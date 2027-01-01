package dev.mcagora.web;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcagora.McAgoraPlugin;
import dev.mcagora.application.MenuState;
import dev.mcagora.application.PlayerHub.Action;
import dev.mcagora.market.DeliveryFlow;
import dev.mcagora.shop.TradeActions;
import dev.mcagora.shop.TradeService.Kind;
import dev.mcagora.util.Result;
import dev.mcagora.cache.Views.AccountView;
import dev.mcagora.cache.Views.GuildSnapshot;
import dev.mcagora.cache.Views.MemberView;
import dev.mcagora.guild.Role;
import dev.mcagora.land.ChunkMath;
import dev.mcagora.land.LeaseView;
import dev.mcagora.market.ListingView;
import dev.mcagora.market.DeliveryService.ItemRow;
import dev.mcagora.guild.GuildRules;
import dev.mcagora.market.MarketRules;
import dev.mcagora.task.DailyService.DailyView;
import dev.mcagora.task.TaskService.TaskView;
import dev.mcagora.util.Ids;
import dev.mcagora.util.Money;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;

/**
 * 网页 API 实现（§7.3/§7.4）：与游戏内**同一批服务层方法**、同一串行写队列（§11.6），
 * 不为网页另写业务逻辑；权限与游戏内完全一致（写操作按角色校验在服务层事务内）。
 * 高风险操作两步确认（preview 签发一次性确认令牌 → execute 消费，§7.4）。
 * 涉及背包的操作（商店购买/市场上架与购买）要求玩家在线，经主线程调度续接（§11.6）；
 * 其余允许离线操作（纯队列）。
 */
public final class PluginWebApi implements WebServer.WebApi {

    private static final Gson GSON = new Gson();

    public enum ModuleMode { OFF, READONLY, READWRITE }

    private final McAgoraPlugin plugin;
    private final dev.mcagora.web.TokenService tokens;
    private final WebSupport.ConfirmTokens confirms;
    private final java.util.function.Supplier<java.util.Map<String, String>> modules;
    private final WebInventoryBridge inventory;

    public PluginWebApi(McAgoraPlugin plugin, dev.mcagora.web.TokenService tokens,
                        WebSupport.ConfirmTokens confirms,
                        java.util.function.Supplier<java.util.Map<String, String>> modules) {
        this.plugin = plugin;
        this.tokens = tokens;
        this.confirms = confirms;
        this.modules = modules;
        this.inventory = new WebInventoryBridge(plugin);
    }

    // ---------- 入口 ----------

    @Override
    public void handle(WebServer.Request req, BiConsumer<Integer, String> respond) {
        long now = req.now();
        switch (req.kind()) {
            case "LOGIN" -> login(req.token(), req.ip(), now, respond);
            case "LOGOUT" -> audit(now, req.player().toString(), Audit.WEB_LOGOUT.code, req.ip());
            case "API" -> dispatch(req, respond);
            default -> respond.accept(404, "{\"ok\":false,\"error\":\"not-found\"}");
        }
    }

    private void login(String token, String ip, long now, BiConsumer<Integer, String> respond) {
        tokens.verify(token, now).whenComplete((uuid, t) -> plugin.scheduler().sync(() -> {
            if (t != null || uuid == null) {
                audit(now, null, Audit.WEB_LOGIN_FAIL.code, "ip=" + ip);
                respond.accept(401, "{\"ok\":false,\"error\":\"bad-token\"}");
                return;
            }
            String name = "?";
            AccountView acc = plugin.cache().account(uuid);
            if (acc != null) name = acc.name();
            JsonObject out = new JsonObject();
            out.addProperty("ok", true);
            out.addProperty("uuid", uuid.toString());
            out.addProperty("name", name);
            audit(now, name, Audit.WEB_LOGIN.code, "ip=" + ip);
            respond.accept(200, GSON.toJson(out));
        }));
    }

    private void audit(long now, String actor, String action, String detail) {
        plugin.queue().submitTx(conn -> {
            dev.mcagora.audit.AuditLog.write(conn, now,
                    actor == null ? "web:?" : "web:" + actor, action, null, null, detail);
            return dev.mcagora.util.Result.success(null);
        });
    }

    private enum Audit {
        WEB_LOGIN(dev.mcagora.audit.AuditLog.WEB_LOGIN),
        WEB_LOGIN_FAIL(dev.mcagora.audit.AuditLog.WEB_LOGIN_FAIL),
        WEB_LOGOUT(dev.mcagora.audit.AuditLog.WEB_LOGOUT);
        final String code;
        Audit(String code) { this.code = code; }
    }

    // ---------- API 分发 ----------

