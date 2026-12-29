package fun.cuzzilla.smp.cars.physics;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** How strongly the cars accelerate ({@link Pull}): every shift is felt, and nothing but the way up to speed gets weaker. */
class PullTest {
    private static final World ROAD = new GridWorld(Surfaces.ROAD);
    private static final Pull[] CALM = {Pull.CALM};

    private static CarSpec car(String id, Pull p) { return p.on(Cars.spec(id), false); }

    private static CarState at(CarSpec c) {
        CarState s = CarState.spawn(c, new Vec3(0.5, 0, 0.5), 0, c.fuelCapacity);
        s.occupied = true;
        s.running = true;
        return s;
    }

    /** Along a flat road that pulls like a slope (up: positive). */
    private static double after(CarSpec c, CarState s, double pedal, double grade, double seconds) {
        CarSim sim = new CarSim(c, Surfaces.standard());
        Vec3 pull = new Vec3(0, 0, -grade / Math.sqrt(1 + grade * grade) * c.gravity * c.mass);
        for (int k = 0; k < seconds * 120; k++) sim.substep(s, CarInput.of(pedal, 0, 0, false), ROAD, pull);
        return s.velocity().dot(s.rotation().rotate(Vec3.FORWARD));
    }

    /** Seconds to each upshift at full throttle, then to 60 km/h. */
    private static double[] climb(CarSpec c) {
        CarSim sim = new CarSim(c, Surfaces.standard());
        CarState s = at(c);
        double[] t = new double[c.gears.length];
        int gear = 1;
        for (int k = 1; k < 60 * 120; k++) {
            sim.substep(s, CarInput.of(1, 0, 0, false), ROAD);
            if (s.gear > gear) { t[gear - 1] = k / 120.0; gear = s.gear; }
            if (t[t.length - 1] == 0 && s.speed() >= 60 / 3.6) t[t.length - 1] = k / 120.0;
        }
        return t;
    }

    @Test
    void everyGearLastsLongEnoughToBeFelt() {
        List<String> bad = new ArrayList<>();
        for (Pull p : CALM) for (String id : Cars.IDS) {
            double[] t = climb(car(id, p)), full = climb(car(id, Pull.FULL));
            for (int g = 1; g < t.length - 1; g++) {
                double lasts = t[g] - t[g - 1];
                // (the 4x4s' second stays close to their crawler gear)
                if (t[g] == 0 || lasts < (g == 1 && java.util.List.of(CarsTest.OFF_ROADERS).contains(id) ? 0.9 : 1.3)) bad.add(p + " " + id + ": gear " + (g + 1) + " lasts " + lasts + " s");
            }
            double sixty = t[t.length - 1];
            if (sixty < 1.3 * full[full.length - 1] || sixty > 14) bad.add(p + " " + id + ": 60 km/h in " + sixty + " s, " + full[full.length - 1] + " at full strength");
        }
        assertTrue(bad.isEmpty(), bad.toString());
    }

    @Test
    void theCarSettlesWhereItsEngineLetsItOnTheFlatAndUphill() {
        List<String> bad = new ArrayList<>();
        for (Pull p : CALM) for (String id : Cars.IDS) for (double grade : new double[]{0, 0.125}) {
            CarSpec calm = car(id, p), full = car(id, Pull.FULL);
            double a = after(calm, at(calm), 1, grade, 70), b = after(full, at(full), 1, grade, 70);
            if (a < (grade == 0 ? 0.985 : 0.9) * b) bad.add(p + " " + id + " at 1:" + (grade == 0 ? "flat" : "8") + " " + a + ", " + b + " at full strength");
        }
        assertTrue(bad.isEmpty(), bad.toString());
    }

    @Test
    void downhillFullThrottleIsNeverSlowerThanRolling() {
        for (Pull p : CALM) for (String id : Cars.IDS) for (double grade : new double[]{0.02, 0.05, 0.125, 0.25, 0.5}) {
            CarSpec c = car(id, p);
            CarState driven = at(c), rolling = at(c);
            driven.vz = rolling.vz = 5;
            rolling.fuel = 0;                                    // (a dead engine is never taken up: rolling free)
            rolling.running = false;
            double a = after(c, driven, 1, -grade, 4), b = after(c, rolling, 0, -grade, 4);
            assertTrue(a >= b, p + " " + id + " down " + grade + ": " + a + " driven, " + b + " rolling");
        }
    }

    @Test
    void thePedalAnswersEvenly() {
        List<String> bad = new ArrayList<>();
        for (Pull p : CALM) for (String id : Cars.IDS) for (double grade : new double[]{0, 0.125}) {
            CarSpec c = car(id, p);
            double last = -99;
            for (double pedal : new double[]{0.25, 0.5, 0.75, 1}) {
                CarState s = at(c);
                after(c, s, 1, 0, 1.5);                          // rolling in a low gear
                double v0 = s.speed(), got = after(c, s, pedal, grade, 1) - v0;
                if (got < last + 0.05) bad.add(p + " " + id + " 1:" + grade + " at " + pedal + ": " + got + " after " + last);
                last = got;
            }
        }
        assertTrue(bad.isEmpty(), bad.toString());
    }

    @Test
    void pullingAwayHasNoLurch() {
        // the first tenth takes the full bite, or the car would not answer; after it the push stays even
        for (Pull p : CALM) for (String id : new String[]{"thunderclap", "diplomat", "hippo", "longhauler"}) {
            CarSpec c = car(id, p);
            CarState s = at(c);
            after(c, s, 0, 0, 0.5);
            double v = after(c, s, 1, 0, 0.3), early = (after(c, s, 1, 0, 0.3) - v) / 0.3;
            v = after(c, s, 1, 0, 0.1);
            double later = (after(c, s, 1, 0, 0.5) - v) / 0.5;
            assertTrue(early < 1.8 * later + 0.5, p + " " + id + ": " + early + " blocks/s2 at first, then " + later);
        }
    }

    @Test
    void aStrengthDependsOnlyOnTheCar() {
        for (String id : Cars.IDS) {
            byte[] straight = car(id, Pull.CALM).encode();
            CarSpec round = Cars.spec(id);
            for (Pull p : new Pull[]{Pull.FULL, Pull.CALM, Pull.FULL, Pull.CALM}) round = CarSpec.decode(p.on(round, false).encode());
            assertArrayEquals(straight, round.encode(), id);
        }
        assertEquals(Pull.FULL, Pull.of(" Full ", Pull.CALM));
        assertEquals(Pull.CALM, Pull.of("fast", Pull.CALM));
        assertEquals(Pull.CALM, Pull.of(null, Pull.CALM));
    }
}
