package fun.cuzzilla.smp.cars.physics;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fun.cuzzilla.smp.polish.core.SmpHandbrake;
import fun.cuzzilla.smp.polish.core.race.DriftSpec;
import fun.cuzzilla.smp.polish.core.race.RaceSpec;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

/**
 * The smp cars' handbrake, halfway between what it was and racing's (the owner, 2026-12-27; docs/DECISIONS.md § The smp's handbrake): it
 * spins a car by accident half as often, a turn on purpose still works, and nothing else about the cars changes.
 */
class SmpHandbrakeTest {
    @BeforeAll
    static void load() throws Exception { DriftCarsTest.load(); }

    private static CarSpec car(String id, boolean held) { return SmpHandbrake.on(DriftCarsTest.model(id), held ? SmpHandbrake.HOLD : 0); }

    @Test
    void theConfigShipsWhatIsTestedAndAWrongValueIsSaid() {
        Map<?, ?> all = new Yaml().load(new InputStreamReader(SmpHandbrakeTest.class.getResourceAsStream("/config.yml"), StandardCharsets.UTF_8));
        Object shipped = ((Map<?, ?>) all.get("cars")).get("handbrake-hold");
        List<String> said = new ArrayList<>();
        assertEquals(SmpHandbrake.HOLD, ((Number) shipped).doubleValue());
        assertEquals(SmpHandbrake.HOLD, SmpHandbrake.read(shipped, said::add));
        assertEquals(SmpHandbrake.HOLD, SmpHandbrake.read(null, said::add));
        assertEquals(0, SmpHandbrake.read(0, said::add));
        assertTrue(said.isEmpty());
        for (Object wrong : new Object[] {"much", -1, 100, Double.NaN}) assertEquals(SmpHandbrake.HOLD, SmpHandbrake.read(wrong, said::add));
        assertEquals(4, said.size(), said.toString());
    }

    /** Racing's and drift's cars are made from the smp's models: they are the same to the byte whatever the smp's handbrake is. */
    @Test
    void itNeverReachesARaceOrADriftCar() {
        for (String id : Cars.IDS) {
            assertArrayEquals(RaceSpec.of(car(id, false)).encode(), RaceSpec.of(car(id, true)).encode(), id);
            assertArrayEquals(DriftSpec.of(car(id, false)).encode(), DriftSpec.of(car(id, true)).encode(), id);
            assertNull(car(id, false).spinCatch, id);
            assertArrayEquals(DriftCarsTest.model(id).encode(), car(id, false).encode(), id + ": 0 is the plain car");
        }
    }

    /** Who never pulls it has the car as it was, to the bit, however wide it slides, on every ground. */
    @Test
    void withoutAPullEveryCarIsTheSameToTheLastBit() {
        int wide = 0;
        for (String id : Cars.IDS) for (int kind : new int[] {Surfaces.ROAD, Surfaces.GRASS, Surfaces.DIRT, Surfaces.SAND, Surfaces.SNOW}) {
            GridWorld on = new GridWorld(kind);
            CarSpec with = car(id, true), without = car(id, false);
            CarState a = HandbrakeTurn.at(with, on, with.topSpeed * 0.7), b = HandbrakeTurn.at(without, on, with.topSpeed * 0.7);
            CarSim sa = new CarSim(with, Surfaces.standard()), sb = new CarSim(without, Surfaces.standard());
            Random r = new Random(17 * kind);
            CarInput in = CarInput.NONE;
            for (int t = 0; t < 1600; t++) {
                if (t % 12 == 0) {
                    double pedal = r.nextDouble();
                    in = CarInput.of(pedal < 0.7 ? 1 : 0, pedal > 0.85 ? 1 : 0, r.nextInt(3) - 1, false);
                }
                if (t % 80 == 79) {                         // something throws it into a spin
                    a.wy += t % 160 == 79 ? 6 : -6;
                    b.wy = a.wy;
                }
                sa.tick(a, in, on);
                sb.tick(b, in, on);
                if (Math.abs(HandbrakeTurn.slide(b)) > 35 && b.speed() > 8) wide++;
                assertArrayEquals(b.encode(), a.encode(), id + " on " + kind + " after " + t + " ticks");
            }
        }
        assertTrue(wide > 500, "it slid wide, or this shows nothing: " + wide);
    }

