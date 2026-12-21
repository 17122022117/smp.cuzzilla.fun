package fun.cuzzilla.smp.cars.net;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class CarCodecTest {
    private static CarView random(Random r) {
        CarView s = new CarView();
        s.seq = r.nextInt();
        s.px = (r.nextDouble() - 0.5) * 6e7;             // the whole world border
        s.py = -64 + r.nextDouble() * 384;
        s.pz = (r.nextDouble() - 0.5) * 6e7;
        double[] q = {r.nextGaussian(), r.nextGaussian(), r.nextGaussian(), r.nextGaussian()};
        M.normalize(q);
        s.qx = q[0];
        s.qy = q[1];
        s.qz = q[2];
        s.qw = q[3];
        s.vx = (r.nextDouble() - 0.5) * 80;
        s.vy = (r.nextDouble() - 0.5) * 80;
        s.vz = (r.nextDouble() - 0.5) * 80;
        s.wx = (r.nextDouble() - 0.5) * 20;
        s.wy = (r.nextDouble() - 0.5) * 20;
        s.wz = (r.nextDouble() - 0.5) * 20;
        s.steer = (r.nextDouble() - 0.5) * 1.6;
        s.wheels = 2 + r.nextInt(Net.MAX_WHEELS - 1);
        for (int i = 0; i < s.wheels; i++) {
            s.compression[i] = r.nextDouble() * 0.5;
            s.spin[i] = (r.nextDouble() - 0.5) * 300;
        }
        s.rpm = r.nextInt(9000);
        s.gear = r.nextInt(8) - 1;
        s.flags = r.nextInt(256);
        s.input = r.nextInt();
        return s;
    }

    private static void assertClose(CarView a, CarView b) {
        assertEquals(a.px, b.px, CarCodec.POS_ERR + 1e-12);
        assertEquals(a.py, b.py, CarCodec.POS_ERR + 1e-12);
        assertEquals(a.pz, b.pz, CarCodec.POS_ERR + 1e-12);
        assertTrue(M.angle(a.qx, a.qy, a.qz, a.qw, b.qx, b.qy, b.qz, b.qw) < CarCodec.ROT_ERR, "rotation");
        assertEquals(a.vx, b.vx, CarCodec.VEL_ERR + 1e-12);
        assertEquals(a.vy, b.vy, CarCodec.VEL_ERR + 1e-12);
        assertEquals(a.vz, b.vz, CarCodec.VEL_ERR + 1e-12);
        assertEquals(a.wx, b.wx, CarCodec.ANG_ERR + 1e-12);
        assertEquals(a.wy, b.wy, CarCodec.ANG_ERR + 1e-12);
        assertEquals(a.wz, b.wz, CarCodec.ANG_ERR + 1e-12);
        assertEquals(a.steer, b.steer, 0.5 / 16384 + 1e-12);
        assertEquals(a.wheels, b.wheels);
        for (int i = 0; i < a.wheels; i++) {
            assertEquals(a.compression[i], b.compression[i], 0.5 / 510 + 1e-12);
            assertEquals(a.spin[i], b.spin[i], 0.5 / 64 + 1e-12);
        }
        assertEquals(a.rpm, b.rpm, 0.5);
        assertEquals(a.gear, b.gear);
        assertEquals(a.flags, b.flags);
    }

    @Test void stateSurvivesTheWireWithinItsRounding() {
        Random r = new Random(1);
        for (int i = 0; i < 20000; i++) {
            CarView s = random(r), back = new CarView();
            Wire.Out o = new Wire.Out();
            CarCodec.writeView(o, s);
            assertEquals(38 + 3 * s.wheels, o.size());
            CarCodec.readView(new Wire.In(o.bytes()), back);
            assertClose(s, back);
        }
    }

    @Test void aStateThatWentThroughOnceGoesThroughUnchanged() {
        Random r = new Random(2);
        for (int i = 0; i < 2000; i++) {
            Wire.Out o = new Wire.Out();
            CarCodec.writeView(o, random(r));
            byte[] first = o.bytes();
            CarView back = new CarView();
            CarCodec.readView(new Wire.In(first), back);
            Wire.Out again = new Wire.Out();
            CarCodec.writeView(again, back);
            assertArrayEquals(first, again.bytes());     // relaying never drifts
        }
    }

    @Test void outOfRangeValuesClampInsteadOfWrapping() {
        CarView s = new CarView(), back = new CarView();
        s.vx = 500;
        s.vy = -500;
        s.wy = 100;
        s.py = 5000;
        s.rpm = 1e6;
        s.spin[0] = -9999;
        Wire.Out o = new Wire.Out();
        CarCodec.writeView(o, s);
        CarCodec.readView(new Wire.In(o.bytes()), back);
        assertEquals(32767 / 256.0, back.vx, 1e-9);
        assertEquals(-128, back.vy, 1e-9);
        assertEquals(32767 / 1024.0, back.wy, 1e-9);
        assertEquals(0x7fffff / 4096.0, back.py, 1e-9);
        assertEquals(65535, back.rpm);
        assertEquals(-512, back.spin[0], 1e-9);
    }

    @Test void everyMessageRoundTrips() {
        Random r = new Random(3);
        for (int i = 0; i < 500; i++) {
            CarCodec.StateMsg m = new CarCodec.StateMsg(), b = new CarCodec.StateMsg();
            m.car = r.nextInt(100000);
            m.epoch = r.nextInt(256);
            m.ack = r.nextInt(256);
            m.mods = r.nextInt(256);
            m.contact = r.nextInt(3) == 0 ? r.nextInt(5000) : 0;
            m.runs = r.nextInt(CarCodec.MAX_RUNS + 1);
            for (int k = 0; k < m.runs; k++) {
                m.runSteps[k] = 1 + r.nextInt(255);
                m.runInputs[k] = r.nextInt();
            }
            m.seq = r.nextInt();
            m.exact = new byte[r.nextInt(300)];
            r.nextBytes(m.exact);
            Wire.In in = new Wire.In(CarCodec.state(m));
            assertEquals(Net.C_STATE, in.u8());
            CarCodec.readReport(in, b);
            assertEquals(0, in.left());
            assertEquals(m.car, b.car);
            assertEquals(m.epoch, b.epoch);
            assertEquals(m.ack, b.ack);
            assertEquals(m.mods, b.mods);
            assertEquals(m.contact, b.contact);
            assertEquals(m.seq, b.seq);
            assertEquals(m.runs, b.runs);
            assertEquals(m.covered(), b.covered());
            for (int k = 0; k < m.covered(); k += 37) {
                assertEquals(m.inputAt(k), b.inputAt(k));
            }
            assertArrayEquals(m.exact, b.exact);

            CarView s = random(r);
            CarCodec.Snap snap = new CarCodec.Snap();
            in = new Wire.In(CarCodec.snap(m.car, 7, Net.SNAP_SERVER, s));
            assertEquals(Net.S_SNAP, in.u8());
            CarCodec.readSnap(in, snap);
            assertEquals(0, in.left());
            assertEquals(m.car, snap.car);
            assertEquals(7, snap.track);
            assertEquals(s.seq, snap.state.seq);
            assertEquals(s.input, snap.state.input);
            assertClose(s, snap.state);

            CarCodec.Correct c = new CarCodec.Correct();
            in = new Wire.In(CarCodec.correct(m.car, 3, 200, Net.WHY_CRASH, s.seq, m.exact));
            assertEquals(Net.S_CORRECT, in.u8());
            CarCodec.readCorrect(in, c);
            assertEquals(0, in.left());
            assertEquals(200, c.id);
            assertEquals(Net.WHY_CRASH, c.why);
            assertEquals(s.seq, c.seq);
            assertArrayEquals(m.exact, c.exact);

            CarCodec.Drive d = new CarCodec.Drive();
            in = new Wire.In(CarCodec.drive(m.car, 9, s.seq, s.input, m.exact));
            assertEquals(Net.S_DRIVE, in.u8());
            CarCodec.readDrive(in, d);
            assertEquals(9, d.epoch);
            assertEquals(s.seq, d.seq);
            assertEquals(s.input, d.input);
            assertArrayEquals(m.exact, d.exact);

            CarCodec.Add a = new CarCodec.Add(), a2 = new CarCodec.Add();
            a.car = m.car;
            a.entity = r.nextInt();
            a.model = "oamp:sedan_blue";
            a.paint = 0x3366cc;
            a.spec.mass = 1850;
            a.spec.hz = 2.5;
            a.track = 11;
            a.state.set(s);
            in = new Wire.In(CarCodec.add(a));
            assertEquals(Net.S_ADD, in.u8());
            CarCodec.readAdd(in, a2);
            assertEquals(0, in.left());
            assertEquals(a.entity, a2.entity);
            assertEquals(a.model, a2.model);
            assertEquals(a.paint, a2.paint);
            assertEquals(1850, a2.spec.mass);
            assertEquals(2.5, a2.spec.hz);
            assertEquals(11, a2.track);
            assertClose(s, a2.state);

            CarCodec.Mods mo = new CarCodec.Mods();
            in = new Wire.In(CarCodec.mods(m.car, 5, new byte[] {1, 2, -3}));
            assertEquals(Net.S_MODS, in.u8());
            CarCodec.readMods(in, mo);
            assertEquals(5, mo.version);
            assertArrayEquals(new byte[] {1, 2, -3}, mo.blob);
        }
    }

    /** The frame every part shares: x = left, y = up, z = forward (the packs' seat offsets are in it). */
    @Test void thePushingMessagesRoundTrip() {
        byte[] x = {1, 2, 3}, y = {9, 8};
        CarCodec.StateMsg m = new CarCodec.StateMsg(), back = new CarCodec.StateMsg();
        m.car = 7;
        m.seq = 1234;
        m.exact = new byte[] {5};
        m.pushed = 2;
        m.pushedCar[0] = 300;
        m.pushedExact[0] = x;
        m.pushedCar[1] = 4;
        m.pushedExact[1] = y;
        Wire.In in = new Wire.In(CarCodec.state(m));
        assertEquals(Net.C_STATE, in.u8());
        CarCodec.readReport(in, back);
        assertEquals(2, back.pushed);
        assertEquals(300, back.pushedCar[0]);
        assertArrayEquals(x, back.pushedExact[0]);
        assertArrayEquals(y, back.pushedExact[1]);

        CarCodec.Correct c = new CarCodec.Correct();
        in = new Wire.In(CarCodec.correct(7, 3, 9, Net.WHY_MOTION, 55, new byte[] {1}, 1, new int[] {300}, new int[] {-12}, new byte[][] {x}));
        assertEquals(Net.S_CORRECT, in.u8());
        CarCodec.readCorrect(in, c);
        assertEquals(1, c.pushed);
        assertEquals(300, c.pushedCar[0]);
        assertEquals(-12, c.pushedSeq[0]);
        assertArrayEquals(x, c.pushedExact[0]);

        CarCodec.Tow t = new CarCodec.Tow();
        in = new Wire.In(CarCodec.tow(300, 7, 99, CarInput.HANDBRAKE, x));
        assertEquals(Net.S_TOW, in.u8());
        CarCodec.readTow(in, t);
        assertEquals(300, t.car);
        assertEquals(7, t.by);
        assertEquals(99, t.seq);
        assertEquals(CarInput.HANDBRAKE, t.input);
        assertArrayEquals(x, t.exact);
        in = new Wire.In(CarCodec.untow(300));
        assertEquals(Net.S_UNTOW, in.u8());
        assertEquals(300, in.varint());

        CarCodec.Snap s = new CarCodec.Snap();
        in = new Wire.In(CarCodec.snap(300, 2, Net.SNAP_SERVER, ToyCar.at(1, 2, 0), 7, 4321));
        assertEquals(Net.S_SNAP, in.u8());
        CarCodec.readSnap(in, s);
        assertEquals(7, s.by);
        assertEquals(4321, s.bySeq);
        assertEquals(Net.SNAP_SERVER | Net.SNAP_PUSHED, s.flags);
        in = new Wire.In(CarCodec.snap(300, 2, 0, ToyCar.at(1, 2, 0)));
        in.u8();
        CarCodec.readSnap(in, s);
        assertEquals(0, s.by);

        // more pushed cars than there can be is malformed, not an array overrun
        byte[] bad = CarCodec.state(m);
        bad[bad.length - (1 + 2 + 3) - (1 + 1 + 2) - 1] = 9;
        Wire.In in2 = new Wire.In(bad);
        in2.u8();
        org.junit.jupiter.api.Assertions.assertThrows(Wire.Malformed.class, () -> CarCodec.readReport(in2, new CarCodec.StateMsg()));
    }

    @Test void plusXIsTheDriversLeft() {
        CarView car = ToyCar.at(10, 20, 0);              // identity rotation: facing +z
        double[] seat = new double[3];
        Seat.place(car, 0.4, 0.5, -0.2, seat);
        assertEquals(10.4, seat[0], 1e-12);              // +x: west of a car that faces south, i.e. on its left
        assertEquals(0.5, seat[1], 1e-12);
        assertEquals(19.8, seat[2], 1e-12);
        assertEquals(0, Seat.yawDegrees(car), 1e-9);     // Minecraft yaw 0 = facing +z
        CarView east = ToyCar.at(0, 0, Math.PI / 2);     // turned towards +x (its left)
        assertEquals(-90, Seat.yawDegrees(east), 1e-9);  // Minecraft: −90 = facing +x (east)
        Seat.place(east, 1, 0, 0, seat);
        assertEquals(0, seat[0], 1e-12);
        assertEquals(-1, seat[2], 1e-12);                // facing east, left is north (−z)
    }

    @Test void inputsPackTheWayThePhysicsCoreDoes() {
        int in = CarInput.pack(1, 0.5, -1, CarInput.HANDBRAKE | CarInput.HORN);   // throttle, brake, steer, flags
        assertEquals(255 << 24 | 128 << 16 | (-127 & 0xff) << 8 | 3, in);
        assertEquals(1, CarInput.throttle(in));
        assertEquals(128 / 255.0, CarInput.brake(in));
        assertEquals(-1, CarInput.steer(in));
        assertTrue(CarInput.has(in, CarInput.HANDBRAKE));
        assertEquals(CarInput.LIGHTS, CarInput.coast(CarInput.pack(1, 1, 1, CarInput.LIGHTS | CarInput.HORN)));
        assertEquals(CarInput.LIGHTS | CarInput.HANDBRAKE, CarInput.park(CarInput.LIGHTS));
    }

    /** Whatever arrives, the server counts it and carries on: no exception, no hang, no state change. */
    @Test void theServerSurvivesGarbage() {
        Random r = new Random(4);
        int[] sent = {0};
        CarServer server = new CarServer(new CarServer.Host() {
            public void send(long player, byte[] msg) {
                sent[0]++;
            }

            public void moved(int car, CarView s) {
            }

            public void crash(int a, int b, double impulse, double closing) {
            }

            public void seat(long player, int car, int seat) {
            }
        });
        CarServer.Car car = server.add(1, new CarSpec(), new ToyCar(new ToyCar.World()), ToyCar.at(0, 0, 0), 0);
        server.receive(7, CarCodec.hello(), 0);
        server.setDriver(1, 7, 0);
        CarCodec.StateMsg good = new CarCodec.StateMsg();
        good.car = 1;
        good.epoch = car.epoch();
        good.runs = 1;
        good.runSteps[0] = 6;
        good.seq = 6;
        good.exact = new ToyCar(new ToyCar.World()).save();
        byte[] valid = CarCodec.state(good);
        long now = 0;
        for (int i = 0; i < 200000; i++) {
            byte[] b;
            switch (r.nextInt(4)) {
                case 0 -> {                               // pure noise
                    b = new byte[r.nextInt(120)];
                    r.nextBytes(b);
                }
                case 1 -> {                               // a valid report, cut short
                    b = new byte[r.nextInt(valid.length)];
                    System.arraycopy(valid, 0, b, 0, b.length);
                }
                case 2 -> {                               // a valid report with a few bytes flipped
                    b = valid.clone();
                    for (int k = 0; k < 1 + r.nextInt(4); k++) {
                        b[r.nextInt(b.length)] = (byte) r.nextInt();
                    }
                }
                default -> {                              // a valid header, noise after it
                    b = new byte[1 + r.nextInt(200)];
                    r.nextBytes(b);
                    b[0] = (byte) r.nextInt(5);
                }
            }
            byte[] msg = b;
            assertDoesNotThrow(() -> server.receive(7, msg, 0));
            now += r.nextInt(3);
            long t = now;
            if (i % 50 == 0) {
                assertDoesNotThrow(() -> server.tick(t));
            }
        }
        assertTrue(server.malformed > 10000, "malformed counted: " + server.malformed);
        assertTrue(car.now.finite());
        assertTrue(car.now.speed() <= new CarSpec().maxSpeed * 1.2 + 1, "garbage never makes the car fast: " + car.now.speed());
    }
}
