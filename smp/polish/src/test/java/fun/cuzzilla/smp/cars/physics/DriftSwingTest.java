package fun.cuzzilla.smp.cars.physics;

import static org.junit.jupiter.api.Assertions.assertTrue;

import fun.cuzzilla.smp.polish.core.race.DriftSpec.Feel;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * A slide swung to the other side (docs/DRIFT-PLAN.md § The swing). The first drive's handling held the car at 10 to 17 degrees
 * and then let it go at once (owner, 2026-12-27: "like there's a magnet holding me ... then it goes suddenly"). The bars are the
 * racing reviewer's: it answers at once, swings through straight ahead at one pace, and doesn't pass the widest angle. One
 * exception, known: the loose quad, very short, is less even (0.53). How even the swing is and how exactly it straightens are tuned to
 * the real cars; any shape gets to the other side and comes back out of the slide.
 */
class DriftSwingTest {
    private static final double DT = 1 / 120.0, WIDE = 35;

    @BeforeAll
    static void load() throws Exception { DriftCarsTest.load(); }

    private interface Hands { CarInput at(double t, double past); }

    /** The angle (degrees, the old side positive) every step from a right-hand slide of 35 degrees at {@code v}; past: seconds since it fell under 8. */
    private static double[] run(CarSpec spec, double v, double secs, Hands h) {
        Rig r = new Rig(spec, new GridWorld(Surfaces.ROAD), new Vec3(0.5, 0, 0.5), 0);
        r.s.occupied = true;
        double go = Math.min(v, 0.85 * spec.topSpeed), b = Math.toRadians(WIDE);
        r.until(1600, t -> TerrainTest.hold(r, go), s -> s.speed() >= go - 0.3);
        Vec3 f = r.s.rotation().rotate(Vec3.FORWARD), l = r.s.rotation().rotate(Vec3.LEFT);
        r.s.vx = v * (f.x * Math.cos(b) + l.x * Math.sin(b));
        r.s.vz = v * (f.z * Math.cos(b) + l.z * Math.sin(b));
        r.s.wy = -0.65 * spec.mu * spec.drift.rear * spec.gravity / v;
        for (int i = 0; i < 12; i++) r.sim.substep(r.s, CarInput.of(1, 0, DriftDriver.slide(r.s) < WIDE ? 1 : 0, false), r.world);
        double[] a = new double[(int) Math.round(secs * 120) + 1];
        a[0] = DriftDriver.slide(r.s);
        double past = -1;
        for (int i = 0; i + 1 < a.length; i++) {
            if (past < 0 && a[i] < 8) past = i * DT;
            r.sim.substep(r.s, h.at(i * DT, past < 0 ? -1 : i * DT - past), r.world);
            a[i + 1] = DriftDriver.slide(r.s);
        }
        return a;
    }

    /** Seconds until the angle is down to {@code to}; 9: never. */
    private static double when(double[] a, double to) {
        for (int i = 0; i < a.length; i++) if (a[i] <= to) return i * DT;
        return 9;
    }

    private record Swing(double first, double over, double even, double fastest, double widest) {}

    private static Swing swing(double[] a) {
        double slow = 999, fast = 0, widest = 0;
        for (int i = 6; i < a.length; i++) {
            double rate = (a[i - 6] - a[i]) / 0.05;
            fast = Math.max(fast, rate);
            if (a[i] < 20 && a[i] > -20) slow = Math.min(slow, rate);
            widest = Math.max(widest, -a[i]);
        }
        return new Swing(when(a, a[0] - 2), when(a, -25), slow / fast, fast, widest);
    }

