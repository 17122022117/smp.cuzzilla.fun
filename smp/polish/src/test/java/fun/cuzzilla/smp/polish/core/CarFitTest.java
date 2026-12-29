package fun.cuzzilla.smp.polish.core;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.Gson;
import fun.cuzzilla.smp.cars.physics.*;
import java.io.File;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import org.junit.jupiter.api.Test;

/** The tuned cars on a real shape: the invented geometry always, the private one too where it exists. */
class CarFitTest {
    @SuppressWarnings("unchecked")
    static Map<String, CarFit.Fitted> load(Reader r) {
        Map<String, String> errors = new TreeMap<>();
        Map<String, CarFit.Fitted> m = CarFit.all(new Gson().fromJson(r, Map.class), (id, g) -> CarGeometry.forCar(id, g), errors);
        assertEquals(Map.of(), errors);
        return m;
    }

    static Map<String, CarFit.Fitted> synthetic() {
        return load(new InputStreamReader(CarFitTest.class.getResourceAsStream("/cars-geometry-test.json"), StandardCharsets.UTF_8));
    }

    static List<Map<String, CarFit.Fitted>> all() throws Exception {
        List<Map<String, CarFit.Fitted>> l = new ArrayList<>(List.of(synthetic()));
        File f = new File("../private/cars-geometry.json");
        if (f.isFile()) try (Reader r = Files.newBufferedReader(f.toPath())) { l.add(load(r)); }
        return l;
    }

    private static CarState at(CarFit.Fitted f, double x, double y, double z) {
        return CarState.spawn(f.spec(), new Vec3(x, y, z), 0, f.spec().fuelCapacity);   // (spawn takes the ground under it)
    }

    @Test
    void everyCarStandsOnItsWheelsAtItsOwnHeight() throws Exception {
        for (var cars : all()) {
            assertEquals(new TreeSet<>(List.of(Cars.IDS)), new TreeSet<>(cars.keySet()));
            for (var e : cars.entrySet()) {
                CarFit.Fitted f = e.getValue();
                CarSim sim = new CarSim(f.spec(), Surfaces.standard());
                World w = new GridWorld(Surfaces.ROAD);
                CarState s = at(f, 0.5, 0, 0.5);
                s.running = false;
                double y0 = s.py, top = 0;
                for (int t = 0; t < 100; t++) {
                    sim.tick(s, CarInput.NONE, w);
                    top = Math.max(top, Math.abs(s.py - y0));
                }
                assertTrue(top < 0.12, e.getKey() + " is placed at its rest height, moved " + top);
                assertTrue(s.asleep, e.getKey() + " comes to rest, still at " + s.speed() + " m/s, " + s.angularVelocity().length() + " rad/s, timer " + s.sleepTimer + ", pitch " + s.wx);
                assertTrue(sim.maxPenetration(s, w) < 0.01, e.getKey());
                assertTrue(f.seats().length >= 1 && f.paints().size() >= 1 && f.display() != null, e.getKey());
                assertEquals(1, Arrays.stream(f.spec().wheels).mapToDouble(x -> x.drive).sum(), 1e-9);
                assertArrayEquals(f.spec().encode(), CarSpec.decode(f.spec().encode()).encode(), "exact bits");
            }
        }
    }

    /**
     * The quad on its real shape falls asleep within 10 s on flat ground and on a slab slope (supervisor 2026-12-21: keep
     * this now that the core holds the quad still by itself: the CarFit roll-inertia stopgap is gone).
     */
    @Test
    void theQuadFallsAsleepOnFlatGroundAndOnASlabSlope() throws Exception {
        GridWorld slope = new GridWorld(Surfaces.ROAD);
        for (int k = 1; k <= 12; k++) {
            if (k >= 2) slope.fill(-6, 0, k, 6, k / 2 - 1, k, Shapes.FULL, Surfaces.ROAD);
            if (k % 2 == 1) slope.fill(-6, k / 2, k, 6, k / 2, k, Shapes.BOTTOM_SLAB, Surfaces.ROAD);
        }
        for (var cars : all()) {
            CarFit.Fitted f = cars.get("quad");
            for (Object[] c : new Object[][] {{new GridWorld(Surfaces.ROAD), new Vec3(0.5, 0, 0.5)}, {slope, new Vec3(0.5, 3.6, 6.5)}}) {
                World w = (World) c[0];
                Vec3 at = (Vec3) c[1];
                CarSim sim = new CarSim(f.spec(), Surfaces.standard());
                CarState s = at(f, at.x, at.y, at.z);
                s.running = false;
                int t = 0;
                while (!s.asleep && t < 20 * 10) {
                    sim.tick(s, CarInput.NONE, w);
                    t++;
                }
                assertTrue(s.asleep, "quad at " + at + " asleep within 10 s; still " + s.speed() + " m/s, " + s.angularVelocity().length() + " rad/s");
            }
        }
    }

