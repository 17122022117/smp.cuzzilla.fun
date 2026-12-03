package fun.cuzzilla.smp.polish;

import org.bukkit.OfflinePlayer;
import org.bukkit.Statistic;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Vanilla statistics, cached so async readers (chat renderer, TAB/PlaceholderAPI threads) never touch Bukkit.
 * Refreshed on the main thread.
 */
final class Stats {
    record Snap(long deaths, long playTicks, long firstPlayed) {}

    private final Map<UUID, Snap> cache = new ConcurrentHashMap<>();

    static Snap read(OfflinePlayer p) {
        return new Snap(p.getStatistic(Statistic.DEATHS), p.getStatistic(Statistic.PLAY_ONE_MINUTE), p.getFirstPlayed());
    }

    /** Main thread only. Returns the previous snapshot (null on first sight). */
    Snap refresh(OfflinePlayer p) {
        return cache.put(p.getUniqueId(), read(p));
    }

    Snap get(UUID id) {
        return cache.getOrDefault(id, new Snap(0, 0, 0));
    }

    void forget(UUID id) {
        cache.remove(id);
    }
}
