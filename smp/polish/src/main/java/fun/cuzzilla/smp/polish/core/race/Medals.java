package fun.cuzzilla.smp.polish.core.race;

import java.util.List;

/**
 * Time-trial medals per track × car (owner 2026-12-23, {@code race.medals}). Their times are in the config ({@code race.medal-times}) and can
 * be changed on the running server; a medal is stored when it is won ({@link Records#earn}), so a change takes none. A car without times there
 * gets them from {@code race.medal-ratios} and the quickest lap found for that car on that exact layout with a keyboard's keys (race/tracks/&lt;id&gt;.keys.json, by the test tool KeyLap).
 * A very good lap, but a strong player was a little quicker (12-29), so gold is just under it ({@code ratios[0]} × that lap), silver and
 * bronze above. Until 12-28
 * they were measured by the simple bot's lap, which everybody beat. Neither times nor such a lap = no medals for that car there.
 */
public final class Medals {
    public enum Medal { NONE, BRONZE, SILVER, GOLD }

    /** Default ratios to that lap: gold, silver, bronze. */
    public static final List<Double> DEFAULT = List.of(0.985, 1.02, 1.06);

    /** The slowest lap for each, in seconds. */
    public record Times(double gold, double silver, double bronze) {
        /**
         * Times from the config: gold, silver, bronze; null when they can't be meant: not three, not in order, or far from this car's
         * {@code known} lap there (NaN: none known). A slip of the comma would give everybody a medal, and medals are kept.
         */
        public static Times read(List<Double> v, double known) {
            if (v == null || v.size() != 3 || !(v.get(0) > 0) || !(v.get(0) <= v.get(1)) || !(v.get(1) <= v.get(2))) return null;
            if (known > 0 && (v.get(0) < known * 0.5 || v.get(2) > known * 3)) return null;
            return new Times(v.get(0), v.get(1), v.get(2));
        }

        /** The medal a lap earns. */
        public Medal of(double lap) {
            if (!(lap > 0)) return Medal.NONE;
            return lap <= gold ? Medal.GOLD : lap <= silver ? Medal.SILVER : lap <= bronze ? Medal.BRONZE : Medal.NONE;
        }

        /** The time to beat for a medal; NaN for NONE. */
        public double target(Medal m) {
            return switch (m) {
                case GOLD -> gold;
                case SILVER -> silver;
                case BRONZE -> bronze;
                case NONE -> Double.NaN;
            };
        }
    }

    private final double gold, silver, bronze;

    /** {@code ratios}: gold, silver, bronze (each ≥ the one before; anything else falls back to the defaults). */
    public Medals(List<Double> ratios) {
        List<Double> r = ratios != null && ratios.size() == 3 && ratios.get(0) > 0 && ratios.get(0) <= ratios.get(1)
                && ratios.get(1) <= ratios.get(2) ? ratios : DEFAULT;
        gold = r.get(0);
        silver = r.get(1);
        bronze = r.get(2);
    }

    /** The times against this reference lap (to the ms, as the menu shows them); null without one. */
    public Times times(double reference) {
        return reference > 0 ? new Times(Timing.ms(reference * gold), Timing.ms(reference * silver), Timing.ms(reference * bronze)) : null;
    }

    /** The next medal up from {@code have} (GOLD stays GOLD). */
    public static Medal next(Medal have) {
        return have == Medal.GOLD ? Medal.GOLD : Medal.values()[have.ordinal() + 1];
    }
}
