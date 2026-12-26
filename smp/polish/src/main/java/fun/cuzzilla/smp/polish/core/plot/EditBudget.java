package fun.cuzzilla.smp.polish.core.plot;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * How many blocks WorldEdit may still change for a player: {@link #PER_EDIT} at once, {@link #PER_MINUTE} in any minute.
 * An edit is given its allowance before it starts and reports what it really changed afterwards; one at a time per player.
 */
public final class EditBudget {
    public static final int PER_EDIT = 100_000, PER_MINUTE = 500_000;
    private static final long WINDOW_MS = 60_000;

    private record Spent(long at, int blocks) {}

    private final Map<UUID, ArrayDeque<Spent>> spent = new HashMap<>();
    private final Map<UUID, Integer> running = new HashMap<>();

    public synchronized boolean busy(UUID who) { return running.containsKey(who); }

    /** Blocks this edit may change; 0 = nothing left this minute; -1 = one is running already. {@link #done} ends it. */
    public synchronized int start(UUID who, long now) {
        if (running.containsKey(who)) return -1;
        int left = Math.min(PER_EDIT, PER_MINUTE - used(who, now));
        if (left <= 0) return 0;
        running.put(who, left);
        return left;
    }

    public synchronized void done(UUID who, int changed, long now) {
        if (running.remove(who) == null) return;
        if (changed > 0) spent.computeIfAbsent(who, u -> new ArrayDeque<>()).add(new Spent(now, changed));
    }

    /** Seconds until something is free again (at least 1). */
    public synchronized int waitSeconds(UUID who, long now) {
        used(who, now);
        ArrayDeque<Spent> q = spent.get(who);
        return q == null || q.isEmpty() ? 1 : (int) Math.max(1, (q.getFirst().at + WINDOW_MS - now + 999) / 1000);
    }

    private int used(UUID who, long now) {
        ArrayDeque<Spent> q = spent.get(who);
        if (q == null) return 0;
        while (!q.isEmpty() && now - q.getFirst().at >= WINDOW_MS) q.removeFirst();
        if (q.isEmpty()) spent.remove(who);
        int n = 0;
        for (Spent s : q) n += s.blocks;
        return n;
    }
}
