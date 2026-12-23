package fun.cuzzilla.smp.polish.core.race;

import java.util.function.DoubleSupplier;
import java.util.function.IntToDoubleFunction;

/**
 * The one seam where a race car's own step becomes server time (docs/RACING-PLAN.md § Timing in server view): every
 * start, checkpoint, split, finish and penalty is judged in server view through here, never by a client-stated time
 * or a latency. The source is the cars' race clock, {@code CarNet.serverMs(Body, seq)} (CarServer.serverMs: the car's
 * step against the low edge of its driver's report timing, never lower than when a release was stamped on it), so a
 * client that holds its reports back is never credited earlier than they imply.
 */
public interface RaceClock {
    /** Server seconds (on the game's clock) at the end of car step {@code seq}; NaN while the car's clock is unknown. */
    double seconds(int seq);

    /** Steps per second of the cars' simulation (Net.STEP_HZ). */
    int STEP_HZ = 120;

    /**
     * The race clock read in the game's seconds: {@code serverMs} is CarNet.serverMs for the car (ms on CarNet.clock()),
     * {@code offsetMs} the game clock's ms minus CarNet.clock()'s now (both run at the same rate; tests jump the game
     * clock, so it is read at each call).
     */
    static RaceClock served(IntToDoubleFunction serverMs, DoubleSupplier offsetMs) {
        return seq -> (serverMs.applyAsDouble(seq) + offsetMs.getAsDouble()) / 1000.0;
    }
}
