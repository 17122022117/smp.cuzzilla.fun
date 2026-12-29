package fun.cuzzilla.smp.polish.core;

import static org.junit.jupiter.api.Assertions.*;

import fun.cuzzilla.smp.polish.core.WallHint.Do;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class WallHintTest {
    private final WallHint h = new WallHint();
    private long now = 1000;

    /** So many ms of the same, 50 ms a tick; what came of it. */
    private List<Do> run(int ms, boolean wall, double gas, double brake, double along, boolean quiet) {
        List<Do> out = new ArrayList<>();
        for (int t = 0; t < ms; t += 50) {
            Do d = h.step(now, wall, gas, brake, Math.abs(along), along, quiet);
            if (d != Do.NOTHING) out.add(d);
            now += 50;
        }
        return out;
    }

    private List<Do> gas(int ms) {
        return run(ms, true, 1, 0, 0.1, false);
    }

    private List<Do> reverse(int ms) {
        return run(ms, true, 0, 1, -3, false);
    }

    @Test void afterOneAndAHalfSecondsAtTheWallOnTheGas() {
        assertEquals(List.of(), gas(1500), "not before");
        assertEquals(List.of(Do.SHOW), gas(100));
        assertEquals(List.of(), gas(2000), "once");
    }

    @Test void goneAsSoonAsTheCarMoves() {
        gas(1600);
        assertEquals(List.of(Do.CLEAR), reverse(500), "and that way out was ours, not theirs");
        now += 20_000;
        assertEquals(List.of(Do.SHOW), gas(1600));
        assertEquals(List.of(Do.CLEAR), run(200, false, 1, 0, 2, false), "forwards too");
    }

    @Test void aHintThatHasFadedIsNotClearedAnymore() {
        gas(1600);
        gas(3500);
        assertEquals(List.of(), reverse(500), "something else may be there by now");
    }

    @Test void atMostEveryTenSeconds() {
        assertEquals(List.of(Do.SHOW), gas(1600));
        reverse(500);
        assertEquals(List.of(), gas(7000), "a new wall right after");
        assertEquals(List.of(Do.SHOW), gas(3000), "still there after ten seconds: again");
    }

    @Test void notWithoutAWallNotWithoutGasNotWhenQuiet() {
        assertEquals(List.of(), run(9000, false, 1, 0, 0, false), "held at the start of the drag strip, or behind a car");
        assertEquals(List.of(), run(9000, true, 0, 0, 0, false), "parked at a wall");
        assertEquals(List.of(), run(9000, true, 1, 0, 0, true), "they know it");
    }

    @Test void backingOutUnaskedCounts() {
        gas(1000);
        assertEquals(List.of(Do.BACKED_OUT), reverse(1000), "once a wall");
        gas(200);
        assertEquals(List.of(), reverse(1000), "a bump is no wall they were stuck at");
        gas(1000);
        assertEquals(List.of(), run(500, true, 1, 0, 2, false), "it came off forwards");
        run(3000, true, 0, 1, 0.1, false);
        assertEquals(List.of(), reverse(500), "reversing in the open isn't backing out");
    }

    @Test void withoutAHintInTheTenSecondsItCountsToo() {
        gas(1600);
        reverse(500);
        gas(2500);
        assertEquals(List.of(Do.BACKED_OUT), reverse(500));
    }
}
