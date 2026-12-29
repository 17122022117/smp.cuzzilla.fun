package fun.cuzzilla.smp.cars.physics;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fun.cuzzilla.smp.cars.check.CarCheck;
import fun.cuzzilla.smp.polish.core.race.DriftSpec;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

/** The checker's slides (client/test/test_car_determinism.py runs them in the browser) really are long slides, to both sides. */
class SlideCheckTest {
    @Test
    void aDriftCarSpendsTheCheckSideways() {
        for (String id : Cars.IDS) {
            byte[] spec = DriftSpec.of(Cars.spec(id)).encode();
            int[] seen = new int[3];
            long[] a = CarCheck.slide(spec, 5, 14400, 600, null, seen);
            System.out.println("  slides of " + id + ": steps to the right, to the left, with the handbrake " + Arrays.toString(seen) + " of 14400");
            assertTrue(seen[0] + seen[1] > 14400 * 0.35, id + ": sideways for " + (seen[0] + seen[1]));
            assertTrue(Math.min(seen[0], seen[1]) > 700 && seen[2] > 100, id + ": both ways, and the handbrake");
            assertEquals(CarCheck.join(a), CarCheck.answer("slide " + CarCheck.hex(spec) + " 5 14400 600"));
            byte[][] end = new byte[1][];
            CarCheck.slide(spec, 5, 14400, 14400, end, null);
            assertArrayEquals(CarCheck.unhex(CarCheck.answer("slidestate " + CarCheck.hex(spec) + " 5 14400")), end[0], id);
        }
    }
}
