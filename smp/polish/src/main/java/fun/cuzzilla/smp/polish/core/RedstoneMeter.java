package fun.cuzzilla.smp.polish.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Per-chunk redstone activity meter (test plot). Events add weighted points to their chunk; once a second
 * {@link #second(long)} closes the window. A chunk over {@code perSecond} for {@code sustainSeconds} seconds in a row,
 * or over {@code burst} in a single second, is paused. Each pause doubles the next one (up to {@code maxPauseSeconds});
 * a chunk that stays quiet for {@code forgiveSeconds} after a pause starts again from the base pause.
 * Not thread-safe: main thread only.
 */
public final class RedstoneMeter<K> {
    public record Limits(int perSecond, int burst, int sustainSeconds, int pauseSeconds, int maxPauseSeconds, int forgiveSeconds) {}

    /** A chunk that was just paused: until when (epoch seconds) and how long. */
    public record Trip<K>(K chunk, long until, int seconds, int score) {}

    private static final class State {
        int score, last, hot, trips;
        long pausedUntil, lastTripEnd;
    }

    private final Limits limits;
    private final Map<K, State> chunks = new HashMap<>();

    public RedstoneMeter(Limits limits) { this.limits = limits; }

    public void add(K chunk, int points) {
        chunks.computeIfAbsent(chunk, k -> new State()).score += points;
    }

    public boolean paused(K chunk, long now) {
        State s = chunks.get(chunk);
        return s != null && s.pausedUntil > now;
    }

    /** Close the current one-second window. Returns the chunks that got paused by it. */
    public List<Trip<K>> second(long now) {
        List<Trip<K>> trips = new ArrayList<>();
        var it = chunks.entrySet().iterator();
        while (it.hasNext()) {
            var e = it.next();
            State s = e.getValue();
            int score = s.score;
            s.score = 0;
            s.last = score;
            if (s.pausedUntil > now) continue; // events are cancelled while paused; don't stack pauses
            if (s.trips > 0 && now - s.lastTripEnd >= limits.forgiveSeconds()) s.trips = 0;
            s.hot = score > limits.perSecond() ? s.hot + 1 : 0;
            if (score > limits.burst() || s.hot >= limits.sustainSeconds()) {
                int secs = (int) Math.min((long) limits.pauseSeconds() << Math.min(s.trips, 20), limits.maxPauseSeconds());
                s.trips++;
                s.hot = 0;
                s.pausedUntil = now + secs;
                s.lastTripEnd = s.pausedUntil;
                trips.add(new Trip<>(e.getKey(), s.pausedUntil, secs, score));
            } else if (score == 0 && s.hot == 0 && s.trips == 0) {
                it.remove(); // quiet and with no history: forget it
            }
        }
        return trips;
    }

    public int tracked() { return chunks.size(); }

    /** Points the chunk scored in the last closed window (0 if unknown). */
    public int lastScore(K chunk) {
        State s = chunks.get(chunk);
        return s == null ? 0 : s.last;
    }
}
