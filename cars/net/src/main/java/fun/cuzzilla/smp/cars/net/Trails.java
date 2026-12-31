package fun.cuzzilla.smp.cars.net;

import java.util.ArrayList;
import java.util.List;

/**
 * Where cars have driven lately, ours and the others', as this client saw it: a point every {@link #STEP} blocks. A car
 * whose news is late is most likely doing what was done at this very place before, by itself a lap ago or by us a second
 * ago: turning into the bend, braking for it. {@link RunOn} takes its guess from there, if a way leads through here in
 * its direction; in open country there is none and it goes by the car's own last moments.
 */
public final class Trails {
    static final double STEP = 2;
    /** Points kept of one car (4 km: two to four laps). */
    private static final int KEEP = 2048;
    /** A way counts for a car this near to it (blocks), this much in its direction (cosine) and at most this far above or below. */
    private static final double NEAR = 7, ALONG = 0.9, LEVEL = 3;

    static final class Way {
        final int car;
        final float[] x = new float[KEEP], y = new float[KEEP], z = new float[KEEP], ux = new float[KEEP], uz = new float[KEEP], v = new float[KEEP];
        final boolean[] cut = new boolean[KEEP];         // the way does not lead here from the point before
        /** Points ever noted; the last {@link #KEEP} are there. */
        int n;
        double lastX, lastY, lastZ;

        Way(int car) {
            this.car = car;
        }
    }

    private final List<Way> ways = new ArrayList<>();
    /** The last match of {@link #find}. */
    Way way;
    int at;

    /** This car was here. In the order it drove. */
    public void note(CarView s, int car) {
        double sp = Math.sqrt(s.vx * s.vx + s.vz * s.vz);
        if (sp < 3) {
            return;
        }
        Way w = null;
        for (int i = 0; i < ways.size() && w == null; i++) {
            w = ways.get(i).car == car ? ways.get(i) : null;
        }
        if (w == null) {
            if (ways.size() >= 16) {
                ways.remove(0);
            }
            ways.add(w = new Way(car));
        }
        double dx = s.px - w.lastX, dz = s.pz - w.lastZ, d2 = dx * dx + dz * dz;
        if (w.n > 0 && d2 < STEP * STEP) {
            return;
        }
        int i = w.n++ % KEEP;
        w.cut[i] = w.n == 1 || d2 > 64 || Math.abs(s.py - w.lastY) > LEVEL;
        w.x[i] = (float) s.px;
        w.y[i] = (float) s.py;
        w.z[i] = (float) s.pz;
        w.ux[i] = (float) (s.vx / sp);
        w.uz[i] = (float) (s.vz / sp);
        w.v[i] = (float) sp;
        w.lastX = s.px;
        w.lastY = s.py;
        w.lastZ = s.pz;
    }

    public void clear() {
        ways.clear();
        way = null;
    }

    private double score(Way w, int i, double x, double y, double z, double ux, double uz) {
        int j = i % KEEP;
        double dx = x - w.x[j], dz = z - w.z[j], d2 = dx * dx + dz * dz;
        if (d2 > NEAR * NEAR || Math.abs(y - w.y[j]) > LEVEL || ux * w.ux[j] + uz * w.uz[j] < ALONG) {
            return 1e9;
        }
        return d2;
    }

    /**
     * The nearest way through here in this direction that leads on for at least {@code on} blocks, into {@link #way} and
     * {@link #at}. {@code from}, {@code fromAt}: the match before, looked at first (null: none); only if it is no good any
     * more, and {@code all}, everything is searched.
     */
    boolean find(double x, double y, double z, double ux, double uz, double on, Way from, int fromAt, boolean all, int own) {
        int more = (int) (on / STEP) + 1;
        double best = 1e8;
        way = null;
        if (from != null) {
            for (int i = Math.max(Math.max(0, from.n - KEEP + 1), fromAt - 3), to = Math.min(from.n - more, fromAt + 12); i < to; i++) {
                double d = score(from, i, x, y, z, ux, uz) + (from.car == own ? 0 : 25);
                if (d < best) {
                    best = d;
                    way = from;
                    at = i;
                }
            }
        }
        if (way != null && (way.car == own || !all) || !all) {
            return way != null;
        }
        for (int k = 0; k < ways.size(); k++) {
            Way w = ways.get(k);
            double less = w.car == own ? 0 : 25;         // (the car's own lap before, rather than another car's)
            for (int i = Math.max(0, w.n - KEEP + 1); i < w.n - more; i += 2) {
                double d = score(w, i, x, y, z, ux, uz) + less;
                if (d < best) {
                    best = d;
                    way = w;
                    at = i;
                }
            }
        }
        return way != null;
    }
}
