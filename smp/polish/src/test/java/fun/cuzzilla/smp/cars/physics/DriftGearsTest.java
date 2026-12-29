package fun.cuzzilla.smp.cars.physics;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fun.cuzzilla.smp.polish.core.race.DriftSpec;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The drift cars' engine and gears (the owner's choice of calm acceleration, 2026-12-27, is for the smp and racing): the automatic
 * drives exactly as in the owner's drift drive, by hand there are a few tall gears, and a change of gear doesn't end a slide.
 */
class DriftGearsTest {
    private static final double DT = 1 / 120.0;

    @BeforeAll
    static void load() throws Exception { DriftCarsTest.load(); }

    /** However strongly the smp's or racing's cars accelerate, the drift car is the same one, with nothing of the calm in it. */
    @Test
    void racingsCalmNeverReachesADriftCar() {
        for (String id : Cars.IDS) {
            CarSpec model = DriftCarsTest.model(id), drift = DriftSpec.of(model);
            assertNull(drift.box, id);
            for (Pull p : Pull.values()) for (boolean race : new boolean[] {false, true})
                assertArrayEquals(drift.encode(), DriftSpec.of(p.on(CarSpec.decode(model.encode()), race)).encode(), id + " made from " + p + (race ? ", racing's" : ", the smp's"));
        }
    }

    /**
     * The path (not the state's bytes, whose format changes) of every generic car through 80 s of gas, keys, handbrake and brake, the gear with
     * it. The number is from db2d8303, the code before the new gears; its path is the one of the owner's drive (90ea20a1) wherever somebody
     * steers or is on the gas.
     */
    @Test
    void theAutomaticDrivesAsInTheOwnersDrive() {
        assertEquals(DRIVEN, path());
    }

    static final long DRIVEN = 0x824a17bc2413b191L;

    static long path() {
        long h = 7;
        for (String id : Cars.IDS) {
            Rig r = new Rig(DriftSpec.of(Cars.spec(id)), new GridWorld(Surfaces.ROAD), new Vec3(0.5, 0, 0.5), 0);
            r.s.occupied = true;
            Random q = new Random(3);
            CarInput in = CarInput.NONE;
            for (int t = 0; t < 1600; t++) {
                if (t % 8 == 0) {
                    boolean brake = q.nextInt(8) == 0;
                    in = CarInput.of(brake ? 0 : q.nextInt(5) > 0 ? 1 : 0.5 * q.nextInt(2), brake ? 1 : 0, q.nextInt(3) - 1, q.nextInt(7) == 0);
                }
                r.run(1, in);
                for (double v : new double[] {r.s.px, r.s.pz, r.s.wy, r.s.gear}) h = h * 31 + Double.doubleToRawLongBits(v);
            }
        }
        return h;
    }

    private static CarInput hand(double gas, double steer, boolean handbrake, boolean up, boolean down) {
        CarInput i = CarInput.of(gas, 0, steer, handbrake);
        return new CarInput(i.throttle, i.brake, i.steer, (handbrake ? CarInput.HANDBRAKE : 0) | CarInput.MANUAL | (up ? CarInput.UP : 0) | (down ? CarInput.DOWN : 0));
    }

    /** The speed at which a gear ends (b/s). */
    private static double ends(CarSpec s, int gear) {
        return s.redlineRpm * Math.PI / 30 * s.wheels[s.wheels.length - 1].radius / (s.gears[gear - 1] * s.finalDrive);
    }

