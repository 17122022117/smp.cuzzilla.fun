package fun.cuzzilla.smp.cars.physics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fun.cuzzilla.smp.polish.core.race.RaceSpec;
import fun.cuzzilla.smp.polish.core.race.Slipstream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** The slipstream's rules, and what it does to two equal race cars flat out on a straight. */
class SlipstreamTest {
    private static final double H = 3;
    private static final Slipstream.Tow TOW = Slipstream.Tow.SHIPPED;
    private static final Slipstream.Sight OPEN = (a, b) -> true;
    private static Map<String, ?> pack;

    @BeforeAll
    @SuppressWarnings("unchecked")
    static void load() throws Exception {
        Path f = RealCarsTest.find();
        if (f != null) pack = (Map<String, ?>) ((Map<String, ?>) Json.parse(Files.readString(f))).get("cars");
    }

    private static Slipstream.Car car(String id, double x, double z, double vx, double vz) {
        return new Slipstream.Car(id, x, 0, z, vx, vz, H);
    }

    /** The level of a car {@code gap} behind (bumper to bumper) and {@code side} beside another, after {@code s} seconds. */
    private static int after(double s, double gap, double side, double vx, double vz, Slipstream.Sight sight) {
        Slipstream w = new Slipstream(TOW);
        for (int i = 0; i < Math.round(s * 20); i++) w.tick(List.of(car("me", side, -gap - 2 * H, 0, 30), car("ahead", 0, 0, vx, vz)), 0.05, sight);
        assertEquals(0, w.level("ahead"), "the car in front has nothing from the one behind");
        return w.level("me");
    }

    @Test
    void onlyInTheWakeOfACarGoingTheSameWay() {
        assertEquals(Slipstream.LEVELS, after(3, 8, 0, 0, 30, OPEN));
        assertEquals(0, after(0.4, 8, 0, 0, 30, OPEN), "not at once");
        assertEquals(0, after(3, 8, 3.2, 0, 30, OPEN), "beside the wake");
        assertEquals(0, after(3, 26, 0, 0, 30, OPEN), "too far back");
        assertEquals(0, after(3, 0.2, 0, 0, 30, OPEN), "pushing");
        assertEquals(0, after(3, 8, 0, 0, -30, OPEN), "coming the other way");
        assertEquals(0, after(3, 8, 0, 30, 0, OPEN), "crossing");
        assertEquals(0, after(3, 8, 0, 0, 5, OPEN), "at a crawl");
        assertEquals(Slipstream.LEVELS, after(3, 8, 0, 2, 30, OPEN), "nearly straight");
        assertEquals(0, after(3, 8, 0, 9, 29, OPEN), "in a bend");
        assertEquals(0, after(3, 8, 0, 0, 30, (a, b) -> false), "through a wall");
    }

    /** Slipping out of the wake for a moment before it works doesn't start the wait over; it never builds up out of it. */
    @Test
    void aShortSlipOutOfTheWakeDoesNotStartItOver() {
        Slipstream w = new Slipstream(TOW);
        int ticks = 0;
        for (; w.level("me") == 0 && ticks < 200; ticks++) w.tick(List.of(car("me", ticks % 8 == 7 ? 5 : 0, -14, 0, 30), car("ahead", 0, 0, 0, 30)), 0.05, OPEN);
        assertTrue(ticks > 10 && ticks < 25, ticks + " ticks until it works");
        Slipstream out = new Slipstream(TOW);
        for (int i = 0; i < 200; i++) {
            out.tick(List.of(car("me", i % 4 == 0 ? 0 : 5, -14, 0, 30), car("ahead", 0, 0, 0, 30)), 0.05, OPEN);
            assertEquals(0, out.level("me"), "mostly out of it");
        }
    }

