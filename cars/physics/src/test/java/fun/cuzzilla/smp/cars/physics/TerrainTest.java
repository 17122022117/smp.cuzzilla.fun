package fun.cuzzilla.smp.cars.physics;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

/** Blocks: steps, slabs, stairs, walls, fences, panes, pillars, ceilings, hills, jumps, the view edge, fluids. */
class TerrainTest {
    static final int R = Surfaces.ROAD;

    /** A car at z = 0.5 heading +z (south) toward obstacles placed by the caller. */
    static Rig rig(GridWorld w) { return new Rig(CarSpec.sedan(), w, new Vec3(0.5, 0, 0.5), 0); }

    /** One tick of a simple speed controller toward +z. */
    static CarInput hold(Rig r, double speed) {
        double v = r.fwdSpeed();
        return v < speed ? CarInput.of(Math.min(1, (speed - v) * 2 + 0.3), 0, 0, false)
                : CarInput.of(0, Math.min(1, (v - speed) * 0.3), 0, false);
    }

    /** {@link #hold} plus a driver who keeps the car pointing +z (steers against heading error and yaw rate). */
    static CarInput drive(Rig r, double speed) {
        CarInput h = hold(r, speed);
        double steer = Math.max(-1, Math.min(1, -r.yaw() / 20 + r.s.wy * 0.6));
        return CarInput.of(h.throttle01(), h.brake01(), steer, false);
    }

    static void cruise(Rig r, double speed, int ticks) { r.run(ticks, t -> hold(r, speed)); }

    @Test
    void climbsAOneBlockStepAtAnyCrawlingSpeed() {
        for (double v : new double[]{1, 3, 6, 9}) {
            GridWorld w = new GridWorld(R).fill(-6, 0, 12, 6, 0, 60, Shapes.FULL, R);
            Rig r = rig(w);
            cruise(r, v, (int) (20 * 18 / v) + 60);
            assertTrue(r.s.pz > 16 && r.groundY() > 0.9, "at " + v + " b/s: z " + r.s.pz + " ground y " + r.groundY());
            assertTrue(r.minUp > 0.8, "no flip at " + v);
            assertTrue(r.penetration() < 0.05, "not inside the step");
        }
    }

    @Test
    void climbingStepsCostsTheirPotentialEnergyAndNeverGainsAny() {
        // coast (no throttle, no brake) from 14 b/s up 3 one-block steps 4 blocks apart, then down again
        GridWorld w = new GridWorld(R);
        for (int k = 0; k < 3; k++) w.fill(-6, 0, 20 + 4 * k, 6, k, 60 - 4 * k, Shapes.FULL, R);
        Rig r = rig(w);
        r.until(200, t -> Rig.throttle(1), s -> s.speed() > 14);
        double m = r.spec.mass, g = r.spec.gravity;
        double v0 = r.s.speed(), e0 = energy(r);
        double maxE = e0, topY = r.s.py, vTop = v0;
        for (int t = 0; t < 300; t++) {
            r.run(1, CarInput.of(0, 0, 0, false));
            double e = energy(r);
            maxE = Math.max(maxE, e);
            if (r.s.py > topY) { topY = r.s.py; vTop = r.s.speed(); }
        }
        assertTrue(maxE <= e0 * 1.02, "never gains energy: " + e0 + " → max " + maxE);
        double lostKe = 0.5 * m * (v0 * v0 - vTop * vTop), gainedPe = m * g * (topY - 0.52);
        assertTrue(lostKe >= gainedPe * 0.9, "the climb cost its height: lost " + lostKe + " J for " + gainedPe + " J");
    }

