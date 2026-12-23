package fun.cuzzilla.smp.polish.core.race;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * Where each track and each of its copies sits in the race server's void world (docs/RACING-PLAN.md § Server layout,
 * § Needs 5). Every track owns a column of square slots {@link #SLOT} blocks wide: track slot {@code i} starts at
 * x = {@code SLOT * (i + 1)} (the lobby stays alone round x 0), copy {@code c} at z = {@code SLOT * c}. A track keeps
 * its slot for good once it has one (the assignment is stored with the build stamps), so adding a track never moves
 * the others and never rebuilds them; a new track takes the lowest free slot. Pure.
 */
public final class TrackSlots {
    /** A slot's side in blocks (a track's blocks must fit inside with {@link #MARGIN} to spare on every side). */
    public static final int SLOT = 1024;
    public static final int MARGIN = 32;
    /** The height of a track's y = 0 (its surface's base) in the world: the lobby's floor height. */
    public static final int BASE_Y = 64;

    private TrackSlots() {
    }

    /** Slots for these tracks: the ones in {@code existing} keep theirs, new ones take the lowest free slots, in order. */
    public static Map<String, Integer> assign(Map<String, Integer> existing, List<String> ids) {
        Map<String, Integer> out = new LinkedHashMap<>();
        TreeSet<Integer> used = new TreeSet<>();
        for (String id : ids) {
            Integer s = existing.get(id);
            if (s != null && s >= 0 && !used.contains(s)) {
                out.put(id, s);
                used.add(s);
            }
        }
        for (String id : ids) {
            if (out.containsKey(id)) continue;
            int s = 0;
            while (used.contains(s)) s++;
            out.put(id, s);
            used.add(s);
        }
        // the stored order: by slot (stable for the stamp file)
        Map<String, Integer> sorted = new LinkedHashMap<>();
        out.entrySet().stream().sorted(Map.Entry.comparingByValue()).forEach(e -> sorted.put(e.getKey(), e.getValue()));
        return sorted;
    }

    /** Why a track can't have a slot (too big), or null. {@code bounds}: BuiltTrack.bounds(). */
    public static String tooBig(int[] bounds) {
        int w = bounds[3] - bounds[0] + 1, d = bounds[5] - bounds[2] + 1;
        int room = SLOT - 2 * MARGIN;
        return w > room || d > room ? "the track is " + w + " × " + d + " blocks; a slot holds " + room + " × " + room : null;
    }

    /**
     * The offset (x, y, z) added to a track's own coordinates for one copy: its blocks' corner sits {@link #MARGIN}
     * inside the slot, whole blocks only (so cells stay cells).
     */
    public static int[] offset(int slot, int copy, int[] bounds) {
        int x0 = SLOT * (slot + 1) + MARGIN, z0 = SLOT * copy + MARGIN;
        return new int[] {x0 - bounds[0], BASE_Y, z0 - bounds[2]};
    }
}
