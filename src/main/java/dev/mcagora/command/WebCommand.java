package dev.mcagora.command;

import dev.mcagora.McAgoraPlugin;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

import java.util.List;

/**
 * /web（§7.2/§11.4）：token 生成（明文仅显示一次）与重置失效。
 * 重置同时踢掉该玩家全部网页会话。
 * 无参数时显示网页控制台链接（点击用浏览器打开；D-038）；
 * token 明文整行可点击复制，免去聊天栏里难以手动选中的麻烦。
 */
public final class WebCommand implements TabExecutor {

    private final McAgoraPlugin plugin;

    public WebCommand(McAgoraPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            plugin.messages().send(sender, "balance.no-player");
            return true;
        }
        String sub = args.length == 0 ? "" : args[0].toLowerCase();
        long now = System.currentTimeMillis();
        switch (sub) {
            case "" -> {
                plugin.messages().sendUrl(player, "web.console-link", consoleUrl());
                plugin.messages().sendSuggest(player, "web.console-hint", "/web token");
            }
            case "token" -> plugin.webTokens().create(player.getUniqueId(),
                            player.getName(), now)
                    .whenComplete((token, t) -> plugin.scheduler().sync(() -> {
                        if (t != null || token == null) {
                            plugin.messages().send(player, "error.internal");
                            return;
                        }
                        // 令牌整行点击复制（聊天栏里的长串令牌不便手动选中）
                        plugin.messages().sendCopy(player, "web.token-created", token);
                        plugin.messages().send(player, "web.token-once",
                                plugin.config().web().tokenDays());
                        // 旧会话全部失效（新 token 登录后重新建立）
                        plugin.webSessions().revokeAll(player.getUniqueId());
                    }));
            case "reset" -> plugin.webTokens().revoke(player.getUniqueId(),
                            player.getName(), now)
                    .whenComplete((ok, t) -> plugin.scheduler().sync(() -> {
                        if (t != null || !Boolean.TRUE.equals(ok)) {
                            plugin.messages().send(player, "web.no-token");
                            return;
                        }
                        plugin.webSessions().revokeAll(player.getUniqueId());
                        plugin.messages().send(player, "web.token-reset");
                    }));
            default -> plugin.messages().send(player, "web.usage");
        }
        return true;
    }

    /** 网页控制台地址：loopback 监听统一按本机地址给出，便于客户端浏览器直接打开。 */
    private String consoleUrl() {
        var web = plugin.config().web();
        String host = web.bind();
        if (host == null || host.isBlank()
                || host.equals("0.0.0.0") || host.equals("::") || host.equals("[::]")) {
            host = "127.0.0.1";
        }
        return (web.tlsEnabled() ? "https://" : "http://") + host + ":" + web.port() + "/";
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String alias, String[] args) {
        if (args.length == 1) {
            return List.of("token", "reset").stream()
                    .filter(s -> s.startsWith(args[0].toLowerCase())).toList();
        }
        return List.of();
    }
}