    /** The survival table still holds on the real shape: top speeds and the time to 90 % of them (15 %, as CarsTest; the last tenth comes slowly, docs/GEARBOX-PLAN.md) with the engine as calibrated, and the top speeds with the pull players get (its times: PullTest, CalmFeelTest). */
    @Test
    void everyCarKeepsItsTunedDriving() throws Exception {
        List<String> off = new ArrayList<>();
        for (var cars : all()) {
            for (var e : cars.entrySet()) {
                CarFit.Fitted f = e.getValue();
                CarSim sim = new CarSim(f.spec(), Surfaces.standard());
                World road = new GridWorld(Surfaces.ROAD), grass = new GridWorld(Surfaces.GRASS);
                CarSpec full = Pull.FULL.on(CarSpec.decode(f.spec().encode()), false);
                CarSim strong = new CarSim(full, Surfaces.standard());
                CarState q = CarState.spawn(full, new Vec3(0.5, 0, 0.5), 0, full.fuelCapacity);
                double secs = -1, fast = 0;
                for (int t = 0; t < 700 && secs < 0; t++) {
                    strong.tick(q, CarInput.of(1, 0, 0, false), road);
                    if (q.speed() >= 0.9 * full.topSpeed) secs = (t + 1) / 20.0;
                }
                CarState s = at(f, 0.5, 0, 0.5);
                for (int t = 0; t < 1000; t++) {
                    sim.tick(s, CarInput.of(1, 0, 0, false), road);
                    fast = Math.max(fast, s.speed());
                }
                double want = Cars.zeroTo90(e.getKey());
                if (secs < 0 || Math.abs(secs - want) > want * 0.15) off.add(e.getKey() + " to 90 % " + secs + " (target " + want + ")");
                if (s.speed() < f.spec().topSpeed - 1.5 || fast > f.spec().topSpeed + 0.3) off.add(e.getKey() + " road " + s.speed());
                CarState g = at(f, 0.5, 0, 0.5);
                for (int t = 0; t < 1000; t++) sim.tick(g, CarInput.of(1, 0, 0, false), grass);
                if (Math.abs(g.speed() - f.spec().offRoadTopSpeed + 0.5) > 1) off.add(e.getKey() + " grass " + g.speed());
            }
        }
        assertEquals(List.of(), off);
    }

    @Test
    void theShapeIsTheModels() {
        var cars = synthetic();
        CarFit.Fitted f = cars.get("cagouille");
        CarSpec s = f.spec();
        assertEquals(-0.45, f.ground(), 1e-9);
        assertEquals(0.45, s.originHeight, 1e-9, "the pack origin over the ground");
        double x = 0, hi = -9;
        for (int b = 0; b < s.body.length; b += 6) {
            x = Math.max(x, s.body[b + 3] + s.comX);
            hi = Math.max(hi, s.body[b + 4] + s.comY - f.ground());
        }
        assertEquals(0.95, x, 1e-9, "the model's half width (CarGeometry keeps 95 % of it)");
        assertEquals(1.8, hi, 1e-9, "the model's roof");
        assertEquals(3.0, s.wheels[0].z - s.wheels[2].z, 1e-9, "wheelbase");
        assertTrue(s.wheels[0].x > 0 && s.wheels[1].x < 0 && s.wheels[0].steer == 1 && s.wheels[2].steer == 0);
        assertEquals(4, f.seats().length, "the classic sedan: 4 upright seats");
        CarSpec t = cars.get("longhauler").spec();
        assertEquals(6, t.wheels.length);
        assertEquals(1, t.wheels[0].tyres);
        assertEquals(2, t.wheels[5].tyres);
        assertEquals(1.15, Math.abs(t.wheels[2].x + t.comX), 1e-9, "a dual pair sits between its tyres");
    }

