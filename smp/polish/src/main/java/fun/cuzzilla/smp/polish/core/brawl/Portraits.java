package fun.cuzzilla.smp.polish.core.brawl;

/** Which fighter's portrait somebody in the fighter room is looking at. The eight hang in a row on the west wall. */
public final class Portraits {
    private Portraits() {}

    /** The wall the pictures hang on, the row's two ends (south = first), blocks from picture to picture. */
    static final double WALL = -7, FIRST = -16.5, STEP = 2;

    /** @param yaw as Minecraft has it: 90 = west, at the wall */
    public static Fighter at(double x, double z, float yaw) {
        double rad = Math.toRadians(yaw), dx = -Math.sin(rad), dz = Math.cos(rad);
        // looking at the wall: where the look meets it; looking anywhere else: the picture they stand in front of
        double hit = dx < -0.2 && x > WALL ? z + dz / dx * (WALL - x) : z;
        int i = (int) Math.round((FIRST - hit) / STEP);
        return Fighter.values()[Math.max(0, Math.min(Fighter.values().length - 1, i))];
    }
}
