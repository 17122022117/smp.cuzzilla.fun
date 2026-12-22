package fun.cuzzilla.smp.polish.core;

/**
 * Which seat a click on a car asks for (supervisor ruling 2026-12-22): the free seat nearest to where the car was
 * clicked, in the car's own frame, seen from above (a click on the right rear door takes the right rear seat, one on the
 * driver's door the driver's). Only the normal seats: the trunk place is never chosen by a click.
 */
public final class CarSeats {
    private CarSeats() {
    }

    /**
     * @param seats per place left / up / forward from the model origin (the driver's first); only the first
     *              {@code normal} are seats
     * @param taken per place: someone sits there
     * @param point the clicked point, same frame; null = unknown (then the first free seat)
     * @return the seat, or -1 when every normal seat is taken
     */
    public static int choose(double[][] seats, int normal, boolean[] taken, double[] point) {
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
