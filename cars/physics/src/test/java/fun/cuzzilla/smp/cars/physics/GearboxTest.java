package fun.cuzzilla.smp.cars.physics;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Every gear is used, the last part of the way up is felt, and a driver who changes gear by hand is never left stranded. */
class GearboxTest {
    private static final World ROAD = new GridWorld(Surfaces.ROAD);

    private static CarState at(CarSpec spec) { return CarState.spawn(spec, new Vec3(0.5, 0, 0.5), 0, spec.fuelCapacity); }

    private static double ahead(CarState s) { return s.velocity().dot(s.rotation().rotate(Vec3.FORWARD)); }

    private static double shaft(CarSpec spec, CarState s) {
        double r = 0;
        for (CarSpec.Wheel w : spec.wheels) r += w.drive * w.radius;
        return Math.abs(ahead(s)) / r * spec.gears[s.gear - 1] * spec.finalDrive * 60 / (2 * Math.PI);
    }

    private static CarInput pedal(double throttle, double brake) { return CarInput.of(throttle, brake, 0, false); }

    /** Drives {@code seconds} in manual without touching the shift controls. */
    private static void drive(CarSim sim, CarState s, double seconds, CarInput in) {
        for (int k = 0; k < seconds * 120; k++) sim.substep(s, in.shifting(0), ROAD);
    }

    /** One press: held for {@code steps}, then let go for one step. */
    private static void press(CarSim sim, CarState s, CarInput in, int shift, int steps) {
        for (int k = 0; k < steps; k++) sim.substep(s, in.shifting(shift), ROAD);
        sim.substep(s, in.shifting(0), ROAD);
    }

    @Test
    void everyCarReachesItsLastGearOnTheRoadAndNoneHuntsOnAnyGround() {
        List<String> bad = new ArrayList<>();
        for (String id : Cars.IDS) {
            for (int ground : new int[]{Surfaces.ROAD, Surfaces.GRASS, Surfaces.DIRT}) {
                CarSpec spec = Cars.spec(id);
                World world = new GridWorld(ground);
                CarSim sim = new CarSim(spec, Surfaces.standard());
                CarState s = at(spec);
                int gear = 1, back = 0;
                double top = 0, lastShift = 0;
                for (int k = 1; k <= 45 * 120; k++) {
                    sim.substep(s, pedal(1, 0), world);
                    if (s.gear < gear) back++;
                    if (s.gear > gear) lastShift = ahead(s);
                    gear = s.gear;
                    top = Math.max(top, ahead(s));
                }
                String where = id + (ground == Surfaces.ROAD ? " road" : ground == Surfaces.GRASS ? " grass" : " dirt");
                System.out.printf("  %-22s %d of %d gears, last at %.0f %%, top %.2f (road %.0f, off it %.0f)%n", where, gear, spec.forwardGears(),
                        100 * lastShift / spec.topSpeed, top, spec.topSpeed, spec.offRoadTopSpeed);
                if (back > 0) bad.add(where + " hunts: " + back + " downshifts");
                if (ground != Surfaces.ROAD) {
                    if (top < 0.9 * spec.offRoadTopSpeed) bad.add(where + " tops out at " + top);
                    continue;
                }
                if (gear != spec.forwardGears()) bad.add(where + " ends in " + gear);
                if (lastShift > 0.95 * spec.topSpeed) bad.add(where + " is in its last gear only at " + lastShift);
                if (top < 0.985 * spec.topSpeed || top > 1.01 * spec.topSpeed) bad.add(where + " tops out at " + top);
            }
        }
        assertTrue(bad.isEmpty(), bad.toString());
    }

