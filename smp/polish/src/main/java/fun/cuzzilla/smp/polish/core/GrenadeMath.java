package fun.cuzzilla.smp.polish.core;

/** Grenades (docs/GUNS-PLAN.md): how hard a frag hits and how blinding a flash is, by distance and facing. Pure. */
public final class GrenadeMath {
    private GrenadeMath() {
    }

    /** Frag: full damage inside the inner part (`full`, 0..1) of the radius, then down to nothing at the edge. */
    public static double frag(double max, double dist, double radius, double full) {
        if (dist >= radius || radius <= 0) return 0;
        double inner = radius * Math.max(0, Math.min(0.99, full));
        return dist <= inner ? max : max * (1 - (dist - inner) / (radius - inner));
    }

    /**
     * Flash: 0..1. facing = cosine between where the player looks and the direction to the flash (1 = straight at it).
     * Looking away still dazzles a little up close; facing it at the edge of the radius barely does.
     */
    public static double flash(double facing, double dist, double radius) {
        if (dist >= radius || radius <= 0) return 0;
        double near = 1 - dist / radius;
        double look = 0.25 + 0.75 * Math.max(0, facing);
        return Math.max(0, Math.min(1, near * near * 0.6 + near * look * 0.8 - 0.05));
    }
}
