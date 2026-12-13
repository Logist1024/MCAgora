package com.mcagora.gui;

import com.mcagora.core.ConfigManager;
import com.mcagora.economy.Money;
import com.mcagora.guild.Guild;
import com.mcagora.guild.GuildService;
import com.mcagora.guild.TreasuryService;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.plugin.java.JavaPlugin;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 公会面板（§3.6 箱子界面，P1 简化版）：
 *
 * <ul>
 *   <li>顶部：公会名/标签/人数/资金池/费率信息；</li>
 *   <li>中部：成员列表（头颅 + 职位/加入时间）；</li>
 *   <li>底部：快捷存入（10/100/全部）、命令帮助、关闭。</li>
 * </ul>
 *
 * <p>复杂成员管理操作（邀请/踢人/升降职/转让/解散）走命令（§3.6 完整交互后续 Phase 增强）。</p>
 */
public final class GuildPanel implements Listener {

    /** 面板 Holder（事件识别）。 */
    public static final class Holder implements InventoryHolder {
        @Override
        public Inventory getInventory() {
            return null;
        }
    }

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    private final JavaPlugin plugin;
    private final GuildService guilds;
    private final TreasuryService treasury;
    private final ConfigManager config;

    public GuildPanel(JavaPlugin plugin, GuildService guilds, TreasuryService treasury, ConfigManager config) {
        this.plugin = plugin;
        this.guilds = guilds;
        this.treasury = treasury;
        this.config = config;
    }

    /** 打开面板（主线程）。 */
    public void open(Player player) {
        GuildService.Membership ms;
        try {
            ms = guilds.requireMembership(player.getUniqueId());
        } catch (GuildService.GuildRuleException e) {
            player.sendMessage("§c" + e.getMessage());
            return;
        }
        Guild g = ms.guild();
        List<Guild.Member> members = guilds.membersOf(g.id());

        Inventory inv = Bukkit.createInventory(new Holder(), 54,
                "§8公会 " + g.name() + " [" + g.tag() + "]");

        // 顶部信息条（0-8）
        inv.setItem(0, item(Material.NETHER_STAR, "§6" + g.name() + " §7[" + g.tag() + "]",
                "§7会长 §f" + g.leaderName(),
                "§7成员 §f" + members.size() + "/" + config.maxMembers(),
                "§7创建 §f" + Instant.ofEpochMilli(g.createdAt()).atZone(ZoneId.systemDefault()).format(DATE)));
        inv.setItem(2, item(Material.GOLD_INGOT, "§6公会资金池",
                "§e" + Money.format(g.treasuryCents()) + " 金币",
                "§7预警线 " + Money.format(config.treasuryWarningCents()),
                "§8存入即属公会、不可提取"));
        inv.setItem(4, item(Material.PAPER, "§6抽成费率（会长免收）",
                "§7干部 §e" + Money.describeRate(g.officerRateMilli()),
                "§7成员 §e" + Money.describeRate(g.memberRateMilli()),
                "§8作用于会员市场成交（P3 上线）"));
        inv.setItem(6, item(Material.COMPASS, "§6你的职位", "§e" + ms.role().display(),
                "§7权限见 §f/guild help"));
        inv.setItem(8, item(Material.BOOK, "§6命令帮助",
                "§f/guild invite|kick|promote|demote",
                "§f/guild leader|disband|deposit|setrate",
                "§f/gchat <消息>"));

        // 成员区（9-44，最多 36 ≥ 30 上限）
        int slot = 9;
        for (Guild.Member m : g.sortedMembers(members)) {
            if (slot >= 45) {
                break;
            }
            inv.setItem(slot++, skull(m));
        }

        // 底部操作条（45-53）
        inv.setItem(45, item(Material.GOLD_NUGGET, "§a存入 10 金币", "§7点击向资金池存入（不可提取）"));
        inv.setItem(46, item(Material.GOLD_NUGGET, "§a存入 100 金币", "§7点击向资金池存入（不可提取）"));
        inv.setItem(47, item(Material.GOLD_BLOCK, "§a存入全部余额", "§7点击向资金池存入（不可提取）"));
        inv.setItem(49, item(Material.OAK_DOOR, "§e邀请/踢人/升降职", "§7请使用命令 §f/guild help"));
        inv.setItem(50, item(Material.IRON_DOOR, "§e转让/解散", "§7/guild leader <成员> confirm", "§7/guild disband confirm"));
        inv.setItem(53, item(Material.BARRIER, "§c关闭"));

        player.openInventory(inv);
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        Inventory top = event.getView().getTopInventory();
        if (!(top.getHolder() instanceof Holder)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (event.getClickedInventory() != top) {
            return;
        }
        int slot = event.getSlot();
        switch (slot) {
            case 45 -> doDeposit(player, 1000L);
            case 46 -> doDeposit(player, 10000L);
            case 47 -> doDeposit(player, 0L);
            case 53 -> player.closeInventory();
            default -> {
                // 成员头颅点击：提示详情
                if (slot >= 9 && slot < 45) {
                    ItemStack item = top.getItem(slot);
                    if (item != null && item.getItemMeta() instanceof SkullMeta meta
                            && meta.getOwningPlayer() != null && meta.getOwningPlayer().getName() != null) {
                        player.sendMessage("§7成员 §f" + meta.getOwningPlayer().getName()
                                + " §7- 管理请用 §f/guild help §7命令");
                    }
                }
            }
        }
    }

    private void doDeposit(Player player, long cents) {
        var result = treasury.deposit(player.getUniqueId(), player.getName(), cents);
        player.sendMessage(result.success() ? "§a" + result.message() : "§c" + result.message());
        // 刷新面板（重新拉取资金池数据）
        if (result.success()) {
            open(player);
        }
    }

    private ItemStack item(Material material, String name, String... lore) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(name);
            meta.setLore(List.of(lore));
            item.setItemMeta(meta);
        }
        return item;
    }

    private ItemStack skull(Guild.Member m) {
        ItemStack item = new ItemStack(Material.PLAYER_HEAD);
        SkullMeta meta = (SkullMeta) item.getItemMeta();
        if (meta != null) {
            meta.setOwningPlayer(Bukkit.getOfflinePlayer(m.uuid()));
            String color = switch (m.role()) {
                case LEADER -> "§c";
                case OFFICER -> "§e";
                case MEMBER -> "§f";
            };
            meta.setDisplayName(color + m.name() + " §7[" + m.roleDisplay() + "]");
            meta.setLore(List.of(
                    "§7加入 §f" + Instant.ofEpochMilli(m.joinedAt()).atZone(ZoneId.systemDefault()).format(DATE),
                    "§8点击查看提示"));
            item.setItemMeta(meta);
        }
        return item;
    }
}
