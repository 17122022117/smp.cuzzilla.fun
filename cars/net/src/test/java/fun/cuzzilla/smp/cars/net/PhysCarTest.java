package fun.cuzzilla.smp.cars.net;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fun.cuzzilla.smp.cars.physics.CarModifiers;
import org.junit.jupiter.api.Test;

/** The adapter over the real physics core: what the net layer relies on, pinned to the core's API (not to how it drives). */
class PhysCarTest {
    private static PhysCar driven() {
        PhysCar c = Bench.car(new Bench.World(), 0, 0, 0);
        c.engine(true);
        return c;
    }

    private static void run(PhysCar c, int steps, int input) {
        for (int i = 0; i < steps; i++) {
            c.step(input);
        }
    }

    @Test void resumingFromTheExactBytesGivesTheSameBitsForever() {
        PhysCar a = driven();
        run(a, 300, CarInput.pack(1, 0, 0.4, 0));
        PhysCar b = Bench.client(new Bench.World(), Bench.sedan(), a.save());
        for (int i = 0; i < 600; i++) {
            int in = CarInput.pack(i < 300 ? 1 : 0, i < 300 ? 0 : 1, Math.sin(i / 40.0), i % 200 > 180 ? CarInput.HANDBRAKE : 0);
            a.step(in);
            b.step(in);
        }
        assertArrayEquals(a.save(), b.save());
        assertTrue(a.save().length <= Net.MAX_EXACT);
    }

    @Test void hornLightsAndDoorsNeverReachTheSimulation() {
        PhysCar a = driven(), b = driven();
        run(a, 240, CarInput.pack(0.7, 0, -0.2, 0));
        run(b, 240, CarInput.pack(0.7, 0, -0.2, CarInput.HORN | CarInput.LIGHTS | CarInput.DOORS));
        assertArrayEquals(a.save(), b.save());
    }

    @Test void theFrameIsMinecrafts() {
        PhysCar c = driven();
        run(c, 360, CarInput.pack(1, 0, 0, 0));
        CarView v = Bench.view(c);
        assertTrue(v.pz > 5 && Math.abs(v.px) < 0.05, "throttle drives towards +z: " + v.px + " " + v.pz);
        run(c, 120, CarInput.pack(0.5, 0, 1, 0));                 // steer right
        c.view(v);
        assertTrue(v.px < -0.2, "steering right goes to -x (+x is the driver's left): " + v.px);
        assertTrue(v.steer > 0, "steer is right-positive");
        assertEquals(4, v.wheels);
        assertTrue((v.flags & PhysCar.RUNNING) != 0 && v.rpm > 500 && v.gear >= 1);
    }

    @Test void aClaimedStateNeverBringsItsOwnFuelWearOrClock() {
        PhysCar server = driven(), cheat = driven();
        run(server, 120, CarInput.pack(1, 0, 0, 0));
        run(cheat, 126, CarInput.pack(1, 0, 0, 0));
        CarModifiers m = CarModifiers.of(cheat.state());
        m.fuel = 900;                                    // (as much as the core's own sanity check lets through)
        m.powerScale = 3;
        m.topSpeedScale = 3;
        m.wear[0] = 0;
        cheat.mods(PhysCar.modsBlob(m, true, 1));
        double fuel = server.state().fuel, wear = server.state().wear[0];
        long steps = server.state().steps;
        server.loadMotion(cheat.save());
        assertEquals(fuel, server.state().fuel, 0);
        assertEquals(wear, server.state().wear[0], 0);
        assertEquals(1, server.state().powerScale, 0);
        assertEquals(1, server.state().topSpeedScale, 0);
        assertEquals(steps, server.state().steps);
        assertEquals(cheat.state().pz, server.state().pz, 0, "the motion is the claim's");
    }

