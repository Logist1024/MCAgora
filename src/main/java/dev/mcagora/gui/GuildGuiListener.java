package dev.mcagora.gui;

import dev.mcagora.McAgoraPlugin;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.ItemStack;

/** 公会 GUI 点击路由：全部取消移动；写操作统一走命令层服务入口。 */
public final class GuildGuiListener implements Listener {

    private final McAgoraPlugin plugin;

    public GuildGuiListener(McAgoraPlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onClick(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof GuildMenuHolder holder)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player player)) return;
        // 只响应点在顶部界面内的点击（点背包仅取消，不触发动作）
        if (e.getClickedInventory() == null || e.getCurrentItem() == null) return;
        if (!(e.getClickedInventory().getHolder() instanceof GuildMenuHolder)) return;

        ItemStack clicked = e.getCurrentItem();
        String action = GuildMenuHolder.actionOf(plugin, clicked);
        String memberUuid = clicked.hasItemMeta()
                ? clicked.getItemMeta().getPersistentDataContainer()
                        .get(new org.bukkit.NamespacedKey(plugin, "gui_member"),
                                org.bukkit.persistence.PersistentDataType.STRING)
                : null;

        switch (holder.screen) {
            case MAIN -> routeMain(player, holder, action, memberUuid);
            case MEMBER -> routeMember(player, holder, action);
            case CONFIRM -> routeConfirm(player, holder, action);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof GuildMenuHolder) {
            e.setCancelled(true);
        }
    }

    private void routeMain(Player player, GuildMenuHolder holder, String action, String memberUuid) {
        var cmd = plugin.guildCommand();
        switch (action == null ? "" : action) {
            case "prev_page" -> plugin.gui().openMain(player, holder.guildId, holder.page - 1);
            case "next_page" -> plugin.gui().openMain(player, holder.guildId, holder.page + 1);
            case "close" -> player.closeInventory();
            case "invite" -> cmd.beginInvitePrompt(player);
            case "deposit" -> cmd.beginDepositPrompt(player);
            case "fee" -> cmd.beginFeePrompt(player);
            case "leave" -> cmd.doLeave(player);
            case "dissolve" -> plugin.gui().openDissolveConfirm(player, holder.guildId);
            default -> {
                if (memberUuid != null) {
                    try {
                        plugin.gui().openMemberMenu(player, holder.guildId,
                                java.util.UUID.fromString(memberUuid));
                    } catch (IllegalArgumentException ignored) {
                    }
                }
            }
        }
    }

    private void routeMember(Player player, GuildMenuHolder holder, String action) {
        var cmd = plugin.guildCommand();
        switch (action == null ? "" : action) {
            case "back" -> plugin.gui().openMain(player, holder.guildId, 0);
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
            case "cancel_dissolve" -> plugin.gui().openMain(player, holder.guildId, 0);
            default -> { }
        }
    }
}