    /** Kinetic (linear + rotational) + potential + spring energy, + what spins in the engine and the wheels. */
    static double energy(Rig r) {
        CarState s = r.s;
        Vec3 w = s.rotation().unrotate(s.angularVelocity()), I = r.spec.inertia();
        double e = 0.5 * r.spec.mass * s.speed() * s.speed() + r.spec.mass * r.spec.gravity * s.py
                + 0.5 * (I.x * w.x * w.x + I.y * w.y * w.y + I.z * w.z * w.z);
        for (int i = 0; i < s.wheels; i++) e += 0.5 * r.spec.wheels[i].spring * s.compression[i] * s.compression[i]
                + 0.5 * r.spec.wheels[i].inertia * s.spin[i] * s.spin[i];
        return e + 0.5 * r.sim.engineInertia() * s.engineSpeed * s.engineSpeed;
    }

    @Test
    void aTwoBlockWallStopsTheCar() {
        GridWorld w = new GridWorld(R).fill(-6, 0, 30, 6, 1, 30, Shapes.FULL, R);
        Rig r = rig(w);
        r.run(80, Rig.throttle(1));
        r.run(80, CarInput.NONE);
        assertTrue(r.s.pz < 30 - 2.1 + 0.05, "front stays out of the wall: " + r.s.pz);
        assertTrue(r.maxImpact > 5, "impact reported: " + r.maxImpact);
        assertTrue(r.minUp > 0.7, "no flip");
        assertTrue(r.penetration() < 0.05);
    }

    @Test
    void aOneInTwoSlabRoadDrivesLikeARampBothWays() {
        // the drivable slope players build: +0.5 per block (slab, block, block + slab, …), 4 high, then a landing
        GridWorld w = new GridWorld(R);
        for (int k = 1; k <= 8; k++) {
            int z = 9 + k;
            if (k >= 2) w.fill(-6, 0, z, 6, k / 2 - 1, z, Shapes.FULL, Surfaces.STONE);
            if (k % 2 == 1) w.fill(-6, k / 2, z, 6, k / 2, z, Shapes.BOTTOM_SLAB, Surfaces.STONE);
        }
        w.fill(-6, 0, 18, 6, 3, 40, Shapes.FULL, Surfaces.STONE);
        Rig r = rig(w);
        cruise(r, 6, 90);
        assertTrue(r.groundY() > 3.9 && r.s.pz > 21, "up: z " + r.s.pz + " y " + r.groundY());
        assertTrue(r.minUp > 0.8, "no flip going up");
        r.reset();
        r.until(200, t -> Rig.brake(1), s -> s.gear < 0);
        r.run(240, t -> r.s.pz > 5 ? CarInput.of(0, 0.5, 0, false) : CarInput.of(0.6, 0, 0, false));
        assertTrue(r.groundY() < 0.2 && r.s.pz < 10, "back down in reverse: z " + r.s.pz + " y " + r.groundY());
        assertTrue(r.minUp > 0.8, "no flip going down");
        assertTrue(r.penetration() < 0.05);
    }

    @Test
    void fortyFiveDegreeStairsAreSafeEvenIfTooSteep() {
        // stair blocks on full blocks: 1 up per block (45°): beyond a car's departure angle; it may not make it, but
        // it never flips over backwards and never ends up inside the stairs
        GridWorld w = new GridWorld(R);
        for (int k = 0; k < 4; k++) {
            w.fill(-6, k, 10 + k, 6, k, 10 + k, Shapes.stairs(Shapes.SOUTH), Surfaces.STONE);
            if (k > 0) w.fill(-6, 0, 10 + k, 6, k - 1, 10 + k, Shapes.FULL, Surfaces.STONE);
        }
        w.fill(-6, 0, 14, 6, 3, 40, Shapes.FULL, Surfaces.STONE);
        Rig r = rig(w);
        for (int t = 0; t < 300; t++) r.run(1, hold(r, 5));
        assertTrue(r.minUp > 0.5, "no flip: min up " + r.minUp);
        assertTrue(r.penetration() < 0.05);
        assertFalse(r.nan);
    }

