package fun.cuzzilla.smp.polish.core.brawl;

import java.util.List;

/** Where things are in the map: the six arenas, 1000 blocks apart, and the three rooms around 0/0. Read from the original. */
public final class Arenas {
    private Arenas() {}

    /** A block. Players stand in the middle of it. */
    public record Point(int x, int y, int z) {}

    /**
     * {@code podium}: where P1 stands before the round (P4 to P1 from north to south, looking east at the arena).
     * {@code above}: the glass platform high over the arena, for watching. {@code middle}: around it the items fall.
     * {@code floor}: whoever is lower has fallen off.
     */
    public record Arena(String id, int offset, List<Point> spawns, Point podium, int podiumStep, Point above, Point middle, int floor) {
        /** The lamps of a colour (1-4) on the big wall west of the arena: from the arena P1 is on the left. The first lost life (5) is the northernmost lamp. */
        public Point lamp(int colour, int life) {
            return new Point(offset + 5, 78, 6 - (colour - 1) * 8 + 5 - life);
        }

        public Point podium(int spot) {
            return new Point(podium.x(), podium.y(), podium.z() - spot * podiumStep);
        }

        /** The box a round can change: everything of this arena. */
        public int minX() { return offset; }
        public int maxX() { return offset + 110; }

        /** Whether something at this x came from this arena: thrown, fallen or walked out of the box too. */
        public boolean owns(double x) { return Math.abs(x - middle.x()) < 400; }
    }

    private static Point p(int x, int y, int z) {
        return new Point(x, y, z);
    }

    public static final List<Arena> ALL = List.of(
            new Arena("fortress", 1000, List.of(p(1043, 71, -11), p(1027, 74, 2), p(1054, 74, -3), p(1054, 74, 14)), p(1071, 81, 17), 11, p(1071, 88, 0), p(1042, 70, -9), 38),
            new Arena("village", 2000, List.of(p(2055, 65, 9), p(2033, 67, -2), p(2068, 66, -8), p(2056, 67, -16)), p(2086, 79, 13), 11, p(2088, 85, -3), p(2048, 71, -8), 53),
            new Arena("mushroom", 3000, List.of(p(3040, 63, 21), p(3021, 68, 7), p(3037, 64, -2), p(3033, 68, -14)), p(3062, 76, 10), 11, p(3063, 83, -6), p(3031, 69, 1), 51),
            new Arena("stronghold", 4000, List.of(p(4023, 65, 22), p(4040, 67, 6), p(4030, 62, -29), p(4035, 65, -11)), p(4057, 78, 12), 10, p(4060, 85, -2), p(4037, 66, 4), 54),
            new Arena("end", 5000, List.of(p(5020, 69, 5), p(5049, 69, 12), p(5051, 69, -15), p(5030, 67, -22)), p(5069, 85, 12), 10, p(5071, 93, -3), p(5035, 69, -6), 54),
            new Arena("towers", 6000, List.of(p(6060, 63, -32), p(6026, 63, -32), p(6026, 63, 24), p(6061, 63, 24)), p(6083, 82, 12), 10, p(6087, 90, -4), p(6046, 62, -4), 30));

    public static final Point LOBBY = p(0, 64, 0), FIGHTERS = p(1, 64, -24), ARENA_ROOM = p(55, 64, -42);

    /**
     * Where to put somebody in one of those three rooms: the original's one spot, or if somebody stands there the next one
     * beside it. Everybody looks west, so rows along z leave the view free; two blocks each way are free floor in all three.
     */
    public static Point beside(Point room, java.util.function.Predicate<Point> taken) {
        for (int row = 0; row < 3; row++) {
            for (int dz : new int[] {0, 1, -1, 2, -2}) {
                Point q = p(room.x() + row, room.y(), room.z() + dz);
                if (!taken.test(q)) return q;
            }
        }
        return room;
    }

    /** The colour whose plate this is (1-4), 0 = none. */
    public static int colourPlate(int x, int z) {
        if (x != -7) return 0;
        return switch (z) {
            case 3 -> 1;
            case 1 -> 2;
            case -1 -> 3;
            case -3 -> 4;
            default -> 0;
        };
    }

    /** The fighter whose plate this is, or null. */
    public static Fighter fighterPlate(int x, int z) {
        if (x != -7 || z > -17 || z < -31 || (z & 1) == 0) return null;
        return Fighter.values()[(-17 - z) / 2];
    }

    /** The arena of a button in the arena room: 0-5, -1 = random, -2 = no such button. */
    public static int button(int x, int y, int z) {
        if (x != 48 || y != 65) return -2;
        if (z == -38) return -1;
        return z <= -40 && z >= -45 ? -40 - z : -2;
    }
}
