package dev.mcagora.util;

import java.util.UUID;

/** UUID 与数据库存储格式（32 位无横线小写）互转。 */
public final class Ids {

    public static String fmt(UUID uuid) {
        return uuid.toString().replace("-", "");
    }

    public static UUID parse(String stored) {
        String s = stored.trim().toLowerCase();
        if (s.length() == 32) {
            s = s.substring(0, 8) + "-" + s.substring(8, 12) + "-" + s.substring(12, 16)
                    + "-" + s.substring(16, 20) + "-" + s.substring(20);
        }
        return UUID.fromString(s);
    }

    private Ids() {}
}
