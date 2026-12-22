package fun.cuzzilla.smp.cars.physics;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Random;
import org.junit.jupiter.api.Test;

/** Nothing breaks the step: wild states, wild inputs, rough ground; and what a driverless car and a kerb at speed do. */
class StabilityTest {
    /** Rolling 1:2 slab ground with bumps, holes, walls and ponds, the same for a seed. */
    private static GridWorld rough(long seed) {
        Random r = new Random(seed);
        GridWorld w = new GridWorld(Surfaces.GRASS);
        for (int k = 0; k < 400; k++) {
            int x = r.nextInt(160) - 80, z = r.nextInt(160) - 80, a = 1 + r.nextInt(6), b = 1 + r.nextInt(6);
            if (Math.abs(x) < 6 && Math.abs(z) < 6) continue;
            switch (r.nextInt(6)) {
                case 0 -> w.fill(x, 0, z, x + a, 0, z + b, Shapes.FULL, Surfaces.GRASS);
                case 1, 2 -> w.fill(x, 0, z, x + a, 0, z + b, Shapes.BOTTOM_SLAB, Surfaces.ROAD);
                case 3 -> w.fill(x, 0, z, x, 2, z + b, Shapes.FULL, Surfaces.GRASS);
                case 4 -> w.fill(x, -1, z, x + a, -1, z + b, Shapes.EMPTY, 0);
                default -> w.fill(x, -1, z, x + a, -1, z + b, Shapes.EMPTY, 0)
                        .fluid(x, -1, z, x + a, -1, z + b, World.FLUID_WATER, 1);
            }
        }
        return w;
    }

    @Test
    void tenMinutesOfWildDrivingPerCarNeverBreaksAnything() {
        long ns = 0, ticks = 0;
        for (String id : Cars.IDS) {
            CarSpec spec = Cars.spec(id);
            CarSim sim = new CarSim(spec, Surfaces.standard());
            for (int seed = 0; seed < 4; seed++) {
                Random r = new Random(seed * 31L + id.hashCode());
                GridWorld w = rough(seed);
                CarState s = CarState.spawn(spec, new Vec3(0.5, 0, 0.5), r.nextInt(360), 1000);
                CarInput in = CarInput.NONE;
                for (int t = 0; t < 3000; t++) {
                    if (t % 20 == 0) in = CarInput.of(r.nextInt(4) > 0 ? 1 : 0, r.nextInt(5) == 0 ? 1 : 0,
                            r.nextInt(3) - 1, r.nextInt(6) == 0);
                    long t0 = System.nanoTime();
                    sim.tick(s, in, w);
                    ns += System.nanoTime() - t0;
                    ticks++;
                    String at = id + " seed " + seed + " tick " + t + " at " + s.position();
                    assertTrue(s.sane(spec), at + ": sane: " + why(s));
                    assertTrue(sim.maxPenetration(s, w) < 0.3, at + ": inside a block by " + sim.maxPenetration(s, w));
                    assertTrue(s.speed() < spec.topSpeed * 1.25, at + ": speed " + s.speed());
                }
            }
        }
        System.out.printf("cost per car-tick (6 substeps, rough ground): %.0f us%n", ns / 1e3 / ticks);
    }

