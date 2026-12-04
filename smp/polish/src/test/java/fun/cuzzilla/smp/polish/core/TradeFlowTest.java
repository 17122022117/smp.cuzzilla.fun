package fun.cuzzilla.smp.polish.core;

import fun.cuzzilla.smp.polish.core.TradeFlow.Tick;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class TradeFlowTest {
    @Test void bothReadyThenCountdownThenExactlyOneExecute() {
        var f = new TradeFlow(3);
        assertEquals(Tick.WAITING, f.tick());
        f.toggleReady(true);
        assertEquals(Tick.WAITING, f.tick());
        assertTrue(f.ready(true) && !f.ready(false));
        f.toggleReady(false);
        assertEquals(3, f.ticksLeft());
        assertEquals(Tick.COUNTING, f.tick());
        assertEquals(Tick.COUNTING, f.tick());
        assertEquals(Tick.EXECUTE, f.tick());
        assertEquals(Tick.SETTLED, f.tick());
        assertFalse(f.settle(), "already settled: no second return of items");
        f.changed();
        f.toggleReady(true);
        assertEquals(Tick.SETTLED, f.tick());
    }

    @Test void anyChangeResetsEverything() {
        var f = new TradeFlow(3);
        f.toggleReady(true);
        f.toggleReady(false);
        f.tick();
        f.changed();
        assertFalse(f.ready(true) || f.ready(false));
        assertEquals(-1, f.ticksLeft());
        assertEquals(Tick.WAITING, f.tick());
        f.toggleReady(true);
        f.toggleReady(false);
        f.toggleReady(true); // un-ready
        assertEquals(Tick.WAITING, f.tick());
    }

    @Test void cancelIsOnceAndBlocksExecute() {
        var f = new TradeFlow(1);
        assertTrue(f.settle());
        assertFalse(f.settle());
        f.toggleReady(true);
        f.toggleReady(false);
        assertEquals(Tick.SETTLED, f.tick());
        assertTrue(f.settled());
        assertThrows(IllegalArgumentException.class, () -> new TradeFlow(0));
    }

    @Test void randomEventsNeverExecuteTwiceOrWithoutAFullCountdown() {
        Random r = new Random(9);
        for (int run = 0; run < 2000; run++) {
            var f = new TradeFlow(5);
            int executes = 0, quietTicks = 0;
            for (int step = 0; step < 200; step++) {
                switch (r.nextInt(6)) {
                    case 0 -> { f.changed(); quietTicks = 0; }
                    case 1 -> { f.toggleReady(true); quietTicks = 0; }
                    case 2 -> { f.toggleReady(false); quietTicks = 0; }
                    default -> {
                        boolean both = f.ready(true) && f.ready(false);
                        Tick t = f.tick();
                        if (t == Tick.EXECUTE) {
                            executes++;
                            assertTrue(both && quietTicks >= 4, "executed without a full quiet countdown");
                        }
                        quietTicks++;
                    }
                }
            }
            assertTrue(executes <= 1);
        }
    }
}
