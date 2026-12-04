package fun.cuzzilla.smp.polish.core;

/**
 * The /trade handshake without a server: both sides mark "ready", then a countdown runs; ANY change to either offer
 * (or un-readying) resets both ready flags and the countdown, so nobody can swap an item in at the last moment.
 * The swap happens exactly once ({@link #settle}).
 */
public final class TradeFlow {
    public enum Tick { WAITING, COUNTING, EXECUTE, SETTLED }

    private final int countdownTicks;
    private boolean readyA, readyB, settled;
    private int left = -1;

    public TradeFlow(int countdownTicks) {
        if (countdownTicks < 1) throw new IllegalArgumentException("countdown must be >= 1 tick");
        this.countdownTicks = countdownTicks;
    }

    /** An offer changed: everyone has to confirm again. */
    public void changed() {
        if (settled) return;
        readyA = readyB = false;
        left = -1;
    }

    public void toggleReady(boolean sideA) {
        if (settled) return;
        if (sideA) readyA = !readyA; else readyB = !readyB;
        left = readyA && readyB ? countdownTicks : -1;
    }

    /** One server tick. EXECUTE is returned exactly once; afterwards only SETTLED. */
    public Tick tick() {
        if (settled) return Tick.SETTLED;
        if (!(readyA && readyB) || left < 0) return Tick.WAITING;
        if (--left > 0) return Tick.COUNTING;
        settled = true;
        return Tick.EXECUTE;
    }

    /** Cancel/close: the flow is over (true only the first time: return the items exactly once). */
    public boolean settle() {
        if (settled) return false;
        settled = true;
        return true;
    }

    public boolean ready(boolean sideA) { return sideA ? readyA : readyB; }
    public int ticksLeft() { return left; }
    public boolean settled() { return settled; }
}
