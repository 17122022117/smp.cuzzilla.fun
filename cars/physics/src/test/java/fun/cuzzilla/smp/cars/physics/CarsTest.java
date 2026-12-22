package fun.cuzzilla.smp.cars.physics;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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

    /** Every seat full: the passengers' mass added to the car (its gearing stays as tuned for that load). */
    CarSpec loaded(String id) {
        CarSpec s = spec(id);
        return s.with(Map.of("mass", s.mass + s.seats * s.seatMass, "seats", 0));
    }

    /** Brings the car to a standstill where it is (the brake held below 0.3 m/s), then a second hands off: hill hold. */
    static void stopHere(Rig r) {
        // only while it still rolls forward: the brake held at a standstill engages reverse
        for (int t = 0; t < 200 && r.fwdSpeed() > 0.3; t++) r.run(1, new CarInput(0, 255, 0, false));
        r.run(120, CarInput.NONE);
    }

    /** Full throttle from rest: the furthest it rolls back and the seconds to climb `gain` blocks along z (NaN: never). */
    static double[] pullAway(Rig r, double gain, int ticks) {
        double z0 = r.s.pz, back = 0;
        for (int t = 0; t < ticks; t++) {
            r.run(1, CarInput.of(1, 0, 0, false));
            back = Math.max(back, z0 - r.s.pz);
            if (r.s.pz >= z0 + gain) return new double[]{back, (t + 1) / 20.0};
        }
        return new double[]{back, Double.NaN};
    }

    @Test
    void everyCarPullsAwayUpASlabRoadAndAGrassHillFullyLoaded() {
        List<String> bad = new ArrayList<>();
        GridWorld grass = new GridWorld(Surfaces.GRASS);
        for (int k = 0; k < 8; k++) grass.fill(-8, 0, 10 + 3 * k, 8, k, 60 - 3 * k, Shapes.FULL, Surfaces.GRASS);
        for (String id : Cars.IDS) {
            CarSpec spec = loaded(id);
            // 1:2 slab road: stopped half way up (z 14, between steps), then flat out
            Rig hill = at(spec, slabHill());
            hill.s.occupied = true;
            hill.until(400, t -> TerrainTest.drive(hill, 5), s -> s.pz > 14);
            stopHere(hill);
            double[] slab = pullAway(hill, 3, 400);
            // a 1-block step every 3 on grass, for the cars that drive it (all the way up at a crawl, 1 b/s: each step
            // from almost nothing; road cars make it only with run-up, if at all): stopped on the 4th step
            Rig up = at(spec, grass);
            up.s.occupied = true;
            up.until(2400, t -> TerrainTest.hold(up, 1), s -> up.groundY() > 7.5);
            boolean drives = up.groundY() > 7.5;
            Rig g = at(spec, grass);
            g.s.occupied = true;
            g.until(800, t -> TerrainTest.hold(g, 3), s -> s.pz > 21.5);
            drives &= g.s.pz > 21.5;
            double[] hillStart = {0, Double.NaN};
            if (drives) {
                stopHere(g);
                hillStart = pullAway(g, 3, 400);
            }
            System.out.printf("  %-16s %4.0f kg loaded: 1:2 slab road from rest +3 blocks in %4.1f s (back %.3f); grass hill %s%n",
                    id, spec.mass, slab[1], slab[0],
                    drives ? String.format("+3 in %4.1f s (back %.3f)", hillStart[1], hillStart[0]) : "doesn't crawl up it");
            if (Double.isNaN(slab[1]) || slab[0] > 0.05) bad.add(id + String.format(" on the slab road: %.1f s, back %.3f", slab[1], slab[0]));
            if (drives && (Double.isNaN(hillStart[1]) || hillStart[0] > 0.05))
                bad.add(id + String.format(" on the grass hill: %.1f s, back %.3f", hillStart[1], hillStart[0]));
            assertTrue(hill.minUp > 0.6 && g.minUp > 0.6, id + ": upright");
        }
        assertTrue(bad.isEmpty(), "a loaded car pulls away uphill from rest: " + bad);
    }

    @Test
    void drivenAt5EveryClimbingCarCrawlsOntoAOneBlockWall() {
        // coasting, a 4x4 stops at the wall's edge (its crawler first gear drags the engine 3x harder at the wheels:
        // CARS-PLAN § Physics); driven at 5 b/s every car of climb class 1+ gets on top, class 0 never
        StringBuilder out = new StringBuilder();
        List<String> bad = new ArrayList<>();
        for (String id : Cars.IDS) {
            CarSpec spec = spec(id);
            GridWorld w = new GridWorld(R).fill(-30, 0, 80, 30, 0, 120, Shapes.FULL, R);
            Rig r = at(spec, w);
            r.s.occupied = true;
            r.until(1500, t -> along(r, 5, 0), st -> st.pz > 74);
            int onAt = -1;
            for (int t = 0; t < 400 && onAt < 0; t++) {
                r.run(1, along(r, 5, 0));
                if (r.groundY() > 0.9 && r.s.pz > 80.5 && r.minUp > 0.5) onAt = t;
            }
            int cls = Cars.climbClass(id);
            out.append(String.format("  %-16s class %d: %s%n", id, cls, onAt < 0 ? "stays in front" : String.format("on top in %.1f s", onAt / 20.0)));
            if (cls >= 1 && onAt < 0) bad.add(id + " doesn't crawl onto it");
            if (cls == 0 && onAt >= 0) bad.add(id + " (class 0) got on top");
            if (r.nan || r.minUp < 0.5) bad.add(id + ": flipped or NaN");
        }
        // at a 1 b/s crawl (no momentum) only a 4x4 (class 3) climbs it: they do it most easily
        for (String id : Cars.IDS) {
            if (Cars.climbClass(id) < 3) continue;
            GridWorld w = new GridWorld(R).fill(-30, 0, 80, 30, 0, 120, Shapes.FULL, R);
            Rig r = at(spec(id), w);
            r.s.occupied = true;
            r.until(1500, t -> along(r, 1, 0), st -> st.pz > 76);
            int onAt = -1;
            for (int t = 0; t < 600 && onAt < 0; t++) {
                r.run(1, along(r, 1, 0));
                if (r.groundY() > 0.9 && r.s.pz > 80.5 && r.minUp > 0.5) onAt = t;
            }
            out.append(String.format("  %-16s at a 1 b/s crawl: %s%n", id, onAt < 0 ? "stays in front" : String.format("on top in %.1f s", onAt / 20.0)));
            if (onAt < 0) bad.add(id + " (4x4) doesn't crawl onto it at 1 b/s");
        }
        System.out.print("one-block wall, driven at 5 b/s:\n" + out);
        assertTrue(bad.isEmpty(), "driven onto a one-block wall: " + bad);
    }

    @Test
    void aFullBlockWallStopsTheCar() {
        // one full block across the road, nothing in front of it (no slab): a wall. Driven into at 5 / 15 / top and
        // coasting from 4 blocks before it. Fast (15+), every car crashes (delta-v) and stays in front, upright. At a
        // crawl (5) a car whose climb class lets it crawl up one block (1+: road cars, truck, 4×4s) may mount it, as
        // a driven one does (TerrainTest.climbsAOneBlockStepAtAnyCrawlingSpeed); a class-0 sports car never does
        List<String> bad = new ArrayList<>();
        for (String id : Cars.IDS) {
            CarSpec spec = spec(id);
            for (double v : new double[]{5, 15, spec.topSpeed}) {
                GridWorld w = new GridWorld(R).fill(-30, 0, 80, 30, 0, 120, Shapes.FULL, R);
                Rig r = at(spec, w);
                r.s.occupied = true;
                r.until(1500, t -> along(r, v, 0), st -> st.pz > 74);
                double v0 = r.fwdSpeed(), maxPen = 0, top = 0;
                r.s.running = false;
                for (int t = 0; t < 200; t++) {
                    r.run(1, CarInput.NONE);
                    maxPen = Math.max(maxPen, r.penetration());
                    top = Math.max(top, r.groundY());
                }
                boolean onTop = r.groundY() > 0.6 && r.s.pz > 80;
                String what = String.format("%s at %.0f", id, v);
                System.out.printf("  %-16s wall at %4.1f: crash %5.1f b/s, %s, peak %.2f, min up %.2f, up at the end %.2f%n", id, v0,
                        r.maxImpact, onTop ? "ON TOP" : "stopped in front", top, r.minUp, r.s.rotation().rotate(Vec3.UP).y);
                // the quad (short and tall, its rider over the front) may stand on its nose against a wall at speed (an
                // endo: real quads do), as long as it drops back onto its wheels; a car never tips that far
                boolean endo = id.equals("quad") && v >= 15;
                if (endo ? r.s.rotation().rotate(Vec3.UP).y < 0.9 || r.minUp <= 0 : r.minUp <= 0.6) bad.add(what + ": flipped");
                if (maxPen >= 0.1) bad.add(what + String.format(": inside the wall %.2f", maxPen));
                if (r.nan) bad.add(what + ": NaN");
                if (onTop && (v >= 15 || Cars.climbClass(id) == 0)) bad.add(what + ": ended on top of the wall");
                if (v >= 15 && r.maxImpact < 0.5 * v0) bad.add(what + String.format(": no crash (%.1f of %.1f)", r.maxImpact, v0));
            }
        }
        assertTrue(bad.isEmpty(), "a one-block wall: " + bad);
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

    // ------------------------------------------------------------------ half-block rises (owner: slab roads; supervisor)
    /** Holds a speed along a heading (degrees, the rig's yaw convention). */
    static CarInput along(Rig r, double speed, double heading) {
        CarInput h = TerrainTest.hold(r, speed);
        double steer = Math.max(-1, Math.min(1, -(r.yaw() - heading) / 20 + r.s.wy * 0.6));
        return CarInput.of(h.throttle01(), h.brake01(), steer, false);
    }

    /** One crossing: cruise to the obstacle, coast over it; what it cost and did. */
    /** v1 = the lowest speed while driving through at that speed. */
    record Crossing(double v0, double v1, double peak, double energyRatio, double crash, double jolt, double minUp, double pen) {}

    static Crossing cross(CarSpec spec, GridWorld w, double speed, double heading, double startX, double startZ, double at,
                          double level) {
        Rig r = new Rig(spec, w, new Vec3(startX, 0, startZ), heading);
        double fx = -StrictMath.sin(Math.toRadians(heading)), fz = StrictMath.cos(Math.toRadians(heading));
        r.until(1500, t -> along(r, speed, heading), st -> (st.px * fx + st.pz * fz) > at - 6);
        r.reset();
        double v0 = r.fwdSpeed(), e0 = 0.5 * r.s.speed() * r.s.speed() + spec.gravity * r.s.py, y0 = r.groundY();
        double peak = -9, emax = 0, crash = 0, jolt = 0, pen = 0;
        for (int t = 0; t < 30; t++) {
            r.run(1, CarInput.NONE);
            peak = Math.max(peak, r.groundY() - y0 - Math.max(0, level));     // above the higher level
            emax = Math.max(emax, 0.5 * r.s.speed() * r.s.speed() + spec.gravity * r.s.py);
            crash = Math.max(crash, r.s.impact);
            jolt = Math.max(jolt, r.s.jolt);
            pen = Math.max(pen, r.penetration());
        }
        // and driven through, as a driver would: what it costs at that speed
        Rig d = new Rig(spec, w, new Vec3(startX, 0, startZ), heading);
        d.until(1500, t -> along(d, speed, heading), st -> (st.px * fx + st.pz * fz) > at - 6);
        double vMin = d.fwdSpeed();
        for (int t = 0; t < 30; t++) {
            d.run(1, along(d, speed, heading));
            vMin = Math.min(vMin, d.fwdSpeed());
            crash = Math.max(crash, d.s.impact);
            jolt = Math.max(jolt, d.s.jolt);
            pen = Math.max(pen, d.penetration());
        }
        return new Crossing(v0, vMin, peak, emax / e0, crash, jolt, Math.min(r.minUp, d.minUp), pen);
    }

    @Test
    void aHalfBlockRiseIsNeverAWall() {
        StringBuilder table = new StringBuilder();
        for (String id : Cars.IDS) {
            CarSpec spec = spec(id);
            for (double v : new double[]{5, 15, spec.topSpeed}) {
                GridWorld up = new GridWorld(R).fill(-200, 0, 80, 200, 0, 400, Shapes.BOTTOM_SLAB, R);
                GridWorld down = new GridWorld(R).fill(-200, -1, 80, 200, -1, 400, Shapes.BOTTOM_SLAB, R)
                        .fill(-200, -1, 0, 200, -1, 79, Shapes.FULL, R);
                Object[][] cases = {
                        {"slab up", up, 0.0, 0.5, 0.5, 0.5},
                        {"slab down", down, 0.0, 0.5, 0.5, -0.5},
                        {"slab up at 30°", up, 30.0, 0.5 + 60 * StrictMath.sin(Math.toRadians(30)), 80 - 60 * StrictMath.cos(Math.toRadians(30)), 0.5},
                        {"slab up at 60°", up, 60.0, 0.5 + 60 * StrictMath.sin(Math.toRadians(60)), 80 - 60 * StrictMath.cos(Math.toRadians(60)), 0.5}};
                for (Object[] c : cases) {
                    double heading = (double) c[2], sx = (double) c[3], sz = (double) c[4], level = (double) c[5];
                    double at = sx * -StrictMath.sin(Math.toRadians(heading)) + sz * StrictMath.cos(Math.toRadians(heading))
                            + (80 - sz) / StrictMath.cos(Math.toRadians(heading));
                    Crossing x = cross(spec, (GridWorld) c[1], v, heading, sx, sz, at, level);
                    String what = id + " " + c[0] + " at " + v;
                    table.append(String.format("  %-16s %-15s %4.1f -> %4.1f b/s  peak %+.2f  jolt %.1f  crash %.1f%n",
                            id, c[0], x.v0(), x.v1(), x.peak(), x.jolt(), x.crash()));
                    assertTrue(x.crash() < 3, what + ": a wall (crash at " + x.crash() + " b/s)");
                    assertTrue(x.v1() > x.v0() * 0.5, what + ": stopped dead (driven through): " + x.v0() + " to " + x.v1());
                    assertTrue(x.energyRatio() <= 1.01, what + ": energy x" + x.energyRatio());
                    assertTrue(x.peak() < 0.5, what + ": launched " + x.peak() + " above the road");
                    assertTrue(x.minUp() > 0.6 && x.pen() < 0.1, what + ": flip " + x.minUp() + " / inside " + x.pen());
                }
            }
        }
        System.out.print("half-block rises:\n" + table);
    }

    @Test
    void aSlabThenABlockIsTheFootOfASlabRoad() {
        List<String> bad = new ArrayList<>();
        for (String id : Cars.IDS) {
            CarSpec spec = spec(id);
            for (double v : new double[]{5, 15, spec.topSpeed}) {
                // one slab, then a full block: the first two steps of a 1:2 slab road (half a block per block), so every
                // car mounts it; fast, it leaves the top like any slab-road crest
                GridWorld w = new GridWorld(R).fill(-30, 0, 80, 30, 0, 80, Shapes.BOTTOM_SLAB, R)
                        .fill(-30, 0, 81, 30, 0, 200, Shapes.FULL, R);
                Rig r = new Rig(spec, w, new Vec3(0.5, 0, 0.5), 0);
                r.until(1500, t -> along(r, v, 0), st -> st.pz > 74);
                double front = Double.NEGATIVE_INFINITY;
                for (int k = 0; k < spec.body.length; k += 6) front = Math.max(front, spec.body[k + 5]);
                r.s.running = false;                                     // coasting: no idle creep adds energy
                double beforeBlock = 0, top = 0, e0 = 0.5 * r.s.speed() * r.s.speed() + spec.gravity * r.s.py, emax = 0;
                for (int t = 0; t < 80; t++) {
                    r.run(1, CarInput.NONE);
                    if (r.s.pz + front < 80.9) beforeBlock = Math.max(beforeBlock, r.s.impact);   // the slab is no wall
                    top = Math.max(top, r.groundY());
                    emax = Math.max(emax, 0.5 * r.s.speed() * r.s.speed() + spec.gravity * r.s.py);
                }
                String what = id + " slab then block at " + v;
                assertTrue(emax <= e0 * 1.01, what + ": energy x" + emax / e0);
                assertTrue(r.penetration() < 0.1, what + ": inside " + r.penetration());
                if (r.minUp <= 0.3) bad.add(String.format("%s flips (up %.2f)", what, r.minUp));
                if (top >= 2.0) bad.add(String.format("%s flies %.2f above the plateau", what, top - 1));
                if (beforeBlock >= 3) bad.add(String.format("%s: the slab was a wall (%.1f b/s)", what, beforeBlock));
                if (v == spec.topSpeed) System.out.printf("  %-16s slab then block at %.0f: top %.2f above the plateau%n", id, v, top - 1);
            }
        }
        assertTrue(bad.isEmpty(), "a slab then a block: " + bad);
    }

    @Test
    void oneWheelOnASlabAlongItsEdgeDoesntSnagOrSteer() {
        for (String id : Cars.IDS) {
            CarSpec spec = spec(id);
            double track = Math.abs(spec.wheels[0].x - spec.wheels[1].x);
            // half a block under one side leans the car by asin(0.5 / track); past its static tip angle
            // (half track over the centre of mass height) any real vehicle goes over: the quad (0.76 track: 41° vs 35°)
            CarSpec.Wheel w0 = spec.wheels[0];
            double lean = Math.toDegrees(StrictMath.asin(Math.min(1, 0.5 / track)));
            double tip = Math.toDegrees(StrictMath.atan(track / 2 / (w0.restLength + w0.radius - w0.y)));
            if (lean > tip - 5) {
                GridWorld w = new GridWorld(R).fill(1, 0, 80, 20, 0, 100, Shapes.BOTTOM_SLAB, R);
                Rig r = new Rig(spec, w, new Vec3(1.0, 0, 0.5), 0);
                r.until(1500, t -> TerrainTest.drive(r, 5), st -> st.pz > 74);
                double rate = 0, top = 0;
                for (int t = 0; t < 200; t++) {
                    r.run(1, TerrainTest.drive(r, 5));
                    rate = Math.max(rate, r.s.angularVelocity().length());
                    top = Math.max(top, r.groundY());
                }
                System.out.printf("  %-16s along a slab edge: leans %.0f°, tips at %.0f°: goes over at %.1f rad/s%n", id, lean, tip, rate);
                assertTrue(rate < 4 && top < 1.2 && r.penetration() < 0.05, id + ": tips over gently, not thrown (" + rate + ", " + top + ")");
                assertTrue(r.s.overturned() && r.s.speed() < 0.1, id + ": lies on its side, still, for the server to right it");
                continue;
            }
            for (double v : new double[]{5, 15, spec.topSpeed}) {
                // the slab strip to the car's left (+x), its edge between the wheels; 20 blocks of it from z 80
                GridWorld w = new GridWorld(R).fill(1, 0, 80, 20, 0, 100, Shapes.BOTTOM_SLAB, R);
                Rig r = new Rig(spec, w, new Vec3(1.0, 0, 0.5), 0);
                r.until(1500, t -> TerrainTest.drive(r, v), st -> st.pz > 74);
                double x0 = r.s.px, v0 = r.fwdSpeed(), yawMax = 0, crash = 0;
                r.reset();
                for (int t = 0; t < 400 && r.s.pz < 104; t++) {
                    r.run(1, TerrainTest.drive(r, v));
                    yawMax = Math.max(yawMax, Math.abs(r.yaw()));
                    crash = Math.max(crash, r.s.impact);
                }
                String what = id + " along a slab edge at " + v;
                assertTrue(r.s.pz >= 104, what + ": snagged at z " + r.s.pz);
                assertTrue(yawMax < 8, what + ": steered off by " + yawMax + "°");
                // the driver holds a heading, not a line: one side half a block up leans the car and it drifts a little
                assertTrue(Math.abs(r.s.px - x0) < 1.5, what + ": pushed sideways " + (r.s.px - x0));
                assertTrue(crash < 3 && r.minUp > 0.6, what + ": crash " + crash + " / up " + r.minUp);
                System.out.printf("  %-16s along a slab edge at %.0f: yaw ≤ %.1f°, drift %.2f%n", id, v, yawMax, r.s.px - x0);
            }
        }
    }
}
