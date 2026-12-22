package fun.cuzzilla.smp.cars.net;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fun.cuzzilla.smp.cars.physics.CarState;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The server puts a driven car on its roof or its side (a test hook, a piston, an explosion): an overturned car is a
 * legal state and the driver's client takes it like any correction. And for a state it cannot take, whatever the
 * cause: the client never throws; it leaves the seat (C_EXIT) and keeps the bytes for the log.
 */
class OverturnedTest {
    @AfterEach void sedanAgain() {
        Bench.model = null;
    }

    /** yaw, pitch, roll in degrees, composed like the server's pose hook does. */
    private static CarView pose(double x, double y, double z, double yawDeg, double pitchDeg, double rollDeg) {
        double[] yw = new double[4], p = new double[4], r = new double[4], yp = new double[4], q = new double[4];
        M.fromRotVec(0, M.neg(Math.toRadians(yawDeg)), 0, yw);
        M.fromRotVec(Math.toRadians(pitchDeg), 0, 0, p);
        M.fromRotVec(0, 0, Math.toRadians(rollDeg), r);
        M.mul(yw[0], yw[1], yw[2], yw[3], p[0], p[1], p[2], p[3], yp);
        M.mul(yp[0], yp[1], yp[2], yp[3], r[0], r[1], r[2], r[3], q);
        CarView to = new CarView();
        to.px = x;
        to.py = y;
        to.pz = z;
        to.qx = q[0];
        to.qy = q[1];
        to.qz = q[2];
        to.qw = q[3];
        return to;
    }

    @Test void aDrivenCarSetOnItsRoofOrItsSideIsTakenByItsDriver() {
        double[][] poses = {{-90, 0, 180}, {0, 0, 180}, {0, 0, 90}, {0, 0, -90}, {-90, 80, 0}, {30, -80, 0}};
        for (String model : new String[] {null, "quad", "cagouille"}) {
            Bench.model = model;
            for (double[] ypr : poses) {
                for (int kind = 0; kind < 4; kind++) {
                    boolean gas = (kind & 1) != 0;           // at rest, or driving with the wheel turned
                    boolean hole = (kind & 2) != 0;          // onto flat ground, or into a two-wide trench
                    Bench.World w = new Bench.World();
                    if (hole) {
                        w.wall(-6, 4, 6, 9).wall(-6, 11, 6, 16);
                    }
                    String what = (model == null ? "sedan" : model) + " yaw " + ypr[0] + " pitch " + ypr[1] + " roll " + ypr[2] + (gas ? ", driving" : ", at rest")
                            + (hole ? ", into a trench" : "");
                    Rig rig = new Rig(5 + kind, w);
                    Rig.Client d = rig.client(1, 60, 0.3, 0);
                    d.script = t -> gas && t > 1 ? CarInput.pack(1, 0, 0.5, 0) : 0;
                    rig.car(1, 0, 0, 0);
                    d.start();
                    rig.net.at(0.6, () -> {
                        rig.server.watch(1, 1);
                        rig.server.setDriver(1, 1, rig.ms());
                    });
                    rig.net.at(3, () -> rig.server.nudge(1, pose(0.5, rig.server.car(1).now.py + 1.5, 10, ypr[0], ypr[1], ypr[2]), rig.ms()));
                    double[] upY = new double[1];
                    rig.net.at(3.1, () -> {
                        CarView v = d.pred.state();              // (the body; the picture blends over to it)
                        double[] up = new double[3];
                        M.rotate(v.qx, v.qy, v.qz, v.qw, 0, 1, 0, up);
                        upY[0] = up[1];
                    });
                    rig.net.run(9);                          // (the rig throws if the driver's simulation refuses a state)
                    assertEquals(1, d.corrections, "the server's move and nothing after it: " + what);
                    assertEquals(1, rig.server.corrected, what);
                    assertEquals(0, rig.server.takeovers, what);
                    assertEquals(CarServer.DRIVEN, rig.server.car(1).mode, "still its driver's: " + what);
                    assertTrue(upY[0] < 0.5, "the driver's own car is overturned too a tenth of a second on, up " + upY[0] + ": " + what);
                    CarView sv = rig.server.car(1).now, cv = d.pred.state();
                    assertTrue(M.len(sv.px - cv.px, sv.py - cv.py, sv.pz - cv.pz) < (gas ? 1.5 : 0.5), "both hold the same car in the end: " + what
                            + " apart " + M.len(sv.px - cv.px, sv.py - cv.py, sv.pz - cv.pz));
                }
            }
        }
    }

    /** A state no car of this spec can be in (one wheel spinning a million radians a second), as the server's bytes. */
    private static byte[] impossible(Rig rig) {
        CarState s = CarState.decode(rig.server.car(1).sim.save(), Bench.sedan());
        s.spin[0] = 1e6;
        return s.encode();
    }

    @Test void aStateTheSimulationRefusesNeverThrowsAtTheClient() {
        Rig rig = new Rig(3, new Bench.World());
        Rig.Client d = rig.client(1, 20, 0, 0);
        d.script = t -> CarInput.pack(1, 0, 0, 0);
        rig.car(1, 0, 0, 0);
        d.start();
        rig.net.at(0.6, () -> {
            rig.server.watch(1, 1);
            rig.server.setDriver(1, 1, rig.ms());
        });
        rig.net.run(3);
        Predictor p = d.pred;
        assertNotNull(p);
        CarView before = new CarView(), after = new CarView();
        p.view(before);
        CarCodec.Correct c = new CarCodec.Correct();
        Wire.In in = new Wire.In(CarCodec.correct(1, rig.server.car(1).epoch, 1, Net.WHY_MOTION, p.state().seq - 5, impossible(rig)));
        in.u8();
        CarCodec.readCorrect(in, c);
        p.correct(c);                                        // no throw
        assertTrue(p.refused);
        assertEquals("not a state this car can be in", p.refusedWhy);
        assertArrayEquals(c.exact, p.refusedExact);
        assertEquals(0, p.advance(4.0, CarInput.pack(1, 0, 0, 0)), "it steps no more");
        p.view(after);
        assertEquals(before.pz, after.pz, 0.2);
        assertArrayEquals(CarCodec.exit(), p.poll(), "out of the seat");
        assertNull(p.poll(), "said once");
        p.correct(c);
        assertNull(p.poll());
    }