    @Test
    void thePullFadesTowardsTheTopInsteadOfEndingAtAWall() {
        // the pull over each 5 % of the speed the ground allows, up to 95 %, once in the gear it ends in: never less than
        // 0.4 of the one before it (the old governor: from 6 m/s² to 0.9 within half a second)
        List<String> bad = new ArrayList<>();
        for (String id : Cars.IDS) {
            for (int ground : new int[]{Surfaces.ROAD, Surfaces.GRASS, Surfaces.DIRT}) {
                CarSpec spec = Cars.spec(id);
                World world = new GridWorld(ground);
                CarSim sim = new CarSim(spec, Surfaces.standard());
                CarState s = at(spec);
                double[] v = new double[45 * 120];
                double last = 0;
                int gear = 1;
                for (int k = 0; k < v.length; k++) {
                    sim.substep(s, pedal(1, 0), world);
                    v[k] = ahead(s);
                    if (s.gear != gear) last = v[k];
                    gear = s.gear;
                }
                double top = v[v.length - 1];
                double[] t = new double[7];
                for (int k = 0; k < v.length; k++)
                    for (int i = 0; i < 6; i++) if (t[i] == 0 && v[k] >= (0.70 + 0.05 * i) * top) t[i] = k / 120.0;
                for (int i = 2; i < 6; i++) {
                    double a = 1 / (t[i - 1] - t[i - 2]), b = 1 / (t[i] - t[i - 1]);
                    if ((0.60 + 0.05 * i) * top >= last && b < 0.4 * a) bad.add(String.format("%s on %d at %.0f %%: %.2f of the pull before", id, ground, 70 + 5.0 * i, b / a));
                }
            }
        }
        assertTrue(bad.isEmpty(), bad.toString());
    }

    @Test
    void theAutomaticHoldsItsGearUpALongHill() {
        // slab roads up at 1:2 and 1:4, from half to full throttle: once settled the automatic never changes up into a gear
        // that can't hold the car there and back again (before 2026-12-27 nearly every car did, up to twice a second), and
        // full throttle is the fastest way up (at the limiter with wheels that slip a little it stayed a gear too low)
        List<String> bad = new ArrayList<>();
        for (int run : new int[]{1, 2}) {
            GridWorld hill = new GridWorld(Surfaces.ROAD);
            for (int k = 0; k < 800; k++) {
                int half = k / run + 1, z = 12 + k;
                if (half % 2 == 1) hill.fill(-3, half / 2, z, 3, half / 2, z, Shapes.BOTTOM_SLAB, Surfaces.ROAD);
                if (half >= 2) hill.fill(-3, Math.max(0, half / 2 - 3), z, 3, half / 2 - 1, z, Shapes.FULL, Surfaces.ROAD);
            }
            for (String id : Cars.IDS) {
                CarSpec spec = Cars.spec(id);
                CarSim sim = new CarSim(spec, Surfaces.standard());
                StringBuilder out = new StringBuilder();
                double fastest = 0;
                for (double throttle = 0.5; throttle < 1.01; throttle += 0.05) {
                    CarState s = at(spec);
                    int changes = 0, gear = 1;
                    for (int k = 0; k < 25 * 120 && s.pz < 780; k++) {
                        sim.substep(s, pedal(throttle, 0), hill);
                        if (k > 12 * 120 && s.gear != gear) changes++;
                        gear = s.gear;
                    }
                    out.append(String.format(" %.1f/g%d", ahead(s), s.gear));
                    if (throttle > 0.99 && ahead(s) < 0.97 * fastest) bad.add(String.format("%s 1:%d: %.1f b/s at %.2f throttle, %.1f with less", id, 2 * run, ahead(s), throttle, fastest));
                    fastest = Math.max(fastest, ahead(s));
                    if (changes > 2) bad.add(String.format("%s 1:%d at %.2f: %d changes", id, 2 * run, throttle, changes));
                }
                System.out.printf("  %-16s 1:%d up, half to full throttle:%s%n", id, 2 * run, out);
            }
        }
        assertTrue(bad.isEmpty(), bad.toString());
    }

    @Test
    void manualChangesOnlyWhenAsked() {
        for (String id : Cars.IDS) {
            CarSpec spec = Cars.spec(id);
            CarSim sim = new CarSim(spec, Surfaces.standard());
            CarState s = at(spec);
            drive(sim, s, 6, pedal(1, 0));
            int first = (int) spec.box.low;                       // (second for the 4x4s: theFourByFoursPullAwayInSecond...)
            assertEquals(first, s.gear, id + " stays in its gear at the limiter");
            assertTrue(s.rpm() > 0.85 * spec.redlineRpm && s.rpm() < 1.06 * spec.redlineRpm, id + " on the limiter: " + s.rpm());
            press(sim, s, pedal(1, 0), 1, 60);
            assertEquals(first + 1, s.gear, id + ": a held control shifts once");
            drive(sim, s, 1, pedal(1, 0));
            assertEquals(first + 1, s.gear, id);
        }
    }

