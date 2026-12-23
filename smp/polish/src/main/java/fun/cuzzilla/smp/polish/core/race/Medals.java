package fun.cuzzilla.smp.polish.core.race;

import java.util.List;

/**
 * Time-trial medals per track × car (owner 2026-12-23, {@code race.medals}): bronze, silver and gold from the car's
 * reference lap on that exact layout (RefLaps). The reference is the bot's decent-but-beatable lap, so gold is a lap at
 * least as fast as the bot ({@code ratios[0]} × reference), silver and bronze a little slower. No reference = no medals
 * for that car there.
 */
public final class Medals {
    public enum Medal { NONE, BRONZE, SILVER, GOLD }

    /** Default ratios to the reference lap: gold, silver, bronze. */
    public static final List<Double> DEFAULT = List.of(1.00, 1.05, 1.12);

    private final double gold, silver, bronze;

    /** {@code ratios}: gold, silver, bronze (each ≥ the one before; anything else falls back to the defaults). */
    public Medals(List<Double> ratios) {
        List<Double> r = ratios != null && ratios.size() == 3 && ratios.get(0) > 0 && ratios.get(0) <= ratios.get(1)
                && ratios.get(1) <= ratios.get(2) ? ratios : DEFAULT;
        gold = r.get(0);
        silver = r.get(1);
        bronze = r.get(2);
    }

    /** The medal a lap earns against this reference lap (NaN or no reference: NONE). */
    public Medal of(double lap, double reference) {
        if (!(lap > 0) || !(reference > 0)) return Medal.NONE;
        if (lap <= Timing.ms(reference * gold)) return Medal.GOLD;
        if (lap <= Timing.ms(reference * silver)) return Medal.SILVER;
        if (lap <= Timing.ms(reference * bronze)) return Medal.BRONZE;
        return Medal.NONE;
    }

    /** The time to beat for a medal (to the ms, as the menu shows it); NaN without a reference or for NONE. */
    public double target(Medal m, double reference) {
        if (!(reference > 0)) return Double.NaN;
        return switch (m) {
            case GOLD -> Timing.ms(reference * gold);
            case SILVER -> Timing.ms(reference * silver);
            case BRONZE -> Timing.ms(reference * bronze);
            case NONE -> Double.NaN;
        };
    }

    /** The next medal up from {@code have} (GOLD stays GOLD). */
    public static Medal next(Medal have) {
        return have == Medal.GOLD ? Medal.GOLD : Medal.values()[have.ordinal() + 1];
    }
}
