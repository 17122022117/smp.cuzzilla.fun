package fun.cuzzilla.smp.polish.core.race;

import java.util.List;

/**
 * What the timing and the penalties need from a built track (docs/RACING-PLAN.md § Timing). The track worker's
 * BuiltTrack is adapted to this (one small adapter), so the race logic never depends on how a track is generated.
 * Coordinates are world blocks; a gate is a vertical plane between two heights (so a bridge over a gate's road
 * doesn't cross it).
 */
public interface Course {
    /** The gates in order of travel. Gate 0 is the start/finish line of a circuit, or the start of a sprint. */
    List<Gate> gates();

    /** A circuit (laps over gate 0) or a sprint (gate 0 → the last gate, once). */
    boolean circuit();

    /** The centreline's length in blocks (a lap, or the sprint). */
    double length();

    /** Road + kerbs: a wheel here is on track. */
    boolean onTrack(double x, double z);

    /** Distance along the centreline (0..length) of the point nearest to (x, z). */
    double distanceAlong(double x, double z);

    /**
     * A gate across the road: the segment a → b on the ground (as wide as road + kerbs + run-off + a margin) and the
     * direction of travel through it (unit vector), between heights {@code yMin} and {@code yMax}. {@code sector} marks
     * a sector line (sectors end at these and at the finish).
     */
    record Gate(int index, double ax, double az, double bx, double bz, double fx, double fz, boolean sector,
                double yMin, double yMax) {
        /** A gate of any height. */
        public Gate(int index, double ax, double az, double bx, double bz, double fx, double fz, boolean sector) {
            this(index, ax, az, bx, bz, fx, fz, sector, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY);
        }

        /** {@link #crossing(double, double, double, double, double, double)} at ground height 0. */
        public double crossing(double px, double pz, double qx, double qz) {
            return crossing(px, 0, pz, qx, 0, qz);
        }

        /**
         * Where the move p → q crosses this gate: the fraction along the move (0..1], positive when crossed in the
         * direction of travel, negative (-fraction) when crossed backwards; NaN when it doesn't cross. Every point is
         * on one side of the plane or the other (a point exactly on it counts as past it, going forward), always by the
         * same sum, so a pose that lands on the plane is crossed by exactly one of its two moves, never neither, never
         * both.
         */
        public double crossing(double px, double py, double pz, double qx, double qy, double qz) {
            double ex = bx - ax, ez = bz - az;            // the gate
            double nx = ez, nz = -ex;                     // its normal, pointing the way of travel
            double nf = nx * fx + nz * fz;
            if (nf == 0) return Double.NaN;               // travel along the gate itself: a broken gate, never crossed
            if (nf < 0) {
                nx = -nx;
                nz = -nz;
            }
            double d0 = (px - ax) * nx + (pz - az) * nz, d1 = (qx - ax) * nx + (qz - az) * nz;
            boolean forward = d0 < 0 && d1 >= 0, back = d0 >= 0 && d1 < 0;
            if (!forward && !back) return Double.NaN;
            double u = d0 / (d0 - d1);                    // along the move (0..1]
            double ix = px + u * (qx - px), iz = pz + u * (qz - pz), iy = py + u * (qy - py);
            double s = ((ix - ax) * ex + (iz - az) * ez) / (ex * ex + ez * ez);   // along the gate
            if (s < 0 || s > 1) return Double.NaN;
            if (iy < yMin || iy > yMax) return Double.NaN;   // over or under the gate (a bridge, a tunnel)
            u = Math.max(u, Double.MIN_VALUE);
            return forward ? u : -u;
        }
    }
}