    @Test
    void itSwingsToTheOtherSideInOneGo() {
        List<String> bad = new ArrayList<>();
        for (Feel feel : new Feel[] {Feel.MIX, Feel.LOOSE}) for (String id : Cars.IDS) for (double kmh : new double[] {50, 70, 90}) {
            CarSpec spec = DriftCarsTest.car(id, feel);
            double v = kmh / 3.6;
            if (v > spec.topSpeed) continue;
            Swing key = swing(run(spec, v, 2, (t, p) -> CarInput.of(1, 0, -1, false)));
            double lift = when(run(spec, v, 2, (t, p) -> CarInput.of(t < 0.3 ? 0 : 1, 0, -1, false)), -25) - key.over;
            double flick = when(run(spec, v, 2, (t, p) -> CarInput.of(1, 0, -1, t < 0.2)), -25) - key.over;
            double half = when(run(spec, v, 3, (t, p) -> CarInput.of(1, 0, -0.5, false)), -15);
            // only straightening up: the key let go a quarter of a second late, or early, the throttle still down
            double[] late = run(spec, v, 3.5, (t, p) -> CarInput.of(1, 0, p < 0.25 ? -1 : 0, false)),
                    early = run(spec, v, 3.5, (t, p) -> CarInput.of(1, 0, p < 0.05 ? -1 : 0, false));
            double end = Math.abs(late[late.length - 1]), end0 = Math.abs(early[early.length - 1]);
            String line = String.format(Locale.ROOT, "%s %s %.0f km/h: first 2 degrees %.2f s, 25 over at %.2f s, slowest/fastest %.2f, fastest %.0f, widest %.0f; lift %+.2f, flick %+.2f, half a key %.2f s, straightened to %.0f and %.0f",
                    feel, id, kmh, key.first, key.over, key.even, key.fastest, key.widest, lift, flick, half, end0, end);
            System.out.println("  " + line);
            double out = CarShapes.REAL ? 3 : Math.toDegrees(Math.asin(spec.drift.free.end));        // (under this the slide is over)
            if (key.first > 0.3 || key.over > 1.35 || CarShapes.REAL && key.even < (id.equals("quad") ? 0.5 : 0.6) || key.fastest > 100 || key.widest > 45 || lift > 0 || flick > 0.1
                    || half > 1.6 || end > out || end0 > out) bad.add(line);
        }
        CarShapes.notJudged("evenness 0.6 (quad 0.5), straightened to 3 degrees");
        assertTrue(bad.isEmpty(), String.join("\n", bad));
    }

    /**
     * MIX (owner, 2026-12-27: "driving of feel 2, but drifting of feel 3"): bit for bit the first handling until the handbrake or
     * an angle of {@link CarSpec.Free#start}, so no driving that isn't a slide can feel different.
     */
    @Test
    void itDrivesLikeTheFirstHandlingUntilItSlides() {
        for (String id : Cars.IDS) {
            CarSpec mix = DriftCarsTest.car(id, Feel.MIX), first = DriftCarsTest.car(id, Feel.FIRST);
            int alike = 0, slides = 0;
            for (double kmh : new double[] {0, 30, 50, 70, 90}) for (double key : new double[] {0.15, 0.3, 0.6, 1}) for (int pedal = 0; pedal < 3; pedal++) {
                double v = kmh / 3.6;
                if (v > 0.9 * mix.topSpeed) continue;
                Rig a = new Rig(mix, new GridWorld(Surfaces.ROAD), new Vec3(0.5, 0, 0.5), 0), b = new Rig(first, new GridWorld(Surfaces.ROAD), new Vec3(0.5, 0, 0.5), 0);
                for (Rig r : new Rig[] {a, b}) {
                    r.s.occupied = true;
                    if (v > 0) r.until(1600, t -> TerrainTest.hold(r, v), q -> q.speed() >= v - 0.3);
                }
                for (int i = 0; i < 360; i++) {
                    double way = i < 90 ? key : i < 180 ? -key : i < 200 ? key : 0;
                    CarInput in = CarInput.of(pedal == 1 ? 1 : 0, pedal == 2 ? 0.5 : 0, way, false);
                    a.sim.substep(a.s, in, a.world);
                    b.sim.substep(b.s, in, b.world);
                    if (a.s.slide > 0) { slides++; break; }
                    // (where the hands are is counted all the time, used only in a slide)
                    a.s.rollLearn = 0;
                    assertTrue(a.s.sameBits(b.s), id + " " + kmh + " km/h, key " + key + ", pedal " + pedal + ", step " + i);
                    a.s.rollLearn = b.s.rollLearn;
                    alike++;
                }
            }
            assertTrue(alike > 4000 && slides > 0, id + ": " + alike + " steps alike, " + slides + " slides");
        }
    }

