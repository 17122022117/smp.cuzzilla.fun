package fun.cuzzilla.smp.polish.core;

/**
 * Light level overlay (owner 2026-12-10): where an overworld monster could spawn. Since 1.18 the block light where it
 * stands must be 0; the sky part is then checked against a random 0..7 after night darkening, so with sky light 8+ it
 * can only happen at night. The block under must be a full solid top and the two blocks it stands in must be free.
 */
public final class SpawnSpot {
    private SpawnSpot() {}

    public enum Mark { NONE, ALWAYS, NIGHT }

    public static Mark mark(boolean solidTop, boolean feetFree, boolean headFree, int blockLight, int skyLight) {
        if (!solidTop || !feetFree || !headFree || blockLight > 0) return Mark.NONE;
        return skyLight <= 7 ? Mark.ALWAYS : Mark.NIGHT;
    }
}
