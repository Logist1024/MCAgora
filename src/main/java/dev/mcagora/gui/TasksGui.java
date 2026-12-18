package dev.mcagora.gui;

import dev.mcagora.McAgoraPlugin;
import dev.mcagora.task.DailyService;
import dev.mcagora.task.TaskService;
import dev.mcagora.util.Money;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

import java.util.List;

/** 每日任务/签到 GUI（§4.5/§8.6）：3 个任务进度 + 签到按钮 + 在线奖励状态。 */
public final class TasksGui {

    private final McAgoraPlugin plugin;

    public TasksGui(McAgoraPlugin plugin) {
        this.plugin = plugin;
    }

    public static final class TasksHolder extends MenuHolder {
        private final McAgoraPlugin plugin;

        public TasksHolder(McAgoraPlugin plugin) {
            this.plugin = plugin;
        }

        @Override
        public void handleClick(Player player, InventoryClickEvent event, String action) {
            plugin.tasksGui().route(player, this, event, action);
        }
    }

    public void open(Player viewer) {
        TasksHolder holder = new TasksHolder(plugin);
        Inventory inv = Bukkit.createInventory(holder, 27, color("&8每日任务 &7（0 点刷新）"));
        holder.bindInventory(inv);
        inv.setItem(4, MenuHolder.button(plugin, new ItemStack(Material.LIME_CONCRETE),
                "checkin", color("&e每日签到 &7（连签第 7 天 100 金币）"),
                List.of(color("&7点击签到；中断连签计数归 1"))));
        inv.setItem(13, MenuHolder.button(plugin, new ItemStack(Material.CLOCK),
                "refresh", color("&7在线奖励 &e10 金币/30 分钟 &7（日上限 80）"),
                List.of(color("&7在线时长自动累计并落库"))));
        inv.setItem(22, MenuHolder.button(plugin, new ItemStack(Material.BARRIER),
                "close", color("&c关闭"), List.of()));
        viewer.openInventory(inv);
        // 任务内容异步填充
        plugin.tasks().tasksOf(viewer.getUniqueId(), System.currentTimeMillis())
                .whenComplete((tasks, t) -> plugin.scheduler().sync(() -> {
                    if (t != null || !viewer.isOnline()
                            || !(viewer.getOpenInventory().getTopInventory().getHolder()
                            instanceof TasksHolder)) return;
                    Inventory top = viewer.getOpenInventory().getTopInventory();
                    int[] slots = {9, 10, 11};
                    List<TaskService.TaskView> list = tasks;
                    for (int i = 0; i < 3 && i < list.size(); i++) {
                        TaskService.TaskView task = list.get(i);
                        String label = switch (task.type()) {
                            case "GATHER" -> "采集 " + task.target() + " 个方块";
                            case "KILL" -> "击杀 " + task.target() + " 只怪物";
                            default -> "完成 " + task.target() + " 笔市场交易";
                        };
                        Material mat = switch (task.type()) {
                            case "GATHER" -> Material.IRON_PICKAXE;
                            case "KILL" -> Material.IRON_SWORD;
                            default -> Material.EMERALD;
                        };
                        top.setItem(slots[i], MenuHolder.button(plugin, new ItemStack(mat),
                                "noop", color(task.completed() ? "&a✔ " : "&6") + label,
                                List.of(color("&7进度：&e" + task.progress() + "/" + task.target()),
                                        color("&7奖励：&e" + Money.format(task.rewardCents()) + " 金币"),
                                        color("&7交易类仅统计拍卖行成交"))));
                    }
                    // 全完成提示
                    boolean all = list.size() == 3 && list.stream().allMatch(TaskService.TaskView::completed);
                    if (all) {
                        top.setItem(15, MenuHolder.button(plugin, new ItemStack(Material.NETHER_STAR),
                                "noop", color("&a全部完成！已获 &e+50 &a加成"), List.of()));
                    }
                }));
    }

    private void route(Player player, TasksHolder holder, InventoryClickEvent event, String action) {
        switch (action == null ? "" : action) {
            case "close" -> player.closeInventory();
            case "checkin" -> {
                player.closeInventory();
                plugin.dailyCommand().doCheckin(player);
            }
            case "refresh" -> open(player);
            default -> { }
        }
    }

    private String color(String s) {
        return ChatColor.translateAlternateColorCodes('&', s);
    }
}
