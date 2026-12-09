package fun.cuzzilla.smp.polish.core;

/**
 * The season finale's signal (owner 2026-12-10): clear until the last day, then it fades - slowly through the last day
 * (1 -> 0.7), faster in the final two hours (0.7 -> 0.15), and dies in the last minute (-> 0). After the end it is clear
 * again (the archive is open). Pure: time to the end in, signal strength / phase / event rate out.
 */
public final class FinaleCurve {
    public static final long DAY = 86_400_000L, FINAL = 2 * 3_600_000L, GATHER = 10 * 60_000L, BLACKOUT = 60_000L;

    public enum Phase { CALM, FADING, FINAL, GATHER, BLACKOUT, OVER }

    private FinaleCurve() {
    }

    public static Phase phase(long msToEnd) {
        if (msToEnd <= 0) return Phase.OVER;
        if (msToEnd <= BLACKOUT) return Phase.BLACKOUT;
        if (msToEnd <= GATHER) return Phase.GATHER;
        if (msToEnd <= FINAL) return Phase.FINAL;
        if (msToEnd <= DAY) return Phase.FADING;
        return Phase.CALM;
    }

    /** 1 = clear, 0 = lost. */
    public static double signal(long msToEnd) {
        if (msToEnd <= 0 || msToEnd > DAY) return 1.0;
        if (msToEnd > FINAL) return 0.7 + 0.3 * (msToEnd - FINAL) / (double) (DAY - FINAL);
        if (msToEnd > BLACKOUT) return 0.15 + 0.55 * (msToEnd - BLACKOUT) / (double) (FINAL - BLACKOUT);
        return 0.15 * msToEnd / (double) BLACKOUT;
    }

    /** Glitch events per player per second: rare at 0.7 (~1 per 4 min), a couple a minute near the end. */
    public static double eventRate(double signal) {
        double loss = Math.max(0, Math.min(1, 1 - signal));
        return loss * loss * 0.05;
    }

    /** "73 %" for the bar. */
    public static int percent(double signal) {
        return (int) Math.round(Math.max(0, Math.min(1, signal)) * 100);
    }
}
