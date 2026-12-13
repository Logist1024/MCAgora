package com.mcagora.guild;

/**
 * 公会三级职位（§3.4）。
 */
public enum GuildRole {

    MEMBER(0, "成员"),
    OFFICER(1, "干部"),
    LEADER(2, "会长");

    private final int code;
    private final String display;

    GuildRole(int code, String display) {
        this.code = code;
        this.display = display;
    }

    public int code() {
        return code;
    }

    public String display() {
        return display;
    }

    /** 数据库 code → 枚举。 */
    public static GuildRole of(int code) {
        return switch (code) {
            case 2 -> LEADER;
            case 1 -> OFFICER;
            default -> MEMBER;
        };
    }

    /** 是否 >= 干部（租地/代付租金/邀请/踢人权限线，§3.4）。 */
    public boolean isAtLeastOfficer() {
        return this != MEMBER;
    }

    /** 是否会长。 */
    public boolean isLeader() {
        return this == LEADER;
    }
}
