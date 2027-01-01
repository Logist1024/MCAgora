package dev.mcagora.preview;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 仅在样板内使用的七列五行俯视图。绝不读写世界，中心区块 (-1,-1)。 */
final class Plots {
    private static final List<Integer> DIRECTIONS = List.of(-9, 1, 9, -1);
    private static final Set<Integer> CABIN = Set.of(21, 20, 19, 10, 11, 28, 29);
    private final Set<Integer> selected = new HashSet<>();
    final int occupied;
    final int quota;
    boolean bounds;

    Plots(boolean settled) {
        occupied = settled ? CABIN.size() : 0;
        quota = settled ? 8 : 4;
    }

    static String coordinate(int slot) {
        return "(" + (slot % 9 - 5) + ", " + (slot / 9 - 3) + ")";
    }

    String blocked(int slot) {
        if (slot < 0 || slot > 44 || slot % 9 == 0 || slot % 9 == 8) return "界外";
        if (occupied > 0 && CABIN.contains(slot)) return "自家已占用";
        return switch (slot) {
            case 2 -> "主城保护区";
            case 14 -> "他人家园";
            case 38 -> "地形未知，先考察";
            default -> null;
        };
    }

    boolean contains(int slot) { return selected.contains(slot); }
    int count() { return selected.size(); }
    void clear() { selected.clear(); bounds = false; }

    void toggle(int slot) {
        if (blocked(slot) != null) return;
        if (!selected.remove(slot) && count() + occupied < 36) selected.add(slot);
    }

    String outerDirections(int slot) {
        var directions = new StringBuilder();
        for (int i = 0; i < 4; i++) {
            if (!contains(slot + DIRECTIONS.get(i))) directions.append("北东南西".charAt(i));
        }
        return directions.toString();
    }

    /** 已有家园本身连通。与其两处相邻的选块不要求互相相邻。 */
    String problem() {
        if (selected.isEmpty()) return "先选一块草地";
        Set<Integer> pending = new HashSet<>(selected);
        var queue = new ArrayDeque<Integer>();
        if (occupied == 0) queue.add(selected.iterator().next());
        else queue.addAll(CABIN);
        pending.removeAll(queue);
        while (!queue.isEmpty()) {
            int current = queue.remove();
            for (int delta : DIRECTIONS) if (pending.remove(current + delta)) queue.add(current + delta);
        }
        return pending.isEmpty() ? null : occupied == 0 ? "选地须连边" : "请连边扩建原家园";
    }

    record Bill(int spareUsed, int first, int second, int third, int last) {
        long coins() { return first * 150L + second * 350L + third * 700L + last * 1200L; }
    }

    Bill bill() {
        // 只买累计额度不够的部分，不按已放置块数重新收费。
        int to = Math.min(36, occupied + count());
        return new Bill(Math.min(count(), quota - occupied), band(to, 4, 9), band(to, 9, 16),
                band(to, 16, 25), band(to, 25, 36));
    }

    private int band(int to, int lower, int upper) {
        return Math.max(0, Math.min(to, upper) - Math.max(quota, lower));
    }
}