    /** The change into a slide and out of it: never a jerk (the turn rate changes no quicker than the first handling's own entry), and it ends. */
    @Test
    void theHandOverIsSmoothAndASwingStaysASlide() {
        List<String> bad = new ArrayList<>();
        for (String id : Cars.IDS) for (double kmh : new double[] {50, 70, 90}) for (boolean hand : new boolean[] {false, true}) {
            double v = kmh / 3.6;
            double[] jerk = new double[2];
            double through = 1, end = 9, left = 9;
            for (Feel feel : new Feel[] {Feel.MIX, Feel.FIRST}) {
                CarSpec spec = DriftCarsTest.car(id, feel);
                if (v > 0.9 * spec.topSpeed) continue;
                Rig r = new Rig(spec, new GridWorld(Surfaces.ROAD), new Vec3(0.5, 0, 0.5), 0);
                r.s.occupied = true;
                r.until(1600, t -> TerrainTest.hold(r, v), q -> q.speed() >= v - 0.3);
                double turn = 0, pull = 0, crossed = -1;
                for (int i = 0; i < 720; i++) {
                    double t = i * DT;
                    CarInput in = CarInput.of(1, 0, t < 1.2 ? 1 : t < 2.6 ? -1 : t < 3 ? 1 : 0, hand && t < 0.3);
                    double angle = DriftDriver.slide(r.s);
                    r.sim.substep(r.s, in, r.world);
                    double now = r.s.wy, a = (now - turn) / DT;
                    if (i > 1 && i < 145) jerk[feel.ordinal()] = Math.max(jerk[feel.ordinal()], Math.abs(a - pull));
                    turn = now;
                    pull = a;
                    if (feel != Feel.MIX) continue;
                    if (t > 1.2 && t < 2.6 && Math.abs(DriftDriver.slide(r.s)) < 6) through = Math.min(through, r.s.slide);
                    if (t > 3 && Math.abs(DriftDriver.slide(r.s)) > 5.5) end = 9;
                    else if (t > 3 && end > 8) end = t;
                    if (t > 3 && r.s.slide == 0 && left > 8) left = t;
                }
            }
            if (jerk[1] == 0) continue;
            String line = String.format(Locale.ROOT, "%s %.0f km/h%s: jerk %.1f (first handling %.1f) rad/s2 a step, slide %.2f on the way through straight ahead, straight at %.2f s, driving again at %.2f s",
                    id, kmh, hand ? " handbrake" : "", jerk[0], jerk[1], through, end, left);
            System.out.println("  " + line);
            if (jerk[0] > 1.1 * jerk[1] + 0.5 || through < 1 || left > 8 || left - end > 1.2) bad.add(line);
        }
        assertTrue(bad.isEmpty(), String.join("\n", bad));
    }

    /** A car in a right-hand slide of {@link #WIDE} degrees at up to 21 b/s, held with the throttle for a moment. */
    private static Rig sliding(CarSpec spec) {
        double v = Math.min(21, 0.85 * spec.topSpeed), b = Math.toRadians(WIDE);
        Rig r = new Rig(spec, new GridWorld(Surfaces.ROAD), new Vec3(0.5, 0, 0.5), 0);
        r.s.occupied = true;
        r.until(1600, t -> TerrainTest.hold(r, v), s -> s.speed() >= v - 0.3);
        Vec3 f = r.s.rotation().rotate(Vec3.FORWARD), l = r.s.rotation().rotate(Vec3.LEFT);
        r.s.vx = v * (f.x * Math.cos(b) + l.x * Math.sin(b));
        r.s.vz = v * (f.z * Math.cos(b) + l.z * Math.sin(b));
        r.s.wy = -0.65 * spec.mu * spec.drift.rear * spec.gravity / v;
        for (int i = 0; i < 24; i++) r.sim.substep(r.s, CarInput.of(1, 0, 0, false), r.world);
        return r;
    }

