package dev.mcagora.gui;

import dev.mcagora.McAgoraPlugin;
import dev.mcagora.cache.Views.GuildSnapshot;
import dev.mcagora.land.GridMath;
import dev.mcagora.land.LeaseView;
import dev.mcagora.util.Money;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.List;

/**
 * 领地地图 GUI（§5.2 /land map，决策 D-011）：
 * 62×62 地块用 9×5 滑窗分页展示（每页 45 块 + 底行平移按钮），
 * 点空地 → 租地确认屏（等级/天数/总价），点自家地块 → 管理屏（续租/自动续费/传送），
 * 点他公会地块 → 聊天栏显示公会标签信息。全部写操作走 LandService 串行队列。
 */
public final class LandMapPanel {

    /** 主图窗口：9 列 × 5 行。 */
    public static final int WIN_W = 9;
    public static final int WIN_H = 5;
    private static final int[] RENT_DAYS = {1, 7, 14, 30};

    private final McAgoraPlugin plugin;

    public LandMapPanel(McAgoraPlugin plugin) {
        this.plugin = plugin;
    }

    // ---------- 主图 ----------

    public void openMap(Player viewer, int cx0, int cz0) {
        cx0 = Math.max(0, Math.min(cx0, GridMath.GRID - WIN_W));
        cz0 = Math.max(0, Math.min(cz0, GridMath.GRID - WIN_H));
        GuildSnapshot myGuild = plugin.cache().guildOf(viewer.getUniqueId());
        String title = ChatColor.translateAlternateColorCodes('&',
                "&8领地地图 &7X" + cx0 + "-" + (cx0 + WIN_W - 1)
                        + " Z" + cz0 + "-" + (cz0 + WIN_H - 1));
        LandMapHolder holder = LandMapHolder.map(this, cx0, cz0);
        Inventory inv = Bukkit.createInventory(holder, 54, title);
        holder.bindInventory(inv);

        for (int row = 0; row < WIN_H; row++) {
            for (int col = 0; col < WIN_W; col++) {
                int cx = cx0 + col;
                int cz = cz0 + row;
                inv.setItem(row * WIN_W + col, plotItem(myGuild, cx, cz));
            }
        }
        fillNavBar(inv, cx0, cz0, myGuild);
        viewer.openInventory(inv);
    }

    private ItemStack plotItem(GuildSnapshot myGuild, int cx, int cz) {
        int plotId = GridMath.plotId(cx, cz);
        LeaseView lease = plugin.land().lease(plotId);
        Material mat;
        String name;
        List<String> lore = new ArrayList<>();
        String pos = "(" + cx + ", " + cz + ")";
        if (lease == null) {
            mat = Material.LIME_STAINED_GLASS_PANE;
            name = "&a空置 " + pos;
            lore.add(color("&7左键：租地设置"));
            lore.add(color("&8租金：普通 " + Money.format(plugin.config().land().normalRentCents())
                    + " / 高级 " + Money.format(plugin.config().land().premiumRentCents()) + " 每天"));
        } else if (myGuild != null && lease.guildId() == myGuild.id()) {
            boolean grace = LeaseView.GRACE.equals(lease.state());
            mat = grace ? Material.ORANGE_CONCRETE
                    : ("PREMIUM".equals(lease.tier()) ? Material.PURPLE_CONCRETE : Material.BLUE_CONCRETE);
            name = (grace ? "&6宽限期 " : "PREMIUM".equals(lease.tier()) ? "&5自家高级 " : "&9自家 ")
                    + pos;
            lore.add(color("&7付至：&e" + lease.paidUntilDay()));
            lore.add(color("&7状态：" + (grace ? "&c宽限期" : "&a正常")
                    + " &7自动续费：" + (lease.autoRenew() ? "&a开" : "&c关")));
            lore.add(color("&7左键：管理（续租/自动/传送）"));
        } else {
            GuildSnapshot owner = plugin.cache().guild(lease.guildId());
            mat = Material.GRAY_CONCRETE;
            name = "&7[" + (owner == null ? "?" : owner.tag()) + "] " + pos;
            lore.add(color("&7所属公会：" + (owner == null ? "?" : owner.name())));
            lore.add(color("&7" + ("PREMIUM".equals(lease.tier()) ? "高级领地" : "普通领地")));
        }
        ItemStack item = new ItemStack(mat);
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName(color(name));
        meta.setLore(lore);
        meta.getPersistentDataContainer().set(
                new org.bukkit.NamespacedKey(plugin, "gui_plot"),
                PersistentDataType.INTEGER, plotId);
        item.setItemMeta(meta);
        return item;
    }

