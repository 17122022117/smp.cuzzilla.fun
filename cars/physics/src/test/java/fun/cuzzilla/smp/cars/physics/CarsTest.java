package fun.cuzzilla.smp.cars.physics;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The 11 launch cars against C0's table (docs/CARS-PLAN.md § The launch cars): top speeds, 0→top, tanks, hill roads
 * for every car, 45° stairs only for the off-roaders (supervisor ruling 2026-12-21: stairs are real geometry, no assist).
 */
class CarsTest {
    static final int R = Surfaces.ROAD;
    static final String[] OFF_ROADERS = {"crocodile", "prospector", "quad"};

    /** The spec under test (the generic placeholder here; the real pack geometry in {@link RealCarsTest}). */
    CarSpec spec(String id) { return Cars.spec(id); }

    static Rig at(CarSpec spec, World w) { return new Rig(spec, w, new Vec3(0.5, 0, 0.5), 0); }

    @Test
    void everyCarHitsItsTopSpeedsAndLaunchTime() {
        for (String id : Cars.IDS) {
            CarSpec spec = spec(id);
            Rig road = at(spec, new GridWorld(R));
            int ticks = road.until(600, k -> Rig.throttle(1), s -> s.speed() >= spec.topSpeed - 1.0);
            road.run(300, Rig.throttle(1));
            double secs = ticks / 20.0, target = Cars.zeroToTop(id);
            assertTrue(ticks > 0 && Math.abs(secs - target) <= target * 0.15, id + " 0→top " + secs + " (target " + target + ")");
            assertTrue(road.s.speed() > spec.topSpeed - 1.5 && road.maxSpeed <= spec.topSpeed + 0.3, id + " road " + road.s.speed());
            Rig grass = at(spec, new GridWorld(Surfaces.GRASS));
            grass.run(600, Rig.throttle(1));
            assertEquals(spec.offRoadTopSpeed - 0.5, grass.s.speed(), 1.0, id + " grass");
            Rig sand = at(spec, new GridWorld(Surfaces.SAND));
            sand.run(800, Rig.throttle(1));
            assertTrue(sand.s.speed() <= spec.offRoadTopSpeed * 0.85 + 0.3, id + " sand " + sand.s.speed());
            assertEquals(spec.fuelCapacity, new double[]{16, 24, 32}[tierOf(id) - 1], 0, id + " tank");
        }
    }

    static int tierOf(String id) {
        switch (id) {
            case "quad": case "cagouille": case "crocodile": return 1;
            case "thunderclap": case "vandal": case "longhauler": return 3;
            default: return 2;
        }
    }

    /** A slab hill road: 1:2 up (slab, block, block + slab, …) to 4 high, a 20-block top, 1:2 down. */
    static GridWorld slabHill() {
        GridWorld w = new GridWorld(R);
        int top = 8;                                   // half-steps
        for (int k = 1; k <= top; k++) {
            int up = 9 + k, down = 9 + top + 21 + (top - k);
            for (int z : new int[]{up, down}) {
                if (k >= 2) w.fill(-30, 0, z, 30, k / 2 - 1, z, Shapes.FULL, R);
                if (k % 2 == 1) w.fill(-30, k / 2, z, 30, k / 2, z, Shapes.BOTTOM_SLAB, R);
            }
        }
        w.fill(-30, 0, 9 + top + 1, 30, top / 2 - 1, 9 + top + 20, Shapes.FULL, R);
        return w;
    }

    @Test
    void everyCarDrivesASlabHillRoadUpAndDownAtEverySpeed() {
        List<String> catches = new ArrayList<>();
        for (String id : Cars.IDS) {
            CarSpec spec = spec(id);
            for (double v : new double[]{5, 15, spec.topSpeed}) {
                Rig r = at(spec, slabHill());
                double maxPen = 0;
                for (int t = 0; t < 1200 && r.s.pz < 70; t++) {
                    r.run(1, TerrainTest.drive(r, v));
                    maxPen = Math.max(maxPen, r.penetration());
                }
                String what = id + " at " + v;
                assertTrue(r.s.pz >= 70, what + ": over the hill (stuck at z " + r.s.pz + " y " + r.groundY() + ")");
                assertTrue(r.minUp > 0.6, what + ": no flip (min up " + r.minUp + ")");
                assertTrue(maxPen < 0.1, what + ": never inside the road (" + maxPen + ")");
                assertFalse(r.nan, what);
                if (r.maxImpact > 2) catches.add(what + String.format(" (%.1f b/s)", r.maxImpact));
            }
        }
        System.out.println("slab hill: nose/belly touches above 2 b/s: " + (catches.isEmpty() ? "none" : catches));
        // sane speeds don't catch: below 15 b/s nothing touches hard
        for (String c : catches) assertFalse(c.contains(" at 5.0") , c);
    }

    /** A 45° flight of 10 stairs (stair blocks on full blocks), a 20-block landing, 10 stairs down. */
    static GridWorld stairFlight() {
        GridWorld w = new GridWorld(R);
        for (int k = 0; k < 10; k++) {
            w.fill(-30, k, 10 + k, 30, k, 10 + k, Shapes.stairs(Shapes.SOUTH), Surfaces.STONE);
            if (k > 0) w.fill(-30, 0, 10 + k, 30, k - 1, 10 + k, Shapes.FULL, Surfaces.STONE);
            int d = 40 + (9 - k);
            w.fill(-30, k, d, 30, k, d, Shapes.stairs(Shapes.NORTH), Surfaces.STONE);
            if (k > 0) w.fill(-30, 0, d, 30, k - 1, d, Shapes.FULL, Surfaces.STONE);
        }
        w.fill(-30, 0, 20, 30, 9, 39, Shapes.FULL, Surfaces.STONE);
        return w;
    }

