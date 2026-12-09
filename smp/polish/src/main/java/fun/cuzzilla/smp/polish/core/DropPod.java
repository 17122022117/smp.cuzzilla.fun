package fun.cuzzilla.smp.polish.core;

import java.util.UUID;

/**
 * One landed Signal Drop: where, when it unlocks, when it goes quiet, who claimed it (first item taken). Pure.
 * Despawn = {@code despawnMs} after unlocking, or as soon as it is empty after a claim.
 */
public final class DropPod {
    public final String world;
    public final int x, y, z;
    public final long landedAt, unlockAt, despawnAt;
    public UUID claimedBy;
    public String claimedName;

    /** A pod landing now: unlocks after {@code unlockMs}, goes quiet {@code despawnMs} after that. */
    public static DropPod landing(String world, int x, int y, int z, long landedAt, long unlockMs, long despawnMs) {
        return new DropPod(world, x, y, z, landedAt, landedAt + unlockMs, landedAt + unlockMs + despawnMs);
    }

    /** Exact times (loading a saved pod). */
    public DropPod(String world, int x, int y, int z, long landedAt, long unlockAt, long despawnAt) {
        this.world = world;
        this.x = x;
        this.y = y;
        this.z = z;
        this.landedAt = landedAt;
        this.unlockAt = unlockAt;
        this.despawnAt = despawnAt;
    }

    public boolean locked(long now) {
        return now < unlockAt;
    }

    public long remainingMs(long now) {
        return Math.max(0, unlockAt - now);
    }

    /** "9:41" countdown text. */
    public static String clock(long ms) {
        long s = (ms + 999) / 1000;
        return (s / 60) + ":" + String.format("%02d", s % 60);
    }

    /** First item taken claims it; later takers don't. True when this call claimed it. */
    public boolean claim(UUID who, String name, long now) {
        if (locked(now) || claimedBy != null) return false;
        claimedBy = who;
        claimedName = name;
        return true;
    }

    public boolean gone(long now, boolean empty) {
        return !locked(now) && (now >= despawnAt || (empty && claimedBy != null));
    }

    public String key() {
        return world + ":" + x + ":" + y + ":" + z;
    }
}
