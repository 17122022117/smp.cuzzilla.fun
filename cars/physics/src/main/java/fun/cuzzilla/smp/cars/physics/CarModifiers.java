package fun.cuzzilla.smp.cars.physics;

/**
 * The server-owned values of one car, written by the server (refuel, repair, tyre swap, damage, wreck) and applied to
 * the car's state "from step N on" on both sides (the net layer carries {@link #encode()} with that step). Never
 * taken from a driver's claim.
 */
public final class CarModifiers {
    public boolean engineEnabled = true;
    /** Only the driver changes gear (the drag strip). */
    public boolean manualOnly;
    /** Engine torque and top speed multipliers (health below 25 % → 0.8). */
    public double powerScale = 1, topSpeedScale = 1;
    /** Bit i = wheel i is flat (a punctured or missing tyre). */
    public int flatMask;
    public double fuel;
    public double[] wear;

    public CarModifiers(int wheels) { wear = new double[wheels]; }

    /** The modifiers a state currently has. */
    public static CarModifiers of(CarState s) {
        CarModifiers m = new CarModifiers(s.wheels);
        m.engineEnabled = s.engineEnabled;
        m.manualOnly = s.manualOnly;
        m.powerScale = s.powerScale;
        m.topSpeedScale = s.topSpeedScale;
        m.flatMask = s.flatMask;
        m.fuel = s.fuel;
        System.arraycopy(s.wear, 0, m.wear, 0, s.wheels);
        return m;
    }

    /** Writes these values into a state (at a step boundary, the same step on both sides). */
    public void applyTo(CarState s) {
        if (wear.length != s.wheels) throw new IllegalArgumentException("wheel count");
        s.engineEnabled = engineEnabled;
        s.manualOnly = manualOnly;
        s.powerScale = powerScale;
        s.topSpeedScale = topSpeedScale;
        s.flatMask = flatMask;
        s.fuel = fuel;
        System.arraycopy(wear, 0, s.wear, 0, s.wheels);
        s.wake();
    }

    /** Exact bytes: version, wheel count, flags, flat mask, powerScale, topSpeedScale, fuel, wear[] (raw double bits). */
    public byte[] encode() {
        byte[] b = new byte[1 + 1 + 1 + 4 + 8 * (3 + wear.length)];
        int at = 0;
        b[at++] = 1;
        b[at++] = (byte) wear.length;
        b[at++] = (byte) ((engineEnabled ? 1 : 0) | (manualOnly ? 2 : 0));
        for (int k = 3; k >= 0; k--) b[at++] = (byte) (flatMask >>> (k * 8));
        double[] d = new double[3 + wear.length];
        d[0] = powerScale;
        d[1] = topSpeedScale;
        d[2] = fuel;
        System.arraycopy(wear, 0, d, 3, wear.length);
        for (double v : d) {
            long l = Double.doubleToRawLongBits(v);
            for (int k = 7; k >= 0; k--) b[at++] = (byte) (l >>> (k * 8));
        }
        return b;
    }

    public static CarModifiers decode(byte[] b) {
        if (b.length < 3 || b[0] != 1) throw new IllegalArgumentException("not car modifiers");
        int wheels = b[1] & 0xff;
        if (wheels < 2 || wheels > 16 || b.length != 1 + 1 + 1 + 4 + 8 * (3 + wheels)) throw new IllegalArgumentException("not car modifiers");
        CarModifiers m = new CarModifiers(wheels);
        int at = 2;
        m.engineEnabled = (b[at] & 1) != 0;
        m.manualOnly = (b[at++] & 2) != 0;
        int fm = 0;
        for (int k = 0; k < 4; k++) fm = fm << 8 | (b[at++] & 0xff);
        m.flatMask = fm;
        double[] d = new double[3 + wheels];
        for (int i = 0; i < d.length; i++) {
            long l = 0;
            for (int k = 0; k < 8; k++) l = l << 8 | (b[at++] & 0xffL);
            d[i] = Double.longBitsToDouble(l);
        }
        m.powerScale = d[0];
        m.topSpeedScale = d[1];
        m.fuel = d[2];
        System.arraycopy(d, 3, m.wear, 0, wheels);
        return m;
    }
}
