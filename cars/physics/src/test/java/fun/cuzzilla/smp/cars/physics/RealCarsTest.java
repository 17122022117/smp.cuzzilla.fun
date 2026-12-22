package fun.cuzzilla.smp.cars.physics;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Assumptions;

/**
 * Every per-car pin and safety sweep of {@link CarsTest}, on the cars players drive: the tuned specs with the pack's
 * real geometry laid over them and calibrated ({@link CarGeometry#forCar}). Needs the private geometry file
 * (smp/private/cars-geometry.json, written by tools/cars_pack.py; never committed): skipped without it (CI).
 */
class RealCarsTest extends CarsTest {
    static Map<String, ?> pack;
    static final Map<String, CarSpec> SPECS = new HashMap<>();

    @BeforeAll
    @SuppressWarnings("unchecked")
    static void load() throws Exception {
        Path f = find();
        Assumptions.assumeTrue(f != null, "no smp/private/cars-geometry.json (private): real-geometry tests skipped");
        Map<String, ?> root = (Map<String, ?>) Json.parse(Files.readString(f));
        pack = (Map<String, ?>) root.get("cars");
    }

    static Path find() {
        String prop = System.getProperty("cars.geometry");
        if (prop != null) return Files.isRegularFile(Path.of(prop)) ? Path.of(prop) : null;
        for (Path d = Path.of("").toAbsolutePath(); d != null; d = d.getParent()) {
            Path p = d.resolve("smp/private/cars-geometry.json");
            if (Files.isRegularFile(p)) return p;
        }
        return null;
    }

    @Override
    @SuppressWarnings("unchecked")
    CarSpec spec(String id) {
        CarSpec s = SPECS.computeIfAbsent(id, k -> CarGeometry.forCar(k, (Map<String, ?>) pack.get(k)));
        return CarSpec.decode(s.encode());
    }

    @Test
    @SuppressWarnings("unchecked")
    void restsInThePacksPoseOnItsWheels() {
        for (String id : Cars.IDS) {
            CarSpec spec = spec(id);
            Rig r = at(spec, new GridWorld(R));
            // at spawn every hub is where the pack puts it: radius above the ground
            for (int i = 0; i < spec.wheelCount(); i++) {
                CarSpec.Wheel w = spec.wheels[i];
                double hubY = r.s.py + w.y - (w.restLength - r.s.compression[i]);
                assertEquals(w.radius, hubY, 0.001, id + " wheel " + i + " hub height at spawn");
            }
            r.run(100, CarInput.NONE);
            Vec3 p0 = r.s.position();
            r.run(1200, CarInput.NONE);
            assertTrue(r.s.position().sub(p0).length() < 0.001, id + ": rests (crept " + r.s.position().sub(p0).length() + ")");
            for (int i = 0; i < spec.wheelCount(); i++) assertTrue(r.s.grounded[i], id + " wheel " + i + " on the ground");
            assertTrue(r.penetration() == 0, id + ": body above the ground");
            int n = ((java.util.List<?>) ((Map<String, ?>) pack.get(id)).get("wheels")).size();
            assertTrue(spec.wheelCount() <= n, id + ": " + n + " pack wheels → " + spec.wheelCount() + " physics wheels");
        }
        assertEquals(6, spec("longhauler").wheelCount(), "dual rears merged: 3 axles × 2");
    }

    @Test
    void calibrationIsDeterministicAndTravelsAsExactBits() {
        @SuppressWarnings("unchecked")
        CarSpec a = CarGeometry.forCar("vandal", (Map<String, ?>) pack.get("vandal"));
        @SuppressWarnings("unchecked")
        CarSpec b = CarGeometry.forCar("vandal", (Map<String, ?>) pack.get("vandal"));
        assertArrayEquals(a.encode(), b.encode());
        assertEquals(a.torqueScale, CarSpec.decode(a.encode()).torqueScale, 0);
        for (String id : Cars.IDS) System.out.printf("%s: torque scale %.3f, %d wheels, mass %.0f%n", id,
                spec(id).torqueScale, spec(id).wheelCount(), spec(id).mass);
    }

    @Test
    void theRollCapNeverRollsAPackCarOnFlatGroundAndNeverHunts() {
        HandlingTest.rollPin(this::spec, "pack geometry");
    }

    @Test
    void parkingAPackCarInReverseKeepsTheWholeLock() {
        HandlingTest.reversePin(this::spec, "pack geometry");
    }

    @Test
    void theRearHandbrakePackCarsTurnAndRecover() {
        HandlingTest.handbrakePin(this::spec, "pack geometry");
    }
}