    @Test
    void aDownshiftThatWouldOverRevIsRefusedAndSaidSo() {
        CarSpec spec = Cars.spec("vandal");
        CarSim sim = new CarSim(spec, Surfaces.standard());
        CarState s = at(spec);
        for (int k = 0; k < 20 * 120; k++) sim.substep(s, pedal(1, 0), ROAD);
        int gear = s.gear;
        assertEquals(spec.forwardGears(), gear);
        double v = ahead(s), most = 0;
        boolean refused = false;
        for (int n = 0; n < 5; n++) {
            press(sim, s, pedal(1, 0), -1, 3);
            for (int k = 0; k < 60; k++) {
                sim.substep(s, pedal(1, 0).shifting(0), ROAD);
                most = Math.max(most, s.rpm());
                refused |= s.askTimer < 0;
            }
        }
        assertEquals(gear, s.gear);
        assertTrue(refused && most <= spec.redlineRpm && ahead(s) > 0.97 * v, "refused " + refused + ", rpm " + most);
    }

    @Test
    void aPressALittleEarlyWaitsForItsMoment() {
        // braking hard, the downshift comes as soon as the revs fit, if that is within a quarter of a second
        CarSpec spec = Cars.spec("diplomat");
        CarSim sim = new CarSim(spec, Surfaces.standard());
        CarState s = at(spec);
        for (int k = 0; k < 20 * 120; k++) sim.substep(s, pedal(1, 0), ROAD);
        int gear = s.gear;
        double fits = 0.985 * spec.gears[gear - 1] / spec.gears[gear - 2];      // of the limiter, in this gear
        while (shaft(spec, s) > (fits + 0.02) * spec.redlineRpm) sim.substep(s, pedal(0, 1).shifting(0), ROAD);
        press(sim, s, pedal(0, 1), -1, 2);
        assertEquals(gear, s.gear, "not yet");
        double most = 0;
        for (int k = 0; k < 36; k++) {
            sim.substep(s, pedal(0, 1).shifting(0), ROAD);
            most = Math.max(most, s.rpm());
        }
        assertEquals(gear - 1, s.gear);
        assertTrue(most <= 1.01 * spec.redlineRpm, "rpm " + most);
    }

    @Test
    void aForgottenGearNeverStrandsAnyone() {
        // left in the last gear, brought to a stop, and floored again: it pulls away as from a fresh start
        for (String id : Cars.IDS) {
            CarSpec spec = Cars.spec(id);
            CarSim sim = new CarSim(spec, Surfaces.standard());
            CarState s = at(spec);
            for (int k = 0; k < 15 * 120; k++) sim.substep(s, pedal(1, 0), ROAD);
            assertTrue(s.gear > 1, id);
            for (int k = 0; k < 15 * 120 && ahead(s) > 0.3; k++) sim.substep(s, pedal(0, 1).shifting(0), ROAD);
            drive(sim, s, 0.2, pedal(0, 0));
            assertEquals((int) spec.box.low, s.gear, id + " is in the gear it pulls away in when it stands");
            assertTrue(s.running, id + " never stalls");
            CarState fresh = at(spec);
            fresh.running = true;
            drive(sim, s, 1.5, pedal(1, 0));
            drive(sim, fresh, 1.5, pedal(1, 0));
            assertTrue(ahead(s) > 0.8 * ahead(fresh), id + ": " + ahead(s) + " after a stop, " + ahead(fresh) + " fresh");
        }
    }

    @Test
    void reverseIsTheBrakeHeldAtAStandstillInBothBoxes() {
        CarSpec spec = Cars.spec("diplomat");
        CarSim sim = new CarSim(spec, Surfaces.standard());
        CarState s = at(spec);
        drive(sim, s, 2, pedal(0, 1));
        assertTrue(s.gear == -1 && ahead(s) < -1, "gear " + s.gear + " at " + ahead(s));
        press(sim, s, pedal(0, 1), 1, 3);
        assertEquals(-1, s.gear, "the shift controls do nothing in reverse");
        drive(sim, s, 3, pedal(1, 0));
        assertTrue(s.gear == 1 && ahead(s) > 1, "gear " + s.gear + " at " + ahead(s));
    }

