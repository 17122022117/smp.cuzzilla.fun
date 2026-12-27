package fun.cuzzilla.smp.cars.net;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fun.cuzzilla.smp.cars.physics.CarState;
import fun.cuzzilla.smp.polish.core.race.ResetPoses;
import java.util.function.DoubleToIntFunction;
import org.junit.jupiter.api.Test;

/**
 * A race car put on the start (polish CarNet.place) after its driver braked past standstill, which is reverse gear with the
 * idle creep armed: it stands there in a forward gear; the driver's client and the server agree with the placement's one
 * correction and none after it (NetSimPlaceTest has the rest of what a placement costs).
 */
class NetSimRestartTest {
    static final double AT = 8.013;
    static final int GAS = CarInput.pack(1, 0, 0, 0), S = CarInput.pack(0, 1, 0, 0);

    private static final class Run {
        double resetZ, back, on;                                      // how far it went back and on after the placement
        int corrections, serverCorrections, gearBefore, gear, gearSoon, gearLater;
        boolean creepBefore, creep;
        double zSoon;
    }

    /** Drives by {@code script}, is placed on its start pose at {@link #AT}, and is watched for 4 s. */
    private static Run run(double rtt, DoubleToIntFunction script) {
        Rig rig = new Rig(31, new Bench.World());
        Rig.Client d = rig.client(1, rtt, 0.3, 0);
        d.script = script;
        rig.car(1, 0, 0, 0);
        d.start();
        Run r = new Run();
        CarView[] pose = new CarView[1];
        byte[][] exact = new byte[1][];
        int[] before = new int[1];
        rig.net.at(0.6, () -> {
            rig.server.watch(1, 1);
            rig.server.setDriver(1, 1, rig.ms());
        });
        rig.net.at(0.9, () -> {
            pose[0] = rig.server.car(1).now.copy();
            exact[0] = rig.server.car(1).sim.save();
        });
        rig.net.at(AT, () -> {
            CarState s = ((PhysCar) rig.server.car(1).sim).state();
            r.gearBefore = s.gear;
            r.creepBefore = s.creep;
            before[0] = rig.server.corrected;
            assertEquals(0, d.corrections, "driven without a correction so far");
            ResetPoses.stand(s, CarState.decode(exact[0]));
            r.gear = s.gear;
            r.creep = s.creep;
            CarView to = new CarView();
            to.px = pose[0].px; to.py = pose[0].py; to.pz = pose[0].pz;
            to.qx = pose[0].qx; to.qy = pose[0].qy; to.qz = pose[0].qz; to.qw = pose[0].qw;
            rig.server.teleport(1, to, rig.ms());
            r.resetZ = to.pz;
        });
        for (double t = AT + 0.05; t < AT + 4; t += 0.05) {
            rig.net.at(t, () -> {
                double z = rig.server.car(1).now.pz - r.resetZ;
                r.back = Math.max(r.back, -z);
                r.on = Math.max(r.on, z);
            });
        }
        rig.net.at(AT + 0.25, () -> {
            r.gearSoon = ((PhysCar) rig.server.car(1).sim).state().gear;
            r.zSoon = rig.server.car(1).now.pz - r.resetZ;
        });
        rig.net.run(AT + 4);
        r.gearLater = ((PhysCar) rig.server.car(1).sim).state().gear;
        r.corrections = d.corrections;
        r.serverCorrections = rig.server.corrected - before[0];
        assertFalse(rig.server.car(1).awaitingAck(), "the driver took it");
        // the two simulations hold the same bits: after the last frames have crossed, no input and no motion differs
        assertEquals(rig.server.car(1).now.pz, d.body.get(d.body.size() - 1).z, r.back > 0.1 ? 1.5 : 0.01, "the driver's own car is where the server's is");
        return r;
    }

    @Test void aCarThatBrakedIntoReverseStandsOnTheStart() {
        for (double rtt : new double[] {20, 60, 120, 250}) {
            // on the gas, on the brake through the standstill and on into reverse, let go; half a second later the restart
            Run r = run(rtt, t -> t < 1 ? 0 : t < 3 ? GAS : t < 7.4 ? S : 0);
            assertEquals(-1, r.gearBefore, "it was in reverse, ping " + rtt);
            assertTrue(r.creepBefore, "with its creep armed, ping " + rtt);
            assertTrue(r.back < 0.05 && r.on < 0.05, "it stands: " + r.back + " back, " + r.on + " on, ping " + rtt);
            assertEquals(1, r.gear);
            assertFalse(r.creep);
            assertEquals(1, r.gearLater, "still in first, ping " + rtt);
            assertEquals(1, r.corrections, "the placement's own correction and no other, ping " + rtt);
            assertEquals(1, r.serverCorrections, "ping " + rtt);
        }
    }

    @Test void aBrakeStillHeldBrakesFirstAndFindsReverseLikeOneJustPressed() {
        Run r = run(60, t -> t < 1 ? 0 : t < 3 ? GAS : S);
        assertEquals(-1, r.gearBefore);
        assertEquals(1, r.gearSoon, "a quarter of a second later it still brakes");
        assertEquals(0, r.zSoon, 0.05, "and stands");
        assertEquals(-1, r.gearLater, "held on, it backs up as always");
        assertTrue(r.back > 1, "backwards: " + r.back);
        assertEquals(1, r.corrections);
        assertEquals(1, r.serverCorrections);
    }

    /** A car in first with nothing armed (the grid's standing start): the same bits as before the gear was reset. */
    @Test void aStandingStartKeepsItsBits() {
        PhysCar car = Bench.car(new Bench.World(), Bench.sedan(), 0, 0, 0);
        CarState s = car.state(), pose = CarState.decode(car.save());
        assertEquals(1, s.gear);
        CarState old = s.copy();
        System.arraycopy(pose.compression, 0, old.compression, 0, old.compression.length);
        java.util.Arrays.fill(old.spin, 0);
        old.offWheels = 0;
        ResetPoses.stand(s, pose);
        assertArrayEquals(old.encode(), s.encode());
    }
}
