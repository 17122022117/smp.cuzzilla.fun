package fun.cuzzilla.smp.polish.core;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Which moving pictures one player's client holds (PictureNet). Pure bookkeeping: the server decides, the client only
 * says how much memory it has. One picture is sent at a time, nearest first. When the memory is full, pictures out of
 * sight go first (longest unseen first), then one that is clearly farther away than the new one (not merely a bit
 * farther, or two pictures would push each other out for ever as the player walks between them). What doesn't fit keeps
 * being pushed frame by frame like before.
 */
public final class PictureShelf {
    /** A picture near the player: its key, what it costs in the client's memory, how far away it is. */
    public record Want(int key, int memory, double distance) {}

    /** An entry in the client's memory (or on its way there). */
    public static final class Held {
        public final int key, memory;
        double distance;
        long seen;
        final long since;
        /** Every byte has arrived and was acknowledged: the client plays it by itself. */
        boolean playing;

        Held(int key, int memory, double distance, long now) {
            this.key = key;
            this.memory = memory;
            this.distance = distance;
            this.seen = this.since = now;
        }
    }

    /** Out of sight this long: its memory is given back even if nobody needs it. */
    public static final long FORGET_MS = 120_000;
    /** Walked away while it was still being sent: stop after this long. */
    public static final long GIVE_UP_MS = 4_000;
    /** A picture stays at least this long before a nearer one may take its place. */
    public static final long STAY_MS = 15_000;

    private final Map<Integer, Held> held = new LinkedHashMap<>();
    private final Set<Integer> refused = new HashSet<>();
    private final long cap;
    private int sending = -1;

    public PictureShelf(long cap) {
        this.cap = cap;
    }

    public long used() {
        long n = 0;
        for (Held h : held.values()) n += h.memory;
        return n;
    }

    public long cap() {
        return cap;
    }

    public boolean plays(int key) {
        Held h = held.get(key);
        return h != null && h.playing;
    }

    public boolean holds(int key) {
        return held.containsKey(key);
    }

    /** The picture being sent, or -1. */
    public int sending() {
        return sending;
    }

    public List<Integer> keys() {
        return List.copyOf(held.keySet());
    }

    /** The client has all of it. */
    public void arrived(int key) {
        Held h = held.get(key);
        if (h != null) h.playing = true;
        if (sending == key) sending = -1;
    }

    /** Deleted or changed on the server; true when the client has (some of) it and must be told. */
    public boolean forget(int key) {
        refused.remove(key);
        if (sending == key) sending = -1;
        return held.remove(key) != null;
    }

    /** The client couldn't use it: not again on this connection. */
    public void refuse(int key) {
        forget(key);
        refused.add(key);
    }

    /** What to do after a look around: pictures the client must drop, then one to start sending (-1 = none). */
    public record Plan(List<Integer> drop, int send) {}

    /** Once a second with everything near the player. */
    public Plan look(List<Want> near, long now) {
        List<Integer> drop = new ArrayList<>();
        Set<Integer> seen = new HashSet<>();
        for (Want w : near) {
            Held h = held.get(w.key);
            if (h == null) continue;
            h.seen = now;
            h.distance = w.distance;
            seen.add(w.key);
        }
        for (Held h : List.copyOf(held.values()))
            if (!seen.contains(h.key) && now - h.seen >= (h.key == sending ? GIVE_UP_MS : FORGET_MS)) {
                forget(h.key);
                drop.add(h.key);
            }
        if (sending >= 0) return new Plan(drop, -1);
        List<Want> next = new ArrayList<>(near);
        next.sort(Comparator.comparingDouble(Want::distance));
        for (Want w : next) {
            if (held.containsKey(w.key) || refused.contains(w.key) || w.memory > cap) continue;
            List<Held> out = room(w, seen, now);
            if (out == null) continue;                                   // a smaller one further on may still fit
            for (Held h : out) {
                forget(h.key);
                drop.add(h.key);
            }
            held.put(w.key, new Held(w.key, w.memory, w.distance, now));
            sending = w.key;
            return new Plan(drop, w.key);
        }
        return new Plan(drop, -1);
    }

    /** What has to go so that {@code w} fits, or null when it can't. */
    private List<Held> room(Want w, Set<Integer> seen, long now) {
        long free = cap - used();
        List<Held> out = new ArrayList<>();
        if (free >= w.memory) return out;
        List<Held> can = new ArrayList<>();
        for (Held h : held.values())
            if (!seen.contains(h.key) || now - h.since >= STAY_MS && h.distance > w.distance * 1.5 + 6) can.add(h);
        can.sort(Comparator.comparing((Held h) -> seen.contains(h.key)).thenComparingLong(h -> h.seen)
                .thenComparingDouble(h -> -h.distance));
        for (Held h : can) {
            out.add(h);
            free += h.memory;
            if (free >= w.memory) return out;
        }
        return null;
    }
}
