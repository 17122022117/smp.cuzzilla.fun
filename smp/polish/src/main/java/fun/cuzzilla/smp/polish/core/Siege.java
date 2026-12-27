package fun.cuzzilla.smp.polish.core;

/**
 * A raid on a protected base (docs/BASE-PROTECTION.md § 2): how long digging and walling take, and when it is over. Pure.
 * <p>
 * The two sides are tied together by one number: putting a wall block up keeps a defender busy for {@code wall} times what
 * digging it costs a raider. So with equal numbers a raider who keeps digging always gets through, whatever the walls are made
 * of, and one who is kept from digging for long enough doesn't: the fight decides.
 */
public final class Siege {
    /** {@code dig}: times normal; {@code digMaxMs}: no block takes longer; {@code wall}: see above; {@code pastMs}: squeezing past one
     *  block that can't be dug; {@code idleMs}, {@code totalMs}: when it is over. */
    public record Config(double dig, long digMaxMs, double wall, long pastMs, long idleMs, long totalMs) {}

    public enum End { NONE, IDLE, TIME }

    private final Config cfg;
    private final long start;
    private long acted;

    public Siege(Config cfg, long now) {
        this.cfg = cfg;
        this.start = now;
        this.acted = now;
    }

    /** A raider dug, hit or squeezed. */
    public void act(long now) { acted = Math.max(acted, now); }

    public End over(long now) {
        if (now - start >= cfg.totalMs()) return End.TIME;
        return now - acted >= cfg.idleMs() ? End.IDLE : End.NONE;
    }

    public long left(long now) { return Math.max(0, start + cfg.totalMs() - now); }

    /** How much faster (or slower) than normal this block must go for this player: 1 = normal. {@code normalMs}: what they'd need. */
    public static double speed(Config c, double normalMs) {
        if (normalMs <= 0) return 1;
        return normalMs / Math.min(c.digMaxMs(), normalMs * c.dig());
    }

    /** What digging a block of this hardness costs a raider with a diamond tool. */
    public static double digMs(Config c, double hardness) {
        return Math.min(c.digMaxMs(), 1000 * hardness * 1.5 / 8 * c.dig());
    }

    /** How long a defender waits after a wall block of this hardness; {@code stuck}: one raiders can't dig, only squeeze past. */
    public static long wallMs(Config c, double hardness, boolean stuck) {
        return Math.round(c.wall() * (stuck ? c.pastMs() : digMs(c, Math.max(0, hardness))));
    }
}
