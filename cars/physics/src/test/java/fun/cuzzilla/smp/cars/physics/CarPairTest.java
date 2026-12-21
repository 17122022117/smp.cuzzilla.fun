package fun.cuzzilla.smp.cars.physics;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

/** Parked and pushed cars, and two cars against each other. */
class CarPairTest {
    private static final GridWorld FLAT = new GridWorld(Surfaces.ROAD);

    /** Two cars in one world: a at the origin facing +z, b somewhere ahead. */
    private static final class Two {
        final CarSim sa, sb;
        final CarState a, b;
        final CarPair pair;
        final World world;
        double maxOverlap;

        Two(CarSpec ca, CarSpec cb, Vec3 at, double yaw, World w) {
            sa = new CarSim(ca, Surfaces.standard());
            sb = new CarSim(cb, Surfaces.standard());
            a = CarState.spawn(ca, new Vec3(0, 0, 0), 0, 50);
            b = CarState.spawn(cb, at, yaw, 50);
            b.running = false;
            a.occupied = true;
            pair = new CarPair(ca, cb);
            world = w;
        }

        void tick(CarInput ia) { pair.tick(sa, a, ia, sb, b, CarInput.NONE, world); }

        double energy() { return energy(a, sa.spec()) + energy(b, sb.spec()); }

        static double energy(CarState s, CarSpec c) {
            Vec3 w = s.rotation().unrotate(s.angularVelocity()), i = c.inertia();
            return 0.5 * c.mass * s.speed() * s.speed() + 0.5 * (i.x * w.x * w.x + i.y * w.y * w.y + i.z * w.z * w.z)
                    + c.mass * c.gravity * s.py;
        }
    }

    @Test
    void anEmptyCarIsParkedUntilThePushBeatsItsTyres() {
        CarSpec spec = CarSpec.sedan();
        Rig held = new Rig(FLAT);
        held.s.running = false;
        for (int t = 0; t < 100; t++) held.sim.tick(held.s, CarInput.NONE, held.world, new Vec3(0, 0, spec.mass * 4));
        assertTrue(held.s.pz < Rig.flat(Surfaces.ROAD).s.pz + 0.05, "a shove doesn't move a parked car: " + held.s.pz);
        Rig slides = new Rig(FLAT);
        slides.s.running = false;
        double z0 = slides.s.pz;
        for (int t = 0; t < 40; t++) slides.sim.tick(slides.s, CarInput.NONE, slides.world, new Vec3(0, 0, spec.mass * 14));
        assertTrue(slides.s.pz - z0 > 3, "a push beyond its grip slides it: " + (slides.s.pz - z0));
        slides.run(600, CarInput.NONE);
        assertTrue(slides.s.speed() < 0.01, "and it parks again");
    }

    @Test
    void aCarWithAnIdleDriverRollsWhenPushedAndHoldsOnAHill() {
        CarSpec spec = CarSpec.sedan();
        for (boolean engine : new boolean[]{true, false}) {
            Rig r = new Rig(FLAT);
            r.s.occupied = true;
            r.s.running = engine;
            double z0 = r.s.pz;
            for (int t = 0; t < 60; t++) r.sim.tick(r.s, CarInput.NONE, r.world, new Vec3(0, 0, spec.mass));
            assertTrue(r.s.pz - z0 > 2, "a gentle push rolls it (engine " + engine + "): " + (r.s.pz - z0));
        }
        Rig hill = CarsTest.at(spec, CarsTest.slabHill());
        hill.s.occupied = true;
        hill.until(400, t -> TerrainTest.drive(hill, 5), s -> s.pz > 14);
        hill.until(100, t -> new CarInput(0, 255, 0, false), s -> s.speed() < 0.05);
        Vec3 at = hill.s.position();
        hill.run(200, CarInput.NONE);                            // hands off: hill hold
        assertTrue(hill.s.position().sub(at).length() < 0.15, "holds on a 1:2 road: " + hill.s.position().sub(at));
        for (int t = 0; t < 40; t++) hill.sim.tick(hill.s, CarInput.NONE, hill.world, new Vec3(0, 0, -spec.mass * 3));
        assertTrue(at.z - hill.s.pz > 0.5, "but a push still moves it: " + (at.z - hill.s.pz));
    }

