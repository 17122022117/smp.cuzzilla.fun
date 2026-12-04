package fun.cuzzilla.smp.polish.core;

/**
 * Sleep at "percent % of the players who aren't AFK". Vanilla (26.3 SleepStatus) needs
 * {@code max(1, ceil(active * rule / 100))} sleepers, where active = every non-spectator player in the world, AFK or
 * not. We can't change that formula, so we pick the game rule value that makes vanilla need exactly our number.
 */
public final class SleepMath {
    private SleepMath() {}

    /** Sleepers we want: percent % of the non-AFK players, rounded up, at least 1 (vanilla never skips with 0). */
    public static int needed(int nonAfk, int percent) {
        check(percent);
        if (nonAfk < 0) throw new IllegalArgumentException("negative player count");
        return Math.max(1, (int) Math.ceil(nonAfk * percent / 100.0));
    }

    /** What vanilla needs for a game rule value. */
    public static int vanillaNeeded(int active, int rule) {
        return Math.max(1, (int) Math.ceil(active * rule / 100.0f));
    }

    /**
     * The game rule value (0..100) for which vanilla needs exactly {@code needed(nonAfk, percent)} sleepers among
     * {@code active} players. If that's impossible (more needed than players: only when nobody counts), 100.
     */
    public static int rule(int active, int nonAfk, int percent) {
        if (active < 0 || nonAfk > active) throw new IllegalArgumentException("nonAfk must be within 0..active");
        int want = needed(nonAfk, percent);
        if (active == 0) return percent;
        for (int r = 0; r <= 100; r++) if (vanillaNeeded(active, r) == want) return r;
        return 100;
    }

    private static void check(int percent) {
        if (percent < 0 || percent > 100) throw new IllegalArgumentException("percent must be 0..100");
    }
}
