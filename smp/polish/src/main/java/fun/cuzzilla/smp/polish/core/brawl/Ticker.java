package fun.cuzzilla.smp.polish.core.brawl;

import java.util.ArrayDeque;

/**
 * Lines that take turns in one place: each stands for {@code stay} ticks, or only {@code hurry} when another one waits.
 * When more than {@code most} wait the oldest go: what happened just now matters more.
 */
public final class Ticker<T> {
    private final int stay, hurry, most;
    private final ArrayDeque<T> waiting = new ArrayDeque<>();
    private T now;
    private int age;

    public Ticker(int stay, int hurry, int most) {
        this.stay = stay;
        this.hurry = hurry;
        this.most = most;
    }

    public void add(T line) {
        waiting.add(line);
        while (waiting.size() > most) waiting.removeFirst();
    }

    /** Once a tick. */
    public void tick() {
        if (now != null && ++age < (waiting.isEmpty() ? stay : hurry)) return;
        now = waiting.poll();
        age = 0;
    }

    /** The line to show, or null. */
    public T now() { return now; }

    /** How much of its time is left, 1 to 0. */
    public float part() { return now == null ? 0 : Math.clamp(1 - (float) age / stay, 0, 1); }

    public void clear() {
        waiting.clear();
        now = null;
        age = 0;
    }
}
