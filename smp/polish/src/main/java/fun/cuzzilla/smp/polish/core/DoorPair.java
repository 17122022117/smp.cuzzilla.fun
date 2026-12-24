package fun.cuzzilla.smp.polish.core;

/**
 * Double doors (QoL batch 4 #18): where the door mirroring a door stands. Vanilla gives a door placed beside another the
 * opposite hinge: a door whose partner is on its left (counter-clockwise of its facing) has its hinge on the right.
 */
public final class DoorPair {
    private DoorPair() {}

    /** {dx, dz} of a horizontal facing (NORTH, EAST, SOUTH, WEST). */
    public static int[] step(String facing) {
        return switch (facing) {
            case "NORTH" -> new int[] {0, -1};
            case "SOUTH" -> new int[] {0, 1};
            case "EAST" -> new int[] {1, 0};
            case "WEST" -> new int[] {-1, 0};
            default -> throw new IllegalArgumentException("not a horizontal facing: " + facing);
        };
    }

    public static String clockwise(String facing) {
        return switch (facing) {
            case "NORTH" -> "EAST";
            case "EAST" -> "SOUTH";
            case "SOUTH" -> "WEST";
            case "WEST" -> "NORTH";
            default -> throw new IllegalArgumentException("not a horizontal facing: " + facing);
        };
    }

    public static String counterClockwise(String facing) {
        return clockwise(clockwise(clockwise(facing)));
    }

    /** {dx, dz} from a door to its partner: hinge RIGHT → partner counter-clockwise, hinge LEFT → clockwise. */
    public static int[] partner(String facing, String hinge) {
        return step("RIGHT".equals(hinge) ? counterClockwise(facing) : clockwise(facing));
    }

    /** The partner is a real pair: same facing, opposite hinge, same open state before the click. */
    public static boolean matches(String facing, String hinge, boolean open, String oFacing, String oHinge, boolean oOpen) {
        return facing.equals(oFacing) && !hinge.equals(oHinge) && open == oOpen;
    }
}
