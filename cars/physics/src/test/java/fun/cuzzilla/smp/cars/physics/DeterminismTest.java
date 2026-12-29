package fun.cuzzilla.smp.cars.physics;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;
import org.junit.jupiter.api.Test;

/**
 * Client and server must compute the same bits (docs/CARS-PLAN.md § Determinism): runs repeat bit for bit, a state
 * sent mid-run continues identically, a tick is six substeps, specs and modifiers travel exactly, the step uses only
 * IEEE-exact operations, and golden hashes catch any change to the physics (update them only on purpose).
 */
class DeterminismTest {
    /** A scenario: a world, a spec, a spawn and one input per tick. */
    record Scenario(String name, CarSpec spec, World world, Vec3 at, int ticks, IntFunction<CarInput> input) {}

    static List<Scenario> scenarios() {
        GridWorld wall = new GridWorld(Surfaces.ROAD).fill(-8, 0, 30, 8, 2, 31, Shapes.FULL, Surfaces.STONE);
        GridWorld ramp = new GridWorld(Surfaces.ROAD);
        for (int k = 0; k < 4; k++) ramp.fill(-4, 0, 30 + 2 * k, 4, k, 31 + 2 * k, k == 3 ? Shapes.BOTTOM_SLAB : Shapes.FULL, Surfaces.ROAD);
        return List.of(
                new Scenario("launch", CarSpec.sedan(), new GridWorld(Surfaces.ROAD), new Vec3(0.5, 0, 0.5), 200,
                        t -> CarInput.of(1, 0, 0, false)),
                new Scenario("slalom", CarSpec.sedan(), new GridWorld(Surfaces.GRASS), new Vec3(0.5, 0, 0.5), 400,
                        t -> CarInput.of(0.7, 0, (t / 30) % 2 == 0 ? 1 : -1, false)),
                new Scenario("drift", Cars.spec("thunderclap"), new GridWorld(Surfaces.ROAD), new Vec3(0.5, 0, 0.5), 300,
                        t -> t < 100 ? CarInput.of(1, 0, 0, false) : CarInput.of(0.8, 0, t < 140 ? 1 : -0.6, t < 110)),
                new Scenario("jump", CarSpec.sedan(), ramp, new Vec3(0.5, 0, 0.5), 260, t -> CarInput.of(1, 0, 0, false)),
                new Scenario("crash", CarSpec.sedan(), wall, new Vec3(0.5, 0, 0.5), 200, t -> CarInput.of(1, 0, 0.1, false)),
                new Scenario("stairs", Cars.spec("crocodile"), CarsTest.stairFlight(), new Vec3(0.5, 0, 0.5), 300,
                        t -> CarInput.of(t % 40 < 30 ? 0.6 : 0, 0, 0, false)),
                new Scenario("truck", Cars.spec("longhauler"), CarsTest.slabHill(), new Vec3(0.5, 0, 0.5), 300,
                        t -> CarInput.of(1, 0, t > 200 ? 0.5 : 0, false)));
    }

    /** FNV-1a 64 over the exact state after every tick. */
    static long run(Scenario sc) {
        CarSim sim = new CarSim(sc.spec(), Surfaces.standard());
        CarState s = CarState.spawn(sc.spec(), sc.at(), 0, sc.spec().fuelCapacity);
        long h = 0xcbf29ce484222325L;
        for (int t = 0; t < sc.ticks(); t++) {
            sim.tick(s, sc.input().apply(t), sc.world());
            for (byte b : s.encode()) h = (h ^ (b & 0xff)) * 0x100000001b3L;
        }
        return h;
    }

    @Test
    void twoRunsAreIdenticalBitForBit() {
        for (Scenario sc : scenarios()) assertEquals(run(sc), run(sc), sc.name());
    }

    /**
     * Golden hashes (OpenJDK 25, x86-64). A change here means the physics changed: on purpose, update the value (the
     * failure prints it); by accident, find out why. The client (TeaVM → WebAssembly) must produce the same values:
     * the client worker runs this table in the browser (docs/CARS-PLAN.md § Client wiring).
     *
     * <p>2026-12-27, all recorded again: the gearbox uses every gear and accelerates calmly (docs/GEARBOX-PLAN.md), and the encoded
     * state has new fields (gear lever, shoved car, a car rocking on a wall), so even a run that moved alike would hash differently.
     */
    static final Map<String, Long> GOLDEN = new HashMap<>();
    static {
        // recorded 2026-12-22 on HotSpot (JDK 25); any change to the step's arithmetic changes them: re-record on purpose
        GOLDEN.put("launch", 0x705c63f635591107L);
        GOLDEN.put("slalom", 0xc61dfebc1d1e28ecL);
        GOLDEN.put("drift", 0xaa22d1c4b689922bL);
        GOLDEN.put("jump", 0x0ace908e5655a7f0L);
        GOLDEN.put("crash", 0xce6b35e948527c91L);
        // stairs re-recorded 2026-12-23 (cars physics P1+P2): the empty crocodile pauses between pulses, and an empty car
        // below 1 m/s is on its parking brake: its locked tyres now give one constant grip (parkGrip) plus the slope hold
        GOLDEN.put("stairs", 0xa16a47995f047713L);
        GOLDEN.put("truck", 0x3153be0d2db87e45L);   // (2026-12-23: the slab hill crosses pitch 0.3-0.45, where the widened ground window now fades out)
    }