    private void fillNavBar(Inventory inv, int cx0, int cz0, GuildSnapshot myGuild) {
        inv.setItem(45, MenuHolder.button(plugin, new ItemStack(Material.ARROW), "prev_x",
                color("&7◀ 西移窗（X-" + WIN_W + "）"), List.of()));
        inv.setItem(46, MenuHolder.button(plugin, new ItemStack(Material.ARROW), "prev_z",
                color("&7◀ 北移窗（Z-" + WIN_H + "）"), List.of()));
        inv.setItem(47, plain(Material.MAP,
                color("&6当前窗口 &7X" + cx0 + "-" + (cx0 + WIN_W - 1) + " Z" + cz0 + "-" + (cz0 + WIN_H - 1))));
        inv.setItem(48, MenuHolder.button(plugin, new ItemStack(Material.ARROW), "next_z",
                color("&7南移窗（Z+" + WIN_H + "）▶"), List.of()));
        inv.setItem(49, MenuHolder.button(plugin, new ItemStack(Material.ARROW), "next_x",
                color("&7东移窗（X+" + WIN_W + "）▶"), List.of()));
        inv.setItem(50, plain(Material.NAME_TAG, color("&e我的领地 &7"
                + (myGuild == null ? "未加入公会" : plugin.land().leasesOfGuild(myGuild.id()).size() + " 块"))));
        inv.setItem(51, MenuHolder.button(plugin, new ItemStack(Material.SUNFLOWER), "refresh",
                color("&7刷新"), List.of()));
        inv.setItem(52, plain(Material.BOOK, color(color(
                "&8图例：&a空置 &f| &9自家 &f| &5自家高级 &f| &6宽限期 &f| &8他公会"))));
        inv.setItem(53, MenuHolder.button(plugin, new ItemStack(Material.BARRIER), "close",
                color("&c关闭"), List.of()));
    }

    // ---------- 租地确认屏 ----------

    public void openRentSetup(Player viewer, int plotId, boolean premium, int days) {
        int cx = GridMath.cxOf(plotId);
        int cz = GridMath.czOf(plotId);
        LandMapHolder holder = LandMapHolder.rentSetup(this, plotId, cx, cz, premium, days);
        Inventory inv = Bukkit.createInventory(holder, 27, color("&8租地确认 &7(" + cx + ", " + cz + ")"));
        holder.bindInventory(inv);

        inv.setItem(4, MenuHolder.button(plugin,
                new ItemStack(premium ? Material.PURPLE_CONCRETE : Material.BLUE_CONCRETE),
                "toggle_tier",
                color(premium ? "&5等级：高级（点击切换为普通）" : "&9等级：普通（点击切换为高级）"),
                List.of(color("&7" + (premium ? "仅会长/干部可进入与交互" : "本会成员可建造，外人不可交互")))));
        long perDay = premium ? plugin.config().land().premiumRentCents()
                : plugin.config().land().normalRentCents();
        for (int i = 0; i < RENT_DAYS.length; i++) {
            int d = RENT_DAYS[i];
            boolean selected = d == days;
            inv.setItem(10 + i, MenuHolder.button(plugin,
                    new ItemStack(selected ? Material.LIME_CONCRETE : Material.WHITE_CONCRETE),
                    "day_" + d,
                    color((selected ? "&a" : "&7") + d + " 天"),
                    List.of(color("&7总价 &e" + Money.format(perDay * d)))));
        }
        inv.setItem(16, plain(Material.EMERALD, color("&6总价：&e" + Money.format(perDay * days)
                + " &7（" + days + " 天 × " + Money.format(perDay) + "）")));
        inv.setItem(21, MenuHolder.button(plugin, new ItemStack(Material.RED_CONCRETE), "cancel",
                color("&c取消"), List.of()));
        inv.setItem(25, MenuHolder.button(plugin, new ItemStack(Material.LIME_CONCRETE), "confirm_rent",
                color("&a确认租下"),
                List.of(color("&7将从公会资金池扣除"), color("&7会长/干部可租（自动续费默认开启）"))));
        viewer.openInventory(inv);
    }

    // ---------- 地块管理屏（自家） ----------

