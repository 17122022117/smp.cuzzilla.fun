package fun.cuzzilla.smp.polish.core;

/** /image size rules: `/image <url> [auto | <w> <h>]`, at most {@code max}×{@code max} maps. */
public final class ImageFit {
    private ImageFit() {}

    public record Request(String url, boolean auto, int w, int h) {}

    /** Parses the greedy argument "url [auto | w h]"; null when malformed. Without a size: auto. */
    public static Request parse(String args, int max) {
        if (args == null) return null;
        String[] p = args.strip().split("\\s+");
        if (p.length == 0 || p[0].isEmpty()) return null;
        if (p.length == 1) return new Request(p[0], true, 0, 0);
        if (p.length == 2 && p[1].equalsIgnoreCase("auto")) return new Request(p[0], true, 0, 0);
        if (p.length == 3) {
            try {
                int w = Integer.parseInt(p[1]), h = Integer.parseInt(p[2]);
                if (w >= 1 && h >= 1 && w <= max && h <= max) return new Request(p[0], false, w, h);
            } catch (NumberFormatException ignored) {
                // fall through
            }
        }
        return null;
    }

    /**
     * The w×h grid (each ≤ max) whose aspect ratio is closest to the image's, preferring the larger grid on ties
     * (more detail). Compared in log space so 2:1 and 1:2 are equally far from 1:1.
     */
    public static int[] auto(int imgW, int imgH, int max) {
        if (imgW <= 0 || imgH <= 0) return new int[] {1, 1};
        double target = Math.log((double) imgW / imgH);
        int bw = 1, bh = 1;
        double best = Double.MAX_VALUE;
        for (int w = 1; w <= max; w++)
            for (int h = 1; h <= max; h++) {
                double d = Math.abs(Math.log((double) w / h) - target);
                if (d < best - 1e-9 || (Math.abs(d - best) <= 1e-9 && w * h > bw * bh)) {
                    best = d;
                    bw = w;
                    bh = h;
                }
            }
        return new int[] {bw, bh};
    }

    /**
     * Source crop {x, y, w, h} that fills a target of the given aspect ("cover": centred, nothing letterboxed).
     */
    public static int[] cover(int imgW, int imgH, int targetW, int targetH) {
        double want = (double) targetW / targetH, have = (double) imgW / imgH;
        if (have > want) {
            int w = Math.max(1, (int) Math.round(imgH * want));
            return new int[] {(imgW - w) / 2, 0, w, imgH};
        }
        int h = Math.max(1, (int) Math.round(imgW / want));
        return new int[] {0, (imgH - h) / 2, imgW, h};
    }
}
