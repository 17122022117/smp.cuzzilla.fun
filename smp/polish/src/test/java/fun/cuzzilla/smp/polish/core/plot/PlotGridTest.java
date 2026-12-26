package fun.cuzzilla.smp.polish.core.plot;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class PlotGridTest {
    @Test
    void plotsAndRoadsAreWholeChunks() {
        assertEquals(0, PlotGrid.SIZE % 16);
        assertEquals(0, PlotGrid.ROAD % 16);
        for (int cx = -20; cx <= 20; cx++) for (int cz = -20; cz <= 20; cz++) {
            boolean road = PlotGrid.roadChunk(cx, cz);
            for (int dx = 0; dx < 16; dx++) for (int dz = 0; dz < 16; dz++)
                assertEquals(road, PlotGrid.at((cx << 4) + dx, (cz << 4) + dz) == null);
        }
    }

    @Test
    void theEdgesOfAPlot() {
        PlotGrid.Cell c = new PlotGrid.Cell(-1, 2);
        assertEquals(-144, c.minX());
        assertEquals(-17, c.maxX());
        assertEquals(c, PlotGrid.at(c.minX(), c.minZ()));
        assertEquals(c, PlotGrid.at(c.maxX(), c.maxZ()));
        assertNull(PlotGrid.at(c.maxX() + 1, c.minZ()));
        assertNull(PlotGrid.at(c.minX() - 1, c.minZ()));
        assertNull(PlotGrid.at(c.minX(), c.minZ() - 1));
        assertEquals(new PlotGrid.Cell(0, 2), PlotGrid.at(0, c.minZ()));
    }

    @Test
    void sameNeedsOnePlotNotTwoAndNotARoad() {
        assertTrue(PlotGrid.same(0, 0, 127, 127));
        assertFalse(PlotGrid.same(127, 0, 128, 0));
        assertFalse(PlotGrid.same(130, 0, 131, 0), "a road is nobody's");
        assertFalse(PlotGrid.same(0, 0, 144, 0));
        assertFalse(PlotGrid.same(0, 0, -17, 0));
    }

    @Test
    void theSpiralVisitsEverySquareOnceAndStaysClose() {
        Set<PlotGrid.Cell> seen = new HashSet<>();
        PlotGrid.Cell before = null;
        for (int n = 0; n < 31 * 31; n++) {
            PlotGrid.Cell c = PlotGrid.nth(n);
            assertTrue(seen.add(c), "twice: " + c);
            if (before != null) assertEquals(1, Math.abs(c.x() - before.x()) + Math.abs(c.z() - before.z()), n + " is not next door");
            before = c;
        }
        for (PlotGrid.Cell c : seen) assertTrue(Math.abs(c.x()) <= 15 && Math.abs(c.z()) <= 15, "far out: " + c);
        assertThrows(IllegalArgumentException.class, () -> PlotGrid.nth(-1));
    }

    @Test
    void theKerbRunsRoundEveryPlotAndOnlyThere() {
        assertTrue(PlotGrid.kerb(128, 5));
        assertTrue(PlotGrid.kerb(143, 5));
        assertTrue(PlotGrid.kerb(128, 128));
        assertTrue(PlotGrid.kerb(-1, -1));
        assertTrue(PlotGrid.kerb(128, 143));
        assertTrue(PlotGrid.kerb(143, 128));
        assertTrue(PlotGrid.kerb(5, 128));
        assertTrue(PlotGrid.kerb(5, 143));
        assertFalse(PlotGrid.kerb(129, 5));
        assertFalse(PlotGrid.kerb(0, 0));
    }
}
