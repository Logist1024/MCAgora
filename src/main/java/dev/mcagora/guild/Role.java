package dev.mcagora.guild;

/** 三级职位（§3.4）：会长 / 干部 / 成员。 */
public enum Role {
    LEADER, OFFICER, MEMBER;

    public int rank() {
        return switch (this) {
            case LEADER -> 3;
            case OFFICER -> 2;
            case MEMBER -> 1;
        };
    }

    public static Role of(String stored) {
        return Role.valueOf(stored);
    }

    /** 中文显示名。 */
    public String displayName() {
        return switch (this) {
            case LEADER -> "会长";
            case OFFICER -> "干部";
            case MEMBER -> "成员";
        };
    }
}