    @Test
    void aWellTimedUpshiftIsQuickerThanTheAutomaticsAndALateOneIsNot() {
        // the same car from the same start over 400 blocks: shifting at 91 % of the limiter beats the automatic by a
        // little (up to 0.4 s), bouncing off the limiter for half a second before every shift loses to it
        for (String id : new String[]{"thunderclap", "vandal", "diplomat", "cagouille"}) {
            CarSpec spec = Cars.spec(id);
            double auto = blocks400(spec, 0, 0), good = blocks400(spec, 0.91, 0), late = blocks400(spec, 0.98, 60);
            System.out.printf("  %-12s 400 blocks: automatic %.3f s, by hand %.3f, late %.3f%n", id, auto, good, late);
            assertTrue(good < auto && good > auto - 0.4, id + ": " + auto + " by itself, " + good + " by hand");
            assertTrue(late > auto, id + ": " + auto + " by itself, " + late + " late");
        }
    }

    /** Seconds for 400 blocks; {@code share} = 0: the automatic, else by hand at that share of the limiter and so many steps later. */
    private static double blocks400(CarSpec spec, double share, int later) {
        CarSim sim = new CarSim(spec, Surfaces.standard());
        CarState s = at(spec);
        int since = -1;
        for (int k = 1; k < 60 * 120; k++) {
            CarInput in = pedal(1, 0);
            if (share > 0) {
                if (since >= 0) since++;
                else if (shaft(spec, s) >= share * spec.redlineRpm && s.gear < spec.forwardGears()) since = 0;
                boolean now = since >= later;
                in = in.shifting(now ? 1 : 0);
                if (now) since = -1;
            }
            sim.substep(s, in, ROAD);
            if (s.pz >= 400.5) return k / 120.0;
        }
        return 99;
    }

    @Test
    void theGridOnlyRevsAndTheStripIsManualWhateverTheInputSays() {
        CarSpec spec = Cars.spec("thunderclap");
        CarSim sim = new CarSim(spec, Surfaces.standard());
        CarState s = at(spec);
        s.running = true;
        s.manualOnly = true;
        s.topSpeedScale = 0;
        double z = s.pz;
        for (int k = 0; k < 240; k++) sim.substep(s, pedal(1, 0), ROAD);
        assertTrue(s.rpm() > 0.85 * spec.redlineRpm, "the engine answers the pedal: " + s.rpm());
        assertEquals(z, s.pz, 0.02, "and the car stands");
        s.topSpeedScale = 1;
        for (int k = 0; k < 5 * 120; k++) sim.substep(s, pedal(1, 0), ROAD);
        assertTrue(s.gear == 1 && ahead(s) > 3, "an automatic's input shifts nothing here: gear " + s.gear + " at " + ahead(s));
    }

    /** The three 4x4s: second on level ground, by themselves and by hand, and the crawler against a block step; every other car starts in first. */
    @Test
    void theFourByFoursPullAwayInSecondAndCrawlUpABlockStep() {
        List<String> bad = new ArrayList<>();
        for (String id : Cars.IDS) for (boolean hand : new boolean[]{false, true}) {
            CarSpec c = Cars.spec(id);
            boolean crawler = List.of(CarsTest.OFF_ROADERS).contains(id);
            String what = id + (hand ? " by hand" : "");
            CarInput go = CarInput.of(1, 0, 0, false), stand = CarInput.NONE;
            if (hand) { go = go.shifting(0); stand = stand.shifting(0); }
            Rig flat = new Rig(c, new GridWorld(Surfaces.ROAD), new Vec3(0.5, 0, 0.5), 0);
            flat.s.occupied = true;
            flat.run(20, stand);
            if (flat.s.gear != (crawler ? 2 : 1)) bad.add(what + " stands in " + flat.s.gear);
            int lowest = 9;
            for (int t = 0; t < 40; t++) {
                flat.run(1, go);
                lowest = Math.min(lowest, flat.s.gear);
            }
            if (lowest != (crawler ? 2 : 1)) bad.add(what + " pulls away in " + lowest);
            if (!crawler) continue;
            // a full block step ahead, clear of its nose (the spawn point is the rear axle)
            Rig step = new Rig(c, new GridWorld(Surfaces.ROAD).fill(-6, 0, 6, 6, 0, 60, Shapes.FULL, Surfaces.ROAD), new Vec3(0.5, 0, 1.5), 0);
            step.s.occupied = true;
            step.run(20, stand);
            boolean first = false;
            double from = step.s.py, high = from;
            for (int t = 0; t < 120; t++) {
                step.run(1, go);
                first |= step.s.gear == 1;
                high = Math.max(high, step.s.py);
            }
            // (by hand it may still be rolling when it gets there: then the gear is the driver's)
            if (!first && !hand || high < from + 0.9) bad.add(what + " at a block step: crawler " + first + ", climbed " + (high - from));
        }
        assertTrue(bad.isEmpty(), bad.toString());
    }