    @Test void aModsBlobSetsOnlyWhatItsMaskNames() {
        PhysCar c = driven();
        run(c, 240, CarInput.pack(1, 0, 0, 0));
        double fuel = c.state().fuel;
        double[] wear = c.state().wear.clone();
        CarModifiers m = CarModifiers.of(c.state());
        m.topSpeedScale = 0.5;
        m.fuel = 3;
        java.util.Arrays.fill(m.wear, 0.25);
        c.mods(PhysCar.modsBlob(m, false, 0b0100));
        assertEquals(0.5, c.state().topSpeedScale, 0);
        assertEquals(fuel, c.state().fuel, 0);
        for (int i = 0; i < 4; i++) {
            assertEquals(i == 2 ? 0.25 : wear[i], c.state().wear[i], 0);
        }
        c.mods(PhysCar.modsBlob(m, true, 0));
        assertEquals(3, c.state().fuel, 0);
    }

    @Test void aModsBlobWithAnyNumberThatIsNotFiniteIsRefused() {
        PhysCar c = driven();
        byte[] before = c.save();
        int wheels = c.state().wheels;
        for (double bad : new double[] {Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
            for (int f = 0; f < 3 + wheels; f++) {
                CarModifiers m = CarModifiers.of(c.state());
                switch (f) {
                    case 0 -> m.powerScale = bad;
                    case 1 -> m.topSpeedScale = bad;
                    case 2 -> m.fuel = bad;
                    default -> m.wear[f - 3] = bad;
                }
                for (int mask : new int[] {0, (1 << wheels) - 1}) {      // named by the mask or not
                    assertThrows(IllegalArgumentException.class, () -> c.mods(PhysCar.modsBlob(m, mask != 0, mask)));
                }
            }
        }
        CarModifiers ok = CarModifiers.of(c.state());
        assertThrows(IllegalArgumentException.class, () -> c.mods(PhysCar.modsBlob(ok, false, 1 << wheels)), "a wheel it has not");
        assertThrows(IllegalArgumentException.class, () -> c.mods(ok.encode()), "no mask");
        assertArrayEquals(before, c.save(), "a refused blob changes nothing");
    }

    @Test void anEmptyTankStopsTheEngineOnBothSides() {
        PhysCar c = driven();
        run(c, 240, CarInput.pack(1, 0, 0, 0));
        c.mods(Bench.emptyTank(c));
        run(c, 12, CarInput.pack(1, 0, 0, 0));
        assertFalse(c.state().running);
        c.engine(true);
        assertFalse(c.state().running, "no fuel, no start");
    }

    @Test void aParkedCarPushedByHandRollsAtWalkingPaceAndStopsWhenLetGo() {
        CarServer server = new CarServer(new CarServer.Host() {
            @Override public void send(long player, byte[] msg) { }
            @Override public void moved(int car, CarView s) { }
            @Override public void crash(int a, int b, double impulse, double closing) { }
            @Override public void seat(long player, int car, int seat) { }
        });
        PhysCar sim = Bench.car(new Bench.World(), 0, 0, 0);
        server.add(1, PhysCar.netSpec(sim.spec()), sim, Bench.view(sim), 0);
        CarServer.Car c = server.car(1);
        long t = 0;
        for (; t < 2000; t += 50) {
            server.tick(t);
        }
        double z0 = c.now.pz;
        for (; t < 7000; t += 50) {
            sim.push(0, 0, 1450 * Math.max(0, Math.min(2.5, (1.5 - c.now.vz) * 5)));
            server.pushed(1, t);
            server.tick(t);
        }
        assertTrue(c.now.vz > 0.8 && c.now.vz < 1.6, "walking pace: " + c.now.vz);
        assertTrue(c.now.pz - z0 > 3, "moved " + (c.now.pz - z0));
        sim.push(0, 0, 0);
        double z1 = c.now.pz;
        for (; t < 12000; t += 50) {
            server.tick(t);
        }
        assertTrue(c.now.atRest() && c.now.pz - z1 < 0.5, "let go: rolled on " + (c.now.pz - z1));
    }

    @Test void garbageIsRefused() {
        PhysCar c = driven();
        byte[] good = c.save();
        assertThrows(IllegalArgumentException.class, () -> c.load(new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> c.load(new byte[good.length - 1]));
        byte[] nan = good.clone();
        for (int i = 2; i < 10; i++) {
            nan[i] = (byte) 0xff;                                 // px = NaN
        }
        assertThrows(IllegalArgumentException.class, () -> c.load(nan));
        assertThrows(IllegalArgumentException.class, () -> c.loadMotion(nan));
        assertThrows(IllegalArgumentException.class, () -> c.mods(new byte[3]));
        java.util.Random r = new java.util.Random(5);
        for (int i = 0; i < 20000; i++) {                         // random damage: refused or loaded, never anything else
            byte[] b = good.clone();
            for (int k = 0; k < 1 + r.nextInt(4); k++) {
                b[r.nextInt(b.length)] = (byte) r.nextInt(256);
            }
            try {
                c.loadMotion(b);
                c.step(0);
            } catch (IllegalArgumentException expected) {
                // fine
            }
        }
        c.load(good);
        assertArrayEquals(good, c.save());
    }

    @Test void theNetSpecComesFromThePhysicsSpec() {
        CarSpec n = PhysCar.netSpec(Bench.sedan());
        fun.cuzzilla.smp.cars.physics.CarSpec p = Bench.sedan();
        assertEquals(p.mass, n.mass, 0);
        assertEquals(p.maxSpeed(), n.maxSpeed, 0);
        assertEquals(p.maxAccel(), n.maxAccel, 0);
        assertEquals(p.maxAngular(), n.maxAngVel, 0);
        assertEquals(2.1, n.hz + n.cz, 1e-9);
        assertTrue(Bench.spec().length <= Net.MAX_SPEC, "spec bytes " + Bench.spec().length);
    }

    /**
     * One press is one gear, however long it is held: also when the picture hangs while the button is down, or the line
     * is silent. The steps filled in meanwhile let go of the pedals; when they let go of the shift button too, the same
     * press counted again afterwards, and the car was two gears up (a browser test saw it now and then, 2026-12-28).
     */
    @Test void aHeldShiftButtonIsOnePressAcrossAHangOrASilentLine() {
        for (int up : new int[]{CarInput.SHIFT_UP, CarInput.SHIFT_DOWN}) {
            for (boolean hang : new boolean[]{true, false}) {
                PhysCar car = driven();
                Predictor p = new Predictor(1, 1, car, PhysCar.netSpec(Bench.sedan()), 0, 0, car.save());
                int gas = CarInput.pack(1, 0, 0, CarInput.MANUAL), held = gas | up;
                double now = 0;
                boolean first = up == CarInput.SHIFT_UP;
                // up: from first. Down: from third, slow enough that second and first both fit
                for (int tapped = 0; tapped < (first ? 0 : 2); tapped++) {
                    now = drive(p, now, 1.5, gas, true);
                    now = drive(p, now, 0.1, gas | CarInput.SHIFT_UP, true);
                    now = drive(p, now, 1, gas, true);
                }
                now = drive(p, now, first ? 2 : 0.1, first ? gas : CarInput.pack(0, 0, 0, CarInput.MANUAL), true);
                if (!first) held = CarInput.pack(0, 0.3, 0, CarInput.MANUAL) | up;
                int gear = car.state().gear;
                assertEquals(first ? 1 : 3, gear, "set up");
                now = drive(p, now, 0.4, held, true);
                int one = gear + (first ? 1 : -1);
                assertEquals(one, car.state().gear, "one press, one gear");
                if (hang) now += 0.9;                                  // one frame of 0.9 s
                else now = drive(p, now, 1.2, held, false);
                now = drive(p, now, 0.6, held, true);
                assertEquals(one, car.state().gear, (first ? "up" : "down") + ", still the same press after " + (hang ? "a hang" : "a silent line"));
                int let = held & ~up;
                now = drive(p, now, 0.2, let, true);
                now = drive(p, now, 0.4, let | CarInput.SHIFT_UP, true);
                assertEquals(one + 1, car.state().gear, "and a new press counts");
            }
        }
    }

    private static double drive(Predictor p, double now, double seconds, int input, boolean heard) {
        for (double end = now + seconds; now < end; now += 1 / 60.0) {
            if (heard) p.heard(now);
            p.advance(now, input);
            while (p.poll() != null) { }
        }
        return now;
    }
}
