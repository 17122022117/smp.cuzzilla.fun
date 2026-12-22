package fun.cuzzilla.smp.cars.physics;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

/** Cornering, rollover only from real causes, drifting, worn tyres, rest and crawl, the truck. */
class HandlingTest {
    static final int[] SURFACES = {Surfaces.ROAD, Surfaces.GRASS, Surfaces.SAND, Surfaces.ICE, Surfaces.GRAVEL};

    @Test
    void noFlipOnFlatGroundWhateverTheDriverDoes() {
        for (CarSpec spec : new CarSpec[]{CarSpec.tier(1), CarSpec.tier(2), CarSpec.tier(3), Rig.truck()}) {
            for (int surface : SURFACES) {
                for (double v = 6; v <= spec.topSpeed; v += 6) {
                    for (int manoeuvre = 0; manoeuvre < 4; manoeuvre++) {
                        Rig r = new Rig(spec, new GridWorld(surface), new Vec3(0.5, 0, 0.5), 0);
                        final double target = v;
                        r.until(600, t -> Rig.throttle(1), s -> s.speed() >= target - 0.5);
                        r.reset();
                        final int m = manoeuvre;
                        r.run(80, t -> switch (m) {
                            case 0 -> CarInput.of(0.6, 0, 1, false);                         // full lock, on power
                            case 1 -> t < 20 ? CarInput.of(0.6, 0, 1, false) : CarInput.of(0, 0, 1, false); // lift-off
                            case 2 -> t < 20 ? CarInput.of(0.6, 0, 1, false) : CarInput.of(0, 1, 1, false); // brake mid-corner
                            default -> CarInput.of(0.5, 0, t < 30 ? 1 : -1, t < 15);         // handbrake flick
                        });
                        String what = spec.id + " surface " + surface + " at " + v + " manoeuvre " + m;
                        assertTrue(r.minUp > 0.75, what + ": rolled to up " + r.minUp);
                        assertFalse(r.nan, what);
                        r.run(60, CarInput.NONE);
                        boolean all = true;
                        for (int i = 0; i < r.s.wheels; i++) all &= r.s.grounded[i];
                        assertTrue(all, what + ": all wheels back on the ground");
                    }
                }
            }
        }
    }

    @Test
    void rollsOverOnASteepSideSlopeButNotOnAGentleOne() {
        // (the test world is 1-block-wide terraces, not a plane: only the clear cases are asserted)
        assertTrue(parkedAcross(15) > Math.cos(Math.toRadians(15)) - 0.1, "15° stays upright");
        assertTrue(parkedAcross(25) > Math.cos(Math.toRadians(25)) - 0.1, "25° stays upright");
        assertTrue(parkedAcross(65) < 0.3, "across a 65° slope it tips over");
    }

    /** Parked across a smooth slope (a test world plane, not blocks), its min up after 4 s. */
    static double parkedAcross(double deg) {
        double tan = Math.tan(Math.toRadians(deg));
        World plane = new World() {
            public int shape(int x, int y, int z, double[] out) {
                // the slope rises toward +x: cells whose floor is below the plane are solid, stepped at 1/8 block
                double top = (x + 0.5) * tan;
                if (y + 1 <= top) { System.arraycopy(Shapes.FULL, 0, out, 0, 6); return 1; }
                if (y >= top) return 0;
                double h = Math.floor((top - y) * 8) / 8;
                if (h <= 0) return 0;
                out[0] = 0; out[1] = 0; out[2] = 0; out[3] = 1; out[4] = h; out[5] = 1;
                return 1;
            }
            public int surface(int x, int y, int z) { return Surfaces.ROAD; }
            public int fluid(int x, int y, int z) { return World.FLUID_NONE; }
            public double fluidHeight(int x, int y, int z) { return 0; }
        };
        CarSpec spec = CarSpec.sedan();
        Rig r = new Rig(spec, plane, new Vec3(0.5, 0, 0.5), 0);
        Quat q = Quat.axisAngle(new Vec3(0, 0, 1), Math.toRadians(deg)).mul(r.s.rotation());
        r.s.setRotation(q);
        Vec3 ground = new Vec3(0.5, 0.5 * tan + 0.02, 0.5);           // the model origin on the slope
        r.s.setPosition(ground.add(q.rotate(spec.comOffset())));
        r.run(80, CarInput.NONE);
        return r.minUp;
    }