    /**
     * Pulls by accident or too long, by every kind of driver: on flat ground at most 60 % as many spins as without it, on each ground
     * fewer; and still some, or it would be racing's. The 60 % is the real cars'; the built-in shapes only have to spin less on each ground.
     */
    @Test
    void itSpinsAboutHalfAsOften() {
        int[] kinds = {Surfaces.ROAD, Surfaces.GRASS, Surfaces.DIRT};
        int[][] spun = new int[3][2];
        int n = 0;
        for (int k = 0; k < 3; k++) for (String id : Cars.IDS) for (int c = 0; c < 2; c++) {
            CarSpec spec = car(id, c == 1);
            GridWorld on = new GridWorld(kinds[k]);
            for (double share : SpinCatchTest.SHARES) {
                CarState at = HandbrakeTurn.at(spec, on, spec.topSpeed * share);
                for (HandbrakeTurn.Driver d : HandbrakeTurn.Driver.values()) for (int pull = 2; pull <= 20; pull += 3) {
                    if (HandbrakeTurn.go(spec, on, at, pull, true, d).spun()) spun[k][c]++;
                    n++;
                }
            }
        }
        int each = n / 6, before = spun[0][0] + spun[1][0] + spun[2][0], now = spun[0][1] + spun[1][1] + spun[2][1];
        String all = String.format(Locale.ROOT, "spins of %d pulls each, without -> with: road %d -> %d, grass %d -> %d, dirt %d -> %d", each,
                spun[0][0], spun[0][1], spun[1][0], spun[1][1], spun[2][0], spun[2][1]);
        System.out.println("  " + all);
        for (int[] s : spun) assertTrue(s[1] < s[0], all);
        if (CarShapes.REAL) assertTrue(now <= 0.6 * before && now >= 0.2 * before, all);
        else CarShapes.notJudged("20 to 60 % of the spins without it");
    }

    /** Degrees turned in 2 s, the mean of 13 speeds round 14 b/s: full lock and the handbrake for {@code pull} ticks, then caught with keys. */
    private static double turned(CarSpec spec, int ground, int pull) {
        double sum = 0;
        for (int i = 0; i < 13; i++) {
            double v = 13.4 + 0.1 * i, h, all = 0, top = 0;
            Rig r = new Rig(spec, new GridWorld(ground), new Vec3(0.5, 0, 0.5), 0);
            r.s.occupied = true;
            r.until(1600, t -> TerrainTest.hold(r, 14.1), s -> s.speed() >= 13.8);
            r.run(20, t -> TerrainTest.hold(r, v));
            double k = v / r.s.speed();                      // (exactly that fast, whatever the engine)
            r.s.vx *= k;
            r.s.vz *= k;
            for (int w = 0; w < r.s.spin.length; w++) r.s.spin[w] *= k;
            h = HandlingTest.headingOf(r);
            double last = Math.abs(HandlingTest.slipAngle(r));
            for (int t = 0; t < 40; t++) {
                double b = HandlingTest.slipAngle(r), fall = Math.abs(b) - last;
                last = Math.abs(b);
                r.run(1, t < pull ? CarInput.of(0, 0, 1, true) : CarInput.of(0, 0, Math.abs(b) > Math.toRadians(10) && fall > -0.015 ? M.neg(Math.signum(b)) : 0, false));
                double now = HandlingTest.headingOf(r), d = now - h;
                all += d > Math.PI ? d - 2 * Math.PI : d < -Math.PI ? d + 2 * Math.PI : d;
                h = now;
                top = Math.max(top, Math.abs(all));
            }
            sum += Math.toDegrees(top) / 13;
        }
        return sum;
    }

    /**
     * A handbrake turn on purpose (0.8 s and 0.6 s at 14 b/s) still comes round: at most 5 % less than without it on the road, 10 % on grass,
     * where the car slides for longer and it so works for longer. More would be felt as a weaker handbrake. The three rear-drive cars,
     * the ones people do this with, turn at least 85 and 65 degrees on the road; the heavy and four-wheel-drive ones never did.
     * The 5 and 10 % are the real cars'. The rule for any shape: a turn that comes round without it (90 degrees) comes round with it.
     */
    @Test
    void aTurnOnPurposeStillWorks() {
        List<String> bad = new ArrayList<>();
        for (String id : Cars.IDS) for (int ground : new int[] {Surfaces.ROAD, Surfaces.GRASS}) for (int pull : new int[] {16, 12}) {
            double plain = turned(car(id, false), ground, pull), held = turned(car(id, true), ground, pull);
            boolean road = ground == Surfaces.ROAD, rear = id.equals("thunderclap") || id.equals("vandal") || id.equals("highwayman");
            String what = String.format(Locale.ROOT, "%s, %s, %.1f s: %.0f degrees, %.0f without it", id, road ? "road" : "grass", pull / 20.0, held, plain);
            System.out.println("  " + what);
            boolean weaker = CarShapes.REAL ? held < (road ? 0.95 : 0.90) * plain : plain >= 90 && held < 90;
            if (weaker || road && rear && held < (pull == 16 ? 85 : 65)) bad.add(what);
        }
        CarShapes.notJudged("at most 5 % less turn on the road, 10 % on grass");
        assertTrue(bad.isEmpty(), String.join("\n", bad));
    }
}