    @Test
    void bottomSlabsAreHalfStepsAndTopSlabsAreWholeBlocks() {
        GridWorld w = new GridWorld(R).fill(-6, 0, 10, 6, 0, 13, Shapes.BOTTOM_SLAB, R).fill(-6, 0, 14, 6, 0, 40, Shapes.FULL, R);
        Rig r = rig(w);
        cruise(r, 4, 140);
        assertTrue(r.groundY() > 0.95 && r.s.pz > 17, "slab then block: " + r.s.pz + " y " + r.groundY());
        GridWorld top = new GridWorld(R).fill(-6, 0, 10, 6, 0, 40, Shapes.TOP_SLAB, R);
        Rig t = rig(top);
        cruise(t, 4, 140);
        assertTrue(t.groundY() > 0.95 && t.s.pz > 14, "a top slab is driven over as a step: " + t.s.pz + " y " + t.groundY());
    }

    @Test
    void carpetsAndTrapdoorsAreBarelyBumps() {
        GridWorld w = new GridWorld(R).fill(-6, 0, 10, 6, 0, 12, Shapes.CARPET, R).fill(-6, 0, 20, 6, 0, 21, Shapes.TRAPDOOR_BOTTOM, R);
        Rig r = rig(w);
        cruise(r, 15, 120);
        assertTrue(r.s.pz > 30 && r.minUp > 0.95, "rolls over them: " + r.s.pz + " up " + r.minUp);
    }

    @Test
    void neverPassesAFencePostAtAnyLateralOffset() {
        // every offset where the body overlaps the post by at least 0.15 (grazing it may slide the car past)
        for (int k = 0; k < 7; k++) {
            double off = -0.75 + k * 0.25;
            GridWorld w = new GridWorld(R).set(0, 0, 40, Shapes.FENCE_POST, Surfaces.WOOD);
            Rig r = new Rig(CarSpec.sedan(), w, new Vec3(0.5 + off, 0, 0.5), 0);
            r.run(110, Rig.throttle(1));
            r.run(40, CarInput.NONE);
            boolean beside = Math.abs(r.s.px - 0.5) > 1.1;           // pushed aside around the post: fine
            assertTrue(r.s.pz < 40 || beside, "offset " + off + ": went through, z " + r.s.pz + " x " + r.s.px);
            assertTrue(r.penetration() < 0.05, "offset " + off + ": inside the post " + r.penetration());
        }
    }

    @Test
    void neverPassesAGlassPaneAtTopSpeed() {
        GridWorld w = new GridWorld(R).fill(-8, 0, 60, 8, 2, 60, Shapes.PANE_X, R);
        Rig r = rig(w);
        r.run(200, Rig.throttle(1));
        assertTrue(r.maxSpeed > 20, "was fast: " + r.maxSpeed);
        assertTrue(r.s.pz < 60.5, "stopped by the pane: " + r.s.pz);
        assertTrue(r.penetration() < 0.05);
    }

    @Test
    void aPillarAndAWallAt45DegreesHold() {
        GridWorld p = new GridWorld(R).fill(0, 0, 40, 0, 3, 40, Shapes.FULL, R);
        Rig r = rig(p);
        r.run(120, Rig.throttle(1));
        assertTrue(r.s.pz < 40 && r.penetration() < 0.05, "pillar: " + r.s.pz);
        GridWorld d = new GridWorld(R);
        for (int k = -30; k <= 30; k++) d.fill(k, 0, 40 + k, k, 2, 40 + k, Shapes.FULL, R);
        Rig q = rig(d);
        q.run(150, Rig.throttle(1));
        assertTrue(q.s.pz - 40 < q.s.px + 0.5, "stays on its side of the diagonal: x " + q.s.px + " z " + q.s.pz);
        assertTrue(q.penetration() < 0.05);
    }

    @Test
    void aCeilingLowerThanTheRoofStopsTheCar() {
        GridWorld w = new GridWorld(R).fill(-6, 1, 30, 6, 1, 40, Shapes.FULL, R);
        Rig r = rig(w);
        r.run(100, Rig.throttle(0.6));
        assertTrue(r.s.pz < 30, "doesn't squeeze under: " + r.s.pz);
        assertTrue(r.penetration() < 0.05);
    }