    /** Only race cars start from a grid (RaceCarsTest calls it with them). */
    static void aStartWithTheRevsHeldBeats(java.util.function.Function<String, CarSpec> car) {
        List<String> bad = new ArrayList<>();
        for (String id : Cars.IDS) {
            double[] held = start(car.apply(id), 0.65), floored = start(car.apply(id), 1), idle = start(car.apply(id), 0);
            System.out.printf("  %-16s 30 blocks: revs held %.3f s, floored %.3f, idling %.3f%n", id, held[0], floored[0], idle[0]);
            assertEquals(0.65, held[1], 0.06, id + ": a key tapped by hand holds the revs");
            assertTrue(floored[1] > 0.9, id + ": floored, the engine is at its limiter");
            double lost = floored[0] - held[0];
            if (!(lost > 0.06 && lost < 0.2)) bad.add(id + " loses " + lost + " floored");
            if (!(idle[0] > held[0] && idle[0] < held[0] + 0.3)) bad.add(id + " loses " + (idle[0] - held[0]) + " idling");
        }
        assertTrue(bad.isEmpty(), bad.toString());
    }

    /** Seconds for 30 blocks after two seconds on the grid with the revs held at this share of the limiter by tapping, and the revs at GO. */
    private static double[] start(CarSpec spec, double revs) {
        CarSim sim = new CarSim(spec, Surfaces.standard());
        CarState s = at(spec);
        s.running = true;
        s.topSpeedScale = 0;
        boolean down = false;
        for (int k = 0; k < 240; k++) {
            if (k % 12 == 0) down = revs >= 1 || s.rpm() < revs * spec.redlineRpm && revs > 0;      // a finger: ten decisions a second
            sim.substep(s, pedal(down ? 1 : 0, 0), ROAD);
        }
        double at = s.rpm() / spec.redlineRpm;
        s.topSpeedScale = 1;
        for (int k = 1; k < 1200; k++) {
            sim.substep(s, pedal(1, 0), ROAD);
            if (s.pz >= 30.5) return new double[]{k / 120.0, at};
        }
        return new double[]{99, at};
    }

    @Test
    void theGearboxIsPartOfTheExactState() {
        CarSpec spec = Cars.spec("vandal");
        CarSim sim = new CarSim(spec, Surfaces.standard());
        CarState a = at(spec), b = a.copy();
        java.util.Random rnd = new java.util.Random(5);
        for (int k = 0; k < 60 * 120; k++) {
            CarInput in = pedal(rnd.nextInt(100) < 97 ? 1 : 0, rnd.nextInt(100) < 5 ? 1 : 0).shifting(rnd.nextInt(3) - 1);
            sim.substep(a, in, ROAD);
            sim.substep(b, CarInput.unpack(in.pack()), ROAD);
            if (k % 7 == 0) b = CarState.decode(b.encode(), spec);
        }
        assertArrayEquals(a.encode(), b.encode());
    }

