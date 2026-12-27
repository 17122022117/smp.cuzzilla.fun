package fun.cuzzilla.smp.cars.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * An exception while a message is handled leaves a trace (2026-12-27: a wrong String.format in the race rules threw on
 * every pose a driver sent, and all there was to see was the count of malformed messages going up).
 */
class FailedMessageTest {
    private final Rig rig = new Rig(3, new Bench.World());
    private final List<byte[]> got = new ArrayList<>();
    private final CarClient client = new CarClient(new Bench.World());
    private double t;
    private long nextTick;

    FailedMessageTest() {
        rig.taps.put(7L, got);
        rig.car(1, 0, 0, 0);
        rig.server.receive(7, client.hello(), 0);
        rig.server.watch(7, 1);
        rig.server.setDriver(1, 7, 0);
        drive(2);
        assertEquals(1, client.driving());
        assertEquals(0, rig.server.malformed);
        assertTrue(rig.failures.isEmpty());
    }

    /** Drives at 60 fps for so long; the server ticks at 20 Hz. The host's rules throw only while a message is handled. */
    private void drive(double seconds) {
        for (double end = t + seconds; t < end; t += 1 / 60.0) {
            long ms = Math.round(t * 1000);
            for (; nextTick <= ms; nextTick += 50) {
                rig.server.tick(nextTick);
            }
            for (byte[] m : new ArrayList<>(got)) {
                client.receive(m, t);
            }
            got.clear();
            for (byte[] m : new ArrayList<>(client.frame(t, CarInput.pack(1, 0, 0, 0)))) {
                receiving = true;
                rig.server.receive(7, m, ms);
                receiving = false;
            }
        }
    }

    private boolean receiving;

    @Test void aBugInTheHostsRulesIsToldWithItsExceptionAndTheCarDrivesOn() {
        RuntimeException[] thrown = new RuntimeException[1];
        rig.onMoved = () -> {
            if (receiving) {
                try {
                    String.format("%.0f", 1);                // (the very one)
                } catch (IllegalArgumentException e) {
                    thrown[0] = e;
                    throw e;
                }
            }
        };
        drive(0.5);
        rig.onMoved = () -> { };
        assertTrue(rig.server.malformed > 0, "counted as before");
        assertEquals(rig.server.malformed, rig.failures.size(), "each one told");
        Object[] last = rig.failures.getLast();
        assertEquals(7L, last[0]);
        assertEquals(Net.C_STATE, last[1]);
        assertSame(thrown[0], last[2]);
        int told = rig.failures.size();
        drive(1);
        assertEquals(told, rig.failures.size());
        assertEquals(1, client.driving(), "still at the wheel");
    }

    @Test void whatIsOnlyABadMessageIsCountedAndNotTold() {
        int before = rig.server.malformed;
        rig.server.receive(7, new byte[] {(byte) 0xff}, 3000);       // unknown type
        rig.server.receive(7, new byte[] {Net.C_STATE}, 3000);       // a report cut short
        rig.server.receive(7, new byte[0], 3000);
        assertEquals(before + 3, rig.server.malformed);
        assertTrue(rig.failures.isEmpty());
    }
}