    @Test
    void climbsAndDescendsABlockHill() {
        GridWorld w = new GridWorld(Surfaces.GRASS);
        for (int k = 0; k < 8; k++) w.fill(-8, 0, 10 + 3 * k, 8, k, 60 - 3 * k, Shapes.FULL, Surfaces.GRASS);
        // 1-block steps every 3 blocks on grass: 4×4 country. A low road car runs out of grip part way and stops there,
        // upright (owner: keep it real)
        Rig low = rig(w);
        low.run(400, t -> hold(low, 8));
        assertTrue(low.minUp > 0.6 && low.penetration() < 0.05, "a road car stops safely: " + low.minUp);
        Rig r = new Rig(Cars.spec("prospector"), w, new Vec3(0.5, 0, 0.5), 0);
        double maxY = 0;
        for (int t = 0; t < 600; t++) {
            r.run(1, hold(r, 8));
            maxY = Math.max(maxY, r.groundY());
        }
        assertTrue(maxY > 7.5, "reached the top: " + maxY);
        assertTrue(r.s.pz > 64 && r.groundY() < 0.3, "and down the far side: z " + r.s.pz + " y " + r.groundY());
        assertTrue(r.minUp > 0.6, "no flip");
    }

    @Test
    void landsAJumpAndSettlesWithinASecond() {
        Rig r = new Rig(CarSpec.sedan(), new GridWorld(R), new Vec3(0.5, 3, 0.5), 0);
        int landed = r.until(100, t -> CarInput.NONE, s -> s.grounded[0] && s.grounded[2]);
        assertTrue(landed > 0);
        r.reset();
        r.run(20, CarInput.NONE);
        assertTrue(Math.abs(r.s.vy) < 0.05 && Math.abs(r.groundY()) < 0.02, "settled: vy " + r.s.vy + " y " + r.groundY());
        assertTrue(r.minUp > 0.99 && r.penetration() < 0.05);
        GridWorld w = new GridWorld(R);
        // a 1:4 slab ramp to 2 blocks, then nothing: a real jump at speed, landing on the wheels
        for (int k = 0; k < 4; k++) {
            if (k > 1) w.fill(-6, 0, 40 + 2 * k, 6, 0, 41 + 2 * k, Shapes.FULL, R);
            w.fill(-6, k / 2, 40 + 2 * k, 6, k / 2, 41 + 2 * k, k % 2 == 0 ? Shapes.BOTTOM_SLAB : Shapes.FULL, R);
        }
        Rig j = rig(w);
        double[] air = {0};
        j.run(240, t -> { if (j.s.airborne) air[0]++; return TerrainTest.drive(j, 14); });
        assertTrue(j.s.pz > 60 && j.minUp > 0.6 && Math.abs(j.groundY()) < 0.05,
                "over the ramp: z " + j.s.pz + " min up " + j.minUp + " y " + j.groundY());
        assertTrue(air[0] >= 4, "it flew: " + air[0] + " ticks");
    }

    @Test
    void unloadedCellsAreAWall() {
        GridWorld w = new GridWorld(R);
        w.loadedRadius = 30;
        Rig r = rig(w);
        r.run(160, Rig.throttle(1));
        assertTrue(r.s.pz < 31 - 2.0, "stops at the view edge: " + r.s.pz);
        assertFalse(r.nan);
    }

