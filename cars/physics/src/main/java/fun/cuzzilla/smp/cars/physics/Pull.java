package fun.cuzzilla.smp.cars.physics;

/**
 * How strongly the cars accelerate (owner 2026-12-27: with every gear in use they went by too fast to be felt; after driving it:
 * "Calm is perfect, for both SMP and racing"). FULL is the calibrated engine. CALM keeps that engine, and with it hills, block
 * steps, shoving and the top speed, but lets only a share of the push that is left over ({@link CarSpec.Box#pace}) speed the car up,
 * with the gears spread so each lasts a little longer than the one before. The numbers per car: that share, then the upshifts at full
 * throttle as shares of the top speed; solved on the pack's geometry. How it feels is pinned by CalmFeelTest (docs/GEARBOX-PLAN.md, 8).
 */
public enum Pull {
    FULL, CALM;

    /** The strength of this name, any case; {@code other} for none or an unknown one. */
    public static Pull of(String name, Pull other) {
        if (name != null) for (Pull p : values()) if (p.name().equalsIgnoreCase(name.trim())) return p;
        return other;
    }

    /** Sets a calibrated car to this strength, whichever it had; a car without {@link CarSpec.Box} or a table stays. */
    public CarSpec on(CarSpec s, boolean race) {
        if (s.box == null) return s;
        double[] t = this == FULL ? null : race ? race(s.id) : smp(s.id);
        s.box.pace = t == null ? 1 : t[0];
        s.box.rise = t == null ? 0 : rise(s.id);
        s.box.low = t != null && CRAWLERS.contains(s.id) ? 2 : 1;
        s.gearTo(t == null ? Cars.shifts(s.id) : java.util.Arrays.copyOfRange(t, 1, t.length));
        s.balance();
        return s;
    }

    /** Their first gear climbs block steps; on a road the shift out of it came too soon to be felt. */
    private static final java.util.Set<String> CRAWLERS = java.util.Set.of("quad", "crocodile", "prospector");

    /** The truck's push dies away soonest, so its share grows most. */
    static double rise(String id) { return id.equals("longhauler") ? 1 : 0; }

    private static double[] smp(String id) {
        switch (id) {
            case "quad": return new double[]{0.67, 0.34, 0.46, 0.69, 0.8, 0.87};
            case "cagouille": return new double[]{0.21, 0.37, 0.61, 0.79};
            case "crocodile": return new double[]{0.23, 0.27, 0.4, 0.59, 0.74, 0.86};
            case "prospector": return new double[]{0.18, 0.28, 0.42, 0.62, 0.74, 0.85};
            case "diplomat": return new double[]{0.19, 0.34, 0.55, 0.72, 0.84};
            case "diplomat_estate": return new double[]{0.19, 0.32, 0.53, 0.7, 0.83};
            case "hippo": return new double[]{0.15, 0.32, 0.53, 0.7, 0.83};
            case "highwayman": return new double[]{0.20, 0.33, 0.54, 0.71, 0.84};
            case "thunderclap": return new double[]{0.11, 0.29, 0.48, 0.64, 0.76, 0.86};
            case "vandal": return new double[]{0.13, 0.29, 0.48, 0.64, 0.76, 0.86};
            case "longhauler": return new double[]{0.18, 0.25, 0.36, 0.52, 0.68, 0.78, 0.87};
            default: return null;
        }
    }

    private static double[] race(String id) {
        switch (id) {
            case "quad": return new double[]{0.75, 0.35, 0.48, 0.71, 0.81, 0.88};
            case "cagouille": return new double[]{0.41, 0.41, 0.65, 0.82};
            case "crocodile": return new double[]{0.44, 0.3, 0.45, 0.64, 0.75, 0.86};
            case "prospector": return new double[]{0.33, 0.3, 0.45, 0.63, 0.76, 0.85};
            case "diplomat": return new double[]{0.39, 0.36, 0.58, 0.73, 0.85};
            case "diplomat_estate": return new double[]{0.43, 0.36, 0.57, 0.72, 0.85};
            case "hippo": return new double[]{0.26, 0.34, 0.55, 0.71, 0.84};
            case "highwayman": return new double[]{0.43, 0.36, 0.57, 0.73, 0.85};
            case "thunderclap": return new double[]{0.26, 0.32, 0.52, 0.67, 0.78, 0.87};
            case "vandal": return new double[]{0.30, 0.32, 0.52, 0.67, 0.78, 0.87};
            case "longhauler": return new double[]{0.35, 0.26, 0.42, 0.55, 0.67, 0.77, 0.85};
            default: return null;
        }
    }
}
