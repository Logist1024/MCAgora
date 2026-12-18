package dev.mcagora;

import dev.mcagora.land.GridMath;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** §5.2/D-002：3844 块网格、互不重叠、坐标范围、plotAt 往返一致。 */
class GridMathTest {

    @Test
    void gridHas3844UniquePlots() {
        Set<Integer> ids = new HashSet<>();
        for (int cz = 0; cz < GridMath.GRID; cz++) {
            for (int cx = 0; cx < GridMath.GRID; cx++) {
                int id = GridMath.plotId(cx, cz);
                assertTrue(id >= 0, "cx=" + cx + " cz=" + cz);
                ids.add(id);
            }
        }
        assertEquals(GridMath.PLOTS, GridMath.GRID * GridMath.GRID);
        assertEquals(3844, GridMath.PLOTS);
        assertEquals(3844, ids.size(), "plot_id 必须两两不同");
        for (int id = 0; id < GridMath.PLOTS; id++) {
            assertTrue(GridMath.valid(id));
            assertEquals(id, GridMath.plotId(GridMath.cxOf(id), GridMath.czOf(id)));
        }
    }

    @Test
    void worldRangeFits2000AndCentered() {
        assertEquals(-992, GridMath.MIN_COORD);
        assertEquals(-992, GridMath.minX(0));
        assertEquals(-992, GridMath.minZ(0));
        assertEquals(991, GridMath.minX(GridMath.PLOTS - 1) + GridMath.PLOT_SIZE - 1);
        assertEquals(991, GridMath.minZ(GridMath.PLOTS - 1) + GridMath.PLOT_SIZE - 1);
        // 居中：原点落在中带地块
        int mid = GridMath.plotAt(0, 0);
        assertTrue(GridMath.valid(mid));
        assertEquals(GridMath.cxOf(mid) * 32 - 992 <= 0, true);
        assertTrue(GridMath.cxOf(mid) * 32 - 992 + 32 > 0);
    }

    @Test
    void plotsDoNotOverlapAndRoundTrip() {
        // 每个地块的四个角与中心都映射回自身（互不重叠的充分条件）
        for (int id = 0; id < GridMath.PLOTS; id++) {
            int x0 = GridMath.minX(id);
            int z0 = GridMath.minZ(id);
            assertEquals(id, GridMath.plotAt(x0, z0), "corner min " + id);
            assertEquals(id, GridMath.plotAt(x0 + 31, z0 + 31), "corner max " + id);
            assertEquals(id, GridMath.plotAt(x0 + 15, z0 + 15), "center " + id);
            assertEquals(id, GridMath.plotAt(GridMath.centerX(id), GridMath.centerZ(id)));
        }
        // 相邻地块边界处归属正确：cx=0 地块右边界外 1 格属于 cx=1
        int left = GridMath.plotId(0, 0);
        int right = GridMath.plotId(1, 0);
        assertEquals(left, GridMath.plotAt(GridMath.minX(left) + 31, GridMath.minZ(left)));
        assertEquals(right, GridMath.plotAt(GridMath.minX(left) + 32, GridMath.minZ(left)));
    }

    @Test
    void outsideGridReturnsInvalid() {
        assertEquals(-1, GridMath.plotAt(-993, 0));
        assertEquals(-1, GridMath.plotAt(992, 0));
        assertEquals(-1, GridMath.plotAt(0, -993));
        assertEquals(-1, GridMath.plotAt(0, 992));
        assertEquals(-1, GridMath.plotId(-1, 0));
        assertEquals(-1, GridMath.plotId(0, 62));
    }
}
