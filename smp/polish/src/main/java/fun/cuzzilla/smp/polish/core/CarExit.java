package fun.cuzzilla.smp.polish.core;

import java.util.ArrayList;
import java.util.List;

/**
 * Where someone who leaves a car stands (supervisor ruling 2026-12-22, after the first two-browser drive: vanilla put
 * them on the roof). Beside the door of the seat they left: from the seat point outward to that seat's side by half the
 * car's width + 0.6, on the ground there, facing the way the car faces. Blocked → the other side, then behind the car,
 * then in front, then the nearest free spot within 3 blocks of the first wish; null = nothing fits (the caller leaves
 * vanilla's spot). The trunk rider starts behind the car. Never inside the car's own box, never in lava or fire, never
 * over the void: a spot needs ground within a block of the car's floor and two free blocks of air for the whole body.
 */
public final class CarExit {
    private CarExit() {
    }

    /** The blocks around the car. */
    public interface Terrain {
        /** The top of block (x, y, z)'s collision shape inside the block (0..1.5), NaN = nothing to stand on. */
        double top(int x, int y, int z);

        /** Nothing in the way of a body here (no collision, no liquid, no fire or other harm). */
        boolean free(int x, int y, int z);

        /** Standing on this block hurts (magma, a campfire, cactus...). */
        default boolean harmful(int x, int y, int z) {
            return false;
        }
    }

    /** Where the car stands: its centre and yaw (Minecraft degrees), half width and half length, floor height. */
    public record Car(double cx, double cz, double yaw, double hx, double hz, double floor) {
        double[] fwd() {
            double r = Math.toRadians(yaw);
            return new double[] {-Math.sin(r), Math.cos(r)};
        }

        /** The car's left (+x of its own frame, the driver's side). */
        double[] left() {
            double r = Math.toRadians(yaw);
            return new double[] {Math.cos(r), Math.sin(r)};
        }
    }

    static final double HALF = 0.3, HEIGHT = 1.8, EPS = 1e-6;

    /**
     * @param seatX the seat point (world x / z, its own height doesn't matter)
     * @param side  +1 a seat on the car's left, -1 on its right, 0 the trunk place (behind first)
     * @return {x, y, z} (feet) or null
     */
    public static double[] place(Terrain t, Car car, double seatX, double seatZ, int side) {
        double[] f = car.fwd(), l = car.left();
        double out = car.hx() + 0.6, back = car.hz() + 0.8;
        List<double[]> wish = new ArrayList<>();
        double[] behind = {car.cx() - f[0] * back, car.cz() - f[1] * back}, ahead = {car.cx() + f[0] * back, car.cz() + f[1] * back};
        if (side == 0) {
            wish.add(behind);
            wish.add(new double[] {car.cx() + l[0] * out, car.cz() + l[1] * out});
            wish.add(new double[] {car.cx() - l[0] * out, car.cz() - l[1] * out});
            wish.add(ahead);
        } else {
            wish.add(new double[] {seatX + side * l[0] * out, seatZ + side * l[1] * out});
            // the other side: as far out there, level with the same seat (its mirror image across the car)
            double dx = seatX - car.cx(), dz = seatZ - car.cz(), across = dx * l[0] + dz * l[1];
            double mx = seatX - 2 * across * l[0], mz = seatZ - 2 * across * l[1];
            wish.add(new double[] {mx - side * l[0] * out, mz - side * l[1] * out});
            wish.add(behind);
            wish.add(ahead);
        }
        for (double[] w : wish) {
            double[] at = stand(t, car, w[0], w[1]);
            if (at != null) {
                return at;
            }
        }
        double[] first = wish.get(0), best = null;
        double bestD = Double.POSITIVE_INFINITY;
        for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                double d = dx * dx + dz * dz;
                if (d == 0 || d > 9 + EPS || d >= bestD) {
                    continue;
                }
                double[] at = stand(t, car, first[0] + dx, first[1] + dz);
                if (at != null) {
                    best = at;
                    bestD = d;
                }
            }
        }
        return best;
    }

    /** A body fits standing at this x / z: on ground within a block of the car's floor, outside the car's box. */
    static double[] stand(Terrain t, Car car, double x, double z) {
        if (insideCar(car, x, z)) {
            return null;
        }
        int bx = (int) Math.floor(x), bz = (int) Math.floor(z);
        for (int y = (int) Math.floor(car.floor() + 1); y >= (int) Math.floor(car.floor() - 1) - 1; y--) {
            double top = t.top(bx, y, bz);
            if (Double.isNaN(top)) {
                continue;
            }
            double feet = y + top;
            if (feet > car.floor() + 1 + EPS) {
                continue;                                // (a wall above the floor: look lower)
            }
            if (feet < car.floor() - 1 - EPS) {
                return null;                             // the highest ground here is too far down: a cliff
            }
            if (t.harmful(bx, y, bz) || !bodyFits(t, x, feet, z)) {
                return null;                             // the highest ground here is taken or hurts
            }
            return new double[] {x, feet, z};
        }
        return null;                                     // no ground within reach: the void, or a deep drop
    }

    /** Every block the standing body touches is free, or solid only below the feet (the slab it stands on, a neighbour's). */
    private static boolean bodyFits(Terrain t, double x, double feet, double z) {
        int y0 = (int) Math.floor(feet - EPS), y1 = (int) Math.floor(feet + HEIGHT - EPS);
        for (double cx : new double[] {x - HALF + EPS, x + HALF - EPS}) {
            for (double cz : new double[] {z - HALF + EPS, z + HALF - EPS}) {
                int bx = (int) Math.floor(cx), bz = (int) Math.floor(cz);
                for (int y = y0; y <= y1; y++) {
                    if (t.free(bx, y, bz)) {
                        continue;
                    }
                    double top = t.top(bx, y, bz);
                    if (Double.isNaN(top) || y + top > feet + EPS) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    /** The body's square overlaps the car's box seen from above. */
    static boolean insideCar(Car car, double x, double z) {
        double[] f = car.fwd(), l = car.left();
        double dx = x - car.cx(), dz = z - car.cz();
        double along = dx * f[0] + dz * f[1], across = dx * l[0] + dz * l[1];
        double r = HALF * Math.sqrt(2);                      // (the body's square, however the car is turned)
        return Math.abs(along) < car.hz() + r && Math.abs(across) < car.hx() + r;
    }
}