    @Test
    void theOffRoadersClimbA45DegreeStairFlight() {
        // owner 2026-12-21, "keep it real": the three 4×4s (crawler gear, clearance, short overhangs) climb a flight
        // slowly; no other car does (roadCarsOnStairs…)
        for (String id : OFF_ROADERS) {
            Rig r = at(spec(id), stairFlight());
            int t = r.until(900, k -> TerrainTest.drive(r, 3), s -> s.pz > 24 && r.groundY() > 9.5);
            assertTrue(t > 0, id + ": up and over the crest (stuck at z " + r.s.pz + " y " + r.groundY() + ")");
            assertTrue(r.minUp > 0.5 && r.penetration() < 0.05 && !r.nan, id + ": safely (min up " + r.minUp + ")");
            System.out.printf("%s: 10 stairs at 45° in %.1f s%n", id, t / 20.0);
        }
    }

    @Test
    void offRoadersCoastDownA45DegreeFlightWithoutGainingEnergy() {
        for (String id : OFF_ROADERS) {
            Rig r = new Rig(spec(id), stairFlight(), new Vec3(0.5, 10, 33), 0);
            r.run(40, CarInput.of(0, 0, 0, true));                       // settle on the landing
            r.reset();
            r.until(400, k -> TerrainTest.drive(r, 2), s -> s.pz > 38);
            double e0 = TerrainTest.energy(r), max = e0;
            for (int k = 0; k < 600 && r.s.pz < 56; k++) {
                r.run(1, CarInput.of(0, r.fwdSpeed() > 4 ? 0.6 : 0, 0, false));
                max = Math.max(max, TerrainTest.energy(r));
            }
            assertTrue(max <= e0 * 1.02, id + ": never gains energy " + e0 + " → " + max);
            assertTrue(r.s.pz >= 52 && r.groundY() < 0.5, id + ": down (z " + r.s.pz + " y " + r.groundY() + ")");
            assertTrue(r.minUp > 0.5 && !r.nan, id + ": upright (" + r.minUp + ")");
        }
    }

    @Test
    void roadCarsOnStairsStallOrGroundOutSafelyAndBackOff() {
        for (String id : Cars.IDS) {
            if (id.equals("quad") || id.equals("crocodile") || id.equals("prospector")) continue;
            Rig r = at(spec(id), stairFlight());
            boolean blocked = false;
            // rolls up to the flight at 4 b/s, then floors it (OPEN: flooring it from afar, ~7 b/s at the first stair,
            // throws the nose up the slope hard enough to flip the tall van over backwards)
            r.until(300, k -> TerrainTest.drive(r, 4), st -> st.pz > 6);
            for (int t = 0; t < 400; t++) {
                r.run(1, Rig.throttle(1));
                blocked |= r.s.climbBlocked;
            }
            // hitting a 45° flight at full throttle kicks the nose up hard (the front wheels are thrown up the slope):
            // it may rear up, never past vertical, and settles back on its wheels
            assertTrue(r.minUp > 0.2, id + ": never rears past vertical (min up " + r.minUp + ")");
            System.out.printf("%s into 45° stairs at full throttle: max pitch %.0f°, stopped at y %.1f%n", id,
                    Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, r.minUp)))), r.groundY());
            assertTrue(r.penetration() < 0.05, id + ": never inside the stairs");
            assertFalse(r.nan, id);
            assertTrue(r.groundY() < 8, id + ": a road car doesn't climb a 45° flight (owner: keep it real), y " + r.groundY());
            assertTrue(blocked, id + ": stuck on the stairs reports climbBlocked (the slab-road hint)");
            // backs off: reverse gets it off the stairs
            r.until(300, k -> Rig.brake(1), s -> s.gear < 0);
            r.until(1200, k -> CarInput.of(0, 0.7, 0, false), s -> s.pz < 8);
            assertTrue(r.s.pz < 8 || r.s.py > 9, id + ": reverses off the stairs (z " + r.s.pz + " y " + r.groundY() + ")");
            assertTrue(r.minUp > 0.2);
        }
    }

    @Test
    void everyCarStaysUprightUnderAbuseOnFlatGround() {
        for (String id : Cars.IDS) {
            CarSpec spec = spec(id);
            for (int surface : new int[]{R, Surfaces.GRASS, Surfaces.ICE}) {
                for (int m = 0; m < 3; m++) {
                    Rig r = at(spec, new GridWorld(surface));
                    r.until(800, k -> Rig.throttle(1), s -> s.speed() >= spec.offRoadTopSpeed * 0.9);
                    r.reset();
                    final int mm = m;
                    r.run(80, k -> switch (mm) {
                        case 0 -> CarInput.of(0.6, 0, 1, false);
                        case 1 -> k < 20 ? CarInput.of(0.6, 0, 1, false) : CarInput.of(0, 1, 1, false);
                        default -> CarInput.of(0.5, 0, k < 30 ? 1 : -1, k < 15);
                    });
                    assertTrue(r.minUp > 0.7, id + " surface " + surface + " manoeuvre " + m + ": min up " + r.minUp);
                    assertFalse(r.nan);
                }
            }
        }
    }
}