    @Test
    void itRunsOutSoftlyAndAtOnceOnTheBumper() {
        for (boolean push : new boolean[] {false, true}) {
            Slipstream w = new Slipstream(TOW);
            for (int i = 0; i < 60; i++) w.tick(List.of(car("me", 0, -14, 0, 30), car("ahead", 0, 0, 0, 30)), 0.05, OPEN);
            assertEquals(Slipstream.LEVELS, w.level("me"));
            int last = Slipstream.LEVELS, ticks = 0;
            while (w.level("me") > 0 && ticks++ < 200) {
                w.tick(List.of(car("me", push ? 0 : 3.2, push ? -2 * H : -14, 0, 30), car("ahead", 0, 0, 0, 30)), 0.05, OPEN);
                assertTrue(last - w.level("me") <= 1, "one step at a time");
                last = w.level("me");
            }
            assertTrue(push ? ticks <= 11 : ticks >= 60 && ticks <= 80, ticks + " ticks to run out");
            w.tick(List.of(), 0.05, OPEN);
            assertEquals(0, w.level("me"));
        }
    }

    /**
     * Two equal cars flat out, the chaser 10 blocks back: it draws level by pulling out, and then stays level at most.
     * If the leader moves over 0.6 s later, it never gets there. How far past it may get is tuned to the real cars' lengths and weights.
     */
    @Test
    @SuppressWarnings("unchecked")
    void anEqualCarDrawsLevelAndNotPast() throws Exception {
        List<String> bad = new ArrayList<>();
        GridWorld road = new GridWorld(Surfaces.ROAD);
        for (String id : Cars.IDS) {
            CarSpec spec = RaceSpec.of(pack == null ? Cars.spec(id) : CarGeometry.forCar(id, (Map<String, ?>) pack.get(id)));
            double half = half(spec);
            double[] most = new double[2];
            double level = Double.NaN, closing = 0;
            for (int defends = 0; defends < 2; defends++) {
                CarSim a = new CarSim(spec, Surfaces.standard()), b = new CarSim(spec, Surfaces.standard());
                CarState lead = CarState.spawn(spec, new Vec3(0, 0, 0), 0, spec.fuelCapacity);
                CarInput go = CarInput.of(1, 0, 0, false);
                for (int t = 0; t < 20 * 25; t++) a.tick(lead, go, road);
                CarState me = lead.copy();
                me.pz -= 10 + 2 * half;
                Slipstream w = new Slipstream(TOW);
                double side = 0, from = lead.pz, leadSide = 0;
                boolean out = false;
                int late = 0;
                most[defends] = -99;
                for (int t = 0; t < 20 * 40; t++) {
                    double gap = lead.pz - me.pz - 2 * half;
                    out |= gap < 2.5;
                    if (out) side = Math.min(3, side + 0.15);
                    if (out && defends == 1 && ++late > 12) leadSide = Math.min(3, leadSide + 0.15);
                    w.tick(List.of(new Slipstream.Car("lead", leadSide, 0, lead.pz, 0, lead.vz, half), new Slipstream.Car("me", side, 0, me.pz, 0, me.vz, half)), 0.05, OPEN);
                    me.topSpeedScale = TOW.topSpeed(w.level("me"));
                    me.powerScale = TOW.power(w.level("me"));
                    a.tick(lead, go, road);
                    // a leader in the way (the cars overlap sideways): the chaser stays behind its bumper
                    if (defends == 1 && side - leadSide < 1.8 && gap < 0.3 && me.vz > lead.vz) me.vz = lead.vz;
                    b.tick(me, go, road);
                    double ahead = (me.pz - lead.pz) / (2 * half);           // in car lengths, nose against nose
                    most[defends] = Math.max(most[defends], ahead);
                    closing = Math.max(closing, me.vz - lead.vz);
                    if (defends == 0 && Double.isNaN(level) && ahead > -0.5) level = lead.pz - from;
                }
            }
            System.out.printf(Locale.ROOT, "  %-16s half alongside after %.0f blocks, at best %+.2f car lengths; the leader moves over: %+.2f%n", id, level, most[0], most[1]);
            if (Double.isNaN(level) || level > 260) bad.add(id + ": alongside only after " + level + " blocks");
            if (CarShapes.REAL && most[0] > 0.3) bad.add(id + ": drives past by itself, " + most[0]);
            if (closing > 3.5) bad.add(id + ": " + closing + " b/s faster");
            if (most[1] > -0.9) bad.add(id + ": the leader can't defend, " + most[1]);
        }
        CarShapes.notJudged("at most 0.3 lengths past by itself");
        assertTrue(bad.isEmpty(), bad.toString());
    }

