package fun.cuzzilla.smp.polish.core;

/**
 * A raid on a protected base (docs/BASE-PROTECTION.md § 2): how long digging and walling take, and when it is over. Pure.
 * <p>
 * The two sides are tied together by one number: putting a wall block up keeps a defender busy for {@code wall} times what
 * digging it costs a raider. So with equal numbers a raider who keeps digging always gets through, whatever the walls are made
 * of, and one who is kept from digging for long enough doesn't: the fight decides.
 * <p>
 * Thickness alone buys little time (owner 2026-12-28): after {@code warmMs} of digging, by all raiders together, no block takes
 * longer than {@code fastMs}. What a defender puts back during the raid always takes its full time, so what they do counts
 * as much as before, and the wait after it is the same all along.
 */
public final class Siege {
    /** {@code dig}: times normal; {@code digMaxMs}: no block takes longer; {@code wall}: see above; {@code pastMs}: squeezing past one
     *  block that can't be dug; {@code idleMs}, {@code totalMs}: when it is over; {@code warmMs}, {@code fastMs}: see above. */
    public record Config(double dig, long digMaxMs, double wall, long pastMs, long idleMs, long totalMs, long warmMs, long fastMs) {}

    public enum End { NONE, IDLE, TIME }

    private final Config cfg;
    private final long start;
    private long acted;
    private double dug;

    public Siege(Config cfg, long now) {
        this.cfg = cfg;
        this.start = now;
        this.acted = now;
    }

    /** A raider dug, hit or squeezed. */
    public void act(long now) { acted = Math.max(acted, now); }

    /** Somebody got through a block that took them this long (not one a defender put back). True: that was the last slow one. */
    public boolean dug(double ms) {
        boolean was = fast();
        dug += Math.max(0, ms);
        return !was && fast();
    }

    /** How much digging counted so far, in ms. */
    public double dug() { return dug; }

    /** The slow part is over: {@code fastMs} at most from now on. */
    public boolean fast() { return dug >= cfg.warmMs(); }

    public End over(long now) {
        if (now - start >= cfg.totalMs()) return End.TIME;
        return now - acted >= cfg.idleMs() ? End.IDLE : End.NONE;
    }

    public long left(long now) { return Math.max(0, start + cfg.totalMs() - now); }

    /** How much faster (or slower) than normal this block must go for this player: 1 = normal. {@code normalMs}: what they'd need. */
    public static double speed(Config c, double normalMs, boolean fast) {
        return normalMs <= 0 ? 1 : normalMs / ms(c, normalMs, fast);
    }

    /** What a block costs a raider who would normally need {@code normalMs}. */
    public static double ms(Config c, double normalMs, boolean fast) {
        double full = Math.min(c.digMaxMs(), normalMs * c.dig());
        return fast ? Math.min(c.fastMs(), full) : full;
    }

    /** Squeezing past one block that can't be dug. */
    public static long pastMs(Config c, boolean fast) { return fast ? Math.min(c.fastMs(), c.pastMs()) : c.pastMs(); }

    /** What digging a block of this hardness costs a raider with a diamond tool. */
    public static double digMs(Config c, double hardness, boolean fast) {
        return ms(c, 1000 * hardness * 1.5 / 8, fast);
    }

    /** How long a defender waits after a wall block of this hardness: by its full time, which it always takes;
     *  {@code stuck}: one raiders can't dig, only squeeze past. */
    public static long wallMs(Config c, double hardness, boolean stuck) {
        return Math.round(c.wall() * (stuck ? c.pastMs() : digMs(c, Math.max(0, hardness), false)));
    }
}
