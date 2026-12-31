package fun.cuzzilla.smp.polish.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * One player's numbers (docs/COUNTERS.md): each key has a total, the part of it since the last recap and since the last
 * weekly paper. The book notes which day and week those parts belong to; an older one reads as 0 and the next count
 * starts it afresh, so nothing has to touch every file at 21:00. Whole numbers only. Not thread-safe: one thread owns a
 * book, {@link #copy} is for the one that writes. Pure.
 */
public final class CounterBook {
    public enum Span { TOTAL, DAY, WEEK }

    /** So a book stays a small file (about 20 KB) whatever a feature does: a new key past this many isn't counted. */
    public static final int MOST = 500;

    private static final class N {
        long total, day, week;
    }

    private String name;
    private long day = Long.MIN_VALUE, week = Long.MIN_VALUE;
    private final Map<String, N> numbers = new HashMap<>();

    public CounterBook(String name) { this.name = name == null ? "?" : name; }

    /** The player's name when they were last here, for boards that list somebody who is gone. */
    public String name() { return name; }

    public void name(String n) { if (n != null && !n.isBlank()) name = n; }

    /** Counts {@code by} more. */
    public void add(String key, long by, long today, long thisWeek) {
        if (by <= 0) return;
        N n = at(key, today, thisWeek);
        if (n == null) return;
        n.total = plus(n.total, by);
        n.day = plus(n.day, by);
        n.week = plus(n.week, by);
    }

    /** A best: the highest value ever, today and this week. True when it beats the best ever. */
    public boolean best(String key, long value, long today, long thisWeek) {
        if (value <= 0) return false;
        N n = at(key, today, thisWeek);
        if (n == null) return false;
        boolean ever = value > n.total;
        n.total = Math.max(n.total, value);
        n.day = Math.max(n.day, value);
        n.week = Math.max(n.week, value);
        return ever;
    }

    public long get(String key, Span span, long today, long thisWeek) {
        N n = numbers.get(key);
        if (n == null) return 0;
        return switch (span) {
            case TOTAL -> n.total;
            case DAY -> day < today ? 0 : n.day;
            case WEEK -> week < thisWeek ? 0 : n.week;
        };
    }

    public java.util.Set<String> keys() { return java.util.Set.copyOf(numbers.keySet()); }

    private static long plus(long a, long b) { return a > Long.MAX_VALUE - b ? Long.MAX_VALUE : a + b; }

    /** (A clock set back never empties a newer day: only a later one starts afresh.) */
    private N at(String key, long today, long thisWeek) {
        if (key.isEmpty() || key.chars().anyMatch(c -> c <= ' ')) throw new IllegalArgumentException("a counter key without spaces: '" + key + "'");
        if (today > day) {
            day = today;
            for (N n : numbers.values()) n.day = 0;
        }
        if (thisWeek > week) {
            week = thisWeek;
            for (N n : numbers.values()) n.week = 0;
        }
        N n = numbers.get(key);
        if (n == null && numbers.size() < MOST) numbers.put(key, n = new N());
        return n;
    }

    public CounterBook copy() {
        CounterBook b = new CounterBook(name);
        b.day = day;
        b.week = week;
        numbers.forEach((k, n) -> {
            N c = new N();
            c.total = n.total;
            c.day = n.day;
            c.week = n.week;
            b.numbers.put(k, c);
        });
        return b;
    }

    // ------------------------------------------------------------------ as text

    public long day() { return day; }

    public long week() { return week; }

    /** {@code key total day week} per number, sorted. (Lines, not a tree: a key may hold dots, "mob" and "mob.cow" both exist.) */
    public List<String> lines() {
        List<String> out = new ArrayList<>();
        new TreeMap<>(numbers).forEach((k, n) -> out.add(k + " " + n.total + " " + n.day + " " + n.week));
        return out;
    }

    /** The book those lines were. Throws IllegalArgumentException on anything that isn't ours: the file is broken then. */
    public static CounterBook read(String name, long day, long week, List<String> lines) {
        CounterBook b = new CounterBook(name);
        b.day = day;
        b.week = week;
        for (String l : lines) {
            String[] p = l.split(" ");
            if (p.length != 4 || p[0].isEmpty()) throw new IllegalArgumentException("not a counter: '" + l + "'");
            N n = new N();
            n.total = Long.parseLong(p[1]);
            n.day = Long.parseLong(p[2]);
            n.week = Long.parseLong(p[3]);
            if (n.total < 0 || n.day < 0 || n.week < 0) throw new IllegalArgumentException("below zero: '" + l + "'");
            if (b.numbers.put(p[0], n) != null) throw new IllegalArgumentException("twice: '" + p[0] + "'");
        }
        return b;
    }
}
