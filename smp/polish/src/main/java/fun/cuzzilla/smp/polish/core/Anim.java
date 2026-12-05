package fun.cuzzilla.smp.polish.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Timing for animated map pictures (owner, batch 3: animated GIFs for /image and last year's Season 0 pictures).
 * Pure: which frame shows at a moment, browser-like GIF delay rules, thinning long GIFs, and turning the old ImageFrame
 * plugin's per-tick frame lists into frames + delays.
 */
public final class Anim {
    private Anim() {}

    /** Frame delays in ms, every one at least {@code minMs}; a GIF's 0/10 ms delays mean "default" (100 ms, as browsers do). */
    public static int[] delays(int[] gifCentis, int minMs) {
        int[] out = new int[gifCentis.length];
        for (int i = 0; i < out.length; i++) {
            int ms = gifCentis[i] <= 1 ? 100 : gifCentis[i] * 10;
            out[i] = Math.max(minMs, ms);
        }
        return out;
    }

    /** Which frame shows {@code ms} after the start (loops forever). */
    public static int frameAt(int[] delays, long ms) {
        long total = 0;
        for (int d : delays) total += d;
        if (total <= 0) return 0;
        long t = Math.floorMod(ms, total);
        for (int i = 0; i < delays.length; i++) {
            if (t < delays[i]) return i;
            t -= delays[i];
        }
        return delays.length - 1;
    }

    /** At most {@code max} frames: keeps every k-th frame, each lasting the frames it stands for (same loop length). */
    public record Thinned(int[] keep, int[] delays) {}

    public static Thinned thin(int[] delays, int max) {
        int n = delays.length;
        if (n <= max) {
            int[] keep = new int[n];
            for (int i = 0; i < n; i++) keep[i] = i;
            return new Thinned(keep, delays.clone());
        }
        int step = (n + max - 1) / max;
        List<Integer> keep = new ArrayList<>();
        List<Integer> d = new ArrayList<>();
        for (int i = 0; i < n; i += step) {
            keep.add(i);
            int sum = 0;
            for (int j = i; j < Math.min(n, i + step); j++) sum += delays[j];
            d.add(sum);
        }
        return new Thinned(keep.stream().mapToInt(Integer::intValue).toArray(), d.stream().mapToInt(Integer::intValue).toArray());
    }

    /** ImageFrame stored one image name per server tick (50 ms) with repeats: consecutive repeats become longer frames. */
    public record Sequence(List<String> images, int[] delays) {}

    public static Sequence collapse(List<String> perTick, int tickMs) {
        List<String> imgs = new ArrayList<>();
        List<Integer> d = new ArrayList<>();
        for (String s : perTick) {
            if (!imgs.isEmpty() && imgs.get(imgs.size() - 1).equals(s)) d.set(d.size() - 1, d.get(d.size() - 1) + tickMs);
            else {
                imgs.add(s);
                d.add(tickMs);
            }
        }
        return new Sequence(imgs, d.stream().mapToInt(Integer::intValue).toArray());
    }

    /** Same loop with every delay raised to at least minMs by merging too-short frames into their predecessor. */
    public static Thinned atLeast(int[] delays, int minMs) {
        List<Integer> keep = new ArrayList<>();
        List<Integer> d = new ArrayList<>();
        for (int i = 0; i < delays.length; i++) {
            if (!d.isEmpty() && d.get(d.size() - 1) < minMs) d.set(d.size() - 1, d.get(d.size() - 1) + delays[i]);
            else {
                keep.add(i);
                d.add(delays[i]);
            }
        }
        if (d.size() > 1 && d.get(d.size() - 1) < minMs) {      // a short tail joins the previous frame
            int last = d.remove(d.size() - 1);
            keep.remove(keep.size() - 1);
            d.set(d.size() - 1, d.get(d.size() - 1) + last);
        }
        return new Thinned(keep.stream().mapToInt(Integer::intValue).toArray(), d.stream().mapToInt(Integer::intValue).toArray());
    }

    public static int total(int[] delays) {
        return Arrays.stream(delays).sum();
    }
}
