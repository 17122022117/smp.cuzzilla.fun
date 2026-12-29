package fun.cuzzilla.smp.cars.physics;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fun.cuzzilla.smp.polish.core.race.DriftSpec;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The drift handling ({@link DriftSpec}) under scripted people, the clumsy ones too, in every car (docs/DRIFT-PLAN.md
 * § Proof). On the pack's bodies where the private geometry is there, else on the generic ones (CI).
 */
class DriftCarsTest {
    private static Map<String, ?> pack;
    /** Fitting a car to its body runs the simulation (seconds): once per car. */
    private static final Map<String, byte[]> SPECS = new HashMap<>();

    @BeforeAll
    @SuppressWarnings("unchecked")
    static void load() throws Exception {
        Path f = RealCarsTest.find();
        if (f != null) pack = (Map<String, ?>) ((Map<String, ?>) Json.parse(Files.readString(f))).get("cars");
    }

    /** The first drive's handling, which the bend and the golden below belong to. */
    static CarSpec car(String id) { return car(id, DriftSpec.Feel.FIRST); }

    static CarSpec car(String id, DriftSpec.Feel feel) {
        CarSpec m = model(id);                                                  // (first: it fills the same map)
        return CarSpec.decode(SPECS.computeIfAbsent(id + feel, k -> DriftSpec.of(m, feel).encode()));
    }

    /** The smp's car: the private pack's, or a generic one. */
    @SuppressWarnings("unchecked")
    static CarSpec model(String id) {
        return CarSpec.decode(SPECS.computeIfAbsent(id, k -> (pack == null ? Cars.spec(id) : CarGeometry.forCar(id, (Map<String, ?>) pack.get(id))).encode()));
    }

    private static void none(List<String> bad) { assertTrue(bad.isEmpty(), String.join("\n", bad)); }

    /** The engine is solved once a car and kept: whoever changes the car they got changes nobody else's, and the first and the kept one are the same to the byte (the boards' key). */
    @Test
    void theKeptEngineIsTheSolvedOne() {
        for (String id : Cars.IDS) {
            CarSpec m = model(id), solved = fun.cuzzilla.smp.polish.core.race.RaceSpec.of(CarGeometry.classic(m), Pull.FULL);
            CarSpec first = DriftSpec.of(m);
            byte[] was = first.encode();
            assertEquals(solved.finalDrive, first.finalDrive, id);
            assertArrayEquals(solved.torqueNm, first.torqueNm, id);
            first.torqueScale *= 2;
            first.torqueNm[0] += 1;
            first.wheels[0].steer += 1;
            assertArrayEquals(was, DriftSpec.of(m).encode(), id);
        }
    }

    /** Every way in, both sides, every kind of driver: it slides, never spins, comes out straight; all but one hold it and link it. */
    @Test
    void everyKindOfDriverHoldsASlideInEveryCar() {
        List<String> bad = new ArrayList<>();
        for (DriftSpec.Feel feel : DriftSpec.Feel.values()) for (String id : Cars.IDS) for (DriftDriver.Kind k : DriftDriver.ALL) for (DriftDriver.Entry e : DriftDriver.Entry.values()) for (int side : new int[] {1, -1}) {
            CarSpec s = car(id, feel);
            DriftDriver.Run r = new DriftDriver(s, new GridWorld(Surfaces.ROAD), k, 7).go(e, side, 0.6 * s.topSpeed, 5, true);
            String who = feel + " " + id + ", " + k.name() + ", " + e + (side > 0 ? " right" : " left");
            if (!r.started() || r.startTime() > 1.5) bad.add(who + ": no slide in 1.5 s");
            if (r.spun()) bad.add(who + ": spun");
            if (r.straight() < 0 || r.straight() > 2) bad.add(who + ": not straight 2 s after letting go");
            if (r.minUp() < 0.9) bad.add(who + ": leaned to " + r.minUp());
            // (the over-steering one holds the counter key half a second: the slide ends and the car drives on)
            if (k == DriftDriver.HEAVY) continue;
            if (r.held() < 4.5) bad.add(String.format(Locale.ROOT, "%s: held %.2f s", who, r.held()));
            if (r.link() < 0) bad.add(who + ": never came round to the other side");
        }
        none(bad);
    }

