package fun.cuzzilla.smp.cars.physics;

import static org.junit.jupiter.api.Assertions.*;

import fun.cuzzilla.smp.cars.check.CarCheck;
import org.junit.jupiter.api.Test;

/**
 * The checker the browser runs (cars/check CarCheck) is the core's own DeterminismTest: the same scenarios, the same
 * golden hashes. So "the browser's hashes equal CarCheck's on the JVM" means "equal to the core's goldens".
 */
class CarCheckTest {
    @Test
    void theCheckersGoldenRunsAreTheCoresOwn() {
        assertEquals(DeterminismTest.GOLDEN.size(), CarCheck.GOLDEN.length);
        for (int i = 0; i < CarCheck.GOLDEN.length; i++) {
            long[] h = CarCheck.golden(i, 0);
            assertEquals((long) DeterminismTest.GOLDEN.get(CarCheck.GOLDEN[i]), h[0], CarCheck.GOLDEN[i]);
            long[] parts = CarCheck.golden(i, 50);
            assertEquals(h[0], parts[parts.length - 1], "the windows end on the same hash");
        }
    }

    @Test
    void theLongDriveMovesMeetsThingsAndRepeats() {
        byte[] spec = CarCheck.spec("diplomat");
        long[] a = CarCheck.drive(spec, 7, 7200, 120), b = CarCheck.drive(spec, 7, 7200, 120);
        assertArrayEquals(a, b);
        assertEquals(61, a.length);
        assertNotEquals(a[1], CarCheck.drive(spec, 8, 240, 120)[2], "another seed, another drive");
        CarSpec s = CarSpec.decode(spec);
        GridWorld w = CarCheck.course();
        assertEquals(World.UNKNOWN, w.shape(200, 0, 0, new double[96]));
        long[] p = CarCheck.pair(spec, CarCheck.spec("hippo"), 3, 2400, 120);
        assertArrayEquals(p, CarCheck.pair(spec, CarCheck.spec("hippo"), 3, 2400, 120));
        assertEquals(CarCheck.join(CarCheck.golden(0, 0)), CarCheck.answer("golden 0 0"));
        assertEquals(CarCheck.hex(s.encode()), CarCheck.answer("spec diplomat"));
    }

    /** What a long drive covers, so that "equal hashes" means something: printed, and the minimums asserted for every car. */
    @Test
    void theCourseExercisesTheCore() {
        for (String id : Cars.IDS) {
            int[] seen = CarCheck.coverage(CarCheck.spec(id), 5, 36000);
            System.out.println("CarCheck coverage (5 min, " + id + "): surfaces " + seen[0] + ", impacts " + seen[1] + ", airborne steps " + seen[2]
                    + ", fluid steps " + seen[3] + ", reverse steps " + seen[4] + ", gears " + seen[5] + ", blocks driven " + seen[6]);
            assertTrue(seen[0] >= 5, id + ": several surfaces");
            assertTrue(seen[1] >= 10, id + ": hits");
            assertTrue(seen[2] > 0, id + ": leaves the ground");
            assertTrue(seen[4] > 0, id + ": reverses");
            assertTrue(seen[5] >= 3, id + ": shifts");
            assertTrue(seen[6] > 500, id + ": covers ground");
        }
    }
}
