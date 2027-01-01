package dev.mcagora.application;

import dev.mcagora.db.WriteQueue;
import dev.mcagora.util.Ids;
import dev.mcagora.util.Result;

import java.time.Clock;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** 手册与网页的本人视图。在线状态由平台提供；视图不是执行凭据。 */
public final class PlayerHub {
    public enum Action {
        WALLET("查看钱包", false), MAIL("查看邮箱", false), INVITES("查看邀请", false),
        MAIL_CLAIM("领取邮件", true), SHOP_BUY("购买商品", true), SHOP_SELL("出售物品", true),
        MARKET_LIST("上架物品", true), MARKET_BUY("购买挂单", true);

        private final String label;
        private final boolean requiresOnline;

        Action(String label, boolean requiresOnline) {
            this.label = label;
            this.requiresOnline = requiresOnline;
        }

        public String permission() {
            return switch (this) {
                case WALLET -> "mcagora.balance";
                case MAIL, MAIL_CLAIM -> "mcagora.mail";
                case INVITES -> "mcagora.guild";
                case SHOP_BUY, SHOP_SELL -> "mcagora.shop";
                case MARKET_LIST, MARKET_BUY -> "mcagora.market";
            };
        }
    }

    public record Option(Action action, String label, boolean enabled, String reasonCode) {}

    /** 未授权的计数为 null，而非 0；余额、费用和差额均为分。 */
    public record Summary(UUID owner, String name, long availableCents, long frozenCents,
                          Integer mailCount, Integer inviteCount, boolean online, long asOf,
                          List<Option> actions) {
        public Summary { actions = List.copyOf(actions); }

        /** 目录单价和手续费由服务端提供。只预览钱包变化，不授权扣款，不模拟发货。 */
        public Result<Quote> quote(Action action, String label, int qty, long unitCents, long feeCents) {
            if (action != Action.SHOP_BUY && action != Action.SHOP_SELL) return Result.fail("asset.invalid");
            var option = actions.stream().filter(o -> o.action == action).findFirst().orElse(null);
            if (option == null) return Result.fail("error.no-permission");
            if (!option.enabled) return Result.fail(option.reasonCode);
            if (label == null || label.isBlank() || unitCents <= 0 || feeCents < 0) return Result.fail("asset.invalid");
            if (qty < 1 || qty > 512) return Result.fail("shop.invalid-qty");
            try {
                long gross = Math.multiplyExact(unitCents, qty);
                long amount = action == Action.SHOP_BUY ? Math.addExact(gross, feeCents) : gross - feeCents;
                if (amount <= 0) return Result.fail("asset.invalid");
                long after = action == Action.SHOP_BUY ? availableCents - amount : Math.addExact(availableCents, amount);
                if (after > Long.MAX_VALUE - frozenCents) return Result.fail("wallet.overflow");
                return Result.success(new Quote(action, label, qty, unitCents, feeCents, amount, availableCents,
                        after < 0 ? null : after, frozenCents, Math.max(0L, -after)));
            } catch (ArithmeticException overflow) {
                return Result.fail("asset.invalid");
            }
        }
    }

    /** 余额不足时 afterCents 留空，不把负余额显示为已成交。商店现货交易不改变冻结。 */
    public record Quote(Action action, String label, int quantity, long unitCents, long feeCents,
                        long amountCents, long beforeCents, Long afterCents, long frozenCents,
                        long shortfallCents) {}

    private static final DateTimeFormatter DISPLAY_TIME = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss");
    private final WriteQueue queue;
    private final Clock clock;

    public PlayerHub(WriteQueue queue, Clock clock) {
        this.queue = queue;
        this.clock = clock;
    }

    public String formatTime(long epochMillis) {
        return DISPLAY_TIME.format(Instant.ofEpochMilli(epochMillis).atZone(clock.getZone()));
    }

    /** 入口与执行前均可调用。不替代交易服务的报价、库存、原槽和归属复查。 */
    public static Result<Void> authorize(Action action, UUID actor, UUID owner, boolean online) {
        if (actor == null || !actor.equals(owner) || action == null) return Result.fail("error.no-permission");
        if (action.requiresOnline && !online) return Result.fail("asset.offline");
        return Result.success(null);
    }

    /** 适配器在主线程提供实时权限；不要把请求正文或上次预览当作授权。 */
    public static Result<Void> authorize(Action action, UUID actor, UUID owner, boolean online,
                                         java.util.function.Predicate<String> hasPermission) {
        var access = authorize(action, actor, owner, online);
        if (!access.ok) return access;
        return hasPermission.test(action.permission()) ? access : Result.fail("error.no-permission");
    }

    public CompletableFuture<Result<Summary>> summary(UUID actor, UUID owner, boolean online) {
        return summary(actor, owner, online, EnumSet.allOf(Action.class));
    }

    /** allowed 由入口依当前模块和读写权限提供，禁止从请求正文读取。单条 SQL 取同一快照。 */
    public CompletableFuture<Result<Summary>> summary(UUID actor, UUID owner, boolean online, Set<Action> allowed) {
        Set<Action> visible = Set.copyOf(allowed);
        if (!authorize(Action.WALLET, actor, owner, online).ok || !visible.contains(Action.WALLET)) {
            return CompletableFuture.completedFuture(Result.fail("error.no-permission"));
        }
        return queue.submit(c -> {
            long now = clock.millis();
            try (var ps = c.prepareStatement("""
                    SELECT p.name, p.balance_cents, p.frozen_cents,
                        (SELECT COUNT(*) FROM mail_items WHERE owner_uuid = p.uuid),
                        (SELECT COUNT(*) FROM guild_invites i JOIN guilds g ON i.guild_id=g.id
                         WHERE i.invitee_uuid=p.uuid AND i.status='PENDING' AND i.expires_at>? AND g.dissolved=0),
                        EXISTS(SELECT 1 FROM market_escrow WHERE owner_uuid=p.uuid)
                    FROM players p WHERE p.uuid=?
                    """)) {
                ps.setLong(1, now);
                ps.setString(2, Ids.fmt(owner));
                try (var rows = ps.executeQuery()) {
                    if (!rows.next()) return Result.fail("wallet.no-account");
                    Integer mail = visible.contains(Action.MAIL) ? rows.getInt(4) : null;
                    Integer invites = visible.contains(Action.INVITES) ? rows.getInt(5) : null;
                    var options = new ArrayList<Option>();
                    for (Action action : Action.values()) {
                        if (!visible.contains(action) || (action == Action.MAIL_CLAIM && mail == null)) continue;
                        String reason = authorize(action, actor, owner, online).code;
                        if (reason == null && action == Action.MAIL_CLAIM && mail == 0) reason = "mail.empty";
                        if (reason == null && action == Action.MARKET_LIST && rows.getBoolean(6)) reason = "market.escrow-block";
                        options.add(new Option(action, action.label, reason == null, reason));
                    }
                    return Result.success(new Summary(owner, rows.getString(1), rows.getLong(2), rows.getLong(3),
                            mail, invites, online, now, options));
                }
            }
        });
    }
}