    @Test
    void goldenHashesHold() {
        StringBuilder now = new StringBuilder();
        for (Scenario sc : scenarios()) now.append(String.format("        GOLDEN.put(\"%s\", 0x%016xL);%n", sc.name(), run(sc)));
        System.out.print("golden hashes now:\n" + now);
        for (Scenario sc : scenarios()) {
            Long want = GOLDEN.get(sc.name());
            if (want != null) assertEquals((long) want, run(sc), sc.name() + " (physics changed? see the printed table)");
        }
        assertEquals(scenarios().size(), GOLDEN.size(), "every scenario has a golden hash");
    }

    @Test
    void aStateSentMidRunContinuesExactly() {
        for (Scenario sc : scenarios()) {
            CarSim sim = new CarSim(sc.spec(), Surfaces.standard());
            CarState a = CarState.spawn(sc.spec(), sc.at(), 0, sc.spec().fuelCapacity);
            for (int t = 0; t < sc.ticks() / 2; t++) sim.tick(a, sc.input().apply(t), sc.world());
            CarState b = CarState.decode(a.encode());               // what the network delivers
            CarSim other = new CarSim(CarSpec.decode(sc.spec().encode()), Surfaces.standard());   // the other side
            for (int t = sc.ticks() / 2; t < sc.ticks(); t++) {
                sim.tick(a, sc.input().apply(t), sc.world());
                other.tick(b, sc.input().apply(t), sc.world());
            }
            assertTrue(a.sameBits(b), sc.name() + ": decode(encode(s)) then N steps == N steps");
        }
    }

    @Test
    void aTickIsSixSubstepsAndModifiersApplyFromTheirStep() {
        for (Scenario sc : scenarios()) {
            CarSim sim = new CarSim(sc.spec(), Surfaces.standard());
            CarState a = CarState.spawn(sc.spec(), sc.at(), 0, 5), b = a.copy();
            for (int t = 0; t < 50; t++) {
                CarInput in = sc.input().apply(t);
                sim.tick(a, in, sc.world());
                for (int k = 0; k < CarSim.SUBSTEPS; k++) sim.substep(b, in, sc.world());
            }
            assertTrue(a.sameBits(b), sc.name());
            assertEquals(50L * CarSim.SUBSTEPS, a.steps);
        }
        CarState s = CarState.spawn(CarSpec.sedan(), new Vec3(0.5, 0, 0.5), 0, 5);
        CarModifiers m = CarModifiers.of(s);
        m.powerScale = 0.5;
        m.flatMask = 2;
        m.wear[1] = 0.9;
        CarModifiers back = CarModifiers.decode(m.encode());
        assertArrayEquals(m.encode(), back.encode());
        back.applyTo(s);
        assertEquals(0.5, s.powerScale, 0);
        assertEquals(2, s.flatMask);
        assertEquals(0.9, s.wear[1], 0);
    }

    @Test
    void specsTravelAsExactBitsAndLoadFromPlainData() {
        for (String id : Cars.IDS) {
            CarSpec s = Cars.spec(id);
            CarSpec back = CarSpec.decode(s.encode());
            assertArrayEquals(s.encode(), back.encode(), id);
        }
        Map<String, Object> data = new HashMap<>();
        data.put("id", "test");
        data.put("topSpeed", 21.5);
        data.put("mass", 1500);
        data.put("wheels", List.of(
                Map.of("x", 0.8, "y", 0.1, "z", 1.2, "steer", 1, "brakeNm", 2500),
                Map.of("x", -0.8, "y", 0.1, "z", 1.2, "steer", 1, "brakeNm", 2500),
                Map.of("x", 0.8, "y", 0.1, "z", -1.2, "drive", 0.5, "handbrake", true),
                Map.of("x", -0.8, "y", 0.1, "z", -1.2, "drive", 0.5, "handbrake", true)));
        CarSpec loaded = CarSpec.load(data);
        assertEquals(21.5, loaded.topSpeed, 0);
        assertEquals(1500, loaded.mass, 0);
        assertEquals(4, loaded.wheelCount());
        assertTrue(loaded.wheels[2].handbrake && loaded.wheels[0].steer == 1);
        assertArrayEquals(loaded.encode(), CarSpec.decode(loaded.encode()).encode());
    }

