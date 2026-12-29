package fun.cuzzilla.smp.polish.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Which items went between an open container and its player's own inventory, from counts alone (LiveNet looks ten times a
 * second). What is on the cursor belongs to neither side yet: a stack taken out and put down in the inventory a second
 * later is one move, a stack shuffled about inside the chest is none. Hoppers and other players change one side only, so
 * they are no move of this player's.
 */
public final class ItemFlow {
    /** {@code toPlayer}: out of the container. */
    public record Move(String kind, int count, boolean toPlayer) {}

    /** kind → {container, own} counts when this kind was last settled. */
    private final Map<String, int[]> settled = new HashMap<>();
    private boolean started;

    /** @param onCursor the kind held by the cursor now, or null */
    public List<Move> step(Map<String, Integer> container, Map<String, Integer> own, String onCursor) {
        List<Move> out = new ArrayList<>(0);
        Set<String> kinds = new HashSet<>(settled.keySet());
        kinds.addAll(container.keySet());
        kinds.addAll(own.keySet());
        for (String k : kinds) {
            int c = container.getOrDefault(k, 0), o = own.getOrDefault(k, 0);
            int[] s = settled.computeIfAbsent(k, x -> started ? new int[2] : new int[]{c, o});
            int dc = c - s[0], dO = o - s[1];
            if (dc < 0 && dO > 0 || dc > 0 && dO < 0) {
                int n = Math.min(Math.abs(dc), Math.abs(dO)), sign = dc < 0 ? 1 : -1;
                out.add(new Move(k, n, sign > 0));
                s[0] -= sign * n;
                s[1] += sign * n;
            }
            if (!k.equals(onCursor)) {                            // nothing under way: whatever else changed wasn't a move
                if (c == 0 && o == 0) settled.remove(k);
                else { s[0] = c; s[1] = o; }
            }
        }
        started = true;
        return out;
    }
}
