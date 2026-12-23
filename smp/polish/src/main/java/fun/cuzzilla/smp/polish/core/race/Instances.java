package fun.cuzzilla.smp.polish.core.race;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Track copies (docs/RACING-PLAN.md § Needs 5): until the cars get collision groups, a time trialist drives a copy of
 * the track nobody else is on. Each track is built {@code copies} times; copy 0 is the race copy (races run there),
 * copies 1.. are for time trials, and copy 0 lends itself to a trialist while no race needs it. Pure: who is on which
 * copy of which track.
 */
public final class Instances {
    private final int copies;
    /** track → copy → player. */
    private final Map<String, String[]> taken = new HashMap<>();
    private final Map<String, String> trackOf = new HashMap<>();
    private final Map<String, Integer> copyOf = new HashMap<>();

    public Instances(int copies) {
        if (copies < 1) throw new IllegalArgumentException("at least one copy of a track");
        this.copies = copies;
    }

    public int copies() {
        return copies;
    }

    /**
     * A free copy of this track for a trialist (already on one: that one), or empty when all are taken. Copy 0 only
     * when {@code raceCopyFree} (no race forming or running on this track).
     */
    public Optional<Integer> claim(String track, String player, boolean raceCopyFree) {
        Integer have = copyOf.get(player);
        if (have != null && track.equals(trackOf.get(player))) return Optional.of(have);
        release(player);
        String[] t = taken.computeIfAbsent(track, k -> new String[copies]);
        for (int i = 1; i < copies; i++) if (t[i] == null) return Optional.of(take(t, i, track, player));
        if (raceCopyFree && t[0] == null) return Optional.of(take(t, 0, track, player));
        return Optional.empty();
    }

    private int take(String[] t, int i, String track, String player) {
        t[i] = player;
        trackOf.put(player, track);
        copyOf.put(player, i);
        return i;
    }

    /** The player is done (stopped, left, joined a race): their copy is free. */
    public void release(String player) {
        String track = trackOf.remove(player);
        Integer i = copyOf.remove(player);
        if (track != null && i != null) taken.get(track)[i] = null;
    }

    /** A race wants copy 0 of this track: the trialist lent it (if any), who must move or stop. */
    public Optional<String> raceCopyHolder(String track) {
        String[] t = taken.get(track);
        return t == null ? Optional.empty() : Optional.ofNullable(t[0]);
    }

    public Optional<Integer> copyOf(String player) {
        return Optional.ofNullable(copyOf.get(player));
    }

    public Optional<String> trackOf(String player) {
        return Optional.ofNullable(trackOf.get(player));
    }

    /** Free time-trial copies of this track right now (for the menu). */
    public int free(String track, boolean raceCopyFree) {
        String[] t = taken.getOrDefault(track, new String[copies]);
        int n = 0;
        for (int i = 1; i < copies; i++) if (t[i] == null) n++;
        if (raceCopyFree && t[0] == null) n++;
        return n;
    }
}
