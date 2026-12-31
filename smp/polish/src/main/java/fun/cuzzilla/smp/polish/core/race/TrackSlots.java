package fun.cuzzilla.smp.polish.core.race;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeSet;

/**
 * Where each track and each of its copies sits in the race server's void world (docs/RACING-PLAN.md § Server layout,
 * § Needs 5). Every track owns a column of square slots {@link #SLOT} blocks wide: track slot {@code i} starts at
 * x = {@code SLOT * (i + 1)} (the lobby stays alone round x 0), copy {@code c} at z = {@code SLOT * c}. A track keeps
 * its slot for good once it has one (the assignment is stored with the build stamps), so adding a track never moves
 * the others and never rebuilds them; a new track takes the lowest free slot.
 * <p>A track too long for a square (the straight highway) gets a long slot instead: {@link #LONG} × {@link #DEEP} blocks, on the
 * other side of the lobby's row (z below 0), numbered from {@link #FIRST_LONG} so that the two kinds never take each other's numbers.
 * Its copies lie side by side, away from the squares. Pure.
 */
public final class TrackSlots {
    /** A slot's side in blocks (a track's blocks must fit inside with {@link #MARGIN} to spare on every side). */
    public static final int SLOT = 1024;
    public static final int MARGIN = 32;
    /** A long slot's sides, and the first one's number. */
    public static final int LONG = 4096, DEEP = 512, FIRST_LONG = 1000;
    /** The height of a track's y = 0 (its surface's base) in the world: the lobby's floor height. */
    public static final int BASE_Y = 64;

    private TrackSlots() {
    }

    /** Whether a track of these bounds (BuiltTrack.bounds()) needs a long slot: along x, and too long for a square. */
    public static boolean isLong(int[] bounds) {
        return bounds[3] - bounds[0] + 1 > SLOT - 2 * MARGIN;
    }

    /**
     * Slots for these tracks ({@code ids}: id → {@link #isLong}): the ones in {@code existing} keep theirs, new ones (and one that
     * needs the other kind now) take the lowest free slot of their kind, in order.
     */
    public static Map<String, Integer> assign(Map<String, Integer> existing, Map<String, Boolean> ids) {
        Map<String, Integer> out = new LinkedHashMap<>();
        TreeSet<Integer> used = new TreeSet<>();
        ids.forEach((id, isLong) -> {
            Integer s = existing.get(id);
            if (s != null && s >= 0 && s >= FIRST_LONG == isLong && used.add(s)) out.put(id, s);
        });
        ids.forEach((id, isLong) -> {
            if (out.containsKey(id)) return;
            int s = isLong ? FIRST_LONG : 0;
            while (!used.add(s)) s++;
            out.put(id, s);
        });
        // the stored order: by slot (stable for the stamp file)
        Map<String, Integer> sorted = new LinkedHashMap<>();
        out.entrySet().stream().sorted(Map.Entry.comparingByValue()).forEach(e -> sorted.put(e.getKey(), e.getValue()));
        return sorted;
    }

    /** Why a track can't have a slot (too big), or null. {@code bounds}: BuiltTrack.bounds(). */
    public static String tooBig(int[] bounds) {
        int w = bounds[3] - bounds[0] + 1, d = bounds[5] - bounds[2] + 1, side = SLOT - 2 * MARGIN;
        if (w <= side && d <= side || w <= LONG - 2 * MARGIN && d <= DEEP - 2 * MARGIN) return null;
        return "the track is " + w + " × " + d + " blocks; a slot holds " + side + " × " + side + ", a long one " + (LONG - 2 * MARGIN) + " × " + (DEEP - 2 * MARGIN);
    }

    /**
     * The offset (x, y, z) added to a track's own coordinates for one copy: its blocks' corner sits {@link #MARGIN}
     * inside the slot, whole blocks only (so cells stay cells).
     */
    public static int[] offset(int slot, int copy, int[] bounds) {
        int x0, z0;
        if (slot >= FIRST_LONG) {
            x0 = SLOT + LONG * (slot - FIRST_LONG) + MARGIN;
            z0 = -DEEP * (copy + 2) + MARGIN;                    // (one empty strip between them and the squares)
        } else {
            x0 = SLOT * (slot + 1) + MARGIN;
            z0 = SLOT * copy + MARGIN;
        }
        return new int[] {x0 - bounds[0], BASE_Y, z0 - bounds[2]};
    }
}
