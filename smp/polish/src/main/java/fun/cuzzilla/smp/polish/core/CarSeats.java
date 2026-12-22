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
}