    /**
     * Braking for the next bend just after a slide: the car is the first handling again at once (the racing reviewer: while the slide still
     * counted, a brake with a tap of the key turned the thunderclap by 83 degrees, the first handling by 4), and with no harder jolt than
     * the first handling's own under braking (12.6 to 15.3 rad/s2 a step). From a tenth of a second after it, about 4 degrees: a car still 6
     * degrees sideways turns round with the brake and the whole key, in the first handling too (there from 8 to 10 degrees on).
     * How much more it may turn and jolt is tuned to the real cars. Any shape: braking never turns it round (90 degrees), or the first handling
     * does that too, and then at most 10 degrees less.
     */
    @Test
    void brakingAfterASlideIsOrdinaryDriving() {
        List<String> bad = new ArrayList<>();
        for (String id : Cars.IDS) for (double wait : new double[] {0.1, 0.2, 0.4, 0.7, 1}) for (double pedal : new double[] {0.6, 1}) {
            double[] turned = new double[2], jerk = new double[2];
            for (Feel feel : new Feel[] {Feel.MIX, Feel.FIRST}) {
                Rig r = sliding(DriftCarsTest.car(id, feel));
                for (int i = 0; i < 480 && Math.abs(DriftDriver.slide(r.s)) >= 6; i++) r.sim.substep(r.s, CarInput.of(0, 0, 0, false), r.world);
                for (int i = 0; i < wait * 120; i++) r.sim.substep(r.s, CarInput.of(0.5, 0, 0, false), r.world);
                double h = HandlingTest.headingOf(r), sum = 0, turn = r.s.wy, pull = 0;
                for (int i = 0; i < 240; i++) {
                    double t = i * DT;
                    r.sim.substep(r.s, CarInput.of(t < 0.4 ? 0 : 1, t < 0.4 ? pedal : 0, t < 0.3 ? 1 : t >= 0.5 && t < 0.7 ? -1 : 0, false), r.world);
                    double n = HandlingTest.headingOf(r), d = n - h, a = (r.s.wy - turn) / DT;
                    sum += d > Math.PI ? d - 2 * Math.PI : d < -Math.PI ? d + 2 * Math.PI : d;
                    h = n;
                    if (i > 0) jerk[feel.ordinal()] = Math.max(jerk[feel.ordinal()], Math.abs(a - pull));
                    turn = r.s.wy;
                    pull = a;
                }
                turned[feel.ordinal()] = Math.toDegrees(sum);
            }
            String line = String.format(Locale.ROOT, "%s, brake %.1f, %.1f s after the slide: turned %.0f, first handling %.0f; jerk %.1f, first handling %.1f", id, pedal, wait, turned[0], turned[1], jerk[0], jerk[1]);
            System.out.println("  " + line);
            double now = Math.abs(turned[0]), then = Math.abs(turned[1]);
            if (CarShapes.REAL ? now > then + 10 || jerk[0] > Math.max(jerk[1] + 0.5, 12.6) : now >= 90 && (then < 90 || now > then + 10)) bad.add(line);
        }
        CarShapes.notJudged("at most 10 degrees more than the first handling, no harder jolt");
        assertTrue(bad.isEmpty(), String.join("\n", bad));
    }