    @Test
    void aPackStyleGeometryFileLoads() {
        // a synthetic entry shaped like worker B's private file: 3 axles with dual rear tyres, hub-height origin
        Map<String, Object> car = new HashMap<>();
        car.put("mass", 6000.0);
        car.put("centre_offset", List.of(0.0, 0.9, 1.2));
        car.put("bbox", Map.of("min", List.of(-1.3, -0.5, -2.6), "max", List.of(1.3, 2.3, 4.7)));
        java.util.ArrayList<Object> wheels = new java.util.ArrayList<>();
        int slot = 0;
        for (double[] w : new double[][]{{1.1, 3.9, 0, 1}, {-1.1, 3.9, 0, 1}, {0.9, 0, 1, 0}, {1.25, 0, 1, 0},
                {-0.9, 0, 1, 0}, {-1.25, 0, 1, 0}, {0.9, -1.4, 2, 0}, {1.25, -1.4, 2, 0}, {-0.9, -1.4, 2, 0},
                {-1.25, -1.4, 2, 0}}) {
            Map<String, Object> m = new HashMap<>();
            m.put("slot", (double) slot++);
            m.put("pos", List.of(w[0], 0.0, w[1]));
            m.put("radius", 0.5);
            m.put("width", 0.3);
            m.put("steers", w[3] == 1);
            m.put("side", w[0] > 0 ? "left" : "right");
            m.put("axle", w[2]);
            wheels.add(m);
        }
        car.put("wheels", wheels);
        car.put("collisions", List.of(Map.of("boxes", List.of(Map.of("min", List.of(-1.0, 0.2, -2.5), "max", List.of(1.0, 2.0, 3.0))),
                "interior", false)));
        CarSpec s = CarGeometry.apply(Cars.raw("longhauler"), car);
        assertEquals(6, s.wheelCount(), "duals merged");
        assertEquals(2, s.wheels[2].tyres);
        assertEquals(0.5, s.originHeight, 1e-12, "hub-height origin");
        assertEquals(1.075, Math.abs(s.wheels[2].x), 1e-9, "dual pair at its mean position");
        assertEquals(3, s.axles.length);
        Rig r = new Rig(s, new GridWorld(Surfaces.ROAD), new Vec3(0.5, 0, 0.5), 0);
        r.run(100, CarInput.NONE);
        Vec3 p0 = r.s.position();
        r.run(400, CarInput.NONE);
        assertTrue(r.s.position().sub(p0).length() < 0.001, "rests");
        r.run(200, Rig.throttle(1));
        assertTrue(r.s.speed() > 5 && r.minUp > 0.95, "drives");
    }

    @Test
    void theSnapshotForWatchersIsCompactAndClose() {
        Scenario sc = scenarios().get(1);
        CarSim sim = new CarSim(sc.spec(), Surfaces.standard());
        CarState s = CarState.spawn(sc.spec(), sc.at(), 0, 5);
        for (int t = 0; t < 120; t++) sim.tick(s, sc.input().apply(t), sc.world());
        byte[] snap = s.snapshot();
        assertTrue(snap.length <= 64, "snapshot " + snap.length + " bytes");
        CarState w = CarState.fromSnapshot(snap);
        assertTrue(w.position().sub(s.position()).length() < 0.01);
        assertTrue(w.velocity().sub(s.velocity()).length() < 0.05);
    }

    @Test
    void theStepUsesOnlyExactOperationsAndNoThreadsOrReflection() throws Exception {
        Path dir = Path.of("src/main/java/fun/cuzzilla/smp/cars/physics");
        if (!Files.isDirectory(dir)) dir = Path.of("../../cars/physics/src/main/java/fun/cuzzilla/smp/cars/physics");
        assertTrue(Files.isDirectory(dir), "sources at " + dir.toAbsolutePath());
        try (var files = Files.list(dir)) {
            for (Path f : (Iterable<Path>) files::iterator) {
                String src = Files.readString(f), name = f.getFileName().toString();
                for (String bad : new String[]{"Math.sin(", "Math.cos(", "Math.tan(", "Math.exp(", "Math.pow(", "Math.atan",
                        "Math.log", "Math.cbrt(", "Math.hypot(", "Thread", "java.util.concurrent", "java.lang.reflect",
                        "synchronized", "Random"}) {
                    // StrictMath (exact everywhere) only in setup code: spawning a yaw, reading the pack's steering angle
                    String scan = src.replace("StrictMath.", "SETUP.");
                    assertFalse(scan.contains(bad), name + " uses " + bad);
                }
                if (src.contains("StrictMath."))
                    assertTrue(name.equals("Quat.java") || name.equals("CarGeometry.java"), name + ": StrictMath outside setup code");
            }
        }
    }

    @Test
    void specOverridesRejectTyposAndWrongTypes() {
        CarSpec sedan = CarSpec.sedan();
        assertEquals(0.3, sedan.with(java.util.Map.of("edgeGrip", 0.3)).edgeGrip);
        assertThrows(IllegalArgumentException.class, () -> sedan.with(java.util.Map.of("edgeGrp", 0.3)));
        assertThrows(IllegalArgumentException.class, () -> sedan.with(java.util.Map.of("mass", "heavy")));
        assertEquals(2000, sedan.with(java.util.Map.of("mass", 2000)).mass);
    }
}