    @Test
    void aSedanShovesAnEqualSedanSmoothly() {
        for (boolean driver : new boolean[]{true, false}) {
            CarSpec c = CarSpec.sedan();
            Two w = new Two(c, c, new Vec3(0, 0, 5), 0, FLAT);
            w.b.occupied = driver;
            double prev = 0, worst = 0;
            int contact = -1;
            for (int t = 0; t < 200; t++) {
                w.tick(new CarInput(170, 0, 0, false));
                if (contact < 0 && w.b.vz > 0.2) contact = t;
                if (contact >= 0 && t > contact + 20 && t < contact + 80) worst = Math.max(worst, Math.abs(w.b.vz - prev));
                if (contact >= 0 && t > contact + 20 && t < contact + 80)
                    assertTrue(w.b.vz - prev > -0.15, "driver " + driver + " tick " + t + ": no pulses " + prev + " to " + w.b.vz);
                prev = w.b.vz;
            }
            System.out.printf("shove, driver %b: contact at tick %d, speeds %.2f / %.2f, largest step %.3f m/s per tick%n",
                    driver, contact, w.a.vz, w.b.vz, worst);
            assertTrue(contact >= 0 && w.b.vz > 3, "it moves the other car: " + w.b.vz);
            assertTrue(worst < 0.8, "smoothly: " + worst);
        }
    }

    @Test
    void aTruckShovesAQuadAndAnAngleTurnsTheOther() {
        Two t = new Two(Cars.spec("longhauler"), Cars.spec("quad"), new Vec3(0, 0, 9), 0, FLAT);
        for (int k = 0; k < 45; k++) t.tick(new CarInput(200, 0, 0, false));
        assertTrue(t.b.vz > 3 && t.b.vz > t.a.vz - 1, "the quad goes with the truck: " + t.b.vz + " / " + t.a.vz);
        assertTrue(t.b.rotation().rotate(Vec3.UP).y > 0.5, "on its wheels");

        CarSpec c = CarSpec.sedan();
        Two s = new Two(c, c, new Vec3(1.1, 0, 6), 0, FLAT);     // it is 1.1 to the left: hit off its centre
        s.a.vz = 8;
        for (int i = 0; i < 4; i++) s.a.spin[i] = 8 / c.wheels[i].radius;
        double yaw = 0;
        for (int k = 0; k < 40; k++) { s.tick(CarInput.NONE); yaw = Math.max(yaw, Math.abs(s.b.rotation().rotate(Vec3.FORWARD).x)); }
        assertTrue(yaw > 0.03 && yaw < 0.95, "an off-centre hit turns it: " + yaw);
    }

    @Test
    void crashesNeverGainEnergyOrTunnel() {
        String[] ids = {"vandal", "longhauler", "quad", "hippo", "crocodile"};
        for (String x : ids) for (String y : ids) for (double closing : new double[]{3, 12, 30})
            for (double side : new double[]{0, 0.8}) for (double yaw : new double[]{0, 90, 180, 37}) {
                CarSpec ca = Cars.spec(x), cb = Cars.spec(y);
                Two w = new Two(ca, cb, new Vec3(side, 0, 14), yaw, FLAT);
                w.a.vz = closing;
                for (int i = 0; i < w.a.wheels; i++) w.a.spin[i] = closing / ca.wheels[i].radius;
                w.a.running = false;
                String what = x + " into " + y + " at " + closing + " side " + side + " yaw " + yaw;
                int since = -1;
                double deepest = 0;
                for (int k = 0; k < 720; k++) {
                    w.sa.substep(w.a, CarInput.NONE, FLAT);
                    w.sb.substep(w.b, CarInput.NONE, FLAT);
                    double before = w.energy();
                    boolean hit = w.pair.solve(w.a, w.b);
                    if (hit && since < 0) since = k;
                    deepest = Math.max(deepest, w.pair.overlap);
                    if (hit) assertTrue(w.energy() <= before * 1.0005 + 60, what + ": energy " + before + " to " + w.energy());
                }
                assertTrue(w.a.sane(ca) && w.b.sane(cb), what);
                // at 30 m/s side-on a truck rides up over a low body or meets another truck's side for a moment (up to 0.9
                // deep), then it's out again: never through
                assertTrue(deepest < 1.0 && w.pair.overlap < 0.15, what + ": overlap " + deepest + ", at the end " + w.pair.overlap);
            }
    }

    @Test
    void aCarPinnedAgainstAWallStaysOutOfItAndRunsAreIdentical() {
        GridWorld wall = new GridWorld(Surfaces.ROAD).fill(-20, 0, 12, 20, 3, 14, Shapes.FULL, Surfaces.ROAD);
        CarSpec c = CarSpec.sedan();
        byte[][] end = new byte[2][];
        for (int run = 0; run < 2; run++) {
            Two w = new Two(c, c, new Vec3(0, 0, 5.5), 0, wall);
            for (int t = 0; t < 300; t++) {
                w.tick(new CarInput(255, 0, 0, false));
                assertTrue(w.sb.maxPenetration(w.b, wall) < 0.1, "tick " + t + ": in the wall " + w.sb.maxPenetration(w.b, wall));
            }
            assertTrue(w.a.pz < w.b.pz && w.b.pz < 12, "still behind it: " + w.a.pz + " " + w.b.pz);
            end[run] = w.b.encode();
        }
        assertArrayEquals(end[0], end[1]);
    }
}