    /** A dab of the brake in a slide, or on the way through straight ahead, leaves it the loose handling's slide: only a slide that is dying ends. */
    @Test
    void aDabOfTheBrakeDoesNotEndASlide() {
        List<String> bad = new ArrayList<>();
        for (String id : Cars.IDS) for (int at : new int[] {35, 25, 15, 5, 0, -5}) for (double dab : new double[] {0.1, 0.2}) {
            double[] over = new double[3], angle = new double[3];
            double least = 9;
            for (Feel feel : new Feel[] {Feel.MIX, Feel.LOOSE}) {
                Rig r = sliding(DriftCarsTest.car(id, feel));
                double since = -1, there = 9;
                for (int i = 0; i < 180; i++) {
                    if (since < 0 && DriftDriver.slide(r.s) <= at) since = i * DT;
                    boolean foot = since >= 0 && i * DT < since + dab;
                    r.sim.substep(r.s, CarInput.of(foot ? 0 : 1, foot ? 0.6 : 0, -1, false), r.world);
                    if (feel == Feel.MIX) least = Math.min(least, r.s.slide);
                    if (there > 8 && DriftDriver.slide(r.s) <= -25) there = i * DT;
                }
                over[feel.ordinal()] = there;
                angle[feel.ordinal()] = DriftDriver.slide(r.s);
            }
            String line = String.format(Locale.ROOT, "%s, %.1f s of brake at %d degrees: 25 over at %.2f s, loose %.2f; then %.0f and %.0f degrees; slide %.2f", id, dab, at, over[0], over[2], angle[0], angle[2], least);
            System.out.println("  " + line);
            if (least < 1 || Math.abs(over[0] - over[2]) > 0.1 || Math.abs(angle[0] - angle[2]) > 3) bad.add(line);
        }
        assertTrue(bad.isEmpty(), String.join("\n", bad));
    }

    /** A car put on the ground at {@code v}, {@code angle} degrees sideways and turning at {@code yaw}, the slide counted as {@code slide}. */
    private static Rig thrown(CarSpec spec, GridWorld w, double y, double heading, double v, double angle, double yaw, double slide) {
        Rig r = new Rig(spec, w, new Vec3(0.5, y, 0.5), heading);
        r.s.occupied = r.s.running = r.s.creep = true;
        r.run(10, CarInput.NONE);
        r.s.gear = 1;
        double b = Math.toRadians(angle);
        Vec3 f = r.s.rotation().rotate(Vec3.FORWARD), l = r.s.rotation().rotate(Vec3.LEFT);
        r.s.vx = v * (f.x * Math.cos(b) + l.x * Math.sin(b));
        r.s.vz = v * (f.z * Math.cos(b) + l.z * Math.sin(b));
        r.s.wy = yaw;
        r.s.slide = slide;
        return r;
    }