    @Test
    void anyFiniteStateStepsInBoundedTimeWithoutNaN() {
        CarSpec spec = CarSpec.sedan();
        CarSim sim = new CarSim(spec, Surfaces.standard());
        GridWorld w = rough(7);
        Random r = new Random(99);
        for (int k = 0; k < 3000; k++) {
            CarState s = CarState.spawn(spec, new Vec3(0.5, 0, 0.5), 0, 5);
            double big = Math.pow(10, r.nextInt(12) - 2);
            s.px = r.nextGaussian() * Math.min(big, 1e7); s.py = r.nextGaussian() * Math.min(big, 1e5); s.pz = r.nextGaussian() * big;
            s.qw = r.nextGaussian() * big; s.qx = r.nextGaussian(); s.qy = r.nextGaussian() * big; s.qz = r.nextGaussian();
            s.vx = r.nextGaussian() * big; s.vy = r.nextGaussian() * big; s.vz = r.nextGaussian() * big;
            s.wx = r.nextGaussian() * big; s.wy = r.nextGaussian() * big; s.wz = r.nextGaussian() * big;
            for (int i = 0; i < 4; i++) {
                s.spin[i] = r.nextGaussian() * big; s.compression[i] = r.nextGaussian() * big; s.wear[i] = r.nextGaussian();
            }
            s.steer = r.nextGaussian() * big; s.engineSpeed = r.nextGaussian() * big; s.gear = r.nextInt(400) - 200;
            s.shiftTimer = r.nextGaussian() * big; s.fuel = r.nextGaussian() * big;
            s.powerScale = r.nextGaussian() * big; s.topSpeedScale = r.nextGaussian() * big;
            CarInput in = CarInput.unpack(r.nextInt());
            long t0 = System.nanoTime();
            for (int t = 0; t < 5; t++) sim.tick(s, in, w);
            long ms = (System.nanoTime() - t0) / 1_000_000;
            assertTrue(ms < 250, "case " + k + ": " + ms + " ms");
            assertTrue(s.sane(spec), "case " + k + ": sane afterwards: " + why(s));
        }
    }

    @Test
    void aDriverlessCarCoastsToAStopAndHolds() {
        for (double slope : new double[]{0, 1}) {
            GridWorld w = new GridWorld(Surfaces.ROAD);
            // flat, or down a 1:4 slab road
            if (slope > 0) for (int k = 0; k < 40; k++)
                w.fill(-20, -10, 4 * (39 - k) - 160, 20, -1, 4 * (39 - k) - 157, Shapes.FULL, Surfaces.ROAD);
            Rig r = new Rig(Cars.spec("vandal"), w, new Vec3(0.5, 0, 0.5), 0);
            r.until(800, t -> TerrainTest.drive(r, 26), s -> r.fwdSpeed() > 25.5);
            double v0 = r.fwdSpeed();
            r.s.running = false;
            r.run(20, CarInput.NONE);
            assertTrue(v0 - r.fwdSpeed() > 0.3 && v0 - r.fwdSpeed() < 5, "gentle: " + v0 + " to " + r.fwdSpeed());
            int stop = r.until(1200, t -> CarInput.NONE, s -> s.speed() < 0.02);
            assertTrue(stop > 0, "it stops");
            Vec3 at = r.s.position();
            r.run(400, CarInput.NONE);
            assertTrue(r.s.position().sub(at).length() < 0.05, "and holds");
        }
    }

