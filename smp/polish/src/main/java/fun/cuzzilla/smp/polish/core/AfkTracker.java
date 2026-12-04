package fun.cuzzilla.smp.polish.core;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Who is away: a player is AFK when their last real input (looking around, chat, commands, clicks, sneaking, hotbar)
 * is at least {@code threshold} old. Passive movement (water, pistons, minecarts) is not input, so it never counts.
 */
public final class AfkTracker<K> {
    private final Map<K, Long> last = new ConcurrentHashMap<>();
    private final long thresholdMs;

    public AfkTracker(long thresholdMs) {
        if (thresholdMs <= 0) throw new IllegalArgumentException("threshold must be positive");
        this.thresholdMs = thresholdMs;
    }

    public void active(K who, long nowMs) {
        last.merge(who, nowMs, Math::max);
    }

    /** Unknown players are treated as just active (a fresh join is not AFK). */
    public boolean afk(K who, long nowMs) {
        Long t = last.get(who);
        return t != null && nowMs - t >= thresholdMs;
    }

    public void forget(K who) {
        last.remove(who);
    }

    public long thresholdMs() {
        return thresholdMs;
    }
}