    /** Keys for a correction stay a correction: a 0.1 s tap at 60 % of the top speed starts no slide. */
    @Test
    void aTapDoesNotStartASlide() {
        List<String> bad = new ArrayList<>();
        for (DriftSpec.Feel feel : DriftSpec.Feel.values()) for (String id : Cars.IDS) {
            CarSpec s = car(id, feel);
            double v = 0.6 * s.topSpeed, max = 0;
            Rig r = new Rig(s, new GridWorld(Surfaces.ROAD), new Vec3(0.5, 0, 0.5), 0);
            r.s.occupied = true;
            r.until(1600, t -> TerrainTest.hold(r, v), q -> q.speed() >= v - 0.3);
            for (int t = 0; t < 40; t++) {
                r.run(1, CarInput.of(1, 0, t < 2 ? 1 : 0, false));
                max = Math.max(max, Math.abs(DriftDriver.slide(r.s)));
            }
            if (max > 8) bad.add(feel + " " + id + ": " + max + " degrees");
        }
        none(bad);
    }

    /** The bend a drift map is made of (180 degrees, radius 28), entered at 22 b/s: driven sideways within 8 blocks of its middle. */
    @Test
    void aBendOfTheNaturalRadiusIsDrivenSideways() {
        List<String> bad = new ArrayList<>();
        for (String id : Cars.IDS) for (DriftDriver.Kind k : new DriftDriver.Kind[] {DriftDriver.NORMAL, DriftDriver.TAPPING, DriftDriver.PHONE}) {
            double v = Math.min(22, 0.85 * car(id).topSpeed);
            DriftBend.Run r = DriftBend.drive(car(id), k, 28, 180, v, 7);
            System.out.printf(Locale.ROOT, "  %-16s %-12s off %.1f, sideways %.0f%%%n", id, k.name(), r.off(), 100 * r.sideways());
            if (r.spun() || r.off() > 8 || r.sideways() < 0.6) bad.add(id + ", " + k.name() + ": " + r);
        }
        none(bad);
    }

    /** Same inputs, same bits; a state encoded and decoded in mid slide goes on bit for bit; the spec comes back whole. */
    @Test
    void aDriftRepeatsBitForBitAndSurvivesTheWire() {
        for (DriftSpec.Feel feel : DriftSpec.Feel.values()) for (String id : Cars.IDS) {
            CarSpec spec = car(id, feel), wire = CarSpec.decode(spec.encode());
            assertArrayEquals(spec.encode(), wire.encode(), id);
            GridWorld w = new GridWorld(Surfaces.ROAD).fill(-60, 0, 90, 60, 3, 91, Shapes.FULL, Surfaces.STONE);
            CarSim a = new CarSim(spec, Surfaces.standard()), b = new CarSim(wire, Surfaces.standard());
            CarState s = CarState.spawn(spec, new Vec3(0.5, 0, 0.5), 0, spec.fuelCapacity);
            s.occupied = true;
            CarState q = CarState.decode(s.encode());
            Random r = new Random(5);
            CarInput in = CarInput.NONE;
            for (int t = 0; t < 1200; t++) {
                if (t % 8 == 0) in = CarInput.of(r.nextInt(5) > 0 ? 1 : 0, 0, r.nextInt(3) - 1, r.nextInt(5) == 0);
                a.tick(s, in, w);
                b.tick(q, in, w);
                if (t % 97 == 0) q = CarState.decode(q.encode());
                assertArrayEquals(s.encode(), q.encode(), id + " tick " + t);
                assertTrue(s.sane(spec), id + " tick " + t);
            }
        }
    }

    /** The generic cars' drift runs: a change of the handling changes this on purpose, and the client must ship with it. */
    @Test
    void theHandlingIsPinned() {
        long h = UntouchedCarsTest.abuse(id -> DriftSpec.of(Cars.spec(id), DriftSpec.Feel.FIRST));
        System.out.printf("  drift golden 0x%016xL%n", h);
        assertEquals(GOLDEN, h);
    }

    static final long GOLDEN = 0x03a03cb20cd288ceL;
}
