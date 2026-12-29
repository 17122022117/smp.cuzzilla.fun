package fun.cuzzilla.smp.cars.physics;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fun.cuzzilla.smp.polish.core.race.RaceSpec;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The race cars' spin catcher (the owner, 2026-12-27: the handbrake is "unusable" in racing): a handbrake pull of any
 * length, at any speed, by any driver, never spins a race car on the road (on grass next to never), and it helps more often than it did. With the private
 * geometry the pack's own cars, else the generic ones: some of those stand across the road at the end of a full second's pull. That is no
 * spin as long as they pass 90 degrees slower than the catcher works at all and stop there; the pack's cars never do even that.
 */
class SpinCatchTest {
    static final double[] SHARES = {0.3, 0.5, 0.7, 0.85, 1.0};
    static final GridWorld ROAD = new GridWorld(Surfaces.ROAD), GRASS = new GridWorld(Surfaces.GRASS);

    private static final Map<String, byte[]> SPECS = new HashMap<>();
    private static Map<String, ?> pack;

    @BeforeAll
    @SuppressWarnings("unchecked")
    static void load() throws Exception {
        Path f = RealCarsTest.find();
        if (f != null) pack = (Map<String, ?>) ((Map<String, ?>) Json.parse(Files.readString(f))).get("cars");
    }

    @SuppressWarnings("unchecked")
    private static CarSpec model(String id) {
        return CarSpec.decode(SPECS.computeIfAbsent(id, k -> (pack == null ? Cars.spec(k) : CarGeometry.forCar(k, (Map<String, ?>) pack.get(k))).encode()));
    }

    private static CarSpec race(String id, boolean caught) {
        CarSpec s = RaceSpec.of(model(id));
        if (!caught) s.spinCatch = null;
        return s;
    }

    /**
     * helped (10 degrees or more further round than the wheel alone), did nothing, spun (the slide past 90 degrees), and, only the
     * built-in shapes and with the catcher: stopped turned round ({@link HandbrakeTurn.Turn#stood}).
     */
    private static int[] count(CarSpec spec, GridWorld on, double share, HandbrakeTurn.Driver d) {
        CarState at = HandbrakeTurn.at(spec, on, spec.topSpeed * share);
        int[] n = new int[4];
        for (int pull = 2; pull <= 20; pull += 3) {
            HandbrakeTurn.Turn with = HandbrakeTurn.go(spec, on, at, pull, true, d), wheel = HandbrakeTurn.go(spec, on, at, pull, false, d);
            n[!CarShapes.REAL && spec.spinCatch != null && with.stood(spec.spinCatch.slow) ? 3 : with.spun() ? 2 : with.turned() < wheel.turned() + 10 ? 1 : 0]++;
        }
        return n;
    }

    @Test
    void aHandbrakePullNeverSpinsARaceCarAndHelpsMoreOften() {
        pulls(ROAD, "on the road", 0);
        pulls(GRASS, "on grass", 2);                 // (it holds less there: 1 of 2310, the highwayman after a full second's pull)
    }

    private static void pulls(GridWorld on, String where, int most) {
        int[][] sum = new int[2][4];
        List<String> bad = new ArrayList<>(), spins = new ArrayList<>();
        for (String id : Cars.IDS) {
            int[][] mine = new int[2][4];
            for (int c = 0; c < 2; c++) {
                CarSpec spec = race(id, c == 1);
                for (double share : SHARES) {
                    for (HandbrakeTurn.Driver d : HandbrakeTurn.Driver.values()) {
                        int[] n = count(spec, on, share, d);
                        if (c == 1 && n[2] > 0) spins.add(id + " " + d + " at " + share + " of its top speed: " + n[2] + " spins " + where);
                        for (int k = 0; k < 4; k++) mine[c][k] += n[k];
                    }
                }
                for (int k = 0; k < 4; k++) sum[c][k] += mine[c][k];
            }
            System.out.printf(Locale.ROOT, "  %-16s %s, helps / nothing / spins / stopped turned round: %s without the catcher, %s with it%n", id, where, Arrays.toString(mine[0]), Arrays.toString(mine[1]));
            if (mine[1][0] < mine[0][0]) bad.add(id + ": helps less often than without it");
        }
        System.out.printf(Locale.ROOT, "  all cars %s: %s -> %s%n", where, Arrays.toString(sum[0]), Arrays.toString(sum[1]));
        CarShapes.notJudged("no car stops turned round either, here " + sum[1][3] + " of " + Arrays.stream(sum[1]).sum() + " pulls " + where);
        assertTrue(bad.isEmpty(), bad.toString());
        assertTrue(sum[1][2] <= most, spins.toString());
        assertTrue(sum[0][2] > 0.2 * Arrays.stream(sum[0]).sum(), "without it these pulls do spin cars, or this shows nothing");
    }

