package dev.mcagora;

import dev.mcagora.util.Mobs;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Allay;
import org.bukkit.entity.Bat;
import org.bukkit.entity.Blaze;
import org.bukkit.entity.Breeze;
import org.bukkit.entity.Chicken;
import org.bukkit.entity.Cod;
import org.bukkit.entity.Cow;
import org.bukkit.entity.Creeper;
import org.bukkit.entity.EnderDragon;
import org.bukkit.entity.Enderman;
import org.bukkit.entity.Evoker;
import org.bukkit.entity.Frog;
import org.bukkit.entity.Ghast;
import org.bukkit.entity.Guardian;
import org.bukkit.entity.Hoglin;
import org.bukkit.entity.Husk;
import org.bukkit.entity.IronGolem;
import org.bukkit.entity.Phantom;
import org.bukkit.entity.Pig;
import org.bukkit.entity.Piglin;
import org.bukkit.entity.Player;
import org.bukkit.entity.PolarBear;
import org.bukkit.entity.Ravager;
import org.bukkit.entity.Shulker;
import org.bukkit.entity.Skeleton;
import org.bukkit.entity.Slime;
import org.bukkit.entity.Spider;
import org.bukkit.entity.Squid;
import org.bukkit.entity.Villager;
import org.bukkit.entity.Warden;
import org.bukkit.entity.Witch;
import org.bukkit.entity.Wither;
import org.bukkit.entity.Wolf;
import org.bukkit.entity.Zombie;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * "怪物"判定回归（2026-12-20 实测批次 4B 时发现）：打怪掉落与击杀任务原先对一切生物生效——
 * 牛羊鸡、村民甚至盔甲架被玩家打死也掉金币、也计击杀进度，刷动物就能刷金币。
 * 设计 §8.7/§4.5 的口径是"怪"。约束：只认敌对生物（Bukkit 的 Enemy 标记，含史莱姆/恶魂/幻翼/
 * 潜影贝/疣猪兽这些不是 Monster 的敌对生物），并且两个监听器都真的先过这道判定。
 */
class MonsterFilterTest {

    @Test
    void hostileMobsAreMonsters() {
        for (Class<?> c : List.of(Zombie.class, Husk.class, Skeleton.class, Creeper.class, Spider.class,
                Enderman.class, Witch.class, Blaze.class, Guardian.class, Ravager.class, Evoker.class,
                Wither.class, Warden.class, Breeze.class, Piglin.class, Slime.class, Phantom.class,
                Ghast.class, Shulker.class, Hoglin.class, EnderDragon.class)) {
            assertTrue(Mobs.isMonster(c), c.getSimpleName());
        }
    }

    @Test
    void passiveCreaturesAreNotMonsters() {
        for (Class<?> c : List.of(Cow.class, Chicken.class, Pig.class, Villager.class, ArmorStand.class,
                IronGolem.class, PolarBear.class, Wolf.class, Bat.class, Cod.class, Squid.class,
                Frog.class, Allay.class, Player.class)) {
            assertFalse(Mobs.isMonster(c), c.getSimpleName());
        }
    }

    @Test
    void bothListenersCheckMonsterFirst() throws IOException {
        Path listener = Path.of("src", "main", "java", "dev", "mcagora", "listener");
        String drop = Files.readString(listener.resolve("CombatDropListener.java"));
        String task = Files.readString(listener.resolve("TaskProgressListener.java"));
        int onDeath = drop.indexOf("public void onDeath(");
        int onKill = task.indexOf("public void onKill(");
        // 反向自检：确实找到了两个处理方法及其判杀逻辑（否则扫描对象已变）
        assertTrue(onDeath >= 0 && drop.indexOf("getLastDamageCause", onDeath) >= 0
                        && onKill >= 0 && task.indexOf("getLastDamageCause", onKill) >= 0,
                "扫描器自检失败：监听器结构已变");
        int guardDrop = drop.indexOf("Mobs.isMonster(", onDeath);
        assertTrue(guardDrop >= 0 && guardDrop < drop.indexOf("getLastDamageCause", onDeath),
                "打怪掉落监听器未先判定\"是怪物\"（动物也会掉金币）");
        int guardTask = task.indexOf("Mobs.isMonster(", onKill);
        assertTrue(guardTask >= 0 && guardTask < task.indexOf("getLastDamageCause", onKill),
                "击杀任务监听器未先判定\"是怪物\"（杀动物也计击杀）");
    }
}