    @Test void theWholeClientLeavesTheSeatAndCanBeSeatedAgain() {
        Rig rig = new Rig(3, new Bench.World());
        List<byte[]> got = new ArrayList<>();
        rig.taps.put(7L, got);
        rig.car(1, 0, 0, 0);
        CarClient client = new CarClient(new Bench.World());
        rig.server.receive(7, client.hello(), 0);
        rig.server.watch(7, 1);
        rig.server.setDriver(1, 7, 0);
        for (byte[] m : got) {
            client.receive(m, 0);
        }
        got.clear();
        assertEquals(1, client.driving());
        client.frame(0.1, 0);
        // a correction it cannot take
        client.receive(CarCodec.correct(1, rig.server.car(1).epoch, 1, Net.WHY_MOTION, 3, impossible(rig)), 0.1);
        assertEquals(0, client.driving(), "no longer driving");
        assertEquals(1, client.refused);
        assertNotNull(client.refusedExact);
        List<byte[]> out = new ArrayList<>(client.frame(0.2, 0));
        assertEquals(1, out.stream().filter(m -> m[0] == Net.C_EXIT).count(), "it asks out of the seat: " + out.size());
        assertNotNull(client.view(1), "the car is still drawn");
        assertEquals(0, client.frame(0.3, 0).stream().filter(m -> m[0] == Net.C_EXIT).count(), "once");
        // an S_DRIVE it cannot take: the same, and no throw
        client.receive(CarCodec.drive(1, rig.server.car(1).epoch, 0, 0, impossible(rig)), 0.3);
        assertEquals(0, client.driving());
        assertEquals(2, client.refused);
        assertEquals(1, client.frame(0.4, 0).stream().filter(m -> m[0] == Net.C_EXIT).count());
        // seated again with a state it can take: it drives
        rig.server.setDriver(1, 0, 400);
        rig.server.setDriver(1, 7, 450);
        for (byte[] m : got) {
            client.receive(m, 0.5);
        }
        assertEquals(1, client.driving(), "a fresh S_DRIVE starts it again");
        assertFalse(client.predictor().refused);
        assertEquals(0, rig.server.unsound);
    }

    /**
     * An empty car set on its roof or its side is "off its wheels" (the core's word: at rest for a second without a
     * loaded wheel on each side; players may then set it upright), and stays so once the server no longer steps it.
     * The server ended its stepping after restSteps = 120 steps at rest, the core counts to 1 s in steps of 1/120 s,
     * and 120 of those add up to 0.9999999999999989: a car that came to rest in the pose it was set in was put to
     * sleep one step short of the answer, for good (found by the real-server tests 2026-12-22: upY −1, never off its
     * wheels). The stepping now goes on while a count of the core's that started at rest has not reached its answer.
     */
    @Test void anEmptyCarOffItsWheelsSaysSoBeforeTheServerLetsItSleep() {
        double[][] poses = {{0, 0, 180}, {-90, 0, 180}, {0, 0, 90}, {0, 0, -90}};
        int onWheels = 0;
        for (String model : new String[] {null, "quad", "cagouille"}) {
            Bench.model = model;
            for (double[] ypr : poses) {
                for (double drop : new double[] {0, 0.02, 1.5}) {
                    String what = (model == null ? "sedan" : model) + " yaw " + ypr[0] + " roll " + ypr[2] + " set " + drop + " above where it lies";
                    Rig rig = new Rig(5, new Bench.World());
                    rig.car(1, 0, 0, 0);
                    // where it lies in this pose: let one fall and rest first
                    rig.net.at(0.5, () -> rig.server.nudge(1, pose(0.5, rig.server.car(1).now.py + 1.5, 10, ypr[0], 0, ypr[2]), rig.ms()));
                    rig.net.at(8, () -> {
                        CarView lies = rig.server.car(1).now.copy();
                        lies.py += drop;
                        lies.vx = lies.vy = lies.vz = lies.wx = lies.wy = lies.wz = 0;
                        rig.server.nudge(1, lies, rig.ms());
                    });
                    rig.net.run(16);
                    CarServer.Car c = rig.server.car(1);
                    fun.cuzzilla.smp.cars.physics.CarState st = fun.cuzzilla.smp.cars.physics.CarState.decode(c.sim.save());
                    double[] up = new double[3];
                    M.rotate(c.now.qx, c.now.qy, c.now.qz, c.now.qw, 0, 1, 0, up);
                    assertEquals(CarServer.ASLEEP, c.mode, what + ": the server no longer steps it");
                    if (up[1] > 0.5) {                       // (a quad set on its side falls back onto its wheels)
                        assertTrue(model != null && ypr[2] != 180, what + ": only a narrow car set on its side lands on its wheels, up " + up[1]);
                        assertTrue(!st.offItsWheels(), what + ": on its wheels again");
                        onWheels++;
                    } else {
                        assertTrue(st.offItsWheels(), what + ": off its wheels, counted to " + st.offWheels + " (up " + up[1] + ")");
                    }
                }
            }
        }
        assertTrue(onWheels <= 12, "most of them stay as they were set: " + onWheels + " of 36 landed on their wheels");
    }
}
