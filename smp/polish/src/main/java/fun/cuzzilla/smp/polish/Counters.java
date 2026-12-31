package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.CounterBook;
import fun.cuzzilla.smp.polish.core.CounterBook.Span;
import fun.cuzzilla.smp.polish.core.Days;
import java.io.File;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

/**
 * The counter store (docs/COUNTERS.md): named numbers per player that vanilla doesn't count or counts too generously. All
 * books are in memory, so somebody who already left can still win the evening; a count is a map lookup. Main thread only.
 * Whoever counts asks {@link Fair} first. Off ({@code engage.counters.enabled}): nothing is counted, what is there stays.
 */
final class Counters implements Listener {
    record Row(UUID who, String name, long value) {}

    private static final long SAVE_TICKS = 600;                // 30 s: what a crash may cost
    private final SmpPolish plugin;
    private final CounterStore store;
    private final Map<UUID, CounterBook> books;
    private final Set<UUID> changed = new HashSet<>();
    private final boolean on;
    private Days days;

    Counters(SmpPolish plugin) {
        this.plugin = plugin;
        on = plugin.settings().on("engage.counters.enabled") && !plugin.sideServer();
        store = new CounterStore(new File(plugin.getDataFolder(), "counters"), plugin.getLogger());
        books = on ? store.load() : new HashMap<>();
        store.broken.forEach((id, note) -> {
            OfflinePlayer p = Bukkit.getOfflinePlayer(id);
            plugin.relay().admin("counters of " + (p.getName() == null ? id : p.getName()) + " are paused: " + note);
        });
        if (on) Bukkit.getScheduler().runTaskTimer(plugin, this::flush, SAVE_TICKS, SAVE_TICKS);
        plugin.testHooks().state("counters", a -> {            // `state counters <player>`
            CounterBook b = books.get(Bukkit.getOfflinePlayer(a.trim()).getUniqueId());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("on", on);
            m.put("numbers", b == null ? List.of() : b.lines());
            return m;
        });
        plugin.testHooks().state("counters-add", a -> {        // `state counters-add <player> <key> <n>`: past the gate
            String[] v = a.trim().split("\\s+");
            add(Bukkit.getPlayerExact(v[0]), v[1], Long.parseLong(v[2]));
            return Map.of("ok", true);
        });
        plugin.testHooks().state("counters-cost", a -> {       // ns per count, measured here and now
            CounterBook b = new CounterBook("cost");
            int n = 200_000;
            long day = today(), week = week(), t = System.nanoTime();
            for (int i = 0; i < n; i++) b.add("k" + (i & 63), 1, day, week);
            return Map.of("ns", (System.nanoTime() - t) / (double) n);
        });
    }

    private Days days() {
        var s = plugin.settings();
        if (days == null || !days.at().equals(s.dailyAt()) || !days.zone().equals(s.zone())) days = new Days(s.dailyAt(), s.zone());
        return days;
    }

    private long today() { return days().day(plugin.clock().now()); }

    private long week() { return days().week(plugin.clock().now()); }

    /** The book to count in, or null while this player's counters are off or paused. */
    private CounterBook open(Player p) {
        UUID id = p.getUniqueId();
        if (!on || store.broken.containsKey(id)) return null;
        CounterBook b = books.computeIfAbsent(id, k -> new CounterBook(p.getName()));
        b.name(p.getName());
        changed.add(id);
        return b;
    }

    void add(Player p, String key, long by) {
        if (by <= 0) return;
        CounterBook b = open(p);
        if (b != null) b.add(key, by, today(), week());
    }

    /** A best (km/h, cm...): true when it beats their best ever. */
    boolean best(Player p, String key, long value) {
        if (value <= 0) return false;
        CounterBook b = open(p);
        return b != null && b.best(key, value, today(), week());
    }

    long get(UUID who, String key, Span span) {
        CounterBook b = books.get(who);
        return b == null ? 0 : b.get(key, span, today(), week());
    }

    /** Everybody who has any, the most first; equal ones by name. */
    List<Row> top(String key, Span span) {
        long day = today(), week = week();
        List<Row> out = new ArrayList<>();
        books.forEach((id, b) -> {
            long v = b.get(key, span, day, week);
            if (v > 0) out.add(new Row(id, b.name(), v));
        });
        out.sort(Comparator.comparingLong(Row::value).reversed().thenComparing(Row::name));
        return out;
    }

    private void flush() {
        changed.addAll(store.takeFailed());
        for (UUID id : changed) save(id);
        changed.clear();
    }

    private void save(UUID id) {
        CounterBook b = books.get(id);
        if (b != null) store.save(id, b.copy());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onQuit(PlayerQuitEvent e) {
        // (a tick later: getting out of a car on the way out still counts its last metres)
        if (!plugin.isEnabled()) return;
        UUID id = e.getPlayer().getUniqueId();
        Bukkit.getScheduler().runTask(plugin, () -> { if (changed.remove(id)) save(id); });
    }

    /** After every feature has closed. */
    void shutdown() {
        flush();
        store.close();
    }
}
