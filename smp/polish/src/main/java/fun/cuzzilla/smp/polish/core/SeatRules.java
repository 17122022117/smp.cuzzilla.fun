package fun.cuzzilla.smp.polish.core;

/**
 * Sitting on stairs and slabs (owner 2026-12-10): a bottom stair or bottom slab is a seat. You face away from the
 * stair's back (its "facing" side is the tall back half): yaw 0 = south, 90 = west, 180 = north, -90 = east.
 */
public final class SeatRules {
    private SeatRules() {}

    public static boolean seat(boolean stairs, boolean slab, boolean bottomHalf) {
        return (stairs || slab) && bottomHalf;
    }

    /** Player yaw for sitting on a stair whose facing is north/south/east/west (any other → 0). */
    public static float yaw(String facing) {
        return switch (facing) {
            case "NORTH" -> 0f;
            case "SOUTH" -> 180f;
            case "EAST" -> 90f;
            case "WEST" -> -90f;
            default -> 0f;
        };
    }
}
