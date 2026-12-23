package fun.cuzzilla.smp.polish.core.race;

/** A lap time as every screen shows it: 1:02.346, or 58.120 under a minute (official times are to the millisecond). */
public final class LapTime {
    private LapTime() {
    }

    public static String format(double seconds) {
        if (Double.isNaN(seconds) || seconds < 0) return "-";
        long ms = Math.round(seconds * 1000);
        long m = ms / 60000, rest = ms % 60000;
        String s = String.format(java.util.Locale.ROOT, "%d.%03d", rest / 1000, rest % 1000);
        return m > 0 ? String.format(java.util.Locale.ROOT, "%d:%02d.%03d", m, rest / 1000, rest % 1000) : s;
    }
}
