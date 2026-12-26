package fun.cuzzilla.smp.polish.core;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Random;
import org.junit.jupiter.api.Test;

class CarBorderTest {
    @Test
    void pastIsTheWorstSide() {
        CarBorder b = CarBorder.of(100, -50, 20);                 // x 90..110, z -60..-40
        assertEquals(-5, b.past(95, -55, 105, -45), 1e-9);
        assertEquals(0, b.past(95, -55, 110, -45), 1e-9);
        assertEquals(3, b.past(108, -55, 113, -45), 1e-9);
        assertEquals(4, b.past(88, -64, 92, -62), 1e-9);
    }

    @Test
    void theWayInEndsInsideWithTheMargin() {
        Random r = new Random(4);
        for (int i = 0; i < 20_000; i++) {
            CarBorder b = CarBorder.of(r.nextDouble() * 200 - 100, r.nextDouble() * 200 - 100, 10 + r.nextDouble() * 200);
            double x = r.nextDouble() * 600 - 300, z = r.nextDouble() * 600 - 300, w = 1 + r.nextDouble() * 5, d = 1 + r.nextDouble() * 5;
            double[] m = b.inside(x, z, x + w, z + d, 1.5);
            assertNotNull(m);
            assertTrue(b.past(x + m[0], z + m[1], x + w + m[0], z + d + m[1]) <= -1.5 + 1e-9);
            if (b.past(x, z, x + w, z + d) <= -1.5) assertArrayEquals(new double[] {0, 0}, m, "inside already: it stays");
        }
    }

    @Test
    void aBorderTooSmallForTheCarHasNoWayIn() {
        assertNull(CarBorder.of(0, 0, 5).inside(10, 10, 13, 13, 1.5));
    }
}