    /** Three or four gears, shown as 1, 2, 3; the last one reaches the top speed; changing up at 93 % of each it is as quick as the automatic. */
    @Test
    void byHandThereAreAFewTallGears() {
        List<String> bad = new ArrayList<>();
        for (String id : Cars.IDS) {
            CarSpec s = DriftSpec.of(DriftCarsTest.model(id));
            int n = s.drift.handTop - s.drift.handLow + 1;
            assertEquals(1, s.shownGear(s.drift.handLow, true));
            assertEquals(s.drift.handLow, s.shownGear(s.drift.handLow, false), "the automatic shows its own");
            double goal = 0.85 * s.topSpeed, auto = 99, hand = 99;
            Rig a = new Rig(s, new GridWorld(Surfaces.ROAD), new Vec3(0.5, 0, 0.5), 0), b = new Rig(s, new GridWorld(Surfaces.ROAD), new Vec3(0.5, 0, 0.5), 0);
            a.s.occupied = b.s.occupied = true;
            boolean held = false;
            int least = 99, most = 0;
            for (int i = 0; i < 1800 && (auto > 98 || hand > 98); i++) {
                a.sim.substep(a.s, CarInput.of(1, 0, 0, false), a.world);
                held = !held && b.s.speed() > 0.93 * ends(s, Math.max(1, b.s.gear));
                b.sim.substep(b.s, hand(1, 0, false, held, false), b.world);
                least = Math.min(least, b.s.gear);
                most = Math.max(most, b.s.gear);
                if (auto > 98 && a.s.speed() >= goal) auto = i * DT;
                if (hand > 98 && b.s.speed() >= goal) hand = i * DT;
            }
            if (n < 3 || n > 4 || ends(s, s.drift.handTop) < s.topSpeed || least < s.drift.handLow || most > s.drift.handTop || hand > auto + 0.15)
                bad.add(String.format(Locale.ROOT, "%s: %d gears, used %d to %d, to %.0f b/s in %.2f s, the automatic %.2f", id, n, least, most, goal, hand, auto));
        }
        assertTrue(bad.isEmpty(), String.join("\n", bad));
    }

    /** A slide held on the throttle: a change up and one down in it move the angle by 6 degrees at most against the automatic's, and it goes on.
     * That every car holds this slide at 12 degrees or more is the real cars'; a built-in shape that can't, can't with the automatic either. */
    @Test
    void aChangeOfGearDoesNotEndASlide() {
        List<String> bad = new ArrayList<>();
        int slid = 0;
        for (String id : Cars.IDS) {
            CarSpec s = DriftSpec.of(DriftCarsTest.model(id));
            double v = Math.min(18, 0.85 * s.topSpeed), off = 0, least = 90;
            Rig[] r = new Rig[2];
            for (int k = 0; k < 2; k++) {
                Rig q = r[k] = new Rig(s, new GridWorld(Surfaces.ROAD), new Vec3(0.5, 0, 0.5), 0);
                q.s.occupied = true;
                q.until(1600, t -> TerrainTest.hold(q, v), c -> c.speed() >= v - 0.3);
            }
            int g = s.drift.handLow;
            while (g < s.drift.handTop && ends(s, g) < 1.1 * v) g++;
            r[1].s.gear = g;
            int changes = 0, was = g;
            boolean top = g == s.drift.handTop;                                    // (then it goes down first and up again)
            for (int i = 0; i < 600; i++) {
                double t = i * DT, steer = t < 0.8 ? 1 : 0;
                boolean hb = t < 0.3, one = t > 2 && t < 2.1, two = t > 3 && t < 3.1;
                r[0].sim.substep(r[0].s, CarInput.of(1, 0, steer, hb), r[0].world);
                r[1].sim.substep(r[1].s, hand(1, steer, hb, top ? two : one, top ? one : two), r[1].world);
                if (r[1].s.gear != was) changes++;
                was = r[1].s.gear;
                if (t < 1.5) continue;
                double a = Math.abs(DriftDriver.slide(r[0].s)), b = Math.abs(DriftDriver.slide(r[1].s));
                off = Math.max(off, Math.abs(a - b));
                least = Math.min(least, b);
            }
            if (least >= 12) slid++;
            if ((CarShapes.REAL || least >= 12) && changes != 2) bad.add(id + ": " + changes + " changes of gear, or this shows nothing");
            if (off > 6 || CarShapes.REAL && least < 12) bad.add(String.format(Locale.ROOT, "%s: up to %.1f degrees off the automatic, least angle %.1f", id, off, least));
        }
        CarShapes.notJudged("every car holds the slide at 12 degrees or more, here " + slid + " of " + Cars.IDS.length);
        assertTrue(bad.isEmpty(), String.join("\n", bad));
        assertTrue(slid > Cars.IDS.length / 2, "most cars slid, or this shows nothing: " + slid);
    }
}
