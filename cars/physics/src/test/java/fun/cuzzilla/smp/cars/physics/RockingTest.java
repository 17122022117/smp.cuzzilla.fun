package fun.cuzzilla.smp.cars.physics;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

/**
 * The second sleep rule (CarSim.rocks): a car left alone that rocks on the spot for 3 s sleeps. It may only ever catch a car
 * that goes nowhere: never one that rolls, floats, is pushed or touches another car, and what wakes a sleeping car wakes it too.
 */
class RockingTest {
    private static final String[] CARS = {"thunderclap", "vandal", "diplomat", "diplomat_estate", "highwayman", "hippo",
            "cagouille", "prospector", "crocodile", "quad", "longhauler"};

    private static Rig parked(String id, World w) {
        Rig r = new Rig(Cars.spec(id), w, new Vec3(0.5, 0, 0.5), 0);
        r.s.occupied = r.s.running = false;
        return r;
    }

    /** Puts a parked car on the move sideways and lengthways in every tick, to and fro, a kick every so often. */
    private static void kick(Rig r, int t) {
        if (t % 10 == 0) r.s.vy += 0.12;
    }

    /** Asleep by the new rule, not the old: kicked twice a second it never rests for a whole second. */
    private static Rig rockedToSleep(String id) {
        Rig r = parked(id, new GridWorld(Surfaces.ROAD));
        for (int t = 0; t < 200 && !r.s.asleep; t++) {
            kick(r, t);
            r.run(1, CarInput.NONE);
            assertTrue(r.s.sleepTimer < 0.9, id + ": the one-second rule isn't what this looks at");
        }
        assertTrue(r.s.asleep, id + " rocks on the spot and sleeps");
        return r;
    }

    @Test
    void aCarRockingOnTheSpotSleepsAndStaysTheSameToTheBit() {
        for (String id : CARS) {
            Rig r = rockedToSleep(id);
            assertEquals(0, r.s.rockTimer);
            assertArrayEquals(new double[6], r.s.rock);
            byte[] a = r.s.encode();
            r.run(40, CarInput.NONE);
            byte[] b = r.s.encode();
            assertArrayEquals(Arrays.copyOf(a, a.length - 8), Arrays.copyOf(b, b.length - 8), id + " asleep");
        }
    }

    /** Runs a car 15 s, kept moving at v along z, and fails if the new rule puts it to sleep while it gets anywhere. */
    private static double roll(Rig r, double v, String what) {
        double[] z = new double[300], y = new double[300];
        for (int t = 0; t < 300; t++) {
            double rested = r.s.sleepTimer;
            for (int k = 0; k < CarSim.SUBSTEPS; k++) {
                if (Math.abs(r.s.vz) < Math.abs(v)) r.s.vz = v;
                r.sim.substep(r.s, CarInput.NONE, r.world);
            }
            z[t] = r.s.pz;
            y[t] = r.s.py;
            if (r.s.asleep) {
                int from = Math.max(0, t - 58);
                double went = Math.hypot(z[t] - z[from], y[t] - y[from]);
                assertTrue(rested > 0.9 * r.spec.sleepTime || went < 0.06, what + ": asleep though it went " + went + " in 3 s");
                r.s.wake();
            }
        }
        return Math.abs(z[299] - z[0]);
    }

    @Test
    void aCarRollingSlowlyNeverSleeps() {
        double flat = 0, down = 0;
        for (String id : CARS) {
            for (double v : new double[]{0.02, 0.06, 0.1, 0.3, 1}) {
                flat = Math.max(flat, roll(parked(id, new GridWorld(Surfaces.ROAD)), v, id + " on the flat at " + v));
                GridWorld slope = new GridWorld(Surfaces.ROAD);          // flat to z 3, then a block down every two blocks
                slope.floorY = -16;
                slope.fill(-4, -16, -6, 4, -1, 3, Shapes.FULL, Surfaces.ROAD);
                for (int z = 4; z <= 30; z++) slope.fill(-4, -16, z, 4, -1 - (z - 2) / 2, z, Shapes.FULL, Surfaces.ROAD);
                down = Math.max(down, roll(parked(id, slope), v, id + " down a slope at " + v));
            }
        }
        assertTrue(flat > 1 && down > 1, "nothing rolled anywhere: " + flat + " " + down);
    }

    @Test
    void aPushedCarNeverSleeps() {
        for (String id : CARS) {
            Rig r = parked(id, new GridWorld(Surfaces.ROAD));
            for (int t = 0; t < 200; t++) {
                r.sim.tick(r.s, CarInput.NONE, r.world, new Vec3(0.01, 0, 0));
                assertFalse(r.s.asleep, id + " with somebody leaning on it");
                assertEquals(0, r.s.rockTimer);
            }
        }
    }