    /**
     * It is the handbrake's: a car whose driver never pulls it is the same to the last bit, however wide it slides, on the
     * road and on loose ground, on a stick and on keys (a car sliding wide on gravel is its driver's own doing).
     */
    @Test
    void withoutAPullEveryCarIsTheSameToTheLastBit() {
        int[] kinds = {Surfaces.ROAD, Surfaces.GRASS, Surfaces.DIRT, Surfaces.SAND, Surfaces.GRAVEL, Surfaces.SNOW};
        int[] wide = new int[2];
        for (String id : Cars.IDS) {
            for (int kind : kinds) {
                for (boolean keys : new boolean[] {false, true}) {
                    CarSpec with = race(id, true), without = race(id, false);
                    GridWorld on = new GridWorld(kind);
                    CarState a = HandbrakeTurn.at(with, on, with.topSpeed * 0.7), b = HandbrakeTurn.at(without, on, with.topSpeed * 0.7);
                    CarSim sa = new CarSim(with, Surfaces.standard()), sb = new CarSim(without, Surfaces.standard());
                    java.util.Random r = new java.util.Random(31 * kind + (keys ? 1 : 0));
                    CarInput in = CarInput.NONE;
                    for (int t = 0; t < 1200; t++) {
                        if (t % 12 == 0) {                              // flicks, lifts, brakes in the bend, full throttle out of it
                            double steer = keys ? r.nextInt(3) - 1 : r.nextDouble() * 2 - 1, pedal = r.nextDouble();
                            in = CarInput.of(pedal < 0.7 ? keys ? 1 : pedal + 0.3 : 0, pedal > 0.85 ? keys ? 1 : pedal : 0, steer, false);
                        }
                        // every 10 s something throws it into a spin: a kerb, a knock from another car
                        if (t % 200 == 199) {
                            a.wy += t % 400 == 199 ? 6 : -6;
                            b.wy = a.wy;
                        }
                        sa.tick(a, in, on);
                        sb.tick(b, in, on);
                        if (Math.abs(HandbrakeTurn.slide(b)) > 35 && b.speed() > 8) wide[kind == Surfaces.ROAD ? 0 : 1]++;
                        assertArrayEquals(b.encode(), a.encode(), id + " on " + kind + (keys ? " keys" : " pad") + " after " + t + " ticks");
                    }
                }
            }
        }
        System.out.println("  ticks slid wider than 35 degrees without a pull, the same to the bit: road " + wide[0] + ", loose " + wide[1]);
        assertTrue(wide[0] > 100 && wide[1] > 500, "it slid wide, or this shows nothing");
    }

    /** The bit goes with the slide: set by the pull, gone when the car goes straight again, and another driver's state has it. */
    @Test
    void aPullIsRememberedUntilItsSlideIsOver() {
        for (String id : Cars.IDS) {
            for (boolean caught : new boolean[] {true, false}) {
                CarSpec spec = race(id, caught);
                CarSim sim = new CarSim(spec, Surfaces.standard());
                CarState s = HandbrakeTurn.at(spec, ROAD, spec.topSpeed * 0.7);
                for (int t = 0; t < 4; t++) sim.tick(s, CarInput.of(0, 0, 1, true), ROAD);
                assertEquals(caught, s.pulled, id);
                assertEquals(caught, CarState.decode(s.encode()).pulled, id);
                for (int t = 0; t < 100; t++) sim.tick(s, CarInput.of(0.5, 0, 0, false), ROAD);
                assertEquals(false, s.pulled, id + " goes straight again");
            }
        }
    }

    /** A client can put the bit into any state it claims: a car without a catcher refuses it, and stepping one is harmless. */
    @Test
    void theBitOnACarWithoutACatcherIsRefusedAndHarmless() {
        CarSpec smp = model("diplomat");
        CarState s = HandbrakeTurn.at(smp, ROAD, 15), plain = s.copy();
        s.pulled = true;
        byte[] claim = s.encode();
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> CarState.decode(claim, smp));
        CarSim sim = new CarSim(smp, Surfaces.standard()), other = new CarSim(smp, Surfaces.standard());
        for (int t = 0; t < 60; t++) {
            sim.tick(s, CarInput.of(1, 0, 1, true), ROAD);
            other.tick(plain, CarInput.of(1, 0, 1, true), ROAD);
        }
        s.pulled = false;
        assertArrayEquals(plain.encode(), s.encode());
    }

    @Test
    void itTravelsInARaceCarsSpecAndInNoOther() {
        for (String id : Cars.IDS) {
            CarSpec smp = model(id), race = race(id, true);
            assertNull(smp.spinCatch, id);
            CarSpec back = CarSpec.decode(race.encode());
            assertArrayEquals(race.encode(), back.encode(), id);
            assertEquals(race.spinCatch.most, back.spinCatch.most);
            assertTrue(race.encode().length > race(id, false).encode().length);
        }
    }
}
