package fun.cuzzilla.smp.polish.core;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Twerking crops: which blocks a sneak can grow, and the per-player rate limit (at most N counted sneaks per second,
 * so macro-spamming sneak is no faster than a human).
 */
public final class TwerkRules {
    /** Grows like bone meal: crops, saplings, stems, berries, cocoa. Never grass/flowers/moss (they'd spread). */
    private static final Set<String> GROWABLE = Set.of("wheat", "carrots", "potatoes", "beetroots", "melon_stem",
            "pumpkin_stem", "sweet_berry_bush", "cocoa", "bamboo_sapling", "torchflower_crop", "pitcher_crop");

    private final Map<Object, Deque<Long>> recent = new ConcurrentHashMap<>();
    private final int maxPerSecond;

    public TwerkRules(int maxPerSecond) {
        if (maxPerSecond < 1) throw new IllegalArgumentException("maxPerSecond must be >= 1");
        this.maxPerSecond = maxPerSecond;
    }

    public static boolean growable(String material) {
        String m = material == null ? "" : material.toLowerCase(Locale.ROOT);
        return GROWABLE.contains(m) || (m.endsWith("_sapling") || m.equals("mangrove_propagule"));
    }

    /** True if this sneak counts (within the per-second allowance); records it. */
    public boolean count(Object who, long nowMs) {
        Deque<Long> d = recent.computeIfAbsent(who, k -> new ArrayDeque<>());
        synchronized (d) {
            while (!d.isEmpty() && nowMs - d.peekFirst() >= 1000) d.pollFirst();
            if (d.size() >= maxPerSecond) return false;
            d.addLast(nowMs);
            return true;
        }
    }

    public void forget(Object who) {
        recent.remove(who);
    }
}
