package fun.cuzzilla.smp.polish.core.race;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * "Race again" after the results (docs/RACING-PLAN.md § Car-game review, lazy flow): the same group votes for the same
 * track or the next one. It closes when everyone voted or the time runs out; the most votes win, a tie (or nobody
 * voting) keeps the same track. Anyone who didn't vote still comes along (they can leave from the menu); whoever leaves
 * is out of the group, their vote with them, and nobody waits for them. Pure.
 */
public final class RaceVote {
    public enum Choice { SAME, NEXT }

    private final Map<String, Choice> votes = new LinkedHashMap<>();
    private final List<String> group;
    private final double closesAt;

    public RaceVote(List<String> group, double now, double seconds) {
        this.group = new ArrayList<>(group);
        this.closesAt = now + seconds;
    }

    public List<String> group() {
        return List.copyOf(group);
    }

    /** A vote from someone in the group (a later vote replaces theirs); false for anyone else. */
    public boolean vote(String who, Choice c) {
        if (!group.contains(who)) return false;
        votes.put(who, c);
        return true;
    }

    /** They went to the lobby or off the server. */
    public void leave(String who) {
        group.remove(who);
        votes.remove(who);
    }

    public boolean voted(String who) {
        return votes.containsKey(who);
    }

    public int count(Choice c) {
        return (int) votes.values().stream().filter(v -> v == c).count();
    }

    public double left(double now) {
        return Math.max(0, closesAt - now);
    }

    /** Everyone still there voted (nobody left: at once), or the time is up. */
    public boolean closed(double now) {
        return now >= closesAt || votes.keySet().containsAll(group);
    }

    public Choice result() {
        return count(Choice.NEXT) > count(Choice.SAME) ? Choice.NEXT : Choice.SAME;
    }

    /** A track the next race could go to: its grid slots, and whether a race can open there now. */
    public record Track(String id, int slots, boolean open) {
    }

    /**
     * The next race's track. NEXT: the first one after this in the menu's order that is open and has a grid slot for
     * everyone (12-27: five friends on a sprint with four slots left one behind); none like that: this one again.
     */
    public static String track(List<Track> tracks, String now, Choice c, int drivers) {
        if (c == Choice.SAME) return now;
        int at = -1;
        for (int i = 0; i < tracks.size(); i++) if (tracks.get(i).id().equals(now)) at = i;
        for (int i = 1; i <= tracks.size(); i++) {
            Track t = tracks.get(Math.floorMod(at + i, tracks.size()));
            if (t.open() && t.slots() >= drivers) return t.id();
        }
        return now;
    }
}