    @Test
    void shallowWaterDragsDeepWaterStallsLavaFlags() {
        GridWorld shallow = new GridWorld(R).fluid(-8, 0, 15, 8, 0, 600, World.FLUID_WATER, 0.2);
        Rig a = rig(shallow);
        a.run(200, Rig.throttle(1));
        assertTrue(a.s.running && a.s.speed() > 5 && a.s.speed() < 22, "wades: " + a.s.speed());

        GridWorld deep = new GridWorld(R);
        deep.fill(-8, -3, 15, 8, -1, 40, Shapes.EMPTY, 0).fluid(-8, -3, 15, 8, -1, 40, World.FLUID_WATER, 1);
        Rig b = rig(deep);
        b.run(200, Rig.throttle(1));
        assertFalse(b.s.running, "stalled in deep water");
        assertTrue(b.s.py < 0, "sank: " + b.s.py);
        assertFalse(b.nan);

        GridWorld lava = new GridWorld(R).fluid(-8, 0, 10, 8, 0, 20, World.FLUID_LAVA, 0.9);
        Rig c = rig(lava);
        boolean flagged = false;
        for (int t = 0; t < 100; t++) {
            c.run(1, Rig.throttle(0.6));
            flagged |= c.s.inLava;
        }
        assertTrue(flagged);
    }

    @Test
    void aStalledCarInWaterCanBePushedOutAndRestarted() {
        // a 1-deep pond: the car stalls in it, a player pushes it out (walking pace), it restarts by cranking
        GridWorld w = new GridWorld(R);
        w.fill(-8, -1, 12, 8, -1, 24, Shapes.EMPTY, 0).fluid(-8, -1, 12, 8, 0, 24, World.FLUID_WATER, 1);
        Rig r = rig(w);
        r.run(160, t -> hold(r, 4));
        assertFalse(r.s.running, "stalled in the pond at z " + r.s.pz);
        r.s.occupied = true;                             // someone at the wheel: it rolls
        Vec3 push = r.fwd().scale(r.spec.mass * 9);      // up a whole block's bank; 3·mass moves it on the flat
        for (int t = 0; t < 600 && r.s.pz < 30; t++) r.sim.tick(r.s, CarInput.NONE, r.world, push);
        assertTrue(r.s.pz > 26, "pushed out: z " + r.s.pz);
        r.run(60, Rig.throttle(1));
        assertTrue(r.s.running, "restarted on dry land");
    }

    @Test
    void aStalledCarRestartsByCranking() {
        Rig r = Rig.flat(R);
        r.s.running = false;
        r.run(10, CarInput.NONE);
        assertFalse(r.s.running);
        r.run(40, Rig.throttle(1));
        assertTrue(r.s.running, "restarted after cranking");
        r.run(40, Rig.throttle(1));
        assertTrue(r.s.speed() > 3);
    }

    @Test
    void climbBlockedMeansAClimbTheCarCantMakeNotAWall() {
        // the server's "too steep for this car" hint: a sports car (climb class 0) floored against a 1-block step reports
        // it; against a 2- or 3-high wall it doesn't, nor does the quad (a wall: anything solid 1.5 blocks above the
        // car's ground just ahead of its nose, a block and a slab, more than any car climbs). Stuck nose-up on a
        // grade is pinned in CarsTest (roadCarsOnStairs…)
        for (String id : new String[]{"thunderclap", "quad"}) {
            CarSpec spec = Cars.spec(id);
            for (int h : id.equals("quad") ? new int[]{2, 3} : new int[]{1, 2, 3}) {
                GridWorld w = new GridWorld(Surfaces.ROAD).fill(-8, 0, 10, 8, h - 1, 30, Shapes.FULL, Surfaces.ROAD);
                Rig r = new Rig(spec, w, new Vec3(0.5, 0, 0.5), 0);
                r.s.occupied = true;
                int blocked = 0;
                for (int t = 0; t < 200; t++) {
                    r.run(1, CarInput.of(t < 40 ? 0.5 : 1, 0, 0, false));
                    if (t >= 160 && r.s.climbBlocked) blocked++;
                }
                boolean climbed = r.groundY() > h - 0.5;
                System.out.printf("  %-11s %d-high: climbed %s, climbBlocked %d of the last 40 ticks%n", id, h, climbed, blocked);
                if (climbed) continue;
                if (h >= 2) assertEquals(0, blocked, id + ": a " + h + "-high wall is no climb");
                else assertTrue(blocked > 30, id + ": stuck at a " + h + "-high step reports it (" + blocked + ")");
            }
        }
    }
}
