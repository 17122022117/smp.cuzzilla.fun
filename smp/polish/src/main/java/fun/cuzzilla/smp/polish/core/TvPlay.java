package fun.cuzzilla.smp.polish.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * What one TV plays (docs/TV-PLAN.md): the video, the queue behind it, and where in the video everybody is
 * ({@link TvClock}). Who may do what is the caller's business. No Bukkit; main thread.
 * <p>
 * YouTube gives no length without a key, so it comes from the players' own video players. A client can say anything: a
 * length is bounded, the middle of all reports counts, and it only ever moves the progress bar and the start of the
 * next video.
 */
public final class TvPlay {
    /** One wish. {@code n} is its number on this TV, never used again while the TV runs. */
    public record Entry(int n, TvLink.Source video, String title, String channel, UUID by, String byName) {}

    public enum Added { NOW, QUEUED, FULL, YOURS_FULL, TWICE }

    /** After its last second a video gets this long before the next one starts (nobody's ending is cut off). */
    static final long TAIL_MS = 1500;
    static final long MAX_LENGTH_MS = 12 * 3600_000L, MIN_LENGTH_MS = 1000;

    private Entry current;
    private TvClock clock = new TvClock(TvClock.VIDEO, false, 0, 0);
    private final List<Entry> queue = new ArrayList<>();
    private final Set<UUID> votes = new HashSet<>();
    private final Map<UUID, Long> lengths = new HashMap<>();
    private final Set<UUID> errors = new HashSet<>();
    private boolean locked, idle;
    private int last;

    public Entry current() { return current; }
    public TvClock clock() { return clock; }
    public List<Entry> queue() { return List.copyOf(queue); }
    public int queued() { return queue.size(); }
    public boolean locked() { return locked; }
    /** Paused because nobody was there, not by somebody. */
    public boolean idle() { return idle; }
    public int votes() { return votes.size(); }
    public int last() { return last; }

    public void lock(boolean on) { locked = on; }
    /** Votes given so far count for nothing any more (voting was switched off). */
    public void dropVotes() { votes.clear(); }

    public Added add(TvLink.Source v, String title, String channel, UUID by, String byName, int maxAll, int maxEach, long now) {
        if (current != null) {
            if (queue.size() >= maxAll) return Added.FULL;
            if (queue.stream().filter(e -> e.by().equals(by)).count() >= maxEach) return Added.YOURS_FULL;
            if (queue.stream().anyMatch(e -> e.video().id().equals(v.id()))) return Added.TWICE;
        }
        Entry e = new Entry(++last, v, title, channel, by, byName);
        if (current == null) {
            begin(e, now);
            return Added.NOW;
        }
        queue.add(e);
        return Added.QUEUED;
    }

    private void begin(Entry e, long now) {
        current = e;
        clock = e == null ? new TvClock(clock.input(), false, 0, now) : new TvClock(clock.input(), true, e.video().start() * 1000L, now);
        votes.clear();
        lengths.clear();
        errors.clear();
        idle = false;
    }

    /** On to the next one, or to nothing. */
    public void next(long now) { begin(queue.isEmpty() ? null : queue.remove(0), now); }

    /** Nothing plays and nothing waits. */
    public void clear(long now) {
        queue.clear();
        begin(null, now);
    }

    public Entry waiting(int n) { return queue.stream().filter(e -> e.n() == n).findFirst().orElse(null); }
    public boolean remove(int n) { return queue.removeIf(e -> e.n() == n); }

    public boolean pause(long now) {
        if (current == null || !clock.playing()) return false;
        clock = clock.pause(now);
        return true;
    }

    public boolean play(long now) {
        idle = false;
        if (current == null || clock.playing()) return false;
        clock = clock.play(now);
        return true;
    }

    /** Within the video, as far as its length is known. */
    public boolean seek(long toMs, long now) {
        if (current == null) return false;
        long len = lengthMs();
        clock = clock.seek(Math.min(toMs, len > 0 ? Math.max(0, len - 1000) : MAX_LENGTH_MS), now);
        return true;
    }

    public void input(int to) { clock = clock.input(to); }

    /** The last one went away: hold the video for them. {@link #somebody} lets it run on. */
    public boolean nobody(long now) {
        if (!pause(now)) return false;
        idle = true;
        return true;
    }

    public boolean somebody(long now) { return idle && play(now); }

    /** How many votes skip a video while this many watch. */
    public static int needed(int watching, double share) { return Math.max(1, (int) Math.ceil(watching * share - 1e-9)); }

    /** A vote (once each); votes of people who left don't count. True: that was enough and the next one is on. */
    public boolean vote(UUID who, Predicate<UUID> watches, int watching, double share, long now) {
        if (current == null) return false;
        votes.add(who);
        votes.removeIf(watches.negate());
        if (votes.size() < needed(watching, share)) return false;
        next(now);
        return true;
    }

    /** What somebody's player says the length of video {@code n} is. */
    public void length(UUID who, int n, long ms) {
        if (current != null && current.n() == n && ms >= MIN_LENGTH_MS && ms <= MAX_LENGTH_MS) lengths.put(who, ms);
    }

    /** 0 = not known. */
    public long lengthMs() {
        if (lengths.isEmpty()) return 0;
        List<Long> l = lengths.values().stream().sorted().toList();
        return l.get(l.size() / 2);
    }

    /** Somebody's player can't play video {@code n}. True: for more than half of those watching, so it goes. */
    public boolean broken(UUID who, int n, Predicate<UUID> watches, int watching, long now) {
        if (current == null || current.n() != n) return false;
        errors.add(who);
        errors.removeIf(watches.negate());
        if (errors.size() * 2 <= watching) return false;
        next(now);
        return true;
    }

    /** True: the video was over and the next one (or nothing) is on. */
    public boolean tick(long now) {
        long len = lengthMs();
        if (current == null || !clock.playing() || len == 0 || clock.position(now) < len + TAIL_MS) return false;
        next(now);
        return true;
    }

    /** From the disk: the video runs on where it would be by now. */
    public static TvPlay restore(Entry current, TvClock clock, List<Entry> queue, boolean locked, boolean idle, long lengthMs) {
        TvPlay p = new TvPlay();
        p.current = current;
        p.clock = current == null ? new TvClock(clock.input(), false, 0, clock.sinceMs()) : clock;
        p.queue.addAll(queue);
        p.locked = locked;
        p.idle = idle && current != null;
        if (current != null) p.length(new UUID(0, 0), current.n(), lengthMs);
        p.last = Math.max(current == null ? 0 : current.n(), queue.stream().mapToInt(Entry::n).max().orElse(0));
        return p;
    }
}
