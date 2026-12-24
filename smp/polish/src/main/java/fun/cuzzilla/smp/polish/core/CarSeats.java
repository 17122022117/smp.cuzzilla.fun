package fun.cuzzilla.smp.polish.core;

/**
 * Which seat a click on a car asks for (supervisor rulings 2026-12-22). A lazy friend who clicks a car expects to drive
 * it, so only a click on a door picks a seat:
 * <ul>
 * <li>a click on a SIDE face of the car's box takes the free seat nearest the clicked point, seen from above (the
 * driver's door drives, the passenger's door rides, a rear door rides in the back);</li>
 * <li>a click on the front, the back, the roof or the bonnet takes the driver's seat if it is free, else the nearest
 * free seat;</li>
 * <li>a car without side doors (every seat on the centre line: a quad) treats every click as the second kind: it drives
 * if the seat is free, else the pillion.</li>
 * </ul>
 * Only the normal seats: the trunk place is never chosen by a click (the trunk lid is the rules' click, before this).
 */
public final class CarSeats {
    private CarSeats() {
    }

    /** Which face of the car's box a click hit. */
    public enum Face { SIDE, END, TOP }

    /** A seat this far from the centre line, or more, sits beside another: the car has side doors. */
    static final double DOOR_OFFSET = 0.2;

    /**
     * The face a point on (or in) the box lies on: the one it is nearest to, each axis' gap measured to its nearer
     * side (x is left/right: a side; z is forward/back: an end; y: the roof, or the underside, counted with the roof).
     */
    public static Face face(double[] p, double[] lo, double[] hi) {
        double gx = Math.min(Math.abs(p[0] - lo[0]), Math.abs(hi[0] - p[0]));
        double gy = Math.min(Math.abs(p[1] - lo[1]), Math.abs(hi[1] - p[1]));
        double gz = Math.min(Math.abs(p[2] - lo[2]), Math.abs(hi[2] - p[2]));
        if (gx <= gy && gx <= gz) return Face.SIDE;
        return gz <= gy ? Face.END : Face.TOP;
    }

    /** Some seat is off the centre line (so there are doors on the sides to click). */
    public static boolean sideDoors(double[][] seats, int normal) {
        for (int i = 0; i < normal && i < seats.length; i++) if (Math.abs(seats[i][0]) >= DOOR_OFFSET) return true;
        return false;
    }

    /**
     * @param seats per place left / up / forward from the model origin (the driver's first); only the first
     *              {@code normal} are seats
     * @param taken per place: someone sits there
     * @param point the clicked point, same frame; null = unknown (the look missed the box: then as an end click)
     * @param face  the face that point is on (ignored when point is null)
     * @return the seat, or -1 when every normal seat is taken
     */
    public static int choose(double[][] seats, int normal, boolean[] taken, double[] point, Face face) {
        boolean door = point != null && face == Face.SIDE && sideDoors(seats, normal);
        if (!door && normal > 0 && !taken[0]) {
            return 0;                                            // the wheel: what a click on a car means
        }
        int best = -1;
        double bestD = Double.POSITIVE_INFINITY;
        for (int i = 0; i < normal && i < seats.length; i++) {
            if (taken[i]) {
                continue;
            }
            if (point == null) {
                return i;
            }
            double dx = seats[i][0] - point[0], dz = seats[i][2] - point[2], d = dx * dx + dz * dz;
            if (d < bestD - 1e-9) {
                bestD = d;
                best = i;
            }
        }
        return best;
    }

    /** What a seat change asked from inside the car gets. */
    public enum Change { MOVE, TAKEN, REFUSED }

    /**
     * A rider of this car asks for another seat (C_ENTER from inside, supervisor 2026-12-22): a free normal seat → they
     * move (the driver's seat too: they take the wheel, also while it rolls); taken → refused with the line; the trunk
     * place is never reached from a seat, nor a seat from the trunk place (you'd climb through the back).
     *
     * @param from  their place now
     * @param to    the place asked for
     * @param trunk the trunk place's index, -1 = none
     */
    public static Change change(int from, int to, int normal, int trunk, boolean[] taken) {
        if (from == to || to < 0 || to >= taken.length || from == trunk || to == trunk || to >= normal) {
            return Change.REFUSED;
        }
        return taken[to] ? Change.TAKEN : Change.MOVE;
    }
}