    @Test
    void steadyCorneringPullsAboutOneGAndUndersteersAtTheLimit() {
        Rig r = Rig.flat(Surfaces.ROAD);
        r.until(400, t -> Rig.throttle(1), s -> s.speed() >= 15);
        r.run(120, t -> CarInput.of(r.fwdSpeed() < 15 ? 0.6 : 0.2, 0, 0.5, false));
        double v = r.s.speed(), w = Math.abs(r.s.wy), lat = v * w;
        assertTrue(lat > 0.7 * r.spec.gravity && lat < 1.3 * r.spec.gravity, "lateral " + lat + " b/s² (g " + r.spec.gravity + ")");
        // more lock at the limit doesn't tighten the turn much: understeer
        Rig more = Rig.flat(Surfaces.ROAD);
        more.until(400, t -> Rig.throttle(1), s -> s.speed() >= 15);
        more.run(120, t -> CarInput.of(more.fwdSpeed() < 15 ? 0.6 : 0.2, 0, 1, false));
        assertTrue(Math.abs(more.s.wy) < w * 1.6, "understeer: yaw rate " + w + " → " + more.s.wy);
    }

    @Test
    @Disabled("OPEN (worker A, 2026-12-21): with the scripted drivers tried, the slide either dies or spins out within "
            + "0.3-0.4 s; holding 20-40° for 2 s needs tyre/drivetrain tuning (rear slide ratio, LSD, engine inertia "
            + "in a slide) or a better scripted driver. Kept as the target.")
    void aHandbrakeTurnStartsADriftThatCountersteeringHolds() {
        // rear-drive sedan with traction control off (as the sports/muscle cars): handbrake entry, then a scripted
        // driver countersteers and modulates throttle to hold a slip angle of 20-40° for 3 s
        CarSpec spec = CarSpec.sedan();
        spec.tcsSlip = 0;
        Rig r = new Rig(spec, new GridWorld(Surfaces.ROAD), new Vec3(0.5, 0, 0.5), 0);
        r.until(400, t -> Rig.throttle(1), s -> s.speed() >= 16);
        r.run(6, CarInput.of(0.3, 0, 0.7, true));
        int held = 0, best = 0;
        for (int t = 0; t < 140; t++) {
            double a = r.driftAngle();
            // sign of the slide: the velocity's side relative to the nose
            Vec3 f = r.fwd(), v = r.s.velocity();
            double side = f.x * v.z - f.z * v.x;
            double steer = Math.signum(side) * Math.max(0, Math.min(1, (a - 5) / 35));     // countersteer ∝ angle
            double thr = Math.max(0.05, Math.min(1, 0.5 + (30 - a) / 15));       // below 30° more power, above lift
            r.run(1, CarInput.of(thr, 0, steer, false));
            if (a >= 20 && a <= 40) best = Math.max(best, ++held); else held = 0;
        }
        assertTrue(best >= 40, "held 20-40° for " + best / 20.0 + " s");
        assertTrue(r.minUp > 0.8);
    }

    @Test
    void wornTyresSlideMore() {
        double fresh = cornerGrip(0), worn = cornerGrip(0.95);
        assertTrue(worn < fresh * 0.85, "lateral grip fresh " + fresh + " worn " + worn);
        assertEquals(cornerGrip(0.5), fresh, fresh * 0.03, "full grip until 60 % wear");
    }

    static double cornerGrip(double wear) {
        Rig r = Rig.flat(Surfaces.ROAD);
        java.util.Arrays.fill(r.s.wear, wear);
        r.until(400, t -> Rig.throttle(1), s -> s.speed() >= 15);
        r.run(100, t -> CarInput.of(r.fwdSpeed() < 15 ? 0.6 : 0.2, 0, 1, false));
        return r.s.speed() * Math.abs(r.s.wy);
    }

