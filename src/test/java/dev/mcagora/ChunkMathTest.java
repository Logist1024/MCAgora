package dev.mcagora;

import dev.mcagora.land.ChunkMath;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 决策 D-039：区块坐标换算、64 位 key 往返（含正负/边界）、世界坐标→区块。 */
class ChunkMathTest {

    @Test
    void chunkOfHandlesNegatives() {
        assertEquals(0, ChunkMath.chunkOf(0));
        assertEquals(0, ChunkMath.chunkOf(15));
        assertEquals(1, ChunkMath.chunkOf(16));
        assertEquals(1, ChunkMath.chunkOf(31));
        assertEquals(-1, ChunkMath.chunkOf(-1));
        assertEquals(-1, ChunkMath.chunkOf(-16));
        assertEquals(-2, ChunkMath.chunkOf(-17));
    }

    @Test
    void boundariesAndCenters() {
        assertEquals(0, ChunkMath.minX(0));
        assertEquals(0, ChunkMath.minZ(0));
        assertEquals(-16, ChunkMath.minX(-1));
        assertEquals(16, ChunkMath.minX(1));
        assertEquals(8, ChunkMath.centerX(0));
        assertEquals(-8, ChunkMath.centerX(-1));
        assertEquals(24, ChunkMath.centerX(1));
    }

    @Test
    void keyRoundTripsPositiveNegativeAndExtremes() {
        int[][] coords = {
                {0, 0}, {1, -1}, {-1, 1}, {6, 2}, {12345, -67890},
                {ChunkMath.MIN_CHUNK, ChunkMath.MAX_CHUNK},
                {ChunkMath.MAX_CHUNK, ChunkMath.MIN_CHUNK},
                {ChunkMath.MAX_CHUNK, ChunkMath.MAX_CHUNK},
                {ChunkMath.MIN_CHUNK, ChunkMath.MIN_CHUNK}
        };
        for (int[] c : coords) {
            long key = ChunkMath.keyOf(c[0], c[1]);
            assertEquals(c[0], ChunkMath.cxOf(key), "cx 往返 cx=" + c[0] + " cz=" + c[1]);
            assertEquals(c[1], ChunkMath.czOf(key), "cz 往返 cx=" + c[0] + " cz=" + c[1]);
        }
    }

    @Test
    void keyIsUniqueAcrossGridSample() {
        Set<Long> keys = new HashSet<>();
        for (int cx = -64; cx <= 64; cx++) {
            for (int cz = -64; cz <= 64; cz++) {
                long k = ChunkMath.keyOf(cx, cz);
                assertTrue(k >= 0, "key 必须为非负 long");
                keys.add(k);
            }
        }
        assertEquals(129 * 129, keys.size(), "区块 key 必须两两不同");
    }

    @Test
    void keyAtMapsBlockToChunk() {
        assertEquals(ChunkMath.keyOf(0, 0), ChunkMath.keyAt(0, 0));
        assertEquals(ChunkMath.keyOf(0, 0), ChunkMath.keyAt(15, 15));
        assertEquals(ChunkMath.keyOf(1, 1), ChunkMath.keyAt(16, 16));
        assertEquals(ChunkMath.keyOf(-1, -1), ChunkMath.keyAt(-1, -1));
        assertEquals(ChunkMath.keyOf(-1, 0), ChunkMath.keyAt(-16, 0));
    }

    @Test
    void outOfRangeThrows() {
        assertThrows(IllegalArgumentException.class,
                () -> ChunkMath.keyOf(ChunkMath.MAX_CHUNK + 1, 0));
        assertThrows(IllegalArgumentException.class,
                () -> ChunkMath.keyOf(0, ChunkMath.MIN_CHUNK - 1));
        assertTrue(ChunkMath.valid(0, 0));
        assertTrue(!ChunkMath.valid(ChunkMath.MAX_CHUNK + 1, 0));
    }
}
