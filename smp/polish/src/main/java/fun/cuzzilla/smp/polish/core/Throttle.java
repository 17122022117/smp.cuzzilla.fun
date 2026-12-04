package fun.cuzzilla.smp.polish.core;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Two small timers for warps. {@link #cooldownLeft}: time until a key may act again after its last success.
 * {@link #failures}: at most {@code max} failures per {@code windowMs} per key (wrong warp codes = brute force).
 */
public final class Throttle<K> {
    private final Map<K, Long> lastSuccess = new ConcurrentHashMap<>();
    private final Map<K, Deque<Long>> fails = new ConcurrentHashMap<>();

    public long cooldownLeft(K key, long nowMs, long cooldownMs) {
        Long last = lastSuccess.get(key);
        if (last == null) return 0;
        return Math.max(0, last + cooldownMs - nowMs);
    }

    public void success(K key, long nowMs) {
        lastSuccess.put(key, nowMs);
    }

    public Long lastSuccess(K key) {
        return lastSuccess.get(key);
    }

    /** Records a failure; true while the key is still within its allowance (false = blocked). */
    public boolean fail(K key, long nowMs, int max, long windowMs) {
        Deque<Long> d = fails.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (d) {
            while (!d.isEmpty() && nowMs - d.peekFirst() >= windowMs) d.pollFirst();
            d.addLast(nowMs);
            return d.size() <= max;
        }
    }

    /** Time until the key may try again (0 = may try now). */
    public long blockedFor(K key, long nowMs, int max, long windowMs) {
        Deque<Long> d = fails.get(key);
        if (d == null) return 0;
        synchronized (d) {
            while (!d.isEmpty() && nowMs - d.peekFirst() >= windowMs) d.pollFirst();
            if (d.size() < max) return 0;
            // the oldest failures must age out until fewer than max remain
            long[] ts = d.stream().mapToLong(Long::longValue).toArray();
            return Math.max(0, ts[d.size() - max] + windowMs - nowMs);
        }
    }
}
