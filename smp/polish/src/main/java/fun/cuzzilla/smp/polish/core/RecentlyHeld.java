package fun.cuzzilla.smp.polish.core;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.function.BiPredicate;

/**
 * What one player really held in the last few seconds (owner 12-22: in creative the client sends every moved item back
 * as a new copy, and the test plot's clean-up stripped our own data from it, so an armored elytra lost its wings mid-air).
 * A copy that matches something the server itself had in their inventory a moment ago is theirs; anything else is made up.
 */
public final class RecentlyHeld<T> {
    private record Snapshot<T>(long at, List<T> items) {}

    private final long windowMs;
    private final Deque<Snapshot<T>> snaps = new ArrayDeque<>();

    public RecentlyHeld(long windowMs) { this.windowMs = windowMs; }

    /** What the server has in their inventory right now (before the client's change is applied). */
    public void remember(long now, List<T> items) {
        prune(now);
        if (!items.isEmpty()) snaps.addLast(new Snapshot<>(now, List.copyOf(items)));
    }

    /** True when {@code item} matches something they held within the window. */
    public boolean held(long now, T item, BiPredicate<T, T> same) {
        prune(now);
        for (Snapshot<T> s : snaps)
            for (T t : s.items()) if (same.test(t, item)) return true;
        return false;
    }

    private void prune(long now) {
        while (!snaps.isEmpty() && now - snaps.peekFirst().at() > windowMs) snaps.removeFirst();
    }
}