    @Test
    void theSaloonsTrunkPlaceIsNeverASeat() {
        var cars = synthetic();
        for (String id : List.of("cagouille", "diplomat")) {
            CarFit.Fitted f = cars.get(id);
            assertEquals(4, f.seats().length, id + ": seat counts never include the trunk place");
            assertNotNull(f.trunk(), id);
            assertEquals(5, f.places().length, id + ": the trunk place comes after the seats");
            assertSame(f.trunk(), f.places()[4]);
            assertTrue(f.trunk()[2] < f.seats()[3][2], id + ": behind the back seats");
        }
        for (String id : List.of("quad", "vandal", "longhauler")) {
            assertNull(cars.get(id).trunk(), id);
            assertSame(cars.get(id).seats(), cars.get(id).places());
        }
    }

    @Test
    void aBadEntryIsNamedAndTheOthersStay() {
        Map<String, Object> file = new HashMap<>();
        Map<String, Object> cars = new LinkedHashMap<>();
        @SuppressWarnings("unchecked") Map<String, Object> good = (Map<String, Object>) ((Map<String, Object>) new Gson().fromJson(
                new InputStreamReader(CarFitTest.class.getResourceAsStream("/cars-geometry-test.json"), StandardCharsets.UTF_8), Map.class).get("cars"));
        cars.put("cagouille", good.get("cagouille"));
        cars.put("quad", Map.of("wheels", List.of()));
        cars.put("nonsense", good.get("quad"));
        @SuppressWarnings("unchecked") Map<String, Object> noBox = new HashMap<>((Map<String, Object>) good.get("longhauler"));
        noBox.remove("bbox");
        cars.put("vandal", noBox);
        file.put("format", 1.0);
        file.put("cars", cars);
        Map<String, String> errors = new TreeMap<>();
        assertEquals(Set.of("cagouille"), CarFit.all(file, (id, g) -> CarGeometry.forCar(id, g), errors).keySet());
        assertEquals(Set.of("quad", "nonsense", "vandal"), errors.keySet());
        errors.clear();
        assertTrue(CarFit.all(Map.of("format", 2), (id, g) -> CarGeometry.forCar(id, g), errors).isEmpty());
        assertEquals(Set.of("file"), errors.keySet());
    }

    @Test
    void aSpecTakesOverridesByFieldName() {
        CarSpec s = Cars.spec("quad").with(Map.of("topSpeed", 12, "tcsSlip", 0.5));
        assertEquals(12, s.topSpeed);
        assertEquals(0.5, s.tcsSlip);
        assertEquals(Cars.spec("quad").mass, s.mass);
        assertEquals(18, Cars.spec("quad").topSpeed);
    }

    /**
     * S_STATUS sends a paint as an index the client reads into car.json {@code variants} in pack order: the server's
     * paints (CarFit, from the private geometry file) must be the same list in the same order, for every car. Only
     * where the private pack and geometry were built (never in CI: both stay out of git).
     */
    @Test
    @SuppressWarnings("unchecked")
    void everyPaintIndexMeansTheSamePaintAsThePacksVariants() throws Exception {
        File zip = new File("../../client/cars/smp-cars.zip"), geo = new File("../private/cars-geometry.json");
        org.junit.jupiter.api.Assumptions.assumeTrue(zip.isFile() && geo.isFile(), "no private pack here");
        Map<String, CarFit.Fitted> cars;
        try (Reader r = Files.newBufferedReader(geo.toPath())) { cars = load(r); }
        int checked = 0;
        try (var z = new java.util.zip.ZipFile(zip)) {
            Map<String, Object> index = new Gson().fromJson(new InputStreamReader(z.getInputStream(z.getEntry("assets/smpcars/index.json")), StandardCharsets.UTF_8), Map.class);
            for (Object o : (List<Object>) index.get("cars")) {
                Map<String, Object> c = (Map<String, Object>) o;
                String id = (String) c.get("id");
                Map<String, Object> car = new Gson().fromJson(new InputStreamReader(z.getInputStream(z.getEntry("assets/smpcars/" + c.get("car"))), StandardCharsets.UTF_8), Map.class);
                List<String> pack = new ArrayList<>();
                for (Object v : (List<Object>) car.get("variants")) pack.add(String.valueOf(((Map<String, Object>) v).get("paint")));
                assertTrue(cars.containsKey(id), id + " is in the pack but not in the server's geometry");
                List<String> server = cars.get(id).paints().stream().map(CarFit.Paint::name).toList();
                assertEquals(pack, server, id + ": paint index i is variants[i] on both sides");
                checked++;
            }
        }
        assertEquals(cars.size(), checked, "every server car is in the pack");
    }
}
