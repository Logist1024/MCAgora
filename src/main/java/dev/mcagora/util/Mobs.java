package dev.mcagora.util;

/**
 * "怪物"判定（§8.7 打怪掉落 / §4.5 击杀任务）：只认敌对生物。
 * 纯类层级判断，不依赖运行中的服务端，便于测试。
 */
public final class Mobs {

    private Mobs() {}

    /**
     * 是否敌对生物：僵尸/骷髅/苦力怕/蜘蛛/末影人/史莱姆/恶魂/幻翼/守卫者/潜影贝/疣猪兽/劫掠兽/凋灵/
     * 监守者等（Bukkit 的 {@link org.bukkit.entity.Enemy} 标记接口，含史莱姆、恶魂这类不是 Monster 的敌对生物）。
     * 牛羊鸡等动物、村民、傀儡、蝙蝠、鱼、盔甲架都不是——否则刷动物就能刷金币（D-031）。
     */
    public static boolean isMonster(Class<?> entityType) {
        return org.bukkit.entity.Enemy.class.isAssignableFrom(entityType);
    }
}
