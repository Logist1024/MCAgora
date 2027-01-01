package dev.mcagora.preview;

import dev.mcagora.McAgoraPlugin;
import dev.mcagora.gui.MenuHolder;
import dev.mcagora.gui.PreviewWindow;
import net.md_5.bungee.api.chat.ClickEvent;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerResourcePackStatusEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.ItemStack;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** 隔离服的原版箱子适配器；每次重绘创建新 holder，旧视图的延迟点击不能命中新页。 */
public final class PreviewMenus implements Listener {
    private static final String PERMISSION = "mcagora.preview";
    private final McAgoraPlugin plugin;
    private final PackOffer pack;
    private final Set<UUID> loaded = new HashSet<>();
    private final Map<UUID, Showcase> sessions = new HashMap<>();

    private PreviewMenus(McAgoraPlugin plugin, PackOffer pack) {
        this.plugin = plugin;
        this.pack = pack;
    }

    public static PreviewMenus install(McAgoraPlugin plugin, String profile) {
        if (!"development".equals(profile) && !"test".equals(profile)) return null;
        var command = plugin.getCommand("m2menu");
        command.setTabCompleter((sender, cmd, label, args) -> List.of());
        var yaml = YamlConfiguration.loadConfiguration(plugin.runtimeFolder().resolve("config.yml").toFile());
        // YAML 1.1 also interprets unquoted off as the boolean false.
        String mode = Boolean.FALSE.equals(yaml.get("preview-pack.mode")) ? "off"
                : yaml.getString("preview-pack.mode", "recommended");
        PackOffer offer = null;
        try {
            offer = PackOffer.parse(mode, yaml.getString("preview-pack.url", ""), yaml.getString("preview-pack.sha1", ""));
        } catch (IllegalArgumentException invalid) {
            plugin.getLogger().warning("[M2] " + invalid.getMessage());
            if (!"recommended".equals(mode)) {
                command.setExecutor((sender, cmd, label, args) -> {
                    sender.sendMessage("资源包配置无效，样板已关闭。请联系服主。");
                    return true;
                });
                return null;
            }
        }
        var menus = new PreviewMenus(plugin, offer);
        command.setExecutor((sender, cmd, label, args) -> {
            if (sender instanceof Player player) menus.open(player);
            else sender.sendMessage("请在隔离服游戏内查看样板。");
            return true;
        });
        Bukkit.getPluginManager().registerEvents(menus, plugin);
        return menus;
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        var player = event.getPlayer();
        if (!player.hasPermission(PERMISSION)) return;
        var link = new TextComponent("§6[打开冒险手册] §7样板不改变实际资产");
        link.setClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/m2menu"));
        player.spigot().sendMessage(link);
        if (pack != null) {
            String prompt = pack.required() ? "本隔离服要求样板资源包；拒绝可能断开连接。" : "推荐手册图标；拒绝仍可使用原版外观。";
            player.addResourcePack(pack.id(), pack.url(), pack.hash(), prompt, pack.required());
        }
    }

    @EventHandler
    public void packStatus(PlayerResourcePackStatusEvent event) {
        if (pack == null || !pack.id().equals(event.getID())) return;
        Player player = event.getPlayer();
        switch (event.getStatus()) {
            case ACCEPTED, DOWNLOADED -> { return; }
            case SUCCESSFULLY_LOADED -> loaded.add(player.getUniqueId());
            default -> {
                loaded.remove(player.getUniqueId());
                player.sendMessage(pack.required() ? "样板需要资源包，请检查下载后重新进入。" : "样板资源包未载入，已使用原版图标。");
            }
        }
        if (current(player) != null) open(player);
    }

    @EventHandler(ignoreCancelled = true)
    public void swap(PlayerSwapHandItemsEvent event) {
        Player player = event.getPlayer();
        Showcase show = sessions.get(player.getUniqueId());
        if (show == null || !show.shortcut() || !player.isSneaking() || !player.hasPermission(PERMISSION)) return;
        event.setCancelled(true);
        open(player);
    }

    private void open(Player player) {
        boolean custom = loaded.contains(player.getUniqueId());
        if (!player.hasPermission(PERMISSION) || (pack != null && pack.required() && !custom)) {
            if (current(player) != null) player.closeInventory();
            player.sendMessage(player.hasPermission(PERMISSION) ? "请先加载要求的样板资源包。" : "没有样板权限。");
            return;
        }
        var show = sessions.computeIfAbsent(player.getUniqueId(), id -> new Showcase(false, false));
        show.reopen();
        var frame = show.frame();
        var holder = new PreviewWindow("§8" + frame.title() + (custom ? " · 图标" : " · 原版"), this::click);
        for (var cell : frame.cells()) holder.getInventory().setItem(cell.slot(), item(cell, custom));
        player.openInventory(holder.getInventory());
    }

    private ItemStack item(Showcase.Cell cell, boolean custom) {
        var stack = new ItemStack(Material.valueOf(cell.material()));
        var meta = stack.getItemMeta();
        if (custom) meta.setItemModel(new NamespacedKey("mcagora", cell.icon()));
        String color = switch (cell.icon()) {
            case "disabled" -> "§c";
            case "grass", "home" -> "§a";
            case "confirm", "selected", "here" -> "§b";
            case "quest", "shop", "wallet", "crest" -> "§6";
            default -> "§f";
        };
        if (cell.icon().equals("here") && cell.name().startsWith("已选")) meta.setEnchantmentGlintOverride(true);
        stack.setItemMeta(meta);
        return MenuHolder.button(plugin, stack, cell.action(), color + cell.name(),
                cell.lore().stream().map(s -> "§7" + s).toList());
    }

    private static PreviewWindow current(Player player) {
        return player.getOpenInventory().getTopInventory().getHolder() instanceof PreviewWindow window ? window : null;
    }

    private void click(Player player, PreviewWindow window, int slot) {
        Showcase show = sessions.get(player.getUniqueId());
        if (show == null || slot < 0 || slot >= 54 || show.waiting()) return;
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (!player.isOnline() || current(player) != window || sessions.get(player.getUniqueId()) != show) return;
            if (!player.hasPermission(PERMISSION)) { player.closeInventory(); return; }
            show.click(slot);
            if (show.closed()) { player.closeInventory(); return; }
            if (show.frame().sound()) player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.22f, 1.2f);
            if (show.waiting()) {
                Bukkit.getScheduler().runTaskLater(plugin, () -> {
                    if (sessions.get(player.getUniqueId()) != show) return;
                    show.finish();
                    if (player.isOnline() && current(player) != null) open(player);
                }, 20L);
            }
            open(player);
        });
    }

    @EventHandler
    public void quit(PlayerQuitEvent event) {
        sessions.remove(event.getPlayer().getUniqueId());
        loaded.remove(event.getPlayer().getUniqueId());
    }

    public void close() {
        for (var player : Bukkit.getOnlinePlayers()) if (current(player) != null) player.closeInventory();
        sessions.clear();
        loaded.clear();
    }
}
