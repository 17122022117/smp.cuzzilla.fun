package fun.cuzzilla.smp.cars.physics;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

/** Straight-line targets: 0→top, top speed per surface and tier, braking distance, reverse (docs/CARS-PLAN.md § Tuning). */
class DrivingTest {
    /** Tier targets (supervisor C0, may move): road / grass top speed, 0→top time. */
    static final double[][] TIERS = {{22, 18, 6.0}, {27, 22, 4.5}, {30, 25, 3.5}};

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
}
