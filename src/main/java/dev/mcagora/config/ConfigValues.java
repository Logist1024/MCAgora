package dev.mcagora.config;

import org.bukkit.configuration.file.FileConfiguration;

import java.math.BigDecimal;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;

/** 避免 Bukkit getInt 静默截断或溢出。提示字段与实际回退值，不打印原配置（可能含秘密）。 */
record ConfigValues(FileConfiguration yaml, List<String> warnings) {
    private <T> T parse(String field, T fallback, Function<String, T> parser) {
        if (!yaml.contains(field)) return fallback;
        try {
            return parser.apply(yaml.getString(field, "").trim());
        } catch (IllegalArgumentException | ArithmeticException | java.time.DateTimeException e) {
            warnings.add(field + " 无效，已回退 " + fallback);
            return fallback;
        }
    }

    int number(String field, int fallback, int min, int max) {
        return parse(field, fallback, raw -> {
            int value = Integer.parseInt(raw);
            if (value < min || value > max) throw new IllegalArgumentException();
            return value;
        });
    }

    boolean flag(String field, boolean fallback) {
        return parse(field, fallback, raw -> switch (raw.toLowerCase(Locale.ROOT)) {
            case "true" -> true;
            case "false" -> false;
            default -> throw new IllegalArgumentException();
        });
    }

    long cents(String field, long fallback, boolean positive) {
        return decimal(field, BigDecimal.valueOf(fallback, 2), 2, positive ? 1 : 0, Integer.MAX_VALUE)
                .movePointRight(2).longValueExact();
    }

    BigDecimal rate(String field, int fallback, int maxPermille) {
        return decimal(field, BigDecimal.valueOf(fallback, 3), 3, 0, maxPermille);
    }

    private BigDecimal decimal(String field, BigDecimal fallback, int precision, int min, int max) {
        return parse(field, fallback, raw -> {
            if (!raw.matches("[0-9]{1,12}(?:\\.[0-9]{1,12})?")) throw new IllegalArgumentException();
            BigDecimal value = new BigDecimal(raw);
            int units = value.movePointRight(precision).intValueExact();
            if (units < min || units > max) throw new IllegalArgumentException();
            return value;
        });
    }

    ZoneId timezone() {
        return parse("timezone", ZoneId.of("Asia/Shanghai"), ZoneId::of);
    }

    LocalTime backupTime() {
        return parse("backup.time", LocalTime.of(4, 0), LocalTime::parse);
    }

    String module(String field) {
        return parse(field, "off", raw -> switch (raw.toLowerCase(Locale.ROOT)) {
            case "off", "false" -> "off"; // YAML 1.1 可能将未加引号的 off 解析为 false
            case "readonly", "readwrite" -> raw.toLowerCase(Locale.ROOT);
            default -> throw new IllegalArgumentException();
        });
    }
}
