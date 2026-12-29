package fun.cuzzilla.smp.polish.core.race;

import java.util.Locale;

/**
 * The race HUD's numbers as text (docs/RACING-PLAN.md § HUD and sounds, § Car-game review): the live lap clock in
 * tenths ("1:12.4"), deltas and gaps with their sign ("-0.31", "+1.2"), and what colour a delta is (faster = good).
 * The plugin puts these into the brand's message templates. Pure.
 */
public final class RaceText {
    private RaceText() {
    }

    /**
     * How soon a driver's row goes when a phone can't show the whole sidebar: the highest first, 0 never (your own row
     * and the leader's); the race lap bests below the drivers ({@link #ROW_BEST}) go before any of them.
     */
    public static int rowRank(boolean you, int place) {
        return you || place <= 1 ? 0 : place;
    }

    public static final int ROW_BEST = 100;

    /** The live clock: tenths, "58.3" or "1:12.4"; "-" before the lap started. */
    public static String clock(double seconds) {
        if (Double.isNaN(seconds) || seconds < 0) return "-";
        long tenths = (long) Math.floor(seconds * 10 + 1e-9);
        long m = tenths / 600, rest = tenths % 600;
        return String.format(Locale.ROOT, "%d:%02d.%d", m, rest / 10, rest % 10);   // always m:ss.s (fixed format)
    }

    /** A delta to the best ("-0.31", "+0.12", "0.00"); "" without one. */
    public static String delta(double d) {
        if (Double.isNaN(d)) return "";
        long c = Math.round(d * 100);
        if (c == 0) return "0.00";
        return (c < 0 ? "-" : "+") + String.format(Locale.ROOT, "%d.%02d", Math.abs(c) / 100, Math.abs(c) % 100);
    }

    /** A gap in a race ("+1.2", "+12.4"); "" without one. */
    public static String gap(double g) {
        if (Double.isNaN(g)) return "";
        long t = Math.round(Math.abs(g) * 10);
        return (g < 0 ? "-" : "+") + String.format(Locale.ROOT, "%d.%d", t / 10, t % 10);
    }

    /** Good (faster than the best), bad (slower) or even: the delta's colour. */
    public enum Tone { GOOD, BAD, EVEN, NONE }

    public static Tone tone(double d) {
        if (Double.isNaN(d)) return Tone.NONE;
        long c = Math.round(d * 100);
        return c < 0 ? Tone.GOOD : c > 0 ? Tone.BAD : Tone.EVEN;
    }

    /** The brand tag for a tone: glow (green) faster, blood (red) slower, iron even. */
    public static String tag(Tone t) {
        return switch (t) {
            case GOOD -> "glow";
            case BAD -> "blood";
            case EVEN, NONE -> "iron";
        };
    }

    /** "P2" style position. */
    public static String place(int p) {
        return p <= 0 ? "-" : "P" + p;
    }
}
