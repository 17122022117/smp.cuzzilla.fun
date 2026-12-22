package fun.cuzzilla.smp.cars.physics;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

/** Straight-line targets: 0→top, top speed per surface and tier, braking distance, reverse (docs/CARS-PLAN.md § Tuning). */
class DrivingTest {
    /**
     * Tier targets (supervisor C0, may move): road / grass top speed, 0→top time. Tiers 1 and 2 moved from 6.0 and 4.5 s
     * to 4.9 and 3.6 when upshifts kept their drive (2026-12-22, supervisor's ruling: the target follows the car; the
     * netcode's bars hold for the tier-2 sedan as it was tuned)
     */
    static final double[][] TIERS = {{22, 18, 4.9}, {27, 22, 3.6}, {30, 25, 3.5}};

    @Test
    void reachesEachTiersTopSpeedOnRoadsAndLessOnGrass() {
        for (int tier = 1; tier <= 3; tier++) {
            double[] t = TIERS[tier - 1];
            Rig road = new Rig(CarSpec.tier(tier), new GridWorld(Surfaces.ROAD), new Vec3(0.5, 0, 0.5), 0);
            int ticks = road.until(400, k -> Rig.throttle(1), s -> s.speed() >= t[0] - 1.0);
            road.run(200, Rig.throttle(1));
            double top = road.s.speed();
            assertTrue(top > t[0] - 1.5 && top <= t[0] + 0.3, "tier " + tier + " road top " + top);
            double secs = ticks / 20.0;
            assertTrue(ticks > 0 && Math.abs(secs - t[2]) <= t[2] * 0.2, "tier " + tier + " 0→top " + secs + " s");

            Rig grass = new Rig(CarSpec.tier(tier), new GridWorld(Surfaces.GRASS), new Vec3(0.5, 0, 0.5), 0);
            grass.run(500, Rig.throttle(1));
            double g = grass.s.speed();
            assertTrue(Math.abs(g - (t[1] - 1)) <= 1.2, "tier " + tier + " grass top " + g);
        }
    }

    @Test
    void neverExceedsTheCapOnFlatGround() {
        Rig r = Rig.flat(Surfaces.ROAD).run(1200, Rig.throttle(1));
        assertTrue(r.maxSpeed <= r.spec.topSpeed * 1.08, "max " + r.maxSpeed);
    }

    @Test
    void brakesFromTopSpeedInAShortStraightLine() {
        Rig r = Rig.flat(Surfaces.ROAD).run(400, Rig.throttle(1));
        double v0 = r.s.speed(), x0 = r.s.pz, lateral0 = r.s.px;
        int ticks = r.until(400, k -> Rig.brake(1), s -> s.speed() < 0.3);
        double dist = r.s.pz - x0;
        // μ·g ≈ 18 b/s² → v²/2a ≈ 20 blocks at 26 b/s; ABS keeps it straight
        assertTrue(ticks > 0 && dist > 14 && dist < 30, "from " + v0 + ": " + dist + " blocks in " + ticks + " ticks");
        assertEquals(lateral0, r.s.px, 0.3, "stays straight");
        assertTrue(r.minUp > 0.97, "no nose dive flip");
    }

    @Test
    void holdingTheBrakeAtAStandstillReverses() {
        Rig r = Rig.flat(Surfaces.ROAD).run(200, Rig.brake(1));
        assertEquals(-1, r.s.gear);
        assertTrue(r.fwdSpeed() < -6 && r.fwdSpeed() > -r.spec.reverseTopSpeed - 0.3, "reverse " + r.fwdSpeed());
        r.run(100, Rig.throttle(1));                       // throttle brakes, then forward again
        assertTrue(r.s.gear >= 1);
        assertTrue(r.fwdSpeed() > 0);
    }

    @Test
    void aStoppedCarNobodyDrivesStaysPut() {
        Rig r = Rig.flat(Surfaces.ROAD).run(100, Rig.throttle(1));
        r.until(200, k -> Rig.brake(1), s -> s.speed() < 0.2);
        r.run(10, CarInput.NONE);
        double z = r.s.pz;
        r.run(400, CarInput.NONE);
        assertEquals(z, r.s.pz, 0.02);
    }

    static final String[] CREEPERS = {"cagouille", "diplomat", "thunderclap", "quad", "longhauler"};

