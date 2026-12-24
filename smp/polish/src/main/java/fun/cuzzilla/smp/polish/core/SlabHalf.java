package fun.cuzzilla.smp.polish.core;

/** Which half of a double slab the player aims at (QoL batch 4 #5). */
public final class SlabHalf {
    private SlabHalf() {}

    /**
     * @param face  the face the ray hit: "UP", "DOWN" or a side
     * @param fracY the hit point's height inside the block, 0..1
     * @return true for the top half
     */
    public static boolean top(String face, double fracY) {
        if ("UP".equals(face)) return true;
        if ("DOWN".equals(face)) return false;
        return fracY >= 0.5;
    }

    /** The hit point's height inside block `blockY` (clamped: a ray grazing an edge can land a hair outside). */
    public static double frac(double hitY, int blockY) {
        return Math.max(0, Math.min(1, hitY - blockY));
    }
}