    /** Full throttle for 40 s up a steady slope (gravity's pull along a flat road): the speed it settles at. */
    private static double upAHill(CarSpec c, double grade) {
        CarSim sim = new CarSim(c, Surfaces.standard());
        World flat = new GridWorld(Surfaces.ROAD);
        CarState s = CarState.spawn(c, new Vec3(0.5, 0, 0.5), 0, c.fuelCapacity);
        s.occupied = true;
        Vec3 pull = new Vec3(0, 0, -grade / Math.sqrt(1 + grade * grade) * c.gravity * c.mass);
        for (int k = 0; k < 40 * 120; k++) sim.substep(s, CarInput.of(1, 0, 0, false), flat, pull);
        return s.speed();
    }

    /** An ordinary hill (one block in eight) costs no car more than a tenth of the speed it had there before the gearbox. */
    @Test
    void anOrdinaryHillIsTakenNearlyAsFastAsBefore() {
        List<String> bad = new ArrayList<>();
        for (String id : Cars.IDS) {
            CarSpec now = Cars.spec(id);
            double was = upAHill(CarGeometry.classic(now), 0.125), is = upAHill(now, 0.125);
            System.out.printf("  1 in 8 %-16s %.1f -> %.1f (%+.1f %%)%n", id, was, is, 100 * (is / was - 1));
            if (is < 0.9 * was) bad.add(id + ": " + was + " -> " + is);
        }
        assertTrue(bad.isEmpty(), bad.toString());
    }

    /** Letting go at top speed slows a car gently: the quad's engine is weak and its air must be too. */
    @Test
    void liftingOffAtTheTopIsNoBrake() {
        for (String id : Cars.IDS) {
            CarSpec c = Cars.spec(id);
            Rig r = new Rig(c, new GridWorld(Surfaces.ROAD), new Vec3(0.5, 0, 0.5), 0);
            r.run(400, Rig.throttle(1));
            double v = r.s.speed();
            r.run(10, Rig.throttle(0));
            double slows = (v - r.s.speed()) / 0.5;
            System.out.printf("  lifting off %-16s %.2f blocks/s2%n", id, slows);
            assertTrue(slows < (id.equals("quad") ? 2.6 : 3.2), id + ": " + slows);
        }
    }

    /** How far a pull of the handbrake with the wheel turned brings the car round in two seconds, caught by countersteering (degrees). */
    private static double pull(CarSpec c, int ground, int ticks, double from) {
        Rig r = new Rig(c, new GridWorld(ground), new Vec3(0.5, 0, 0.5), 0);
        r.s.occupied = true;
        r.until(1600, t -> TerrainTest.hold(r, 14.1), st -> st.speed() >= 13.8);
        r.run(20, t -> TerrainTest.hold(r, from));
        double k = from / r.s.speed();
        r.s.vx *= k;
        r.s.vz *= k;
        for (int w = 0; w < r.s.spin.length; w++) r.s.spin[w] *= k;
        double h = HandlingTest.headingOf(r), turned = 0, last = Math.abs(HandlingTest.slipAngle(r)), most = 0;
        for (int t = 0; t < 40; t++) {
            double b = HandlingTest.slipAngle(r), falls = Math.abs(b) - last;
            last = Math.abs(b);
            r.run(1, t < ticks ? CarInput.of(0, 0, 1, true)
                    : CarInput.of(0, 0, Math.abs(b) > Math.toRadians(10) && falls > -0.015 ? -Math.signum(b) : 0, false));
            double now = HandlingTest.headingOf(r), d = now - h;
            turned += d > Math.PI ? d - 2 * Math.PI : d < -Math.PI ? d + 2 * Math.PI : d;
            h = now;
            most = Math.max(most, Math.abs(turned));
        }
        return Math.toDegrees(most);
    }