    public void openManage(Player viewer, int plotId) {
        LeaseView lease = plugin.land().lease(plotId);
        if (lease == null) return;
        int cx = GridMath.cxOf(plotId);
        int cz = GridMath.czOf(plotId);
        LandMapHolder holder = LandMapHolder.manage(this, plotId, cx, cz);
        Inventory inv = Bukkit.createInventory(holder, 27, color("&8地块管理 &7(" + cx + ", " + cz + ")"));
        holder.bindInventory(inv);

        boolean grace = LeaseView.GRACE.equals(lease.state());
        inv.setItem(4, plain("PREMIUM".equals(lease.tier()) ? Material.PURPLE_CONCRETE : Material.BLUE_CONCRETE,
                color("&9自家地块 (" + cx + ", " + cz + ")")));
        for (int i = 0; i < RENT_DAYS.length; i++) {
            int d = RENT_DAYS[i];
            inv.setItem(9 + i, MenuHolder.button(plugin, new ItemStack(Material.PAPER),
                    "renew_" + d, color("&e续租 " + d + " 天"),
                    List.of(color("&7从资金池支付 &e" + Money.format(rentPerDay(lease) * d)))));
        }
        inv.setItem(13, MenuHolder.button(plugin,
                new ItemStack(lease.autoRenew() ? Material.LEVER : Material.GUNPOWDER),
                "toggle_auto",
                color(lease.autoRenew() ? "&a自动续费：开（点击关闭）" : "&c自动续费：关（点击开启）"),
                List.of(color("&7自动续费每日 0 点扣 1 天租金（§5.5）"))));
        inv.setItem(15, plain(Material.CLOCK, color("&7付至：&e" + lease.paidUntilDay()
                + (grace ? " &c（宽限期 " + lease.graceUntilDay() + " 前）" : ""))));
        inv.setItem(16, MenuHolder.button(plugin, new ItemStack(Material.ENDER_PEARL), "tp",
                color("&d传送到地块中心"), List.of()));
        inv.setItem(22, MenuHolder.button(plugin, new ItemStack(Material.ARROW), "back",
                color("&7返回地图"), List.of()));
        viewer.openInventory(inv);
    }

    private long rentPerDay(LeaseView lease) {
        return plugin.config().land().rentCents(lease.tier());
    }

    // ---------- 点击路由 ----------

    public void handleClick(Player player, InventoryClickEvent event, String action) {
        if (!(event.getView().getTopInventory().getHolder() instanceof LandMapHolder holder)) return;
        String a = action == null ? "" : action;
        switch (holder.screen) {
            case MAP -> routeMap(player, holder, a, event.getCurrentItem());
            case RENT_SETUP -> routeRentSetup(player, holder, a);
            case MANAGE -> routeManage(player, holder, a);
        }
    }

    private void routeMap(Player player, LandMapHolder holder, String action, ItemStack clicked) {
        switch (action) {
            case "prev_x" -> openMap(player, holder.cx0 - WIN_W, holder.cz0);
            case "next_x" -> openMap(player, holder.cx0 + WIN_W, holder.cz0);
            case "prev_z" -> openMap(player, holder.cx0, holder.cz0 - WIN_H);
            case "next_z" -> openMap(player, holder.cx0, holder.cz0 + WIN_H);
            case "refresh" -> openMap(player, holder.cx0, holder.cz0);
            case "close" -> player.closeInventory();
            case "" -> {
                if (clicked == null) return;
                Integer plotId = plotIdOf(clicked);
                if (plotId == null) return;
                LeaseView lease = plugin.land().lease(plotId);
                GuildSnapshot myGuild = plugin.cache().guildOf(player.getUniqueId());
                if (lease == null) {
                    if (myGuild == null) {
                        plugin.messages().send(player, "land.not-in-guild");
                        return;
                    }
                    openRentSetup(player, plotId, false, 7);
                } else if (myGuild != null && lease.guildId() == myGuild.id()) {
                    openManage(player, plotId);
                } else {
                    GuildSnapshot owner = plugin.cache().guild(lease.guildId());
                    plugin.messages().send(player, "land.info-line",
                            GridMath.cxOf(plotId), GridMath.czOf(plotId),
                            "PREMIUM".equals(lease.tier()) ? "高级" : "普通",
                            Money.format(rentPerDay(lease)),
                            owner == null ? "?" : owner.name());
                }
            }
            default -> { }
        }
    }

