package dev.mcagora.gui;

import dev.mcagora.McAgoraPlugin;
import dev.mcagora.cache.Views.GuildSnapshot;
import dev.mcagora.cache.Views.MemberView;
import dev.mcagora.guild.Role;
import dev.mcagora.util.Money;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * 公会箱子面板（§3.6）：顶部概览、分页成员列表、底部功能按钮；
 * 解散走二次确认屏（§3.3）。全部写操作经服务层串行队列；点击由 MenuListener 统一转交 route。
 */
public final class GuildPanel {

    public static final int MEMBERS_PER_PAGE = 36;

    private final McAgoraPlugin plugin;

    public GuildPanel(McAgoraPlugin plugin) {
        this.plugin = plugin;
    }

    // ---------- 打开 ----------

    public void openMain(Player viewer, int guildId, int page) {
        GuildSnapshot snap = plugin.cache().guild(guildId);
        if (snap == null) {
            viewer.closeInventory();
            plugin.messages().send(viewer, "guild.guild-not-found");
            return;
        }
        List<MemberView> members = sortedMembers(snap);
        int pages = Math.max(1, (members.size() + MEMBERS_PER_PAGE - 1) / MEMBERS_PER_PAGE);
        int safePage = Math.max(0, Math.min(page, pages - 1));

        GuildMenuHolder holder = new GuildMenuHolder(
                plugin, GuildMenuHolder.Screen.MAIN, guildId, null, safePage);
        Inventory inv = Bukkit.createInventory(
                holder, 54, color("&8公会面板 &7- &6" + snap.name()));
        holder.bindInventory(inv);

        fillOverview(inv, snap);
        fillMemberPage(inv, members, safePage);
        fillBottomBar(inv, snap, safePage, pages);

        viewer.openInventory(inv);
    }

    public void openMemberMenu(Player viewer, int guildId, UUID target) {
        GuildSnapshot snap = plugin.cache().guild(guildId);
        if (snap == null || snap.member(target) == null) return;
        Role viewerRole = snap.roleOf(viewer.getUniqueId());
        if (viewerRole == null) return;

        GuildMenuHolder holder = new GuildMenuHolder(
                plugin, GuildMenuHolder.Screen.MEMBER, guildId, target, 0);
        Inventory inv = Bukkit.createInventory(
                holder, 27, color("&8成员管理 &7- &e" + nameOf(target)));
        holder.bindInventory(inv);

        inv.setItem(4, memberHead(null, snap.member(target)));

        Role targetRole = snap.member(target).role();
        boolean viewerIsLeader = viewerRole == Role.LEADER;
        boolean targetNotSelf = !target.equals(viewer.getUniqueId());

        if (targetNotSelf && (viewerIsLeader || targetRole == Role.MEMBER)) {
            inv.setItem(10, MenuHolder.button(plugin, new ItemStack(Material.IRON_AXE),
                    "kick", color("&c踢出公会"), List.of(color("&7将被移出公会"))));
        }
        if (viewerIsLeader && targetRole == Role.MEMBER && snap.officerCount() < plugin.config().rules().officerLimit()) {
            inv.setItem(12, MenuHolder.button(plugin, new ItemStack(Material.ANVIL),
                    "promote", color("&a升为干部"), List.of(color("&7干部上限 %limit%")
                            .replace("%limit%", String.valueOf(plugin.config().rules().officerLimit())))));
        }
        if (viewerIsLeader && targetRole == Role.OFFICER) {
            inv.setItem(14, MenuHolder.button(plugin, new ItemStack(Material.LEVER),
                    "demote", color("&e降为成员"), List.of()));
        }
        if (viewerIsLeader && targetNotSelf) {
            inv.setItem(16, MenuHolder.button(plugin, new ItemStack(Material.NETHER_STAR),
                    "transfer", color("&6转让会长"), List.of(color("&7原会长将变为成员"))));
        }
        inv.setItem(22, MenuHolder.button(plugin, new ItemStack(Material.ARROW),
                "back", color("&7返回"), List.of()));
        viewer.openInventory(inv);
    }

    public void openDissolveConfirm(Player viewer, int guildId) {
        GuildSnapshot snap = plugin.cache().guild(guildId);
        if (snap == null || !snap.isLeader(viewer.getUniqueId())) return;
        GuildMenuHolder holder = new GuildMenuHolder(
                plugin, GuildMenuHolder.Screen.CONFIRM, guildId, null, 0);
        Inventory inv = Bukkit.createInventory(holder, 27, color("&c确认解散公会？"));
        holder.bindInventory(inv);
        inv.setItem(11, MenuHolder.button(plugin, new ItemStack(Material.LIME_CONCRETE),
                "confirm_dissolve", color("&a确认解散"),
                List.of(color("&7资金池 &e" + Money.format(snap.fundCents()) + " &7将退还给你"))));
        inv.setItem(15, MenuHolder.button(plugin, new ItemStack(Material.RED_CONCRETE),
                "cancel_dissolve", color("&c取消"), List.of()));
        viewer.openInventory(inv);
    }

