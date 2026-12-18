package dev.mcagora.util;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

/**
 * 日期键工具（领地日结 / 每日任务 / 签到的持久化日期判定，§5.5/§4.5）。
 * 日期键为 ISO-8601 本地日期字符串（如 "2026-12-20"），比较与加减基于字符串序与 LocalDate，
 * 不读系统时钟——时刻与生态时区一律由调用方显式传入（可测试时钟约束）。
 */
public final class DayKey {

    /** 时刻 → 生态时区下的日期键。 */
    public static String of(long epochMillis, ZoneId zone) {
        return LocalDate.ofInstant(Instant.ofEpochMilli(epochMillis), zone).toString();
    }

    /** 日期键加 n 天。 */
    public static String plusDays(String day, int n) {
        return LocalDate.parse(day).plusDays(n).toString();
    }

    /** day1 - day2 的天数差（正数表示 day1 更晚）。 */
    public static int diffDays(String day1, String day2) {
        return (int) java.time.temporal.ChronoUnit.DAYS.between(LocalDate.parse(day2), LocalDate.parse(day1));
    }

    /** 合法性校验（解析失败抛 DateTimeParseException）。 */
    public static LocalDate parse(String day) {
        return LocalDate.parse(day);
    }

    private DayKey() {}
}
