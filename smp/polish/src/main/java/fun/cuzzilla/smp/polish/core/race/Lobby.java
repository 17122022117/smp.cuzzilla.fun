package fun.cuzzilla.smp.polish.core.race;

import java.util.ArrayList;
import java.util.List;

/**
 * The racing server's lobby (docs/RACING-PLAN.md § Lobby): a pad in the void at the world's origin where players stand
 * between sessions, with an invisible rail so nobody walks off into the void. Cars never enter it. Pure: the same
 * blocks on every run (the plugin places them on start; the tracks live in their own slots far from here).
 */
public final class Lobby {
    private Lobby() {
    }

    /** A block relative to the floor's top surface (y 0 = where feet stand, the floor itself is y -1). */
    public record Block(int x, int y, int z, String type) {
    }

    /** Half the pad's width: the floor runs from -HALF to +HALF on x and z. */
    public static final int HALF = 10;
    /** How high the invisible rail goes (a jump never clears it). */
    public static final int RAIL = 3;

    public static List<Block> blocks() {
        List<Block> out = new ArrayList<>();
        for (int x = -HALF; x <= HALF; x++) {
            for (int z = -HALF; z <= HALF; z++) {
                boolean edge = Math.abs(x) == HALF || Math.abs(z) == HALF;
                // a chequered strip across the middle, like a start line: the one thing to look at in the void
                String floor = edge ? "polished_andesite" : Math.abs(z) <= 1 && Math.floorMod(x + z, 2) == 0 ? "white_concrete"
                        : Math.abs(z) <= 1 ? "black_concrete" : "light_gray_concrete";
                out.add(new Block(x, -1, z, floor));
                if (Math.floorMod(x, 5) == 0 && Math.floorMod(z, 5) == 0 && !edge) out.add(new Block(x, -2, z, "sea_lantern"));
                if (edge) for (int y = 0; y < RAIL; y++) out.add(new Block(x, y, z, "barrier"));
            }
        }
        return out;
    }

    /** Below this (relative to the floor) a player on foot has fallen off something: back to the lobby. */
    public static final int VOID_BELOW = -24;

    /** A player on foot at this height (relative to the lobby floor) has fallen into the void. */
    public static boolean fell(double yAboveFloor) {
        return yAboveFloor < VOID_BELOW;
    }
}
