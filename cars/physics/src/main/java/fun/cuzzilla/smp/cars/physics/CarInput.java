package fun.cuzzilla.smp.cars.physics;

/**
 * The driver's controls for one tick, quantised so both sides feed the simulation the same numbers (the client sends
 * exactly these bytes; a float slider value would round differently).
 */
public final class CarInput {
    public static final CarInput NONE = new CarInput(0, 0, 0, false);

    /** 0..255 */
    public final int throttle, brake;
    /** -127 (full left) .. 127 (full right) */
    public final int steer;
    public final boolean handbrake;
    /** The driver changes gear (else the car does), and the two shift controls as held right now. */
    public final boolean manual, up, down;

    /** The flag bits of {@link #pack} (the net layer's CarInput has the same). */
    static final int HANDBRAKE = 1, MANUAL = 16, UP = 32, DOWN = 64;

    public CarInput(int throttle, int brake, int steer, boolean handbrake) { this(throttle, brake, steer, handbrake ? HANDBRAKE : 0); }

    /** With the flags as packed; bits that aren't the simulation's are ignored, a shift without {@link #MANUAL} does nothing. */
    public CarInput(int throttle, int brake, int steer, int flags) {
        this.throttle = clamp(throttle, 0, 255);
        this.brake = clamp(brake, 0, 255);
        this.steer = clamp(steer, -127, 127);
        this.handbrake = (flags & HANDBRAKE) != 0;
        this.manual = (flags & MANUAL) != 0;
        this.up = (flags & UP) != 0;
        this.down = (flags & DOWN) != 0;
    }

    /** From analogue values (throttle/brake 0..1, steer -1..1), quantised. */
    public static CarInput of(double throttle, double brake, double steer, boolean handbrake) {
        return new CarInput(q(throttle, 255), q(brake, 255), q(steer, 127), handbrake);
    }

    /** v × scale rounded, v clamped to −1..1 first; a NaN or infinite value is refused as 0 (the door for input). */
    private static int q(double v, int scale) {
        if (!M.finite(v)) return 0;
        return (int) M.round((v < -1 ? -1 : v > 1 ? 1 : v) * scale);
    }

    private static int clamp(int v, int lo, int hi) { return v < lo ? lo : v > hi ? hi : v; }

    public double throttle01() { return throttle / 255.0; }

    public double brake01() { return brake / 255.0; }

    public double steer11() { return steer / 127.0; }

    /** True when the driver touches nothing (a stopped car then parks itself). */
    public boolean idle() { return throttle == 0 && brake == 0 && !handbrake; }

    /** The same pedals and wheel with the driver changing gear: {@code shift} 1 = the upshift held, -1 = the downshift, 0 = neither. */
    public CarInput shifting(int shift) {
        return new CarInput(throttle, brake, steer, (handbrake ? HANDBRAKE : 0) | MANUAL | (shift > 0 ? UP : shift < 0 ? DOWN : 0));
    }

    /**
     * 4 bytes: throttle, brake, steer (signed), flags. Flag bit 0 = handbrake, 4 = manual, 5 = upshift held, 6 = downshift
     * held (the simulation's); bits 1-3 are the net layer's (horn, lights, doors) and ignored here; bit 7 must be 0.
     */
    public int pack() {
        return throttle << 24 | brake << 16 | (steer & 0xff) << 8
                | (handbrake ? HANDBRAKE : 0) | (manual ? MANUAL : 0) | (up ? UP : 0) | (down ? DOWN : 0);
    }

    public static CarInput unpack(int p) {
        return new CarInput(p >>> 24 & 0xff, p >>> 16 & 0xff, (byte) (p >>> 8 & 0xff), p & 0xff);
    }

    @Override
    public boolean equals(Object o) { return o instanceof CarInput c && c.pack() == pack(); }

    @Override
    public int hashCode() { return pack(); }
}
