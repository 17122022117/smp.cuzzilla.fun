package fun.cuzzilla.smp.polish.core;

import java.util.List;

/** Dye → the model's nearest paint, by how different the colours look (CIE Lab, ΔE76), docs/CARS-PLAN.md § Extras. */
public final class CarPaint {
    private CarPaint() {
    }

    /** Further than this and the model simply doesn't come in that colour. */
    public static final double MOST = 40;

    /** The paint nearest to an RGB colour, or -1 when none is close enough. Ties go to the first. */
    public static int nearest(List<CarFit.Paint> paints, int r, int g, int b) {
        double[] want = lab(r, g, b);
        int best = -1;
        double d = MOST;
        for (int i = 0; i < paints.size(); i++) {
            CarFit.Paint p = paints.get(i);
            double e = delta(want, lab(p.r(), p.g(), p.b()));
            if (e < d || best < 0 && e <= d) {
                d = e;
                best = i;
            }
        }
        return best;
    }

    static double delta(double[] a, double[] b) {
        double l = a[0] - b[0], u = a[1] - b[1], v = a[2] - b[2];
        return Math.sqrt(l * l + u * u + v * v);
    }

    /** sRGB (0-255) → CIE Lab, D65. */
    static double[] lab(int r, int g, int b) {
        double lr = linear(r), lg = linear(g), lb = linear(b);
        double x = f((0.4124564 * lr + 0.3575761 * lg + 0.1804375 * lb) / 0.95047);
        double y = f(0.2126729 * lr + 0.7151522 * lg + 0.0721750 * lb);
        double z = f((0.0193339 * lr + 0.1191920 * lg + 0.9503041 * lb) / 1.08883);
        return new double[] {116 * y - 16, 500 * (x - y), 200 * (y - z)};
    }

    private static double linear(int c) {
        double v = c / 255.0;
        return v <= 0.04045 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4);
    }

    private static double f(double t) {
        return t > 216.0 / 24389 ? Math.cbrt(t) : (24389.0 / 27 * t + 16) / 116;
    }
}
