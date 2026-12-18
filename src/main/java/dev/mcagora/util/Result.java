package dev.mcagora.util;

import java.util.Arrays;

/**
 * 服务层统一返回：成功带值，失败带 messages.yml 的错误码与占位参数。
 * 错误码即 messages.yml 的节.key（如 "guild.name-taken"）。
 */
public final class Result<T> {

    public final boolean ok;
    public final String code;      // 失败时的文案键；成功时为 null
    public final Object[] args;    // 失败时的占位符参数
    public final T value;          // 成功时的返回值

    private Result(boolean ok, String code, Object[] args, T value) {
        this.ok = ok;
        this.code = code;
        this.args = args;
        this.value = value;
    }

    public static <T> Result<T> success(T value) {
        return new Result<>(true, null, null, value);
    }

    public static <T> Result<T> fail(String code, Object... args) {
        return new Result<>(false, code, args, null);
    }

    @Override
    public String toString() {
        return ok ? "Result(" + value + ")" : "Result(" + code + ": " + Arrays.toString(args) + ")";
    }
}
