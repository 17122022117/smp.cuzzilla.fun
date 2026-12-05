package fun.cuzzilla.smp.polish.core;

/**
 * Floyd–Steinberg dithering of ARGB pixels onto the map colour palette. Pure: the palette is passed in (index → RGB,
 * entries with alpha 0 are unusable/transparent), so it's unit-testable without a server.
 */
public final class Dither {
    private Dither() {}

    /**
     * @param argb    pixels, row-major, width*height
     * @param palette index → 0xAARRGGBB; indices whose alpha is 0 are never chosen except as transparent (0)
     * @return palette index per pixel; pixels with alpha &lt; 128 become 0 (transparent)
     */
    public static byte[] toPalette(int[] argb, int width, int height, int[] palette) {
        float[] r = new float[argb.length], g = new float[argb.length], b = new float[argb.length];
        for (int i = 0; i < argb.length; i++) {
            r[i] = argb[i] >> 16 & 0xff;
            g[i] = argb[i] >> 8 & 0xff;
            b[i] = argb[i] & 0xff;
        }
        byte[] out = new byte[argb.length];
        for (int y = 0; y < height; y++)
            for (int x = 0; x < width; x++) {
                int i = y * width + x;
                if ((argb[i] >>> 24) < 128) {
                    out[i] = 0;
                    continue;
                }
                float cr = clamp(r[i]), cg = clamp(g[i]), cb = clamp(b[i]);
                int idx = nearest(palette, cr, cg, cb);
                out[i] = (byte) idx;
                int c = palette[idx];
                float er = cr - (c >> 16 & 0xff), eg = cg - (c >> 8 & 0xff), eb = cb - (c & 0xff);
                spread(r, g, b, argb, width, height, x + 1, y, er, eg, eb, 7f / 16);
                spread(r, g, b, argb, width, height, x - 1, y + 1, er, eg, eb, 3f / 16);
                spread(r, g, b, argb, width, height, x, y + 1, er, eg, eb, 5f / 16);
                spread(r, g, b, argb, width, height, x + 1, y + 1, er, eg, eb, 1f / 16);
            }
        return out;
    }

    private static float clamp(float v) {
        return v < 0 ? 0 : Math.min(255, v);
    }

    private static void spread(float[] r, float[] g, float[] b, int[] argb, int w, int h, int x, int y,
                               float er, float eg, float eb, float k) {
        if (x < 0 || x >= w || y >= h) return;
        int i = y * w + x;
        if ((argb[i] >>> 24) < 128) return;
        r[i] += er * k;
        g[i] += eg * k;
        b[i] += eb * k;
    }

    /** Nearest usable palette entry by a perceptual-ish weighted RGB distance ("redmean"). */
    public static int nearest(int[] palette, float r, float g, float b) {
        int best = -1;
        double bestD = Double.MAX_VALUE;
        for (int i = 0; i < palette.length; i++) {
            int c = palette[i];
            if ((c >>> 24) == 0) continue;
            float pr = c >> 16 & 0xff, pg = c >> 8 & 0xff, pb = c & 0xff;
            float rm = (r + pr) / 2, dr = r - pr, dg = g - pg, db = b - pb;
            double d = (2 + rm / 256) * dr * dr + 4 * dg * dg + (2 + (255 - rm) / 256) * db * db;
            if (d < bestD) {
                bestD = d;
                best = i;
            }
        }
        if (best < 0) throw new IllegalArgumentException("palette has no usable colours");
        return best;
    }
}