    /**
     * The handbrake turns every car at least 95 % as far as before the gearbox, on road and grass, for a pull of 0.8 and of 0.6 s.
     * The mean of 13 start speeds: how far one pull goes jumps with the speed it starts at.
     */
    static void handbrakeTurnsAsFarAsBefore(java.util.function.Function<String, CarSpec> cars) {
        List<String> bad = new ArrayList<>();
        for (String id : Cars.IDS) {
            CarSpec now = cars.apply(id), was = CarGeometry.classic(now);
            StringBuilder row = new StringBuilder(String.format("  handbrake %-16s", id));
            for (int ground : new int[]{Surfaces.ROAD, Surfaces.GRASS}) for (int ticks : new int[]{16, 12}) {
                double a = 0, b = 0;
                for (int i = 0; i < 13; i++) {
                    a += pull(was, ground, ticks, 13.4 + i * 0.1) / 13;
                    b += pull(now, ground, ticks, 13.4 + i * 0.1) / 13;
                }
                String what = (ground == Surfaces.ROAD ? "road " : "grass ") + ticks / 20.0 + " s";
                row.append(String.format("  %s %.0f -> %.0f", what, a, b));
                if (b < 0.95 * a) bad.add(id + " " + what + ": " + a + " -> " + b);
            }
            System.out.println(row);
        }
        assertTrue(bad.isEmpty(), bad.toString());
    }

    @Test
    void theHandbrakeTurnsAsFarAsBeforeTheGearbox() {
        handbrakeTurnsAsFarAsBefore(Cars::spec);
    }

    /** Blocks per fuel unit: held at 75 % of the top speed, flat out, and flat out to 80 % and braked again and again. */
    private static double range(CarSpec c, int how) {
        Rig r = new Rig(c, new GridWorld(Surfaces.ROAD), new Vec3(0.5, 0, 0.5), 0);
        double pedal = 0, z = 0, fuel = 0;
        boolean go = true;
        for (int t = 0; t < 2400; t++) {
            if (t == (how < 2 ? 900 : 0)) {
                z = r.s.pz;
                fuel = r.s.fuel;
            }
            if (how == 0) pedal = Math.max(0, Math.min(1, pedal * 0.98 + (c.topSpeed * 0.75 - r.s.speed()) * 0.05));
            if (go && r.s.speed() > 0.8 * c.topSpeed) go = false;
            if (!go && r.s.speed() < 1) go = true;
            r.run(1, how == 0 ? Rig.throttle(pedal) : how == 1 || go ? Rig.throttle(1) : Rig.brake(0.6));
        }
        return (r.s.pz - z) / (fuel - r.s.fuel);
    }

    @Test
    void aTankGoesAsFarAsBeforeTheGearbox() {
        List<String> bad = new ArrayList<>();
        for (String id : Cars.IDS) {
            CarSpec now = Cars.spec(id), was = CarGeometry.classic(now);
            StringBuilder row = new StringBuilder(String.format("  blocks per fuel unit %-16s", id));
            String[] how = {"cruise", "flat out", "stop and go"};
            for (int k = 0; k < 3; k++) {
                double a = range(was, k), b = range(now, k);
                row.append(String.format("  %s %.0f -> %.0f (%+.1f %%)", how[k], a, b, 100 * (b / a - 1)));
                if (Math.abs(b / a - 1) > 0.05) bad.add(id + " " + how[k] + ": " + a + " -> " + b);
            }
            System.out.println(row);
        }
        assertTrue(bad.isEmpty(), bad.toString());
    }

    /** Full throttle on a flat road: the seconds to 60 km/h, 85 % and 98 % of the top speed, and the speed after 40 s. */
    private static double[] climb(CarSpec spec) {
        Rig r = new Rig(spec, new GridWorld(Surfaces.ROAD), new Vec3(0.5, 0, 0.5), 0);
        r.s.occupied = true;
        double[] at = {60 / 3.6, 0.85 * spec.topSpeed, 0.98 * spec.topSpeed}, out = {99, 99, 99, 0};
        for (int t = 1; t <= 800; t++) {
            r.run(1, CarInput.of(1, 0, 0, false));
            for (int k = 0; k < 3; k++) if (out[k] == 99 && r.s.speed() >= at[k]) out[k] = t / 20.0;
        }
        out[3] = r.s.speed();
        return out;
    }

    @Test
    void theClassicCarHasNoneOfIt() {
        for (String id : Cars.IDS) {
            CarSpec c = CarGeometry.classic(Cars.spec(id));
            assertNull(c.box);
            assertArrayEquals(c.encode(), CarSpec.decode(c.encode()).encode());
            assertArrayEquals(Cars.spec(id).encode(), CarSpec.decode(Cars.spec(id).encode()).encode());
        }
    }
}
