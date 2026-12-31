package fun.cuzzilla.smp.polish.core;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.IntFunction;
import java.util.function.Predicate;

/**
 * When something said to everybody may be said (docs/AIRTIME.md): news one line at a time, never too many in a while, held
 * back for who is in a fight; one title a minute per player. {@code T} is a line as the server shows it. Pure: the caller
 * brings the time, who is here and who is busy, and does the showing.
 */
public final class AirQueue<T> {
    /** ms between two news lines; how many in {@code window} ms; how long one waits for its turn or for a player; between two titles. */
    public record Rules(long gap, int most, long window, long patience, long titleGap) {}

    public record Out<T>(UUID to, T line) {}

    private static final class Item<T> {
        final String kind;
        final long since;
        final IntFunction<T> merged;
        final List<T> lines = new ArrayList<>();

        Item(String kind, long since, IntFunction<T> merged) {
            this.kind = kind;
            this.since = since;
            this.merged = merged;
        }

        T line() { return lines.size() == 1 ? lines.get(0) : merged.apply(lines.size()); }
    }

    private record Held<T>(T line, long since) {}

    /** What didn't fit is kept for the evening recap, this much of it. */
    static final int LEFT = 50;

    private final Rules r;
    private final Deque<Item<T>> queue = new ArrayDeque<>();
    private final Deque<Long> said = new ArrayDeque<>();
    private final Map<UUID, Deque<Held<T>>> held = new LinkedHashMap<>();
    private final Map<UUID, Long> heard = new HashMap<>(), titles = new HashMap<>();
    private final Deque<T> left = new ArrayDeque<>();

    public AirQueue(Rules r) { this.r = r; }

    /**
     * One more piece of news. With {@code merged}, those of the same {@code kind} still waiting become one line that says
     * how many ("3 records changed hands"); without, each keeps its own.
     */
    public void news(String kind, T line, IntFunction<T> merged, long now) {
        if (merged != null) for (Item<T> i : queue) if (i.merged != null && i.kind.equals(kind)) {
            i.lines.add(line);
            return;
        }
        Item<T> i = new Item<>(kind, now, merged);
        i.lines.add(line);
        queue.add(i);
    }

    /** Call it about once a second: what to show to whom now. */
    public List<Out<T>> tick(long now, Collection<UUID> here, Predicate<UUID> busy) {
        List<Out<T>> out = new ArrayList<>();
        held.keySet().retainAll(here);
        heard.keySet().retainAll(here);
        titles.keySet().retainAll(here);
        // what was held back for somebody, one line at a time
        held.forEach((who, q) -> {
            Held<T> h = q.peek();
            if (h == null || now - heard.getOrDefault(who, now - r.gap()) < r.gap() || busy.test(who) && now - h.since() < r.patience()) return;
            q.poll();
            heard.put(who, now);
            out.add(new Out<>(who, h.line()));
        });
        held.values().removeIf(Collection::isEmpty);
        while (!said.isEmpty() && now - said.peek() >= r.window()) said.poll();
        while (!queue.isEmpty() && now - queue.peek().since >= r.patience()) {          // old news is no news
            for (T l : queue.poll().lines) left.add(l);
            while (left.size() > LEFT) left.poll();
        }
        if (queue.isEmpty() || said.size() >= r.most() || !said.isEmpty() && now - said.peekLast() < r.gap()) return out;
        T line = queue.poll().line();
        said.add(now);
        for (UUID who : here) {
            if (busy.test(who) || held.containsKey(who) || now - heard.getOrDefault(who, now - r.gap()) < r.gap())
                held.computeIfAbsent(who, k -> new ArrayDeque<>()).add(new Held<>(line, now));
            else {
                heard.put(who, now);
                out.add(new Out<>(who, line));
            }
        }
        return out;
    }

    /** May this player get a title now? True counts as shown. */
    public boolean title(UUID who, boolean busy, long now) {
        Long t = titles.get(who);
        if (busy || t != null && now - t < r.titleGap()) return false;
        titles.put(who, now);
        return true;
    }

    /** The news nobody was told, for the recap; empties the list. */
    public List<T> takeLeft() {
        List<T> l = List.copyOf(left);
        left.clear();
        return l;
    }
}
