package fun.cuzzilla.smp.polish.core.brawl;

import fun.cuzzilla.smp.polish.core.brawl.Arenas.Point;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Tower Control's towers, as measured on the original. Each has two plates on top, one of gold and one of iron. Whoever
 * steps on one takes the tower for that side: its column of blocks slides down one (the windows below then show its
 * metal), the other side's slides back up. Three towers do more: the bridge's raises that side's steps on the bridge, the
 * sniper's raises the steps to that side's nest and switches its "Free Health!" plate on, the lava tower's lights an X in the
 * cellar wall. The bonus tower and the four corner towers only change colour: the "bonus spawn potions" on its signs belong to
 * an older map (measured: four falls with the tower taken, no potion; there is no dispenser for them either).
 *
 * <p>No blocks are named here: everything is told as "what stood there or next to it in the untouched map".
 */
public final class Towers {
    public enum Side { GOLD, IRON;
        public Side other() { return this == GOLD ? IRON : GOLD; }
    }

    /**
     * @param plates by side. The column under a plate: 12 blocks from 4 below it, with room for one more at the bottom
     * @param steps  by side: blocks that rise by one (a sticky piston under each)
     * @param sign   by side: blocks that turn into the metal of that side
     * @param health by side: the plate that heals while this side holds the tower, or null
     */
    public record Tower(String id, Map<Side, Point> plates, Map<Side, List<Point>> steps, Map<Side, List<Point>> sign, Map<Side, Point> health) {}

    /** How a block has to look. {@code from}: like that block in the untouched map. */
    public record Want(Kind kind, Point from) {
        public enum Kind { LIKE, AIR, PISTON_HEAD, PISTON_OUT }
    }

    public static final int TOP = 3, BOTTOM = 15;

    private static Point p(int x, int y, int z) {
        return new Point(x, y, z);
    }

    private static List<Point> row(int x, int n, int y, int z) {
        List<Point> r = new ArrayList<>();
        for (int i = 0; i < n; i++) r.add(p(x + i, y, z));
        return r;
    }

    private static List<Point> cross(int z) {
        return List.of(p(6023, 44, z), p(6023, 46, z), p(6023, 45, z + 1), p(6023, 44, z + 2), p(6023, 46, z + 2));
    }

    private static Tower tower(String id, int x, int y, int z, Map<Side, List<Point>> steps, Map<Side, List<Point>> sign, Map<Side, Point> health) {
        return new Tower(id, Map.of(Side.GOLD, p(x, y, z), Side.IRON, p(x, y, z + 2)), steps, sign, health);
    }

    public static final List<Tower> ALL = List.of(
            tower("bridge", 6029, 65, -5, Map.of(Side.GOLD, row(6015, 8, 60, -5), Side.IRON, row(6015, 8, 60, -3)), Map.of(), Map.of()),
            tower("sniper", 6063, 65, -5, Map.of(Side.GOLD, row(6070, 3, 64, -12), Side.IRON, row(6070, 3, 64, 4)), Map.of(),
                    Map.of(Side.GOLD, p(6071, 68, -9), Side.IRON, p(6071, 68, 1))),
            tower("bonus", 6046, 65, -5, Map.of(), Map.of(), Map.of()),
            tower("lava", 6025, 44, -5, Map.of(), Map.of(Side.GOLD, cross(-12), Side.IRON, cross(2)), Map.of()),
            tower("northwest", 6023, 74, -33, Map.of(), Map.of(), Map.of()),
            tower("southwest", 6023, 74, 23, Map.of(), Map.of(), Map.of()),
            tower("northeast", 6064, 74, -33, Map.of(), Map.of(), Map.of()),
            tower("southeast", 6064, 74, 23, Map.of(), Map.of(), Map.of()));

    /** The lava tower stands on the ground: no column under its plates. */
    public static boolean column(Tower t) {
        return !t.id().equals("lava");
    }

    private final Map<String, Side> held = new java.util.HashMap<>();

    public void reset() {
        held.clear();
    }

    /** Who holds it; null: nobody yet this round. */
    public Side holder(Tower t) {
        return held.get(t.id());
    }

    /** Somebody (or something) steps on a plate. False: that side has it already. */
    public boolean take(Tower t, Side s) {
        return held.put(t.id(), s) != s;
    }

    /** Whether this side's free health works right now. */
    public boolean heals(Tower t, Side s) {
        return t.health().containsKey(s) && holder(t) == s;
    }

    /** Every block this tower can change, and how it has to look with this holder (null: nobody). */
    public static Map<Point, Want> wants(Tower t, Side holder) {
        Map<Point, Want> m = new LinkedHashMap<>();
        for (Side s : Side.values()) {
            boolean mine = s == holder;
            Point plate = t.plates().get(s);
            if (column(t)) {
                for (int d = TOP; d <= BOTTOM; d++) {
                    Point at = p(plate.x(), plate.y() - d, plate.z());
                    if (!mine) m.put(at, like(at));
                    else m.put(at, d == TOP ? new Want(Want.Kind.AIR, null) : like(p(at.x(), at.y() + 1, at.z())));
                }
            }
            for (Point b : t.steps().getOrDefault(s, List.of())) {
                Point under = p(b.x(), b.y() - 1, b.z()), over = p(b.x(), b.y() + 1, b.z());
                m.put(under, mine ? new Want(Want.Kind.PISTON_OUT, under) : like(under));
                m.put(b, mine ? new Want(Want.Kind.PISTON_HEAD, under) : like(b));
                m.put(over, mine ? like(b) : like(over));
            }
            for (Point b : t.sign().getOrDefault(s, List.of())) m.put(b, like(mine ? p(plate.x(), plate.y() - 1, plate.z()) : b));
        }
        return m;
    }

    private static Want like(Point at) {
        return new Want(Want.Kind.LIKE, at);
    }

    /** Holders by name, for tests and logs. */
    public Map<String, Side> held() {
        return Map.copyOf(held);
    }
}