    // ---------- 状态查询 / 刷新 ----------

    public boolean isViewing(Player player) {
        return player.getOpenInventory().getTopInventory().getHolder() instanceof GuildMenuHolder;
    }

    public void refreshIfViewing(Player player) {
        if (!(player.getOpenInventory().getTopInventory().getHolder() instanceof GuildMenuHolder h)) {
            return;
        }
        switch (h.screen) {
            case MAIN -> openMain(player, h.guildId, h.page);
            case MEMBER -> openMemberMenu(player, h.guildId, h.target);
            case CONFIRM -> { /* 确认屏保持静态 */ }
        }
    }

    // ---------- 点击路由（全部取消移动由 MenuListener 统一处理；写操作统一走命令层服务入口） ----------

    void route(Player player, GuildMenuHolder holder, InventoryClickEvent event, String action) {
        switch (holder.screen) {
            case MAIN -> routeMain(player, holder, event, action);
            case MEMBER -> routeMember(player, holder, action);
            case CONFIRM -> routeConfirm(player, holder, action);
        }
    }

    private void routeMain(Player player, GuildMenuHolder holder, InventoryClickEvent event, String action) {
        var cmd = plugin.guildCommand();
        switch (action == null ? "" : action) {
            case "prev_page" -> openMain(player, holder.guildId, holder.page - 1);
            case "next_page" -> openMain(player, holder.guildId, holder.page + 1);
            case "close" -> player.closeInventory();
            case "invite" -> cmd.beginInvitePrompt(player);
            case "deposit" -> cmd.beginDepositPrompt(player);
            case "fee" -> cmd.beginFeePrompt(player);
            case "leave" -> cmd.doLeave(player);
            case "dissolve" -> openDissolveConfirm(player, holder.guildId);
            default -> {
                // 无动作的成员头像：PDC gui_member 指向目标成员
                ItemStack clicked = event.getCurrentItem();
                String memberUuid = clicked != null && clicked.hasItemMeta()
                        ? clicked.getItemMeta().getPersistentDataContainer()
                                .get(new org.bukkit.NamespacedKey(plugin, "gui_member"),
                                        PersistentDataType.STRING)
                        : null;
                if (memberUuid != null) {
                    try {
                        openMemberMenu(player, holder.guildId, UUID.fromString(memberUuid));
                    } catch (IllegalArgumentException ignored) {
                    }
                }
            }
        }
    }

    private void routeMember(Player player, GuildMenuHolder holder, String action) {
        var cmd = plugin.guildCommand();
        switch (action == null ? "" : action) {
            case "back" -> openMain(player, holder.guildId, 0);
            case "kick" -> cmd.doKickByUuid(player, holder.target);
            case "promote" -> cmd.doPromoteByUuid(player, holder.target);
            case "demote" -> cmd.doDemoteByUuid(player, holder.target);
            case "transfer" -> cmd.doTransferByUuid(player, holder.target);
            default -> { }
        }
    }

    private void routeConfirm(Player player, GuildMenuHolder holder, String action) {
        switch (action == null ? "" : action) {
            case "confirm_dissolve" -> plugin.guildCommand().doDissolve(player, "confirm");
            case "cancel_dissolve" -> openMain(player, holder.guildId, 0);
            default -> { }
        }
    }

    // ---------- 填充 ----------

    private void fillOverview(Inventory inv, GuildSnapshot snap) {
        inv.setItem(0, plain(Material.NAME_TAG, color("&6" + snap.name())));
        inv.setItem(1, plain(Material.PAPER, color("&7标签：&f" + snap.tag())));
        inv.setItem(2, headOf(snap.leaderUuid(), color("&e会长：&f" + nameOf(snap.leaderUuid()))));
        inv.setItem(3, plain(Material.BONE, color("&7成员：&f" + snap.memberCount()
                + "/" + plugin.config().rules().maxMembers()
                + " &7(干部 " + snap.officerCount() + "/" + plugin.config().rules().officerLimit() + ")")));
        inv.setItem(4, plain(Material.GOLD_INGOT, color("&6资金池：&e" + Money.format(snap.fundCents())
                + " 金币")));
        inv.setItem(5, plain(Material.EMERALD, color("&7抽成：干部 &f"
                + plugin.config().feePermilleText(snap.officerFeePermille())
                + " &7/ 成员 &f" + plugin.config().feePermilleText(snap.memberFeePermille()))));
        inv.setItem(6, plain(Material.CLOCK, color("&7创建于：&f" + plugin.formatDate(snap.createdAt()))));
    }