    @Test
    void everyPlausibleMassAndInertiaStandsStillAndSleeps() {
        GridWorld flat = new GridWorld(Surfaces.ROAD), slope = CarsTest.slabHill();
        String[] ids = Cars.IDS;
        int slowest = 0;
        String slowestCase = "";
        for (String id : ids) for (double mass : new double[]{0.4, 1, 3}) for (double inertia : new double[]{0.3, 0.5, 1, 3})
            for (boolean hill : new boolean[]{false, true}) {
                CarSpec c = Cars.spec(id);
                c.mass *= mass;
                c.inertiaX *= mass * inertia; c.inertiaY *= mass * inertia; c.inertiaZ *= mass * inertia;
                for (CarSpec.Wheel w : c.wheels) { w.spring *= mass; w.damper *= mass; }
                CarSim sim = new CarSim(c, Surfaces.standard());
                CarState s = CarState.spawn(c, new Vec3(0.5, 0.05, 0.5), 0, 10);
                if (hill) {                                     // parked on the 1:2 slab road, nose up, on its wheels
                    Quat q = Quat.axisAngle(Vec3.LEFT, -StrictMath.atan(0.5));
                    Vec3 origin = new Vec3(0.5, 1.5 + 0.03, 12);   // the slope's surface is y = (z - 9) / 2
                    s.setRotation(q);
                    s.setPosition(origin.add(q.rotate(c.comOffset().add(new Vec3(0, c.originHeight, 0)))));
                }
                s.running = false;
                String what = id + " mass x" + mass + " inertia x" + inertia + (hill ? " on a slab slope" : " on the flat");
                int slept = -1, flips = 0;
                double wz = 0, wx = 0;
                int run = 0;
                for (int k = 0; k < 6 * 400 && slept < 0; k++) {
                    sim.substep(s, CarInput.NONE, hill ? slope : flat);
                    if (k > 6 * 60) {
                        // a slow rocking on the springs is fine; a rate that turns round every substep is not
                        boolean turned = s.wz * wz < 0 && Math.min(Math.abs(s.wz), Math.abs(wz)) > 0.005
                                || s.wx * wx < 0 && Math.min(Math.abs(s.wx), Math.abs(wx)) > 0.005;
                        run = turned && s.speed() < 0.1 ? run + 1 : 0;
                        flips = Math.max(flips, run);
                    }
                    wz = s.wz;
                    wx = s.wx;
                    if (s.asleep) slept = k / 6;
                }
                if (slept > slowest) {
                    slowest = slept;
                    slowestCase = what;
                }
                assertTrue(slept >= 0, what + ": asleep within 20 s, still at " + s.velocity() + " " + s.angularVelocity());
                // two in a row happen on a light car resting on its belly (body contacts); never a sustained shake
                assertTrue(flips <= 2, what + ": shakes, " + flips + " reversals in a row");
                assertTrue(s.rotation().rotate(Vec3.UP).y > 0.8, what + ": upright");
            }
        System.out.println("slowest to sleep: " + slowestCase + ", " + slowest / 20.0 + " s");
    }

    @Test
    void overASlabThenABlockAtSpeedIsNoCatapult() {
        for (String id : new String[]{"vandal", "diplomat", "crocodile"}) for (double v : new double[]{5, 15, 25}) {
            CarSpec spec = Cars.spec(id);
            GridWorld w = new GridWorld(Surfaces.ROAD).fill(-20, 0, 80, 20, 0, 80, Shapes.BOTTOM_SLAB, Surfaces.ROAD)
                    .fill(-20, 0, 81, 20, 0, 300, Shapes.FULL, Surfaces.ROAD);
            Rig r = new Rig(spec, w, new Vec3(0.5, 0, 0.5), 0);
            double cruise = Math.min(v, spec.topSpeed - 1);
            r.until(900, t -> TerrainTest.drive(r, cruise), s -> s.pz > 74);
            r.s.running = false;                              // coasting: no engine work (idle creep would add energy)
            double y0 = r.s.py, e0 = energy(r), peak = 0, e = 0;
            for (int t = 0; t < 80; t++) {
                r.run(1, CarInput.NONE);
                peak = Math.max(peak, r.s.py - y0);
                e = Math.max(e, energy(r));
            }
            String at = id + " at " + cruise + ": peak " + peak + ", energy " + e0 + " to " + e;
            assertTrue(peak < 2.0, at);                         // the platform is 1 up: under a block of air
            assertTrue(e <= e0 * 1.01, at);
            assertTrue(r.minUp > 0.6, at);
        }
    }

    private static String why(CarState s) {
        return "rpm " + s.rpm() + " gear " + s.gear + " fuel " + s.fuel + " w " + s.angularVelocity().length() + " v " + s.speed()
                + " q " + (s.qw * s.qw + s.qx * s.qx + s.qy * s.qy + s.qz * s.qz) + " p " + s.position() + " steer " + s.steer
                + " spin " + java.util.Arrays.toString(s.spin) + " comp " + java.util.Arrays.toString(s.compression)
                + " wear " + java.util.Arrays.toString(s.wear) + " timers " + s.shiftTimer + " " + s.reverseTimer + " " + s.crankTimer
                + " scales " + s.powerScale + " " + s.topSpeedScale;
    }

    private static double energy(Rig r) {
        return 0.5 * r.s.speed() * r.s.speed() + r.spec.gravity * r.s.py;
    }
}