    /**
     * Out of a bend (60 % of the top speed, 6 blocks behind) the tow helps, and is no rocket: on a straight of 260 blocks the chaser gets
     * to the other's door and at most 1.2 lengths past (tuned to the real cars), never more than 3.5 blocks/s faster.
     */
    @Test
    @SuppressWarnings("unchecked")
    void outOfABendItHelpsAndIsNoRocket() {
        List<String> bad = new ArrayList<>();
        GridWorld road = new GridWorld(Surfaces.ROAD);
        for (String id : Cars.IDS) {
            CarSpec spec = RaceSpec.of(pack == null ? Cars.spec(id) : CarGeometry.forCar(id, (Map<String, ?>) pack.get(id)));
            double half = half(spec), side = 0, best = -99, closing = 0;
            CarSim a = new CarSim(spec, Surfaces.standard()), b = new CarSim(spec, Surfaces.standard());
            CarState lead = HandbrakeTurn.at(spec, road, 0.6 * spec.topSpeed), me = lead.copy();
            me.pz -= 6 + 2 * half;
            CarInput go = CarInput.of(1, 0, 0, false);
            Slipstream w = new Slipstream(TOW);
            boolean out = false;
            for (double from = lead.pz; lead.pz - from < 260; ) {
                out |= lead.pz - me.pz - 2 * half < 2.5;
                if (out) side = Math.min(3, side + 0.15);
                w.tick(List.of(new Slipstream.Car("lead", 0, 0, lead.pz, 0, lead.vz, half), new Slipstream.Car("me", side, 0, me.pz, 0, me.vz, half)), 0.05, OPEN);
                me.topSpeedScale = TOW.topSpeed(w.level("me"));
                me.powerScale = TOW.power(w.level("me"));
                a.tick(lead, go, road);
                b.tick(me, go, road);
                best = Math.max(best, (me.pz - lead.pz) / (2 * half));
                closing = Math.max(closing, me.vz - lead.vz);
            }
            System.out.printf(Locale.ROOT, "  %-16s out of a bend: %+.2f car lengths after 260 blocks, up to %.1f b/s faster%n", id, best, closing);
            if (best < -0.5 || CarShapes.REAL && best > 1.2 || closing > 3.5) bad.add(id + ": " + best + " lengths, " + closing + " b/s");
        }
        CarShapes.notJudged("at most 1.2 lengths past after 260 blocks");
        assertTrue(bad.isEmpty(), bad.toString());
    }

    /** In the tow the engine may turn its last gear further: held on the gas, by hand, its fuel is never cut and it gets most of the tow. */
    @Test
    @SuppressWarnings("unchecked")
    void inTheTowTheLimiterIsNotInTheWay() {
        GridWorld road = new GridWorld(Surfaces.ROAD);
        for (String id : Cars.IDS) for (boolean hand : new boolean[] {false, true}) {
            CarSpec spec = RaceSpec.of(pack == null ? Cars.spec(id) : CarGeometry.forCar(id, (Map<String, ?>) pack.get(id)));
            CarSim sim = new CarSim(spec, Surfaces.standard());
            CarState s = HandbrakeTurn.at(spec, road, 0.97 * spec.topSpeed);
            CarInput go = new CarInput(255, 0, 0, hand ? CarInput.MANUAL : 0);
            for (int t = 0; t < 200; t++) sim.tick(s, CarInput.of(1, 0, 0, false), road);
            double alone = s.speed();
            s.topSpeedScale = TOW.topSpeed(Slipstream.LEVELS);
            s.powerScale = TOW.power(Slipstream.LEVELS);
            for (int t = 0; t < 200; t++) {
                sim.tick(s, go, road);
                assertEquals(0, s.cutTimer, 0, id + (hand ? " by hand" : "") + ": the limiter cut in");
            }
            assertTrue(s.speed() > alone * (1 + 0.75 * TOW.top()), id + (hand ? " by hand " : " ") + alone + " -> " + s.speed());
        }
    }

    private static double half(CarSpec s) {
        double back = 99, front = -99;
        for (int i = 0; i < s.body.length; i += 6) {
            back = Math.min(back, s.body[i + 2]);
            front = Math.max(front, s.body[i + 5]);
        }
        return (front - back) / 2;
    }
}