    private void routeRentSetup(Player player, LandMapHolder holder, String action) {
        switch (action) {
            case "toggle_tier" -> openRentSetup(player, holder.plotId, !holder.premium, holder.days);
            case "cancel" -> openMap(player, holder.cx0, holder.cz0);
            case "confirm_rent" -> doRent(player, holder);
            default -> {
                if (action.startsWith("day_")) {
                    try {
                        openRentSetup(player, holder.plotId, holder.premium,
                                Integer.parseInt(action.substring(4)));
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }
    }

    private void doRent(Player player, LandMapHolder holder) {
        GuildSnapshot myGuild = plugin.cache().guildOf(player.getUniqueId());
        if (myGuild == null) {
            plugin.messages().send(player, "land.not-in-guild");
            return;
        }
        long now = System.currentTimeMillis();
        plugin.land().rent(myGuild.id(), player.getUniqueId(), holder.cx0, holder.cz0,
                        holder.days, holder.premium, now)
                .whenComplete((r, t) -> plugin.scheduler().sync(() -> {
                    if (t != null || r == null || !r.ok) {
                        sendFail(player, r, t);
                        return;
                    }
                    plugin.messages().send(player, "land.rent-success",
                            holder.cx0, holder.cz0,
                            holder.premium ? "高级" : "普通",
                            holder.days, Money.format(r.value.paidCents()), r.value.paidUntilDay());
                    broadcastGuild(myGuild, "land.rent-broadcast",
                            player.getName(), holder.cx0, holder.cz0,
                            holder.premium ? "高级" : "普通", holder.days);
                    openMap(player, holder.cx0, holder.cz0);
                }));
    }

    private void routeManage(Player player, LandMapHolder holder, String action) {
        switch (action) {
            case "toggle_auto" -> {
                LeaseView lease = plugin.land().lease(holder.plotId);
                if (lease == null) return;
                GuildSnapshot myGuild = plugin.cache().guildOf(player.getUniqueId());
                if (myGuild == null) return;
                boolean target = !lease.autoRenew();
                plugin.land().setAuto(myGuild.id(), player.getUniqueId(), holder.plotId,
                                target, System.currentTimeMillis())
                        .whenComplete((r, t) -> plugin.scheduler().sync(() -> {
                            if (t != null || r == null || !r.ok) {
                                sendFail(player, r, t);
                                return;
                            }
                            plugin.messages().send(player, target ? "land.auto-on" : "land.auto-off",
                                    GridMath.cxOf(holder.plotId), GridMath.czOf(holder.plotId));
                            openManage(player, holder.plotId);
                        }));
            }
            case "tp" -> plugin.landCommand().doTp(player, holder.cx0, holder.cz0);
            case "back" -> openMap(player, GridMath.cxOf(holder.plotId), GridMath.czOf(holder.plotId));
            default -> {
                if (action.startsWith("renew_")) {
                    try {
                        doRenew(player, holder.plotId, Integer.parseInt(action.substring(6)));
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }
    }

    private void doRenew(Player player, int plotId, int days) {
        GuildSnapshot myGuild = plugin.cache().guildOf(player.getUniqueId());
        if (myGuild == null) {
            plugin.messages().send(player, "land.not-in-guild");
            return;
        }
        plugin.land().renew(myGuild.id(), player.getUniqueId(), plotId, days,
                        System.currentTimeMillis())
                .whenComplete((r, t) -> plugin.scheduler().sync(() -> {
                    if (t != null || r == null || !r.ok) {
                        sendFail(player, r, t);
                        return;
                    }
                    plugin.messages().send(player, "land.renew-success",
                            GridMath.cxOf(plotId), GridMath.czOf(plotId), days,
                            Money.format(r.value.paidCents()), r.value.paidUntilDay());
                    openManage(player, plotId);
                }));
    }

    // ---------- 工具 ----------

    private Integer plotIdOf(ItemStack item) {
        if (item == null || !item.hasItemMeta()) return null;
        return item.getItemMeta().getPersistentDataContainer()
                .get(new org.bukkit.NamespacedKey(plugin, "gui_plot"), PersistentDataType.INTEGER);
    }

    private ItemStack plain(Material mat, String name) {
        ItemStack item = new ItemStack(mat);
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName(name);
        item.setItemMeta(meta);
        return item;
    }

    private String color(String s) {
        return ChatColor.translateAlternateColorCodes('&', s);
    }

    private void sendFail(Player player, dev.mcagora.util.Result<?> r, Throwable t) {
        if (r != null && !r.ok) {
            plugin.messages().sendFail(player, r);
        } else {
            plugin.messages().send(player, "error.internal");
        }
        if (t != null) plugin.getLogger().warning("[land-gui] " + t);
    }

    private void broadcastGuild(GuildSnapshot guild, String key, Object... args) {
        String msg = plugin.messages().prefix() + plugin.messages().raw(key, args);
        for (java.util.UUID u : guild.members().keySet()) {
            Player p = plugin.getServer().getPlayer(u);
            if (p != null) p.sendMessage(msg);
        }
    }
}