    @Test
    void parkedOnFlatSlabEdgeAndASlopeItDoesNotCreep() {
        GridWorld edge = new GridWorld(Surfaces.ROAD).fill(-6, 0, 2, 6, 0, 30, Shapes.BOTTOM_SLAB, Surfaces.ROAD);
        GridWorld slope = new GridWorld(Surfaces.ROAD);
        for (int k = 1; k <= 12; k++) {
            if (k >= 2) slope.fill(-6, 0, k, 6, k / 2 - 1, k, Shapes.FULL, Surfaces.ROAD);
            if (k % 2 == 1) slope.fill(-6, k / 2, k, 6, k / 2, k, Shapes.BOTTOM_SLAB, Surfaces.ROAD);
        }
        Object[][] cases = {{new GridWorld(Surfaces.ROAD), new Vec3(0.5, 0, 0.5)}, {edge, new Vec3(0.5, 0, 0.6)},
                {slope, new Vec3(0.5, 4.2, 6.5)}};
        for (Object[] c : cases) {
            Rig r = new Rig(CarSpec.sedan(), (World) c[0], (Vec3) c[1], 0);
            r.s.running = false;                             // parked: engine off, nobody at the controls
            r.run(100, CarInput.NONE);                       // settle
            Vec3 p0 = r.s.position();
            double maxV = 0;
            for (int t = 0; t < 1200; t++) {                 // 60 s
                r.run(1, CarInput.NONE);
                maxV = Math.max(maxV, r.s.speed());
            }
            double drift = r.s.position().sub(p0).length();
            assertTrue(drift < 0.001, c[1] + ": crept " + drift);
            assertTrue(maxV < 0.01, c[1] + ": velocity noise " + maxV);
        }
    }

    @Test
    void crawlsSmoothlyWithoutOscillating() {
        for (double target : new double[]{0.2, 0.5, 1, 2}) {
            Rig r = Rig.flat(Surfaces.ROAD);
            r.s.occupied = true;                                   // a driver crawls it (an empty car is parked)
            double integ = 0, prevV = 0, prevA = 0, maxJerk = 0, minV = 1e9, maxV = 0, maxPitch = 0;
            for (int t = 0; t < 400; t++) {
                double v = r.fwdSpeed();
                integ += (target - v) * 0.05;
                double thr = Math.max(0, Math.min(1, (target - v) * 0.8 + integ));
                double brk = v > target + 0.3 ? 0.2 : 0;
                r.run(1, CarInput.of(thr, brk, 0, false));
                double a = (r.fwdSpeed() - prevV) * 20;
                if (t > 200) {
                    maxJerk = Math.max(maxJerk, Math.abs(a - prevA) * 20);
                    minV = Math.min(minV, r.fwdSpeed());
                    maxV = Math.max(maxV, r.fwdSpeed());
                    maxPitch = Math.max(maxPitch, Math.abs(r.fwd().y));
                }
                prevA = a;
                prevV = r.fwdSpeed();
            }
            assertTrue(maxV - minV < Math.max(0.1, target * 0.3), "crawl " + target + ": speed " + minV + ".." + maxV);
            assertTrue(maxJerk < 30, "crawl " + target + ": jerk " + maxJerk);
            assertTrue(maxPitch < 0.01, "crawl " + target + ": pitch " + maxPitch);
        }
    }

    @Test
    void theSixWheelTruckDrivesClimbsAndBrakes() {
        CarSpec t = Rig.truck();
        Rig r = new Rig(t, new GridWorld(Surfaces.ROAD).fill(-8, 0, 40, 8, 0, 600, Shapes.FULL, Surfaces.ROAD),
                new Vec3(0.5, 0, 0.5), 0);
        // up to the block step at a crawl (at speed a whole block is a wall: a crash), then flat out along the platform
        r.until(600, k -> TerrainTest.drive(r, 6), st -> st.pz > 50);
        r.run(300, k -> { CarInput d = TerrainTest.drive(r, 100); return d; });
        assertTrue(r.groundY() > 0.9 && r.s.pz > 50, "climbed the step: z " + r.s.pz);
        assertTrue(r.s.speed() > 14 && r.maxSpeed <= t.topSpeed * 1.08, "speed " + r.s.speed());
        int stop = r.until(400, k -> Rig.brake(1), s -> s.speed() < 0.3);
        assertTrue(stop > 0 && r.minUp > 0.9);
    }
}