    private void dispatch(WebServer.Request req, BiConsumer<Integer, String> respond) {
        UUID player = req.player();
        String path = req.path();
        String method = req.method();
        long now = req.now();
        JsonObject body = parseBody(req.bodyJson());

        if (path.equals("/api/me")) {
            me(player, respond);
            return;
        }
        ModuleMode mode = moduleOf(path);
        if (mode == ModuleMode.OFF) {
            respond.accept(403, "{\"ok\":false,\"error\":\"module-off\"}");
            return;
        }
        boolean write = "POST".equals(method);
        boolean mutation = WebWriteAudit.shouldAudit("POST", path) || path.endsWith("/preview");
        if (mutation != write || (!write && !"GET".equals(method))) {
            respond.accept(405, "{\"ok\":false,\"error\":\"method\"}");
            return;
        }
        if (write && mode != ModuleMode.READWRITE) {
            respond.accept(403, "{\"ok\":false,\"error\":\"readonly\"}");
            return;
        }
        // 2026-12-24：在真正执行成功的写请求（execute / shop buy）返回 2xx 时补 WEB_EXEC。
        // 以前 auditWebExec 没有调用点，生产环境从不写 WEB_EXEC；preview 与失败请求不审计。
        final BiConsumer<Integer, String> reply = WebWriteAudit.shouldAudit(method, path)
                ? (status, json) -> {
                    if (status >= 200 && status < 300) {
                        auditWebExec(player, WebWriteAudit.detail(path, body), now);
                    }
                    respond.accept(status, json);
                }
                : respond;
        if (path.startsWith("/api/shop/receipt/") || path.startsWith("/api/mail/receipt/")) {
            receipt(player, path, reply);
            return;
        }
        switch (path) {
            case "/api/summary" -> summary(player, reply);
            case "/api/overview" -> overview(player, now, reply);
            case "/api/guild" -> guildInfo(player, reply);
            case "/api/guild/preview" -> guildPreview(player, body, now, reply);
            case "/api/guild/execute" -> guildExecute(player, body, now, reply);
            case "/api/land" -> landInfo(player, reply);
            case "/api/land/preview" -> landPreview(player, body, now, reply);
            case "/api/land/execute" -> landExecute(player, body, now, reply);
            case "/api/daily" -> dailyInfo(player, now, reply);
            case "/api/daily/checkin" -> dailyCheckin(player, now, reply);
            case "/api/mail" -> mailInfo(player, reply);
            case "/api/mail/claim" -> mailClaim(player, body, now, reply);
            case "/api/inventory" -> inventoryInfo(player, reply);
            case "/api/shop" -> shopCatalog(reply);
            case "/api/shop/buy" -> shopBuy(player, body, now, reply);
            case "/api/shop/sell" -> shopSell(player, body, now, reply);
            case "/api/market" -> marketList(reply);
            case "/api/market/list" -> marketListCreate(player, body, now, reply);
            case "/api/market/preview" -> marketPreview(player, body, now, reply);
            case "/api/market/execute" -> marketExecute(player, body, now, reply);
            default -> respond.accept(404, "{\"ok\":false,\"error\":\"not-found\"}");
        }
    }

