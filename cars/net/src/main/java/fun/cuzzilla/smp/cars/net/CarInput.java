package fun.cuzzilla.smp.cars.net;

/**
 * One step's controls, packed in an int with the physics core's layout (cars/physics CarInput.pack):
 * throttle 0..255 << 24 | brake 0..255 << 16 | steer −127..127 << 8 | flags. The driver quantises here BEFORE
 * simulating, so the server re-simulates with exactly the numbers the client used. Flag bit 0 (handbrake) is the
 * physics core's; horn, lights and doors ride along for the other players' picture and sound and never reach the sim.
 */
public final class CarInput {
    private CarInput() {
    }

    public static final int HANDBRAKE = 1, HORN = 2, LIGHTS = 4, DOORS = 8;
    /** The driver changes gear; the up- and the downshift control, held. The physics core's too. Bit 7 is unused: always 0. */
    public static final int MANUAL = 16, SHIFT_UP = 32, SHIFT_DOWN = 64;
    /** (The shift controls too: only pressing one changes gear, so a held one that is let go of here and is still held
     *  afterwards would count as a second press. PhysCarTest.) */
    private static final int KEPT = LIGHTS | DOORS | MANUAL | SHIFT_UP | SHIFT_DOWN;
    public static final int NONE = 0;

    /** (A value that is not a number packs as nothing pressed: M.clamp keeps the NaN, M.round makes it 0.) */
    public static int pack(double throttle, double brake, double steer, int flags) {
        int t = (int) M.round(M.clamp(throttle, 0, 1) * 255);
        int b = (int) M.round(M.clamp(brake, 0, 1) * 255);
        int s = (int) M.round(M.clamp(steer, -1, 1) * 127);
        return t << 24 | b << 16 | (s & 0xff) << 8 | flags & 0x7f;
    }

    public static double throttle(int in) {
        return (in >>> 24) / 255.0;
    }

    public static double brake(int in) {
        return (in >> 16 & 0xff) / 255.0;
    }

    public static double steer(int in) {
        return (byte) (in >> 8) / 127.0;
    }

    public static int flags(int in) {
        return in & 0xff;
    }

    public static boolean has(int in, int flag) {
        return (in & flag) != 0;
    }

    /** No pedal, wheel or handbrake (lights, doors, the gearbox's setting and its two controls stay as they were in {@code keep}). */
    public static int coast(int keep) {
        return keep & KEPT;
    }

    /** No pedal, brake or handbrake pressed: a driver whose car another driver may push along. */
    public static boolean idle(int in) {
        return (in & 0xffff0000) == 0 && (in & HANDBRAKE) == 0;
    }

    /** Holding a driverless car at rest: the handbrake. */
    public static int park(int keep) {
        return keep & KEPT | HANDBRAKE;
    }

    /** Above this speed along its gear a car nobody controls is on the foot brake, below it on the handbrake (m/s). */
    public static final double STOP_SPEED = 1;

    /**
     * Bringing a car nobody controls to rest, as a careful driver would: the foot brake, full (the core's ABS keeps the
     * wheels turning, so it stays straight), until it is under {@link #STOP_SPEED}, then the handbrake. The pedal that
     * brakes is the one the driver would press: in reverse gear the throttle brakes and the brake pedal drives. A car
     * that is not moving the way its gear points (rolling back in a forward gear, sliding sideways) gets the handbrake
     * only: there the pedal would change gear after 0.3 s and drive.
     *
     * @param along the car's speed along its nose (m/s, negative backwards)
     * @param gear  its gear (negative: reverse)
     */
    public static int stop(int keep, double along, int gear) {
        if ((gear < 0 ? M.neg(along) : along) > STOP_SPEED) {
            return keep & KEPT | 255 << (gear < 0 ? 24 : 16);
        }
        return park(keep);
    }
}