    @Test
    void inWaterOnlyTheOldRulePutsItToSleep() {
        for (String id : CARS) {
            for (int depth : new int[]{1, 2, 6}) {
                GridWorld w = new GridWorld(Surfaces.ROAD);
                w.floorY = -depth;
                w.fluid(-12, -depth, -12, 12, -1, 12, World.FLUID_WATER, 1);
                Rig r = parked(id, w);
                for (int t = 0; t < 600 && !r.s.asleep; t++) {
                    if (t % 10 == 0) r.s.vy += 0.12;                      // waves
                    double before = r.s.sleepTimer;
                    r.run(1, CarInput.NONE);
                    if (r.s.fluidDepth > 0) assertEquals(0, r.s.rockTimer, id + " in water " + depth + " deep");
                    if (r.s.asleep) assertTrue(before > 0.9 * r.spec.sleepTime, id + " in water " + depth + " deep: rested " + before);
                }
            }
        }
    }

    @Test
    void touchingAnotherCarNeverCountsAsRocking() {
        // one car creeps into the other's side at 0.1 b/s and shifts it: neither may fall asleep on the way
        CarSpec c = Cars.spec("vandal");
        Rig a = parked("vandal", new GridWorld(Surfaces.ROAD));
        Rig b = new Rig(c, a.world, new Vec3(0.5, 0, 0.5 + 5.2), 0);
        b.s.occupied = b.s.running = false;
        CarPair pair = new CarPair(c, c);
        boolean met = false;
        for (int t = 0; t < 400; t++) {
            for (int k = 0; k < CarSim.SUBSTEPS; k++) {
                a.s.vz = 0.3;
                a.sim.substep(a.s, CarInput.NONE, a.world);
                b.sim.substep(b.s, CarInput.NONE, b.world);
                if (pair.solve(a.s, b.s)) {
                    met = true;
                    assertEquals(0, a.s.rockTimer);
                    assertEquals(0, b.s.rockTimer);
                }
            }
        }
        assertTrue(met, "they never touched");
    }

    @Test
    void whatWakesASleepingCarWakesIt() {
        for (String id : CARS) {
            Rig r = rockedToSleep(id);
            r.sim.tick(r.s, CarInput.NONE, r.world, new Vec3(0.5, 0, 0));
            assertFalse(r.s.asleep, id + ": a push");
            r = rockedToSleep(id);
            r.s.occupied = r.s.running = true;
            r.run(1, CarInput.of(1, 0, 0, false));
            assertFalse(r.s.asleep, id + ": a driver's throttle");
            r = rockedToSleep(id);
            r.s.wake();                                                  // a block changed near it, a door opened
            assertFalse(r.s.asleep);
            assertEquals(0, r.s.rockTimer);
        }
        CarSpec c = Cars.spec("vandal");
        Rig r = rockedToSleep("vandal");
        CarState hitter = CarState.spawn(c, new Vec3(r.s.px, 0, r.s.pz - 4.2), 0, 50);
        hitter.vz = 5;
        CarPair pair = new CarPair(c, c);
        for (int t = 0; t < 60 && r.s.asleep; t++) {
            hitter.pz += hitter.vz * CarSim.DT;
            pair.solve(hitter, r.s);
        }
        assertFalse(r.s.asleep, "a car that runs into it");
    }

    @Test
    void theNewNumbersAreCheckedLikeTheOthers() {
        Rig r = parked("vandal", new GridWorld(Surfaces.ROAD));
        for (int t = 0; t < 30; t++) {
            kick(r, t);
            r.run(1, CarInput.NONE);
        }
        assertTrue(r.s.rockTimer > 0);
        CarState twin = CarState.decode(r.s.encode(), r.spec);
        assertTrue(twin.sameBits(r.s));
        for (int t = 30; t < 120; t++) {                                 // a copy made on the way falls asleep in the same step
            kick(r, t);
            r.run(1, CarInput.NONE);
            if (t % 10 == 0) twin.vy += 0.12;
            r.sim.tick(twin, CarInput.NONE, r.world);
            assertTrue(twin.sameBits(r.s), "tick " + t);
        }
        for (double bad : new double[]{-1, 1e9, Double.NaN}) {
            CarState s = r.s.copy();
            s.rockTimer = bad;
            assertFalse(s.sane(r.spec), "rockTimer " + bad);
            s = r.s.copy();
            s.rock[3] = bad == -1 ? -2 : bad;
            assertFalse(s.sane(r.spec), "rock " + bad);
        }
    }
}
