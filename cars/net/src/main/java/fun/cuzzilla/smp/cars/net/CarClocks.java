package fun.cuzzilla.smp.cars.net;

import java.util.function.IntFunction;

/**
 * Reads the server's S_CLOCKS for a driver's client: from its usual arrivals, when (on our own clock) each other car
 * was at its step 0, handed to the cars' pictures ({@link RemoteCar#present}).
 */
public final class CarClocks {
    private final CarCodec.Clocks m = new CarCodec.Clocks();
    private final double[] late = new double[32], sorted = new double[32];
    private int n, first;
    private double lastAt = Double.NaN;
    /** Messages read. */
    public int read;

    /** An S_CLOCKS (after its type byte) that arrived at {@code now}. */
    public void receive(Wire.In in, double now, IntFunction<RemoteCar> cars, Iterable<RemoteCar> all) {
        CarCodec.readClocks(in, m);
        if (n == 0 || now - lastAt > 5) {
            n = 0;                                       // (the first, or the first after a while: a new start)
            first = m.stamp;
        }
        lastAt = now;
        read++;
        double stamp = (m.stamp - first) / 1000.0;       // (the difference: the 32 bits may wrap)
        late[n++ % late.length] = now - stamp;
        if (n >= 1 << 30) {
            n = late.length;
        }
        int k = Math.min(n, late.length);
        System.arraycopy(late, 0, sorted, 0, k);
        java.util.Arrays.sort(sorted, 0, k);
        double usual = (sorted[(k - 1) / 2] + sorted[k / 2]) / 2;
        double said = stamp + usual - m.rtt / 2000.0;    // when the server said it, on our clock
        for (RemoteCar r : all) {
            boolean named = false;
            for (int i = 0; i < m.n; i++) {
                named |= m.car[i] == r.id;
            }
            if (!named) {
                r.past();
            }
        }
        for (int i = 0; i < m.n; i++) {
            RemoteCar r = cars.apply(m.car[i]);
            if (r != null) {
                r.present(said - m.step16[i] / 16.0 * Net.STEP, now);
            }
        }
    }
}
