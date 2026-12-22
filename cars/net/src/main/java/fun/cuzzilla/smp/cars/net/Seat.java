package fun.cuzzilla.smp.cars.net;

/**
 * Where a rider is, from the drawn car: seat offsets are in the car's own axes (x = left, y = up, z = forward), as
 * the packs give them.
 * Camera and rider bodies use the same drawn pose as the car model, so they are rigidly locked to it.
 */
public final class Seat {
    private Seat() {
    }

    /** out = the seat's world position for the drawn car pose. */
    public static void place(CarView drawn, double left, double up, double forward, double[] out) {
        M.rotate(drawn.qx, drawn.qy, drawn.qz, drawn.qw, left, up, forward, out);
        out[0] += drawn.px;
        out[1] += drawn.py;
        out[2] += drawn.pz;
    }

    /** The car's heading in Minecraft yaw degrees (0 = south/+Z, 90 = west/−X), for turning the rider's view with it. */
    public static double yawDegrees(CarView drawn) {
        return M.neg(Math.toDegrees(M.yaw(drawn.qx, drawn.qy, drawn.qz, drawn.qw)));
    }
}
