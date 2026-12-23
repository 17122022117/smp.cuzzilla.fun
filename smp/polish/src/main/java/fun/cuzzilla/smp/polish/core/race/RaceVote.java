package fun.cuzzilla.smp.polish.core.race;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * "Race again" after the results (docs/RACING-PLAN.md § Car-game review, lazy flow): the same group votes for the same
 * track or the next one. It closes when everyone voted or the time runs out; the most votes win, a tie (or nobody
 * voting) keeps the same track. Anyone who didn't vote still comes along (they can leave from the menu). Pure.
 */
public final class RaceVote {
    public enum Choice { SAME, NEXT }

    private final Map<String, Choice> votes = new LinkedHashMap<>();
    private final List<String> group;
    private final double closesAt;

    public RaceVote(List<String> group, double now, double seconds) {
        this.group = List.copyOf(group);
        this.closesAt = now + seconds;
    }

    public List<String> group() {
        return group;
    }

    /** A vote from someone in the group (a later vote replaces theirs); false for anyone else. */
    public boolean vote(String who, Choice c) {
        if (!group.contains(who)) return false;
        votes.put(who, c);
        return true;
    }

    public int count(Choice c) {
        return (int) votes.values().stream().filter(v -> v == c).count();
    }

    public double left(double now) {
        return Math.max(0, closesAt - now);
    }

    /** Everyone voted, or the time is up. */
    public boolean closed(double now) {
        return now >= closesAt || votes.keySet().containsAll(group);
    }

    public Choice result() {
        return count(Choice.NEXT) > count(Choice.SAME) ? Choice.NEXT : Choice.SAME;
    }
}