    @Test
    void anAutomaticCreepsAtWalkingPaceOnceDrivenUntilTheBrake() {
        // a tap of W arms the creep: with nothing pressed the car settles at 1.0-1.3 b/s on a road and on grass (the
        // converter's pull, creepGrade 0.12 of the weight, tapers to nothing at 1.3 b/s), and in reverse after a tap of
        // S there. Up the 1:2 slab road it can't climb it holds (never rolls back). The brake stops it and it stays
        // stopped (the brake disarms the creep); a car that was never driven doesn't creep; an empty car never does
        StringBuilder out = new StringBuilder();
        for (String id : CREEPERS) {
            CarSpec spec = Cars.spec(id);
            out.append(String.format("  %-11s", id));
            for (int surface : new int[]{Surfaces.ROAD, Surfaces.GRASS}) {
                Rig r = new Rig(spec, new GridWorld(surface), new Vec3(0.5, 0, 0.5), 0);
                r.s.occupied = true;
                r.run(40, CarInput.NONE);
                assertEquals(0, r.s.speed(), 0.02, id + ": never driven, it doesn't creep");
                r.run(3, Rig.throttle(1));                     // a tap of W
                r.run(200, CarInput.NONE);
                double v = r.fwdSpeed();
                out.append(String.format(" %s %.2f b/s (rpm %.0f)", surface == Surfaces.ROAD ? "road" : "grass", v, r.s.rpm()));
                assertTrue(v > 1.0 && v < 1.3, id + " creeps at " + v + " b/s");
                r.until(40, k -> Rig.brake(1), st -> st.speed() < 0.05);   // (a stop rocks back a few cm/s)
                double z = r.s.pz;
                r.run(200, CarInput.NONE);
                assertEquals(z, r.s.pz, 0.02, id + ": stopped with the brake, it stays stopped");
                if (surface == Surfaces.ROAD) {
                    r.run(10, Rig.brake(1));                   // held at a standstill: reverse, and a tap of S drives it
                    r.run(200, CarInput.NONE);
                    double back = r.fwdSpeed();
                    out.append(String.format(", reverse %.2f", back));
                    assertTrue(r.s.gear < 0 && back < -1.0 && back > -1.3, id + " creeps back at " + back);
                    // the driver gets out: the car parks (an empty car never creeps)
                    r.s.occupied = false;
                    r.run(100, CarInput.NONE);
                    double zz = r.s.pz;
                    r.run(400, CarInput.NONE);
                    assertEquals(zz, r.s.pz, 0.001, id + ": an empty car doesn't creep");
                }
            }
            Rig hill = CarsTest.at(spec, CarsTest.slabHill());
            hill.s.occupied = true;
            hill.until(400, t -> TerrainTest.drive(hill, 5), st -> st.pz > 14);
            hill.until(100, t -> Rig.throttle(0.05), st -> st.speed() < 0.05 || st.pz > 20);   // let it slow, the pedal just on
            double z0 = hill.s.pz, low = z0;
            for (int t = 0; t < 100; t++) {
                hill.run(1, CarInput.NONE);
                low = Math.min(low, hill.s.pz);
            }
            out.append(String.format(", 1:2 slab road: rolled back %.3f, moved %+.2f%n", z0 - low, hill.s.pz - z0));
            assertTrue(z0 - low < 0.05, id + " creeping on the slab road rolled back " + (z0 - low));
        }
        System.out.print(out);
    }

    @Test
    void aKeyboardDriverEdgesUpToAWallAndStopsWithinAQuarterBlock() {
        // tap W, let go, creep toward a wall 6 blocks ahead, press S once the nose is within 0.35 of it (what a driver
        // sees from the seat, a tick to react), let go of S once stopped: it stops short of the wall, within a quarter
        // block (0.15 at most from the tick it was seen), without touching it, and stays there (no creeping on into it, no rolling back)
        for (String id : CREEPERS) {
            CarSpec spec = Cars.spec(id);
            double nose = -1e9;
            for (int b = 0; b + 5 < spec.body.length; b += 6) nose = Math.max(nose, spec.body[b + 5]);   // (the car frame: from the centre of mass)
            Rig r = new Rig(spec, new GridWorld(Surfaces.ROAD), new Vec3(0.5, 0, 0.5), 0);
            int wall = (int) Math.ceil(r.s.pz + nose + 6);
            ((GridWorld) r.world).fill(-8, 0, wall, 8, 3, wall, Shapes.FULL, Surfaces.ROAD);
            r.s.occupied = true;
            r.run(3, Rig.throttle(1));
            int t = 0;
            while (t++ < 400 && wall - (r.s.pz + nose) > 0.35) r.run(1, CarInput.NONE);
            double seen = wall - (r.s.pz + nose);
            r.run(1, CarInput.NONE);                           // a tick to react
            r.until(40, k -> Rig.brake(1), st -> st.speed() < 0.05);
            double gap = wall - (r.s.pz + nose), impact = 0;
            for (int k = 0; k < 100; k++) {
                r.run(1, CarInput.NONE);
                impact = Math.max(impact, r.s.impact);
            }
            double after = wall - (r.s.pz + nose);
            System.out.printf("  %-11s saw %.2f, stopped %.3f short (%.3f blocks from seeing it to standing)%n", id, seen, gap, seen - gap);
            assertTrue(gap > 0 && gap < 0.25 && impact == 0, id + ": stopped " + gap + " short of the wall (impact " + impact + ")");
            assertTrue(seen - gap < 0.15, id + ": " + (seen - gap) + " blocks from seeing the gap to standing");
            assertEquals(gap, after, 0.02, id + ": stays stopped");
        }
    }
}