    private void fillMemberPage(Inventory inv, List<MemberView> members, int page) {
        int from = page * MEMBERS_PER_PAGE;
        int to = Math.min(members.size(), from + MEMBERS_PER_PAGE);
        int slot = 9;
        for (int i = from; i < to; i++) {
            inv.setItem(slot++, memberHead(null, members.get(i)));
        }
    }

    private void fillBottomBar(Inventory inv, GuildSnapshot snap, int page, int pages) {
        // 权限在点击路由时校验；这里仅统一展示按钮
        if (page > 0) {
            inv.setItem(45, MenuHolder.button(plugin, new ItemStack(Material.ARROW),
                    "prev_page", color("&7上一页"), List.of(color("&f第 " + page + " 页"))));
        }
        inv.setItem(46, MenuHolder.button(plugin, new ItemStack(Material.WRITABLE_BOOK),
                "invite", color("&a邀请成员"), List.of(color("&7会长/干部可用，点击后聊天栏输入名字"))));
        inv.setItem(47, MenuHolder.button(plugin, new ItemStack(Material.GOLD_NUGGET),
                "deposit", color("&e存入资金池"), List.of(color("&7存入即属公会、不可提取"), color("&7点击后聊天栏输入金额"))));
        inv.setItem(48, MenuHolder.button(plugin, new ItemStack(Material.EMERALD_BLOCK),
                "fee", color("&b设置抽成费率"), List.of(color("&7仅会长；点击后聊天栏输入"))));
        inv.setItem(49, MenuHolder.button(plugin, new ItemStack(Material.BARRIER),
                "close", color("&c关闭"), List.of()));
        inv.setItem(51, MenuHolder.button(plugin, new ItemStack(Material.OAK_DOOR),
                "leave", color("&e退出公会"), List.of(color("&7会长需先转让或解散"))));
        inv.setItem(52, MenuHolder.button(plugin, new ItemStack(Material.TNT),
                "dissolve", color("&c解散公会"), List.of(color("&7仅会长；需二次确认"))));
        if (page + 1 < pages) {
            inv.setItem(53, MenuHolder.button(plugin, new ItemStack(Material.ARROW),
                    "next_page", color("&7下一页"), List.of(color("&f第 " + (page + 2) + " 页"))));
        }
    }

    // ---------- 物品工具 ----------

    private ItemStack memberHead(UUID unused, MemberView m) {
        ItemStack head = new ItemStack(Material.PLAYER_HEAD);
        SkullMeta meta = (SkullMeta) head.getItemMeta();
        OfflinePlayer op = Bukkit.getOfflinePlayer(m.uuid());
        meta.setOwningPlayer(op);
        String roleColor = switch (m.role()) {
            case LEADER -> "&6";
            case OFFICER -> "&a";
            case MEMBER -> "&7";
        };
        meta.setDisplayName(color(roleColor + m.name() + " &7(" + m.role().displayName() + ")"));
        meta.setLore(List.of(
                color("&7加入时间：&f" + plugin.formatDate(m.joinedAt())),
                color("&7点击打开成员管理")));
        meta.getPersistentDataContainer().set(
                new org.bukkit.NamespacedKey(plugin, "gui_member"),
                PersistentDataType.STRING, m.uuid().toString());
        head.setItemMeta(meta);
        return head;
    }

    private ItemStack headOf(UUID uuid, String name) {
        ItemStack head = new ItemStack(Material.PLAYER_HEAD);
        SkullMeta meta = (SkullMeta) head.getItemMeta();
        meta.setOwningPlayer(Bukkit.getOfflinePlayer(uuid));
        meta.setDisplayName(name);
        head.setItemMeta(meta);
        return head;
    }

    private ItemStack plain(Material mat, String name) {
        ItemStack item = new ItemStack(mat);
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName(name);
        item.setItemMeta(meta);
        return item;
    }

    private String nameOf(UUID uuid) {
        var acc = plugin.cache().account(uuid);
        return acc == null ? "?" : acc.name();
    }

    private List<MemberView> sortedMembers(GuildSnapshot snap) {
        List<MemberView> list = new ArrayList<>(snap.members().values());
        list.sort(Comparator.comparing((MemberView m) -> m.role().rank()).reversed()
                .thenComparing(m -> m.name().toLowerCase()));
        return list;
    }

    private String color(String s) {
        return ChatColor.translateAlternateColorCodes('&', s);
    }
}
