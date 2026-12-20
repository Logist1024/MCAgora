package dev.mcagora.gui;

import dev.mcagora.McAgoraPlugin;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;

import java.util.UUID;

/** 公会 GUI 容器（MenuHolder 基座）：标识屏幕类型与上下文，点击转交 GuildPanel.route 路由。 */
public final class GuildMenuHolder extends MenuHolder {

    public enum Screen { MAIN, MEMBER, CONFIRM }

    public final Screen screen;
    public final int guildId;
    public final UUID target;
    public final int page;

    private final McAgoraPlugin plugin;

    public GuildMenuHolder(McAgoraPlugin plugin, Screen screen, int guildId, UUID target, int page) {
        this.plugin = plugin;
        this.screen = screen;
        this.guildId = guildId;
        this.target = target;
        this.page = page;
    }

    @Override
    public void handleClick(Player player, InventoryClickEvent event, String action) {
        plugin.gui().route(player, this, event, action);
    }
}
