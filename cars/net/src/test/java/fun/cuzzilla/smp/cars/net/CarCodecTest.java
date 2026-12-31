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
            a.odometer = 0xfffffff0L;                         // (u32: above Integer.MAX_VALUE survives)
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
            assertEquals(0xfffffff0L, a2.odometer);

            CarCodec.Mods mo = new CarCodec.Mods();
            in = new Wire.In(CarCodec.mods(m.car, 5, 123456789, new byte[] {1, 2, -3}));
            assertEquals(Net.S_MODS, in.u8());
            CarCodec.readMods(in, mo);
            assertEquals(5, mo.version);
            assertEquals(123456789, mo.from);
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
        m.pushedInput[0] = CarInput.HANDBRAKE;
        m.pushedInput[1] = CarInput.pack(0, 0, 0.25, CarInput.LIGHTS);
        m.pushedCar[1] = 4;
        m.pushedExact[1] = y;
        Wire.In in = new Wire.In(CarCodec.state(m));
        assertEquals(Net.C_STATE, in.u8());
        CarCodec.readReport(in, back);
        assertEquals(2, back.pushed);
        assertEquals(300, back.pushedCar[0]);
        assertEquals(CarInput.HANDBRAKE, back.pushedInput[0]);
        assertEquals(CarInput.pack(0, 0, 0.25, CarInput.LIGHTS), back.pushedInput[1]);
        assertArrayEquals(x, back.pushedExact[0]);
        assertArrayEquals(y, back.pushedExact[1]);

        CarCodec.Correct c = new CarCodec.Correct();
        in = new Wire.In(CarCodec.correct(7, 3, 9, Net.WHY_MOTION, 55, new byte[] {1}, 1, new int[] {300}, new int[] {-12}, new int[] {CarInput.pack(0, 0, -0.5, 0)}, new byte[][] {x}));
        assertEquals(Net.S_CORRECT, in.u8());
        CarCodec.readCorrect(in, c);
        assertEquals(1, c.pushed);
        assertEquals(300, c.pushedCar[0]);
        assertEquals(-12, c.pushedSeq[0]);
        assertEquals(CarInput.pack(0, 0, -0.5, 0), c.pushedInput[0]);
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
        bad[bad.length - (2 + 4 + 1 + 3) - (1 + 4 + 1 + 2) - 1] = 9;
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
            if (!server.saidHello(7)) {                   // noise that read as a hello of another version cut it off:
                server.receive(7, CarCodec.hello(), 0);   // from there nothing is read, so say a good one and go on
                server.setDriver(1, 7, 0);
            }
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

    private static CarCodec.Status status(Random r) {
        CarCodec.Status s = new CarCodec.Status();
        s.car = r.nextInt(100000);
        s.maxHealth = 1 + r.nextFloat() * 200;
        s.health = s.maxHealth * r.nextFloat();
        s.flags = r.nextInt(256);
        s.radio = r.nextInt(100);
        s.flatMask = r.nextInt(256);
        s.paint = r.nextInt(64);
        s.fuel = r.nextInt(256);
        return s;
    }

    @Test void statusRoundTripsAndRefusesMalformed() {
        Random r = new Random(9);
        for (int i = 0; i < 500; i++) {
            CarCodec.Status a = status(r), b = new CarCodec.Status();
            byte[] m = CarCodec.status(a);
            Wire.In in = new Wire.In(m);
            assertEquals(Net.S_STATUS, in.u8());
            CarCodec.readStatus(in, b);
            assertEquals(a.car, b.car);
            assertEquals(a.health, b.health);
            assertEquals(a.maxHealth, b.maxHealth);
            assertEquals(a.flags, b.flags);
            assertEquals(a.radio, b.radio);
            assertEquals(a.flatMask, b.flatMask);
            assertEquals(a.paint, b.paint);
            assertEquals(a.fuel, b.fuel);
            for (int cut = 1; cut < m.length; cut++) {    // every shorter one, and a longer one
                byte[] s = java.util.Arrays.copyOf(m, cut);
                assertThrows(Wire.Malformed.class, () -> readStatus(s));
            }
            assertThrows(Wire.Malformed.class, () -> readStatus(java.util.Arrays.copyOf(m, m.length + 1)));
        }
        for (float[] bad : new float[][] {{Float.NaN, 10}, {1, Float.NaN}, {-1, 10}, {11, 10}, {0, 0}, {1, Float.POSITIVE_INFINITY}}) {
            CarCodec.Status a = new CarCodec.Status();
            a.health = bad[0];
            a.maxHealth = bad[1];
            assertThrows(Wire.Malformed.class, () -> readStatus(CarCodec.status(a)), bad[0] + "/" + bad[1]);
        }
    }

    private static void readStatus(byte[] m) {
        Wire.In in = new Wire.In(m);
        in.u8();
        CarCodec.readStatus(in, new CarCodec.Status());
    }

    /** Messages the server sent, by player and type; what the host heard. */
    private static final class Ears implements CarServer.Host {
        final java.util.List<String> sent = new java.util.ArrayList<>(), heard = new java.util.ArrayList<>();

        public void send(long player, byte[] msg) {
            sent.add(player + ":" + msg[0] + (msg[0] == Net.S_FX ? "/" + msg[2] : ""));
        }

        public void moved(int car, CarView s) {
        }

        public void crash(int a, int b, double impulse, double closing) {
        }

        public void seat(long player, int car, int seat) {
        }

        public void menu(long player) {
            heard.add("menu " + player);
        }

        public void note(long player, int reason) {
            heard.add("note " + player + " " + reason);
        }

        public void pick(long player, int car, int button, double x, double y, double z) {
            heard.add("pick " + player + " " + car + " " + button + " " + x + " " + y + " " + z);
        }

        public void outdated(long player, int version) {
            heard.add("outdated " + player + " v" + version);
        }

        public void horn(int car) {
            heard.add("horn " + car);
        }

        long count(String what) {
            return sent.stream().filter(what::equals).count();
        }
    }

    private static CarServer server(Ears e) {
        CarServer server = new CarServer(e);
        server.add(1, new CarSpec(), new ToyCar(new ToyCar.World()), ToyCar.at(0, 0, 0), 0);
        for (long p : new long[] {7, 8}) {
            server.receive(p, CarCodec.hello(), 0);
        }
        return server;
    }

    @Test void statusGoesOutAfterAddAndOnlyWhenAWatcherCouldTell() {
        Ears e = new Ears();
        CarServer server = server(e);
        server.watch(7, 1);
        assertEquals(0, e.count("7:" + Net.S_STATUS), "nothing to say yet");
        CarCodec.Status a = new CarCodec.Status();
        a.health = a.maxHealth = 40;
        a.fuel = 200;
        server.setStatus(1, a);
        server.watch(8, 1);
        assertEquals(1, e.count("7:" + Net.S_STATUS));
        assertEquals("8:" + Net.S_ADD, e.sent.get(e.sent.size() - 2), "the car first");
        assertEquals("8:" + Net.S_STATUS, e.sent.get(e.sent.size() - 1), "then its status");
        for (int i = 1; i <= 100; i++) {                  // a crash worth 4 health, in 100 crumbs
            CarCodec.Status s = new CarCodec.Status();
            s.maxHealth = 40;
            s.health = 40 - i * 0.04f;
            s.fuel = 200;
            server.setStatus(1, s);
        }
        long n = e.count("7:" + Net.S_STATUS) - 1;
        assertTrue(n >= 8 && n <= 10, "10 % of the health is about ten messages, not 100: " + n);
        for (int field = 0; field < 5; field++) {
            CarCodec.Status s = new CarCodec.Status();
            s.maxHealth = 40;
            s.health = 36;
            s.fuel = field == 0 ? 199 : 200;
            s.paint = field == 1 ? 3 : 0;
            s.flatMask = field == 2 ? 4 : 0;
            s.radio = field == 3 ? 12 : 0;
            s.flags = field == 4 ? Net.STATUS_WRECKED : 0;
            long before = e.count("7:" + Net.S_STATUS);
            server.setStatus(1, s);
            assertEquals(before + 1, e.count("7:" + Net.S_STATUS), "field " + field);
        }
        assertEquals(1, CarCodec.Status.fuelLevel(0.001, 16), "a drop left is not an empty tank");
        assertEquals(0, CarCodec.Status.fuelLevel(0, 16));
        assertEquals(255, CarCodec.Status.fuelLevel(16, 16));
    }

    /** A browser with a cached older client after a deploy: it must fail cleanly, never half-work. */
    @Test void aClientOfAnotherVersionGetsNoCarMessagesAndIsNamedOnce() {
        Ears e = new Ears();
        CarServer server = new CarServer(e);
        server.add(1, new CarSpec(), new ToyCar(new ToyCar.World()), ToyCar.at(0, 0, 0), 0);
        byte[] old = new Wire.Out().u8(Net.C_HELLO).i32(Net.VERSION - 1).bytes();
        server.receive(9, old, 0);
        server.receive(9, old, 50);                       // said again: named once
        server.receive(9, new Wire.Out().u8(Net.C_HELLO).i32(Net.VERSION + 1).bytes(), 60);   // a newer one is as wrong
        assertEquals(java.util.List.of("outdated 9 v" + (Net.VERSION - 1)), e.heard);
        assertFalse(server.saidHello(9));
        server.watch(9, 1);                               // the host shows it the car: nothing goes out
        server.setDriver(1, 9, 100);
        server.receive(9, CarCodec.menu(), 200);
        server.receive(9, CarCodec.enter(1, 255), 200);
        server.receive(9, new byte[] {Net.C_STATE, 1, 2, 3}, 200);   // not even parsed
        for (long t = 0; t < 2000; t += 50) {
            server.tick(t);
        }
        assertEquals(java.util.List.of("outdated 9 v" + (Net.VERSION - 1)), e.heard, "nothing it asks for is done");
        assertEquals(0, e.sent.stream().filter(x -> x.startsWith("9:")).count(), "not one car message: " + e.sent);
        assertEquals(0, server.malformed);

        // it reloads the page: a new connection with the right version works, and a later stale tab is named again
        server.quit(9, 2000);
        server.receive(9, CarCodec.hello(), 2100);
        assertTrue(server.saidHello(9));
        assertEquals(1, e.count("9:" + Net.S_HELLO));
        server.quit(9, 3000);
        server.receive(9, old, 3100);
        assertEquals(2, e.heard.size());

        // a client that said a good hello and then a wrong one is cut off like one that left
        server.receive(8, CarCodec.hello(), 4000);
        server.watch(8, 1);
        long before = e.sent.stream().filter(x -> x.startsWith("8:")).count();
        server.receive(8, old, 4100);
        for (long t = 4100; t < 6000; t += 50) {
            server.tick(t);
        }
        assertFalse(server.saidHello(8));
        assertEquals(before, e.sent.stream().filter(x -> x.startsWith("8:")).count());
    }

    @Test void aNoteReachesTheHostOnceASecondAndUnknownReasonsAreDropped() {
        Ears e = new Ears();
        CarServer server = server(e);
        assertArrayEquals(new byte[] {Net.C_NOTE, 1}, CarCodec.note(Net.NOTE_ARMED_CLICK));
        int bad = server.malformed, dropped = server.dropped;
        server.receive(7, CarCodec.note(Net.NOTE_ARMED_CLICK), 1000);
        server.receive(7, CarCodec.note(Net.NOTE_ARMED_CLICK), 1500);    // within the second: silently gone
        server.receive(8, CarCodec.note(Net.NOTE_ARMED_CLICK), 1500);    // someone else's limit is their own
        server.receive(7, CarCodec.note(0), 2100);                       // reasons we do not know: no error, and
        server.receive(7, CarCodec.note(200), 2100);                     // they do not use up the second
        server.receive(7, CarCodec.note(Net.NOTE_ARMED_CLICK), 2100);
        assertEquals(java.util.List.of("note 7 1", "note 8 1", "note 7 1"), e.heard);
        assertEquals(3, server.notes);
        assertEquals(3, server.notesDropped);
        assertEquals(bad, server.malformed, "none of that is an error");
        assertEquals(dropped, server.dropped);
        server.receive(7, new byte[] {Net.C_NOTE}, 5000);                // no reason at all, or more than one byte
        server.receive(7, new byte[] {Net.C_NOTE, 1, 1}, 5000);
        assertEquals(bad + 2, server.malformed);
        assertEquals(3, e.heard.size());
        server.receive(99, CarCodec.note(Net.NOTE_ARMED_CLICK), 6000);   // no hello: not read
        assertEquals(3, e.heard.size());
        server.receive(7, CarCodec.note(Net.NOTE_WHEEL_CLICK), 7000);    // the race menu's item, clicked while rolling by hand
        assertEquals("note 7 2", e.heard.get(3));
        server.receive(7, CarCodec.note(Net.NOTE_MAX + 1), 9000);        // a newer client's reason: silently gone
        assertEquals(4, e.heard.size());
    }

    @Test void aPickIsPassedToTheHostForACarThePlayerWatches() {
        Ears e = new Ears();
        CarServer server = server(e);
        server.watch(7, 1);
        byte[] pick = CarCodec.pick(1, Net.PICK_USE, 0.5, 1.25, -2);
        assertEquals(12, pick.length);
        int bad = server.malformed;
        server.receive(7, pick, 1000);
        server.receive(7, pick, 1020);                                   // within pickMs: gone
        server.receive(7, CarCodec.pick(1, Net.PICK_USE | Net.PICK_OFF_HAND, 0, 0, 0), 1060);
        server.receive(8, pick, 1060);                                   // does not watch the car
        server.receive(7, CarCodec.pick(5, 0, 0, 0, 0), 1200);           // no such car
        server.receive(7, CarCodec.pick(1, 4, 0, 0, 0), 1200);           // a button we do not know
        assertEquals(java.util.List.of("pick 7 1 1 0.5 1.25 -2.0", "pick 7 1 3 0.0 0.0 0.0"), e.heard);
        assertEquals(2, server.picks);
        assertEquals(4, server.picksDropped);
        assertEquals(bad, server.malformed, "none of that is an error");
        server.receive(7, java.util.Arrays.copyOf(pick, 11), 2000);      // cut short, or with a byte too many
        server.receive(7, java.util.Arrays.copyOf(pick, 13), 2000);
        assertEquals(bad + 2, server.malformed);
        server.receive(99, pick, 3000);                                  // no hello: not read
        assertEquals(2, e.heard.size());
    }

    @Test void theMenuIsRateLimitedAndRefusedWhenMalformed() {
        Ears e = new Ears();
        CarServer server = server(e);
        server.receive(7, CarCodec.menu(), 1000);
        server.receive(7, CarCodec.menu(), 1100);
        server.receive(8, CarCodec.menu(), 1100);         // someone else's limit is their own
        server.receive(7, CarCodec.menu(), 1250);
        assertEquals(java.util.List.of("menu 7", "menu 8", "menu 7"), e.heard);
        int bad = server.malformed;
        server.receive(7, new byte[] {Net.C_MENU, 1}, 5000);
        assertEquals(bad + 1, server.malformed);
        assertEquals(3, e.heard.size());
    }

    @Test void theHornSoundsOnThePressOncePerSecond() {
        Ears e = new Ears();
        CarServer server = server(e);
        server.tune.resim = false;
        server.watch(7, 1);
        server.watch(8, 1);
        server.setDriver(1, 7, 0);
        int horn = CarInput.pack(0, 0, 0, CarInput.HORN), quiet = CarInput.pack(0, 0, 0, 0);
        // held for 2 s: one horn; pressed again: another; tapped twice within a second: one
        int[] at = {0};
        java.util.function.IntConsumer report = in -> {
            CarCodec.StateMsg m = new CarCodec.StateMsg();
            m.car = 1;
            m.epoch = server.car(1).epoch();
            m.runs = 1;
            m.runSteps[0] = 6;
            m.runInputs[0] = in;
            m.seq = at[0] += 6;
            m.exact = new ToyCar(new ToyCar.World()).save();
            server.receive(7, CarCodec.state(m), at[0] * 1000L / 120);
        };
        for (int i = 0; i < 40; i++) report.accept(horn);
        assertEquals(java.util.List.of("horn 1"), e.heard);
        report.accept(quiet);
        report.accept(horn);
        assertEquals(2, e.heard.size());
        report.accept(quiet);
        report.accept(horn);
        assertEquals(2, e.heard.size(), "within the second");
        assertEquals(2, e.count("8:" + Net.S_FX + "/" + Net.FX_HORN));
        assertEquals(0, e.count("7:" + Net.S_FX + "/" + Net.FX_HORN), "the driver's client plays its own");
    }

    @Test void ownRoundTripsCapsTheNameAndRefusesMalformed() {
        java.util.List<CarCodec.Own> cars = new java.util.ArrayList<>();
        for (int i = 0; i < 3; i++) {
            CarCodec.Own o = new CarCodec.Own();
            o.id = 1000 * i + 7;
            o.name = "x".repeat(i * 40);
            o.world = "minecraft:the_nether";
            o.x = -30_000_000 + i;
            o.y = -64;
            o.z = 12;
            o.flags = i;
            cars.add(o);
        }
        byte[] m = CarCodec.own(cars);
        java.util.List<CarCodec.Own> back = readOwn(m);
        assertEquals(3, back.size());
        for (int i = 0; i < 3; i++) {
            assertEquals(cars.get(i).id, back.get(i).id);
            assertEquals(Math.min(Net.MAX_NAME, i * 40), back.get(i).name.length());
            assertEquals("minecraft:the_nether", back.get(i).world);
            assertEquals(cars.get(i).x, back.get(i).x);
            assertEquals(-64, back.get(i).y);
            assertEquals(12, back.get(i).z);
            assertEquals(i, back.get(i).flags);
        }
        for (int cut = 1; cut < m.length; cut++) {
            byte[] s = java.util.Arrays.copyOf(m, cut);
            assertThrows(Wire.Malformed.class, () -> readOwn(s));
        }
        assertThrows(Wire.Malformed.class, () -> readOwn(java.util.Arrays.copyOf(m, m.length + 1)));
        assertThrows(Wire.Malformed.class, () -> readOwn(new byte[] {Net.S_OWN, (byte) 200}));
        assertTrue(readOwn(CarCodec.own(java.util.List.of())).isEmpty());
    }

    private static java.util.List<CarCodec.Own> readOwn(byte[] m) {
        Wire.In in = new Wire.In(m);
        assertEquals(Net.S_OWN, in.u8());
        return CarCodec.readOwn(in);
    }

    @Test void inputsAndJointStatesRoundTrip() {
        Random r = new Random(11);
        for (int i = 0; i < 500; i++) {
            CarCodec.StateMsg m = new CarCodec.StateMsg(), b = new CarCodec.StateMsg();
            m.car = 1 + r.nextInt(100000);
            m.epoch = r.nextInt(256);
            m.seq = r.nextInt();
            m.runs = r.nextInt(CarCodec.MAX_RUNS + 1);
            for (int k = 0; k < m.runs; k++) {
                m.runSteps[k] = 1 + r.nextInt(255);
                m.runInputs[k] = r.nextInt();
            }
            byte[] wire = CarCodec.input(m);
            Wire.In in = new Wire.In(wire);
            assertEquals(Net.C_INPUT, in.u8());
            CarCodec.readInput(in, b);
            assertEquals(m.car, b.car);
            assertEquals(m.epoch, b.epoch);
            assertEquals(m.seq, b.seq);
            assertEquals(m.runs, b.runs);
            for (int k = 0; k < m.runs; k++) {
                assertEquals(m.runSteps[k], b.runSteps[k]);
                assertEquals(m.runInputs[k], b.runInputs[k]);
            }
            assertArrayEquals(wire, CarCodec.input(b));
            assertTrue(wire.length <= 11 + 5 * CarCodec.MAX_RUNS, "an INPUT is small: " + wire.length);

            CarCodec.Joint j = new CarCodec.Joint(), k2 = new CarCodec.Joint();
            j.car = 1 + r.nextInt(100000);
            j.epoch = r.nextInt(256);
            j.flags = new int[] {0, Net.JOINT_START, Net.JOINT_END, Net.JOINT_FIRST}[i % 4];   // (FIRST: a state that says where each other car's holds)
            j.seq = r.nextInt();
            j.exact = new byte[1 + r.nextInt(400)];
            r.nextBytes(j.exact);
            j.others = j.flags == Net.JOINT_END ? r.nextInt(Net.JOINT_MAX) : 1 + r.nextInt(Net.JOINT_MAX - 1);   // (an end: the cars handed over, often none)
            for (int o = 0; o < j.others; o++) {
                j.other[o] = 1 + r.nextInt(100000);
                j.otherExact[o] = new byte[1 + r.nextInt(400)];
                r.nextBytes(j.otherExact[o]);
                j.otherSeq[o] = r.nextInt();
                j.otherInput[o] = r.nextInt();
                j.runs[o] = j.flags == Net.JOINT_END ? 0 : r.nextInt(CarCodec.MAX_RUNS + 1);
                for (int k = 0; k < j.runs[o]; k++) {
                    j.runSteps[o][k] = 1 + r.nextInt(255);
                    j.runInputs[o][k] = r.nextInt();
                }
                j.otherAt[o] = r.nextInt();
            }
            wire = CarCodec.joint(j);
            in = new Wire.In(wire);
            assertEquals(Net.S_JOINT, in.u8());
            CarCodec.readJoint(in, k2);
            assertEquals(j.car, k2.car);
            assertEquals(j.epoch, k2.epoch);
            assertEquals(j.flags, k2.flags);
            assertEquals(j.seq, k2.seq);
            assertEquals(j.others, k2.others);
            if (j.flags == Net.JOINT_START) {
                assertEquals(null, k2.exact);            // a start says only "from your report seq on, with these": no state
            } else {
                assertArrayEquals(j.exact, k2.exact);
            }
            for (int o = 0; o < j.others; o++) {
                assertEquals(j.other[o], k2.other[o]);
                if (j.flags != Net.JOINT_START) {
                    assertArrayEquals(j.otherExact[o], k2.otherExact[o]);
                    assertEquals(j.otherSeq[o], k2.otherSeq[o]);
                    assertEquals(j.otherInput[o], k2.otherInput[o]);
                    assertEquals(j.runs[o], k2.runs[o]);
                    // (a plain state holds every car at the same step: seq; FIRST says it for each)
                    if (j.flags != Net.JOINT_END) {
                        assertEquals(j.flags == Net.JOINT_FIRST ? j.otherAt[o] : j.seq, k2.otherAt[o]);
                    }
                } else {
                    assertEquals(null, k2.otherExact[o]);
                }
            }
            assertArrayEquals(wire, CarCodec.joint(k2));
            // cut short anywhere: Malformed, never anything else
            byte[] cut = java.util.Arrays.copyOf(wire, r.nextInt(wire.length));
            if (cut.length > 0) {
                try {
                    Wire.In c = new Wire.In(cut);
                    c.u8();
                    CarCodec.readJoint(c, k2);
                    assertTrue(j.flags == Net.JOINT_START || cut.length == wire.length, "a cut message was read: " + cut.length + " of " + wire.length);
                } catch (Wire.Malformed expected) {
                    // good
                }
            }
        }
    }
}
