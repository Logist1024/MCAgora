package dev.mcagora.preview;

import org.bukkit.Material;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ShowcaseTest {
    private static Showcase.Cell cell(Showcase show, int slot) {
        return show.frame().cells().stream().filter(c -> c.slot() == slot).findFirst().orElseThrow();
    }

    private static void clicks(Showcase show, int... slots) {
        for (int slot : slots) {
            assertFalse(cell(show, slot).action().isEmpty(), show.frame().title() + " slot=" + slot);
            show.click(slot);
        }
    }

    @Test void noPlayerOrServerNeededAndNoProductionRegistration() {
        assertNull(PreviewMenus.install(null, "production"));
        assertNull(PreviewMenus.install(null, "typo"));
        assertNull(PreviewMenus.install(null, null));
        for (var icon : Showcase.Icon.values()) assertNotNull(Material.valueOf(icon.material));
    }

    @Test void beginnerCanPauseAndTrackWithoutBeingInGuild() {
        var show = new Showcase(false, false);
        assertFalse(show.shortcut());
        clicks(show, 12, 48);
        assertTrue(show.frame().cells().stream().noneMatch(c -> c.action().equals("guild")));
        clicks(show, 45, 10, 10, 40, 45);
        assertTrue(cell(show, 33).name().contains("已追踪"));
        clicks(show, 49, 50, 53);
        assertTrue(show.closed());
        show.click(51);
        show.reopen();
        assertTrue(show.shortcut());
        assertFalse(show.frame().sound());
        assertTrue(cell(show, 33).name().contains("已追踪"));
        clicks(show, 51, 12);
        assertTrue(show.frame().title().contains("干部"));
        clicks(show, 45, 16);
        assertTrue(show.frame().cells().stream().noneMatch(c -> c.slot() == 14));
        clicks(show, 48, 15, 51);
        assertTrue(show.frame().title().contains("手册"));
        assertEquals("", cell(show, 4).action());
        assertTrue(cell(show, 4).name().contains("未入会"));
        show.click(45);
        assertTrue(show.frame().title().contains("手册"));
    }

    @Test void quoteKeepsContextAcrossQuestAndOnlySettlesOnce() {
        var show = new Showcase(false, true);
        clicks(show, 29, 20);
        assertTrue(cell(show, 22).lore().contains("还差 10.00"));
        clicks(show, 24, 40, 40, 45);
        assertTrue(cell(show, 22).lore().contains("还差 14.00"));
        clicks(show, 30);
        show.click(20);
        assertTrue(cell(show, 22).lore().contains("余 2.00"));
        clicks(show, 40);
        var busy = show.frame();
        assertTrue(busy.waiting());
        assertTrue(busy.cells().stream().allMatch(c -> c.action().isEmpty()));
        for (int i = 0; i < 54; i++) show.click(i);
        assertEquals(busy, show.frame());
        show.finish();
        show.finish();
        assertFalse(show.frame().waiting());
        assertEquals("可用 2.00", cell(show, 8).name());
        clicks(show, 45, 24, 32);
        show.click(24);
        assertTrue(cell(show, 22).name().contains("指南针 × 64"));
        clicks(show, 45);
        assertEquals("可用 2.00", cell(show, 8).name());
        assertEquals("可用 6.00", cell(new Showcase(false, true), 8).name());
    }

    @Test void mapRetainsSelectionAndExplainsWhyCellsAreBlocked() {
        var show = new Showcase(false, true);
        clicks(show, 31);
        assertTrue(cell(show, 22).name().contains("脚下 (-1, -1)"));
        for (int slot : List.of(2, 14, 38)) {
            assertEquals("", cell(show, slot).action());
            assertEquals(1, cell(show, slot).lore().size());
            show.click(slot);
        }
        clicks(show, 22, 24);
        assertEquals("", cell(show, 44).action());
        clicks(show, 23, 25, 31, 17);
        assertTrue(cell(show, 22).lore().contains("边线：北西"));
        assertTrue(cell(show, 35).lore().contains("还差 144.00"));
        assertTrue(cell(show, 8).lore().contains("面积 1280 格"));
        clicks(show, 44, 45, 31);
        assertEquals("扩建 0 金币", cell(show, 35).name());
        clicks(show, 44);
        assertTrue(cell(show, 47).name().contains("未认领"));
        assertTrue(cell(show, 35).lore().contains("可用 6.00"));
        clicks(show, 26);
        assertEquals("已选 0 块", cell(show, 8).name());
    }

    @Test void purchasesQuotaOnceAndUsesAllFourPriceBands() {
        var show = new Showcase(true, false);
        clicks(show, 31, 23);
        assertEquals("请连边扩建原家园", cell(show, 44).name());
        clicks(show, 22, 24);
        assertEquals("扩建 500 金币", cell(show, 35).name());
        assertTrue(cell(show, 35).lore().containsAll(List.of("用已有额度 1 块", "第 5–9 块：1 × 150", "第 10–16 块：1 × 350")));
        var plots = new Plots(false);
        for (int i = -5; i < 60; i++) plots.toggle(i);
        assertEquals(32, plots.count());
        assertEquals(9500 + 7 * 1200, plots.bill().coins());
    }

    @Test void gridStaysWithinSixRowsWithoutWideTooltips() {
        var show = new Showcase(true, false);
        for (int next : List.of(29, 20, 32, 52, 40, 45, 46, 31)) {
            var slots = new HashSet<Integer>();
            for (var cell : show.frame().cells()) {
                assertTrue(slots.add(cell.slot()) && cell.slot() >= 0 && cell.slot() < 54);
                assertTrue(cell.name().length() <= 18, cell.name());
                assertTrue(cell.lore().size() <= 8);
                for (String line : cell.lore()) assertTrue(line.length() <= 20, line);
            }
            clicks(show, next);
        }
    }
}
