package dev.mcagora.config;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;

/**
 * 配置极端值护栏（0.6.1 / 决策 D-049）：把容易导致除零、500% 税、负数奖励等
 * 危险的配置项收敛到安全值，并把问题记入 warnings 由启动/重载日志输出。
 * 纯函数、无 Bukkit 依赖，便于单测。
 */
public final class ConfigGuard {

    private ConfigGuard() {}

    /** market.base-tax：原始“元”值，须 ∈[0,1)；折算为 permille。非法 → 50（5%）并告警。 */
    public static int baseTaxPermille(String raw, List<String> warns) {
        try {
            BigDecimal b = new BigDecimal(raw == null ? "" : raw.trim());
            if (b.signum() < 0 || b.compareTo(BigDecimal.ONE) >= 0) {
                warn(warns, "market.base-tax=" + raw + " 超出 [0,1)，已回退 0.05（5%）");
                return 50;
            }
            return (int) Math.round(b.movePointRight(3).doubleValue());
        } catch (Exception e) {
            warn(warns, "market.base-tax 无法解析（" + raw + "），已回退 0.05（5%）");
            return 50;
        }
    }

    /** 金额配置（元字符串）：必须 > 0，否则回退 fallbackCents 并告警。 */
    public static long positiveCents(String raw, long fallbackCents, String name, List<String> warns) {
        try {
            long cents = dev.mcagora.util.Money.roundCents(new BigDecimal(raw == null ? "" : raw.trim()));
            if (cents <= 0) {
                warn(warns, name + "=" + raw + " 必须 > 0，已回退 " + fmt(fallbackCents));
                return fallbackCents;
            }
            return cents;
        } catch (Exception e) {
            warn(warns, name + " 无法解析（" + raw + "），已回退 " + fmt(fallbackCents));
            return fallbackCents;
        }
    }

    /** 整数配置须 ≥ min，否则回退 fallback 并告警。 */
    public static int atLeastInt(int raw, int min, int fallback, String name, List<String> warns) {
        if (raw < min) {
            warn(warns, name + "=" + raw + " 必须 ≥ " + min + "，已回退 " + fallback);
            return fallback;
        }
        return raw;
    }

    /** 模块灰度：off/readonly/readwrite；非法 → readwrite 并告警（不使用 fail-open 的静默）。 */
    public static String moduleMode(String raw, String name, List<String> warns) {
        String v = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if (v.equals("off") || v.equals("readonly") || v.equals("readwrite")) return v;
        warn(warns, "web.modules." + name + "=" + raw + " 非法（应为 off/readonly/readwrite），已回退 readwrite");
        return "readwrite";
    }

    private static void warn(List<String> warns, String msg) {
        if (warns != null) warns.add(msg);
    }

    private static String fmt(long cents) {
        return dev.mcagora.util.Money.format(cents);
    }
}