    private ModuleMode moduleOf(String path) {
        java.util.Map<String, String> m = modules.get();
        String key = path.startsWith("/api/guild") ? "guild"
                : path.startsWith("/api/land") ? "land"
                : path.startsWith("/api/shop") || path.startsWith("/api/market")
                        || path.startsWith("/api/inventory") ? "shopmarket"
                : "overview";
        String v = m.getOrDefault(key, "off");
        try {
            return ModuleMode.valueOf(v.toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return ModuleMode.OFF;
        }
    }

    private JsonObject parseBody(String body) {
        if (body == null || body.isEmpty()) return new JsonObject();
        try {
            JsonObject o = GSON.fromJson(body, JsonObject.class);
            return o == null ? new JsonObject() : o;
        } catch (Exception e) {
            return new JsonObject();
        }
    }

    // ---------- 只读 ----------

    private void me(UUID player, BiConsumer<Integer, String> respond) {
        JsonObject out = new JsonObject();
        AccountView acc = plugin.cache().account(player);
        out.addProperty("ok", true);
        out.addProperty("name", acc == null ? "?" : acc.name());
        out.addProperty("balance", acc == null ? 0 : acc.balanceCents());
        respond.accept(200, GSON.toJson(out));
    }

    private void overview(UUID player, long now, BiConsumer<Integer, String> respond) {
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        AccountView acc = plugin.cache().account(player);
        out.addProperty("balance", acc == null ? 0 : acc.balanceCents());
        GuildSnapshot guild = plugin.cache().guildOf(player);
        if (guild != null) {
            JsonObject g = new JsonObject();
            g.addProperty("id", guild.id());
            g.addProperty("name", guild.name());
            g.addProperty("tag", guild.tag());
            g.addProperty("fund", guild.fundCents());
            g.addProperty("role", guild.roleOf(player) == null ? "?"
                    : guild.roleOf(player).name());
            out.add("guild", g);
        }
        out.addProperty("memberCount", guild == null ? 0 : guild.memberCount());
        // 我的领地
        JsonArray lands = new JsonArray();
        int landCount = 0;
        String soonest = null;
        if (guild != null) {
            for (LeaseView v : plugin.land().leasesOfGuild(guild.id())) {
                JsonObject l = new JsonObject();
                l.addProperty("plot", v.plotKey());
                l.addProperty("cx", v.cx());
                l.addProperty("cz", v.cz());
                l.addProperty("tier", v.tier());
                l.addProperty("state", v.state());
                l.addProperty("paidUntil", v.paidUntilDay());
                l.addProperty("autoRenew", v.autoRenew());
                lands.add(l);
                landCount++;
                if (soonest == null || v.paidUntilDay().compareTo(soonest) < 0) {
                    soonest = v.paidUntilDay();
                }
            }
        }
        out.add("lands", lands);
        out.addProperty("landCount", landCount);
        if (soonest != null) out.addProperty("landSoonestExpiry", soonest);
        // 我的挂单
        JsonArray listings = new JsonArray();
        for (ListingView v : plugin.market().listingsOf(player)) {
            JsonObject l = new JsonObject();
            l.addProperty("id", v.id());
            l.addProperty("item", plugin.itemNames().ofStored(v.itemName()));
            l.addProperty("qty", v.quantity());
            l.addProperty("unitPrice", v.unitPriceCents());
            listings.add(l);
        }
        out.add("listings", listings);
        // 任务 / 签到 / 邮箱（队列异步读取，聚合后一次性应答）
        CompletableFuture<List<TaskView>> tf = plugin.tasks().tasksOf(player, now);
        CompletableFuture<DailyView> df = plugin.daily().viewOf(player, now);
        CompletableFuture<Integer> mf = plugin.delivery().mailCountAsync(player);
        CompletableFuture.allOf(tf, df, mf).whenComplete((v, t) -> {
            if (t != null) {
                problem(respond, "error.internal", null);
                return;
            }
            List<TaskView> tasks = tf.getNow(List.of());
            int done = 0;
            int total = 0;
            for (TaskView tv : tasks) {
                total++;
                if (tv.completed()) done++;
            }
            JsonObject ts = new JsonObject();
            ts.addProperty("done", done);
            ts.addProperty("total", total);
            ts.addProperty("bonus", plugin.config().market().bonusAllCents());
            out.add("taskSummary", ts);
            DailyView d = df.getNow(null);
            JsonObject dj = new JsonObject();
            if (d != null) {
                dj.addProperty("checkedIn", d.checkedIn());
                dj.addProperty("streak", d.streak());
                dj.addProperty("onlineSeconds", d.onlineSeconds());
                dj.addProperty("onlineRewardPaid", d.onlineRewardPaid());
            }
            out.add("daily", dj);
            out.addProperty("mailCount", mf.getNow(0));
            respond.accept(200, GSON.toJson(out));
        });
    }

    // ---------- 公会详情（成员列表） ----------

    private void guildInfo(UUID player, BiConsumer<Integer, String> respond) {
        GuildSnapshot guild = plugin.cache().guildOf(player);
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        if (guild == null) {
            out.add("guild", null);
            out.add("members", new JsonArray());
            respond.accept(200, GSON.toJson(out));
            return;
        }
        GuildRules r = plugin.config().rules();
        JsonObject g = new JsonObject();
        g.addProperty("id", guild.id());
        g.addProperty("name", guild.name());
        g.addProperty("tag", guild.tag());
        g.addProperty("fund", guild.fundCents());
        Role myRole = guild.roleOf(player);
        g.addProperty("role", myRole == null ? "?" : myRole.name());
        g.addProperty("officerFeePermille", guild.officerFeePermille());
        g.addProperty("memberFeePermille", guild.memberFeePermille());
        g.addProperty("officerLimit", r.officerLimit());
        g.addProperty("memberLimit", r.maxMembers());
        g.addProperty("memberCount", guild.memberCount());
        out.add("guild", g);
        // 在线状态需回主线程读 Bukkit（§11.6）
        plugin.scheduler().sync(() -> {
            List<MemberView> sorted = new ArrayList<>(guild.members().values());
            sorted.sort(Comparator.comparingInt((MemberView m) -> m.role().rank()).reversed()
                    .thenComparing(m -> m.name() == null ? "" : m.name()));
            JsonArray members = new JsonArray();
            for (MemberView m : sorted) {
                Player p = Bukkit.getPlayer(m.uuid());
                JsonObject mo = new JsonObject();
                mo.addProperty("name", m.name());
                mo.addProperty("role", m.role().name());
                mo.addProperty("roleText", m.role().displayName());
                mo.addProperty("online", p != null && p.isOnline());
                mo.addProperty("joinedAt", m.joinedAt());
                members.add(mo);
            }
            out.add("members", members);
            respond.accept(200, GSON.toJson(out));
        });
    }

    // ---------- 日常（任务 / 签到 / 在线奖励） ----------

    private void dailyInfo(UUID player, long now, BiConsumer<Integer, String> respond) {
        CompletableFuture<List<TaskView>> tf = plugin.tasks().tasksOf(player, now);
        CompletableFuture<DailyView> df = plugin.daily().viewOf(player, now);
        CompletableFuture.allOf(tf, df).whenComplete((v, t) -> {
            if (t != null) {
                problem(respond, "error.internal", null);
                return;
            }
            JsonObject out = new JsonObject();
            out.addProperty("ok", true);
            JsonArray tasks = new JsonArray();
            for (TaskView tv : tf.getNow(List.of())) {
                JsonObject o = new JsonObject();
                o.addProperty("slot", tv.slot());
                o.addProperty("type", tv.type());
                o.addProperty("target", tv.target());
                o.addProperty("progress", tv.progress());
                o.addProperty("rewardCents", tv.rewardCents());
                o.addProperty("completed", tv.completed());
                o.addProperty("label", dev.mcagora.task.TaskService.taskLabel(tv.type(), tv.target()));
                tasks.add(o);
            }
            out.add("tasks", tasks);
            DailyView d = df.getNow(null);
            JsonObject dj = new JsonObject();
            if (d != null) {
                dj.addProperty("checkedIn", d.checkedIn());
                dj.addProperty("streak", d.streak());
                dj.addProperty("onlineSeconds", d.onlineSeconds());
                dj.addProperty("onlineRewardPaid", d.onlineRewardPaid());
            }
            out.add("daily", dj);
            MarketRules mr = plugin.config().market();
            JsonObject cfg = new JsonObject();
            cfg.addProperty("checkinCents", mr.checkinCents());
            cfg.addProperty("checkinStreakCents", mr.checkinStreakCents());
            cfg.addProperty("checkinStreakDays", mr.checkinStreakDays());
            cfg.addProperty("onlineRewardCents", mr.onlineRewardCents());
            cfg.addProperty("onlineIntervalSeconds", mr.onlineIntervalSeconds());
            cfg.addProperty("onlineDailyCapCents", mr.onlineDailyCapCents());
            cfg.addProperty("bonusAllCents", mr.bonusAllCents());
            out.add("config", cfg);
            respond.accept(200, GSON.toJson(out));
        });
    }

    private void dailyCheckin(UUID player, long now, BiConsumer<Integer, String> respond) {
        plugin.daily().checkin(player, now).whenComplete((r, t) -> {
            JsonObject out = new JsonObject();
            if (t != null || r == null) {
                out.addProperty("ok", false);
                out.addProperty("error", "internal");
                respond.accept(500, GSON.toJson(out));
            } else if (!r.ok) {
                out.addProperty("ok", false);
                out.addProperty("error", r.code);
                respond.accept(400, GSON.toJson(out));
            } else {
                out.addProperty("ok", true);
                out.addProperty("reward", r.value.rewardCents());
                out.addProperty("streak", r.value.streak());
                respond.accept(200, GSON.toJson(out));
            }
        });
    }

    // ---------- 邮箱 ----------

    private void mailInfo(UUID player, BiConsumer<Integer, String> respond) {
        plugin.delivery().mailOf(player).whenComplete((rows, error) -> {
            if (error != null) {
                problem(respond, "error.internal", null);
                return;
            }
            JsonObject out = new JsonObject();
            out.addProperty("ok", true);
            out.addProperty("capacity", plugin.config().market().mailCapacity());
            JsonArray arr = new JsonArray();
            for (ItemRow row : rows) {
                JsonObject o = new JsonObject();
                o.addProperty("id", row.id());
                o.addProperty("item", plugin.itemNames().ofStored(row.itemName()));
                o.addProperty("qty", row.quantity());
                o.addProperty("reason", row.reason());
                o.addProperty("createdAt", row.createdAt());
                arr.add(o);
            }
            out.add("items", arr);
            respond.accept(200, GSON.toJson(out));
        });
    }

    private void mailClaim(UUID player, JsonObject body, long now,
                           BiConsumer<Integer, String> respond) {
        UUID id = operation(body);
        boolean all = body.has("all") && body.get("all").isJsonPrimitive()
                && body.getAsJsonPrimitive("all").isBoolean() && body.get("all").getAsBoolean();
        long mailId = longv(body, "id");
        if (id == null || (all ? body.has("id") : mailId < 1)) {
            problem(respond, "asset.invalid", id);
            return;
        }
        DeliveryFlow.claim(plugin, player, all ? null : mailId, id, now).whenComplete((r, t) -> {
            if (failed(respond, id, r, t)) return;
            JsonObject out = success(id);
            out.add("receipts", GSON.toJsonTree(r.value));
            out.addProperty("claimed", r.value.stream().mapToInt(row -> row.given()).sum());
            out.addProperty("remaining", r.value.stream().mapToInt(row -> row.remaining()).sum());
            out.addProperty("review", r.value.stream().anyMatch(row -> row.state().equals("REVIEW")
                    || row.state().equals("APPLYING")));
            respond.accept(200, GSON.toJson(out));
        });
    }

    // ---------- 背包（主线程快照） ----------

    private void inventoryInfo(UUID player, BiConsumer<Integer, String> respond) {
        plugin.scheduler().sync(() -> {
            Player p = Bukkit.getPlayer(player);
            if (p == null || !p.isOnline()) {
                problem(respond, "asset.offline", null);
                return;
            }
            if (!p.hasPermission(Action.SHOP_SELL.permission()) && !p.hasPermission(Action.MARKET_LIST.permission())) {
                problem(respond, "error.no-permission", null);
                return;
            }
            JsonObject out = new JsonObject();
            out.addProperty("ok", true);
            JsonArray arr = new JsonArray();
            out.addProperty("online", true);
            for (WebInventoryBridge.SlotView s : inventory.snapshot(p)) {
                JsonObject o = new JsonObject();
                o.addProperty("slot", s.slot());
                o.addProperty("version", s.version());
                o.addProperty("material", s.material());
                o.addProperty("name", s.name());
                o.addProperty("amount", s.amount());
                o.addProperty("hasPdc", s.hasPdc());
                o.addProperty("sellable", s.sellable());
                o.addProperty("sellUnit", s.sellUnit());
                arr.add(o);
            }
            out.add("slots", arr);
            respond.accept(200, GSON.toJson(out));
        });
    }

    // ---------- 市场上架（读背包，需在线，主线程重读槽位） ----------

    private void marketListCreate(UUID player, JsonObject body, long now,
                                  BiConsumer<Integer, String> respond) {
        try {
            submitItem(player, body, Kind.LIST, Money.parseCents(str(body, "unitPrice")), respond);
        } catch (NumberFormatException ex) {
            problem(respond, "market.invalid-price", operation(body));
        }
    }

    private void shopSell(UUID player, JsonObject body, long now, BiConsumer<Integer, String> respond) {
        submitItem(player, body, Kind.SELL, longv(body, "sellUnit"), respond);
    }

    private void submitItem(UUID player, JsonObject body, Kind kind, long price,
                            BiConsumer<Integer, String> respond) {
        UUID id = operation(body);
        int slot;
        try {
            slot = Integer.parseInt(str(body, "slot"));
        } catch (NumberFormatException ex) {
            problem(respond, "asset.invalid", id);
            return;
        }
        plugin.trades().submit(player, id, kind, slot, str(body, "version"), false, intv(body, "qty"), price)
                .thenApply(TradeActions::outcome).whenComplete((r, t) -> {
                    if (failed(respond, id, r, t)) return;
                    JsonObject out = success(id);
                    if (kind == Kind.LIST) {
                        out.addProperty("id", r.value.reference());
                        out.addProperty("unitPrice", price);
                    } else {
                        out.addProperty("income", r.value.totalCents());
                        out.addProperty("balance", r.value.balance());
                        out.addProperty("removed", r.value.removed());
                    }
                    out.addProperty("qty", r.value.quantity());
                    respond.accept(200, GSON.toJson(out));
                });
    }

    private void landInfo(UUID player, BiConsumer<Integer, String> respond) {
        // 已租区块全量（读内存缓存）
        JsonArray claims = new JsonArray();
        for (LeaseView v : plugin.land().leasesOfAll()) {
            JsonObject o = new JsonObject();
            o.addProperty("plot", v.plotKey());
            o.addProperty("cx", v.cx());
            o.addProperty("cz", v.cz());
            GuildSnapshot owner = plugin.cache().guild(v.guildId());
            o.addProperty("tag", owner == null ? "?" : owner.tag());
            o.addProperty("mine", owner != null && owner.members().containsKey(player));
            o.addProperty("tier", v.tier());
            o.addProperty("state", v.state());
            o.addProperty("paidUntil", v.paidUntilDay());
            o.addProperty("autoRenew", v.autoRenew());
            claims.add(o);
        }
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.add("claims", claims);
        // 出生点双圈 + 价格配置
        var r = plugin.config().land();
        JsonObject spawn = new JsonObject();
        spawn.addProperty("x", r.spawnX());
        spawn.addProperty("z", r.spawnZ());
        spawn.addProperty("protectRadius", r.spawnProtectRadius());
        spawn.addProperty("rentRadius", r.spawnRentRadius());
        out.add("spawn", spawn);
        JsonObject cfg = new JsonObject();
        cfg.addProperty("normalRent", r.normalRentCents());
        cfg.addProperty("premiumRent", r.premiumRentCents());
        cfg.addProperty("maxPrepaidDays", r.maxPrepaidDays());
        cfg.addProperty("graceDays", r.graceDays());
        cfg.addProperty("maxNormalPerGuild", r.maxNormalPerGuild());
        cfg.addProperty("maxPremiumPerGuild", r.maxPremiumPerGuild());
        cfg.addProperty("worldName", r.worldName());
        out.add("config", cfg);
        // 玩家当前位置（读写 Bukkit 必须回主线程，§11.6）
        plugin.scheduler().sync(() -> {
            try {
                Player p = Bukkit.getPlayer(player);
                if (p != null) {
                    var loc = p.getLocation();
                    JsonObject pl = new JsonObject();
                    pl.addProperty("name", p.getName());
                    pl.addProperty("uuid", p.getUniqueId().toString());
                    pl.addProperty("world", loc.getWorld() == null ? "" : loc.getWorld().getName());
                    pl.addProperty("x", loc.getX());
                    pl.addProperty("y", loc.getY());
                    pl.addProperty("z", loc.getZ());
                    boolean inWorld = loc.getWorld() != null && loc.getWorld().getName()
                            .equals(plugin.config().land().worldName());
                    pl.addProperty("inWorld", inWorld);
                    int cx = ChunkMath.chunkOf((int) Math.floor(loc.getX()));
                    int cz = ChunkMath.chunkOf((int) Math.floor(loc.getZ()));
                    pl.addProperty("cx", cx);
                    pl.addProperty("cz", cz);
                    out.add("player", pl);
                }
            } catch (Exception ignored) {
                // 位置读取失败不影响区块数据
            }
            respond.accept(200, GSON.toJson(out));
        });
    }

    private void shopCatalog(BiConsumer<Integer, String> respond) {
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        double rate = plugin.config().market().shopSellRate();
        JsonArray items = new JsonArray();
        for (dev.mcagora.shop.ShopCatalog.Entry e : plugin.shopCatalog().all()) {
            JsonObject o = new JsonObject();
            o.addProperty("material", e.material().name());
            o.addProperty("name", plugin.itemNames().of(e.material()));
            o.addProperty("category", e.category());
            o.addProperty("buy", e.buyCents());
            o.addProperty("sell", e.sellCents(rate));
            o.addProperty("sellable", e.sellable());
            items.add(o);
        }
        out.add("items", items);
        JsonArray specials = new JsonArray();
        for (dev.mcagora.special.SpecialCatalog.Entry e : plugin.specialCatalog().all()) {
            JsonObject o = new JsonObject();
            o.addProperty("id", e.id());
            o.addProperty("name", plain(e.name()));
            o.addProperty("category", e.category().name());
            o.addProperty("price", e.priceCents());
            o.addProperty("limited", e.limited());
            specials.add(o);
        }
        out.add("specials", specials);
        respond.accept(200, GSON.toJson(out));
    }

    private void marketList(BiConsumer<Integer, String> respond) {
        JsonArray arr = new JsonArray();
        for (ListingView v : plugin.market().activeListings()) {
            JsonObject o = new JsonObject();
            o.addProperty("id", v.id());
            o.addProperty("item", plugin.itemNames().ofStored(v.itemName()));
            o.addProperty("qty", v.quantity());
            o.addProperty("unitPrice", v.unitPriceCents());
            o.addProperty("total", v.totalCents());
            o.addProperty("seller", v.sellerName());
            arr.add(o);
        }
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.add("listings", arr);
        respond.accept(200, GSON.toJson(out));
    }

    private static String plain(String colored) {
        return colored == null ? "" : colored.replaceAll("§[0-9a-fk-or]", "")
                .replaceAll("&[0-9a-fk-or]", "");
    }

    // ---------- 两步确认（公会） ----------

    private void guildPreview(UUID player, JsonObject body, long now,
                              BiConsumer<Integer, String> respond) {
        String action = str(body, "action");
        String payloadHash = guildPayloadHash(action, body, player);
        String token = confirms.issue(player, "guild:" + action, payloadHash, now);
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("action", action);
        out.addProperty("confirmToken", token);
        out.addProperty("ttlSeconds", 60);
        out.addProperty("preview", describe(action, body));
        respond.accept(200, GSON.toJson(out));
    }

    private void guildExecute(UUID player, JsonObject body, long now,
                              BiConsumer<Integer, String> respond) {
        String action = str(body, "action");
        String payloadHash = guildPayloadHash(action, body, player);
        if (!confirms.consume(player, "guild:" + action, payloadHash,
                str(body, "confirmToken"), now)) {
            respond.accept(400, "{\"ok\":false,\"error\":\"confirm-token\"}");
            return;
        }
        GuildSnapshot guild = plugin.cache().guildOf(player);
        if (guild == null) {
            respond.accept(400, "{\"ok\":false,\"error\":\"no-guild\"}");
            return;
        }
        final int gid = guild.id();
        final UUID p = player;
        String name = str(body, "player");
        switch (action) {
            case "deposit" -> {
                long cents;
                try {
                    cents = Money.parseCents(str(body, "amount"));
                } catch (NumberFormatException e) {
                    respond.accept(400, "{\"ok\":false,\"error\":\"bad-amount\"}");
                    return;
                }
                if (cents <= 0) {
                    respond.accept(400, "{\"ok\":false,\"error\":\"bad-amount\"}");
                    return;
                }
                plugin.guilds().donate(gid, p, cents, now).whenComplete((r, t) ->
                        respondResult(respond, r, t, "fund", Money.format(cents)));
            }
            case "fee" -> {
                boolean officer = "officer".equalsIgnoreCase(str(body, "target"));
                int permille;
                try {
                    permille = Integer.parseInt(str(body, "permille").trim());
                } catch (NumberFormatException e) {
                    respond.accept(400, "{\"ok\":false,\"error\":\"guild.fee-invalid\"}");
                    return;
                }
                if (permille < 0 || permille > 50) {
                    respond.accept(400, "{\"ok\":false,\"error\":\"guild.fee-invalid\"}");
                    return;
                }
                plugin.guilds().setFee(gid, p, officer, permille, now)
                        .whenComplete((r, t) -> respondResult(respond, r, t, "permille", null));
            }
            case "kick" -> {
                UUID target = resolve(name);
                if (target == null) {
                    respond.accept(400, "{\"ok\":false,\"error\":\"unknown-player\"}");
                    return;
                }
                plugin.guilds().kick(gid, p, target, now)
                        .whenComplete((r, t) -> respondResult(respond, r, t, "player", name));
            }
            case "transfer" -> {
                UUID target = resolve(name);
                if (target == null) {
                    respond.accept(400, "{\"ok\":false,\"error\":\"unknown-player\"}");
                    return;
                }
                plugin.guilds().transfer(gid, p.toString(), target, false,
                        dev.mcagora.audit.AuditLog.GUILD_TRANSFER, now)
                        .whenComplete((r, t) -> respondResult(respond, r, t, "player", name));
            }
            case "dissolve" -> {
                final var members = new java.util.ArrayList<>(guild.members().keySet());
                plugin.guilds().dissolve(gid, p.toString(), false, now)
                        .whenComplete((r, t) -> {
                            respondResult(respond, r, t, "guild", null);
                            if (r != null && r.ok) {
                                // 名下领地收回（决策 D-043：直接删租约，不清容器）+ 通知成员（D-049）
                                plugin.land().releaseByGuildDetailed(gid, "web", now)
                                        .thenAccept(o -> plugin.scheduler().sync(() ->
                                                dev.mcagora.land.LandNotifier.dispatchTo(
                                                        plugin, o.notices(), members)));
                            }
                        });
            }
            case "invite" -> {
                UUID target = resolve(name);
                if (target == null) {
                    respond.accept(400, "{\"ok\":false,\"error\":\"unknown-player\"}");
                    return;
                }
                plugin.guilds().invite(gid, p, target, now)
                        .whenComplete((r, t) -> respondResult(respond, r, t, "player", name));
            }
            case "promote" -> {
                UUID target = resolve(name);
                if (target == null) {
                    respond.accept(400, "{\"ok\":false,\"error\":\"unknown-player\"}");
                    return;
                }
                plugin.guilds().promote(gid, p, target, now)
                        .whenComplete((r, t) -> respondResult(respond, r, t, "player", name));
            }
            case "demote" -> {
                UUID target = resolve(name);
                if (target == null) {
                    respond.accept(400, "{\"ok\":false,\"error\":\"unknown-player\"}");
                    return;
                }
                plugin.guilds().demote(gid, p, target, now)
                        .whenComplete((r, t) -> respondResult(respond, r, t, "player", name));
            }
            case "leave" -> plugin.guilds().leave(gid, p, now)
                    .whenComplete((r, t) -> respondResult(respond, r, t, "guild", null));
            default -> respond.accept(400, "{\"ok\":false,\"error\":\"bad-action\"}");
        }
    }

    /** 审计网页发起的写操作（WEB_EXEC + 动作名）。 */
    private void auditWebExec(UUID player, String detail, long now) {
        plugin.queue().submitTx(conn -> {
            dev.mcagora.audit.AuditLog.write(conn, now, "web:" + nameOf(player),
                    dev.mcagora.audit.AuditLog.WEB_EXEC, null, null, detail);
            return dev.mcagora.util.Result.success(null);
        });
    }

    private String nameOf(UUID player) {
        AccountView acc = plugin.cache().account(player);
        return acc == null ? "?" : acc.name();
    }

    private <T> void respondResult(BiConsumer<Integer, String> respond,
                                   dev.mcagora.util.Result<T> r, Throwable t,
                                   String key, String value) {
        plugin.scheduler().sync(() -> {
            if (t != null || r == null) {
                respond.accept(500, "{\"ok\":false,\"error\":\"internal\"}");
            } else if (!r.ok) {
                JsonObject out = new JsonObject();
                out.addProperty("ok", false);
                out.addProperty("error", r.code);
                respond.accept(400, GSON.toJson(out));
            } else {
                JsonObject out = new JsonObject();
                out.addProperty("ok", true);
                if (key != null) {
                    out.addProperty(key, value != null ? value
                            : (r.value == null ? "done" : String.valueOf(r.value)));
                }
                respond.accept(200, GSON.toJson(out));
            }
        });
    }

    /** payload 哈希（剔除 confirmToken：preview 与 execute 的哈希基准必须一致）。 */
    private static String payloadHash(String kind, String action, JsonObject body, UUID player) {
        JsonObject copy = body.deepCopy();
        copy.remove("confirmToken");
        return TokenService.sha256Hex(kind + ":" + action + "|" + player + "|"
                + copy.toString());
    }

    private String guildPayloadHash(String action, JsonObject body, UUID player) {
        return payloadHash("guild", action, body, player);
    }

    private String describe(String action, JsonObject body) {
        return switch (action) {
            case "deposit" -> "向公会资金池存入 " + str(body, "amount");
            case "fee" -> "设置抽成费率 " + str(body, "target") + "=" + intv(body, "permille") + "‰";
            case "kick" -> "踢出成员 " + str(body, "player");
            case "transfer" -> "转让会长给 " + str(body, "player");
            case "promote" -> "提拔干部 " + str(body, "player");
            case "demote" -> "降职为成员 " + str(body, "player");
            case "leave" -> "退出公会";
            case "dissolve" -> "解散公会（资金池退还会长）";
            case "invite" -> "邀请 " + str(body, "player");
            default -> action;
        };
    }

    // ---------- 两步确认（领地） ----------

    private void landPreview(UUID player, JsonObject body, long now,
                             BiConsumer<Integer, String> respond) {
        String action = str(body, "action");
        String payloadHash = payloadHash("land", action, body, player);
        String token = confirms.issue(player, "land:" + action, payloadHash, now);
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("action", action);
        out.addProperty("confirmToken", token);
        out.addProperty("preview", "地块操作 " + action + " " + body.toString());
        respond.accept(200, GSON.toJson(out));
    }

    private void landExecute(UUID player, JsonObject body, long now,
                             BiConsumer<Integer, String> respond) {
        String action = str(body, "action");
        String payloadHash = payloadHash("land", action, body, player);
        if (!confirms.consume(player, "land:" + action, payloadHash,
                str(body, "confirmToken"), now)) {
            respond.accept(400, "{\"ok\":false,\"error\":\"confirm-token\"}");
            return;
        }
        GuildSnapshot guild = plugin.cache().guildOf(player);
        if (guild == null) {
            respond.accept(400, "{\"ok\":false,\"error\":\"no-guild\"}");
            return;
        }
        final UUID p = player;
        final int gid = guild.id();
        int cx = intv(body, "cx"), cz = intv(body, "cz");
        int days = Math.max(1, intv(body, "days"));
        long plotKey;
        try {
            plotKey = ChunkMath.keyOf(cx, cz);
        } catch (IllegalArgumentException e) {
            respond.accept(400, "{\"ok\":false,\"error\":\"land.plot-invalid\"}");
            return;
        }
        switch (action) {
            case "rent" -> plugin.land().rent(gid, p, cx, cz, days,
                            body.has("premium") && body.get("premium").isJsonPrimitive()
                                    && body.get("premium").getAsBoolean(), now)
                    .whenComplete((r, t) -> respondResult(respond, r, t, "plot", null));
            case "renew" -> plugin.land().renew(gid, p, plotKey, days, now)
                    .whenComplete((r, t) -> respondResult(respond, r, t, "plot", null));
            case "auto" -> plugin.land().setAuto(gid, p, plotKey,
                            "on".equalsIgnoreCase(str(body, "on")) || intv(body, "on") == 1, now)
                    .whenComplete((r, t) -> respondResult(respond, r, t, "plot", null));
            case "unrent" -> plugin.land().unrent(gid, p, plotKey, now)
                    .whenComplete((r, t) -> respondResult(respond, r, t, "plot", null));
            case "tp" -> {
                // 传送到区块中心地表：Bukkit 调用必须回主线程（§11.6）
                final int tcx = cx, tcz = cz;
                plugin.scheduler().sync(() -> {
                    Player pl = Bukkit.getPlayer(p);
                    var w = plugin.landWorld();
                    if (pl == null || w == null) {
                        respond.accept(400, "{\"ok\":false,\"error\":\"require-online\"}");
                        return;
                    }
                    // 0.6.1/D-049：只允许传送到本公会已租区块；高级需会长/干部
                    dev.mcagora.land.LeaseView lease = plugin.land().lease(plotKey);
                    if (lease == null || lease.guildId() != gid) {
                        respond.accept(400, "{\"ok\":false,\"error\":\"land.not-owner\"}");
                        return;
                    }
                    if (!lease.isNormal()) {
                        Role role = guild.roleOf(p);
                        if (role == null || role.rank() < Role.OFFICER.rank()) {
                            respond.accept(400, "{\"ok\":false,\"error\":\"land.tp-premium-no-entry\"}");
                            return;
                        }
                    }
                    pl.teleport(dev.mcagora.land.LandWorld.tpPoint(w, tcx, tcz));
                    JsonObject out = new JsonObject();
                    out.addProperty("ok", true);
                    respond.accept(200, GSON.toJson(out));
                });
            }
            default -> respond.accept(400, "{\"ok\":false,\"error\":\"bad-action\"}");
        }
    }

    // ---------- 商店 / 市场（涉及背包：要求在线，主线程续接） ----------

    private void shopBuy(UUID player, JsonObject body, long now, BiConsumer<Integer, String> respond) {
        UUID id = operation(body);
        long price = longv(body, "unitCents");
        if (id == null || price <= 0) {
            problem(respond, "asset.invalid", id);
            return;
        }
        plugin.trades().buy(player, id, str(body, "item"), intv(body, "qty"), price).whenComplete((r, t) -> {
            if (failed(respond, id, r, t)) return;
            JsonObject out = success(id);
            out.addProperty("cost", Money.format(r.value.cost()));
            out.addProperty("pendingId", r.value.pendingId());
            respond.accept(200, GSON.toJson(out));
        });
    }

    private void summary(UUID player, BiConsumer<Integer, String> respond) {
        var allowed = java.util.EnumSet.of(Action.WALLET, Action.MAIL);
        if (moduleOf("/api/mail") == ModuleMode.READWRITE) allowed.add(Action.MAIL_CLAIM);
        if (moduleOf("/api/guild") != ModuleMode.OFF) allowed.add(Action.INVITES);
        if (moduleOf("/api/shop") == ModuleMode.READWRITE) {
            allowed.addAll(List.of(Action.SHOP_BUY, Action.SHOP_SELL, Action.MARKET_BUY, Action.MARKET_LIST));
        }
        plugin.scheduler().sync(() -> {
            Player p = Bukkit.getPlayer(player);
            if (p != null) allowed.removeIf(a -> !p.hasPermission(a.permission()));
            plugin.playerHub().summary(player, player, p != null && p.isOnline(), allowed).whenComplete((r, t) -> {
                if (failed(respond, null, r, t)) return;
                JsonObject out = GSON.toJsonTree(r.value).getAsJsonObject();
                out.addProperty("ok", true);
                out.addProperty("timezone", plugin.config().timezone().getId());
                respond.accept(200, GSON.toJson(out));
            });
        });
    }

    private void receipt(UUID player, String path, BiConsumer<Integer, String> respond) {
        UUID id = parseId(path.substring(path.lastIndexOf('/') + 1));
        if (id == null) {
            problem(respond, "asset.invalid", null);
            return;
        }
        if (path.startsWith("/api/mail/")) {
            plugin.delivery().receipts(player, id.toString()).whenComplete((r, t) -> receiptReply(id, respond, r, t));
        } else {
            plugin.trades().service().receipt(player, id).whenComplete((r, t) -> receiptReply(id, respond, r, t));
        }
    }

    private static void receiptReply(UUID id, BiConsumer<Integer, String> respond, Result<?> result, Throwable t) {
        if (failed(respond, id, result, t)) return;
        JsonObject out = success(id);
        out.add("receipt", GSON.toJsonTree(result.value));
        respond.accept(200, GSON.toJson(out));
    }

    private static UUID operation(JsonObject body) { return parseId(str(body, "operationId")); }

    private static UUID parseId(String raw) {
        try { return raw.length() == 36 ? UUID.fromString(raw) : null; }
        catch (IllegalArgumentException ex) { return null; }
    }

    private static JsonObject success(UUID id) {
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("operationId", id.toString());
        return out;
    }

    private static boolean failed(BiConsumer<Integer, String> respond, UUID id, Result<?> r, Throwable t) {
        if (t == null && r != null && r.ok) return false;
        problem(respond, t != null || r == null ? "error.internal" : r.code, id);
        return true;
    }

    private static void problem(BiConsumer<Integer, String> respond, String code, UUID id) {
        JsonObject out = new JsonObject();
        out.addProperty("ok", false);
        out.addProperty("error", code);
        out.addProperty("message", MenuState.Feedback.failure(code).text());
        if (id != null) out.addProperty("operationId", id.toString());
        respond.accept("error.internal".equals(code) ? 500 : 400, GSON.toJson(out));
    }

    private void marketPreview(UUID player, JsonObject body, long now,
                               BiConsumer<Integer, String> respond) {
        String action = str(body, "action");
        String payloadHash = payloadHash("market", action, body, player);
        String token = confirms.issue(player, "market:" + action, payloadHash, now);
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("action", action);
        out.addProperty("confirmToken", token);
        respond.accept(200, GSON.toJson(out));
    }

    private void marketExecute(UUID player, JsonObject body, long now,
                               BiConsumer<Integer, String> respond) {
        String action = str(body, "action");
        String payloadHash = payloadHash("market", action, body, player);
        if (!confirms.consume(player, "market:" + action, payloadHash,
                str(body, "confirmToken"), now)) {
            respond.accept(400, "{\"ok\":false,\"error\":\"confirm-token\"}");
            return;
        }
        final UUID p = player;
        switch (action) {
            case "buy" -> {
                long id = longv(body, "id");
                plugin.trades().buyListing(p, id).whenComplete((r, t) -> {
                    respondResult(respond, r, t, "listing", String.valueOf(id));
                    plugin.scheduler().sync(() -> {
                        dev.mcagora.market.DeliveryFlow.pump(plugin);
                        // 交易类任务刚完成时提示买卖双方（与游戏内购买一致，D-034）
                        if (t == null && r != null && r.ok) {
                            dev.mcagora.market.MarketService.BuyResult b = r.value;
                            plugin.taskProgress().tellOutcome(p, b.buyerTasks());
                            org.bukkit.entity.Player seller = org.bukkit.Bukkit.getPlayer(b.seller());
                            if (seller != null) {
                                plugin.taskProgress().tellOutcome(seller.getUniqueId(), b.sellerTasks());
                            }
                        }
                    });
                });
            }
            case "cancel" -> {
                plugin.market().cancel(p, longv(body, "id"), now).whenComplete((r, t) -> {
                    respondResult(respond, r, t, "listing", String.valueOf(longv(body, "id")));
                    plugin.scheduler().sync(() -> dev.mcagora.market.DeliveryFlow.pump(plugin));
                });
            }
            default -> respond.accept(400, "{\"ok\":false,\"error\":\"bad-action\"}");
        }
    }

    // ---------- 工具 ----------

    private static String str(JsonObject o, String key) {
        return o.has(key) && o.get(key).isJsonPrimitive() ? o.get(key).getAsString() : "";
    }

    private static int intv(JsonObject o, String key) {
        try {
            return o.has(key) && o.get(key).isJsonPrimitive()
                    ? Integer.parseInt(o.get(key).getAsString().trim()) : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static long longv(JsonObject o, String key) {
        try {
            return o.has(key) && o.get(key).isJsonPrimitive()
                    ? Long.parseLong(o.get(key).getAsString().trim()) : 0L;
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    private UUID resolve(String name) {
        if (name == null || name.isEmpty()) return null;
        var acc = plugin.cache().accountByName(name);
        return acc == null ? null : acc.uuid();
    }
}