    /**
     * Nobody steers and the throttle is half down at most (a pad's trigger, a phone's pedal): from every kind of slide, on the flat and
     * across, up and down a hill, the car runs straight or stands within 5 s. The owner's thunderclap circled for 11 s with no key pressed.
     */
    @Test
    void aCarNobodySteersStopsTurning() {
        GridWorld hill = new GridWorld(Surfaces.ROAD);
        for (int h = 1; h <= 24; h++) {                                     // half blocks, one every 5 blocks; the car starts half way up
            int z = -60 + 5 * h;
            if (h >= 2) hill.fill(-80, 0, z, 80, h / 2 - 1, z + 4, Shapes.FULL, Surfaces.ROAD);
            if (h % 2 == 1) hill.fill(-80, h / 2, z, 80, h / 2, z + 4, Shapes.BOTTOM_SLAB, Surfaces.ROAD);
        }
        List<String> bad = new ArrayList<>();
        int runs = 0;
        for (String id : Cars.IDS) {
            CarSpec spec = DriftCarsTest.car(id, Feel.MIX);
            double in = 1 + spec.drift.free.over / spec.drift.free.fall;
            for (double gas : new double[] {0, 0.1, 0.25, 0.5}) for (double v : new double[] {5, 8, 14}) for (double yaw : new double[] {-2.8, 0, 1.5, 2.8})
                for (double angle : new double[] {0, 11, 30, 60}) for (double slide : new double[] {0, 0.5, in}) {
                    Rig r = thrown(spec, new GridWorld(Surfaces.ROAD), 0, 0, v, angle, yaw, slide);
                    r.run(100, CarInput.of(gas, 0, 0, false));
                    runs++;
                    if (Math.abs(r.s.wy) > 0.2) bad.add(String.format(Locale.ROOT, "%s, gas %.2f, from %.0f b/s, %.0f degrees, turning %.1f, slide %.1f: after 5 s %.1f b/s, turning %.2f", id, gas, v, angle, yaw, slide, r.s.speed(), r.s.wy));
                }
            for (double heading : new double[] {0, 90, 180}) for (double v : new double[] {6, 12}) for (double yaw : new double[] {-2.8, 2.8}) for (double angle : new double[] {0, 30}) {
                Rig r = thrown(spec, hill, 6, heading, v, angle, yaw, in);
                r.run(120, CarInput.NONE);
                runs++;
                if (Math.abs(r.s.wy) > 0.2) bad.add(String.format(Locale.ROOT, "%s, hill, heading %.0f, from %.0f b/s, %.0f degrees, turning %.1f: after 6 s %.1f b/s, turning %.2f", id, heading, v, angle, yaw, r.s.speed(), r.s.wy));
            }
        }
        System.out.printf("  nobody steers: %d of %d still turning%n", bad.size(), runs);
        assertTrue(bad.isEmpty(), String.join("\n", bad));
    }

    /**
     * What the owner drove and approved stays, bit for bit: a whole link with the throttle down, and the throttle let go for 0.1 to 0.4 s
     * in the middle of one with the key held, above 10 b/s. (With {@code rest} 0 the car is the one of that drive.)
     */
    @Test
    void aLinkIsTheOneTheOwnerDrove() {
        int runs = 0;
        double slowest = 99;
        for (String id : Cars.IDS) for (double kmh : new double[] {50, 70, 90}) for (double lift : new double[] {0, 0.1, 0.2, 0.3, 0.4}) for (double at : new double[] {1.0, 1.2, 1.4}) {
            CarSpec now = DriftCarsTest.car(id, Feel.MIX), then = DriftCarsTest.car(id, Feel.MIX);
            then.drift.free.rest = 0;
            double v = Math.min(kmh / 3.6, 0.85 * now.topSpeed);
            Rig[] r = {new Rig(now, new GridWorld(Surfaces.ROAD), new Vec3(0.5, 0, 0.5), 0), new Rig(then, new GridWorld(Surfaces.ROAD), new Vec3(0.5, 0, 0.5), 0)};
            for (Rig q : r) {
                q.s.occupied = true;
                q.until(1600, t -> TerrainTest.hold(q, v), s -> s.speed() >= v - 0.3);
            }
            runs++;
            for (int i = 0; i < 360; i++) {
                double t = i * DT;
                CarInput in = CarInput.of(t >= at && t < at + lift ? 0 : 1, 0, t < 1.2 ? 1 : t < 2.6 ? -1 : 0, t < 0.3);
                for (Rig q : r) q.sim.substep(q.s, in, q.world);
                if (lift > 0 && t >= at && t < at + lift) slowest = Math.min(slowest, r[1].s.speed());
                if (r[1].s.speed() < 10 && in.throttle < 255) break;         // slower than 10 b/s it may differ
                org.junit.jupiter.api.Assertions.assertArrayEquals(r[1].s.encode(), r[0].s.encode(), id + " " + kmh + " km/h, lifted " + lift + " s at " + at + ", step " + i);
            }
        }
        System.out.printf(Locale.ROOT, "  links as driven: %d, the slowest while lifted %.1f b/s%n", runs, slowest);
        assertTrue(slowest > 5, "the lifts were driven at " + slowest);
    }
}
