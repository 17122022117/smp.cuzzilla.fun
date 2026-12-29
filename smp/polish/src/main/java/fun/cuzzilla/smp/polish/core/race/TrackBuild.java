package fun.cuzzilla.smp.polish.core.race;

import fun.cuzzilla.smp.polish.core.race.BuiltTrack.Gate;
import fun.cuzzilla.smp.polish.core.race.BuiltTrack.GateKind;
import fun.cuzzilla.smp.polish.core.race.BuiltTrack.Kind;
import fun.cuzzilla.smp.polish.core.race.BuiltTrack.Marker;
import fun.cuzzilla.smp.polish.core.race.BuiltTrack.PitLane;
import fun.cuzzilla.smp.polish.core.race.BuiltTrack.Pose;
import fun.cuzzilla.smp.polish.core.race.BuiltTrack.Sample;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Builds a {@link BuiltTrack} from a {@link TrackSpec}: deterministic (only arithmetic, StrictMath trigonometry and
 * ordered collections, so the same file gives the same blocks on every machine).
 *
 * <p>How: the centerline points are joined by a centripetal Catmull-Rom spline and resampled every
 * {@link #STEP} blocks. Width, run-off and height are eased between the points (smoothstep). Every cell near the
 * spline finds its nearest sample; its sideways offset from it says road, kerb, run-off, pit lane or pit wall. A cell
 * outside every allowed cell but touching one becomes barrier, so the barrier always closes. Heights are rounded to
 * slab steps (≤ 0.5 between neighbours: the cars' slab-road rule) or, on an off-road-only track, to whole blocks.
 * Gates are vertical lines across the whole allowed width plus a margin, at the start line, the sector lines, the
 * checkpoints (denser where the track bends) and the finish.
 */
public final class TrackBuild {
    private TrackBuild() {
    }

    private static final Kind[] KINDS = Kind.values();

    /** Sample spacing along the centerline, blocks. */
    public static final double STEP = 0.5;
    /** Gates reach this far past the allowed width on each side (through the barriers). */
    public static final double GATE_MARGIN = 3;
    /** A reset pose sits this far past its gate. */
    public static final double RESET_AFTER = 3;
    /** Pit lane: the entry and exit tapers are at most this long. */
    public static final double PIT_TAPER = 20;
    /** Level road needed around a reset pose or a grid slot, blocks (racing supervisor, 12-23). */
    public static final double LEVEL_AROUND = 3;
    /** How far past {@code RESET_AFTER} a reset pose may slide to find level road, blocks. */
    public static final double RESET_SLIDE = 60;
    /** The longest car's nose ahead of its model origin and the widest car's half width (pack geometry, 12-23). */
    static final double CAR_FRONT = 5, CAR_HALF_WIDTH = 1.45;
    /** A corner: the centerline bends tighter than this (1/blocks: radius 130), turning at least {@link #CORNER_TURN}. */
    public static final double CORNER_K = 1.0 / 130, CORNER_TURN = 0.2;
    /** Kerbs: the inside one starts this far before the corner and ends this far after it, blocks. */
    public static final double KERB_LEAD = 3;
    /** Kerbs: the outside one runs from the apex to this far past the corner, plus {@link #KERB_EXIT_PER_R} × its radius. */
    public static final double KERB_EXIT = 6, KERB_EXIT_PER_R = 0.15;
    /** Braking boards stand before corners this tight (radius ≤ 16 laid out; the spline measures a little tighter). */
    public static final double BOARD_RADIUS = 17;
    /** A corner wider than that gets no board this close after a slow corner: nobody is fast there yet. */
    static final double SPEED_AGAIN = 45;
    /** Chevron walls stand outside corners this tight (radius ≤ 25 laid out), from this far before to after them. */
    public static final double CHEVRON_RADIUS = 26, CHEVRON_LEAD = 6;
    /** After a crest (the end of a climb) the road runs straight at least this far: no blind crest into a corner. */
    public static final double CREST_STRAIGHT = 40;
    /** "Straight" for the crest rule: bending less than this (radius 150). */
    public static final double STRAIGHT_K = 1.0 / 150;

    static IllegalArgumentException bad(TrackSpec spec, String why) {
        return new IllegalArgumentException(spec.file + ": " + why);
    }

    private static double smooth(double t) { return t * t * (3 - 2 * t); }

    // ------------------------------------------------------------------ the spline

    /** A fine polyline along the spline, with arc length, and the arc length at each control point. */
    private static final class Path {
        double[] x, z, s;
        int n;
        double[] controlS;
        double total;

        double[] at(double d) {                          // point at arc length d (clamped / wrapped by the caller)
            int lo = 0, hi = n - 1;
            while (hi - lo > 1) {
                int mid = (lo + hi) >>> 1;
                if (s[mid] <= d) lo = mid; else hi = mid;
            }
            double seg = s[hi] - s[lo], t = seg > 0 ? (d - s[lo]) / seg : 0;
            return new double[]{x[lo] + (x[hi] - x[lo]) * t, z[lo] + (z[hi] - z[lo]) * t};
        }
    }

    private static Path spline(TrackSpec spec) {
        List<TrackSpec.Point> p = spec.centerline;
        int n = p.size();
        boolean closed = spec.closed();
        int segs = closed ? n : n - 1;
        List<double[]> pts = new ArrayList<>();
        double[] controlS = new double[n + 1];
        for (int i = 0; i < segs; i++) {
            double[] p0 = ctrl(p, i - 1, closed), p1 = ctrl(p, i, closed), p2 = ctrl(p, i + 1, closed), p3 = ctrl(p, i + 2, closed);
            double t0 = 0, t1 = t0 + knot(p0, p1), t2 = t1 + knot(p1, p2), t3 = t2 + knot(p2, p3);
            double chord = Math.hypot(p2[0] - p1[0], p2[1] - p1[1]);
            int sub = Math.max(8, (int) Math.ceil(chord * 4));
            for (int k = 0; k < sub; k++) {
                double t = t1 + (t2 - t1) * k / sub;
                pts.add(cr(p0, p1, p2, p3, t0, t1, t2, t3, t));
            }
        }
        pts.add(closed ? ctrl(p, 0, true) : ctrl(p, n - 1, false));
        Path path = new Path();
        path.n = pts.size();
        path.x = new double[path.n];
        path.z = new double[path.n];
        path.s = new double[path.n];
        int perIndex = 0;
        for (int i = 0; i < path.n; i++) {
            path.x[i] = pts.get(i)[0];
            path.z[i] = pts.get(i)[1];
            if (i > 0) path.s[i] = path.s[i - 1] + Math.hypot(path.x[i] - path.x[i - 1], path.z[i] - path.z[i - 1]);
        }
        // the arc length at each control point: the first fine point of its segment
        int at = 0;
        for (int i = 0; i < segs; i++) {
            controlS[i] = path.s[at];
            double[] p1 = ctrl(p, i, closed), p2 = ctrl(p, i + 1, closed);
            at += Math.max(8, (int) Math.ceil(Math.hypot(p2[0] - p1[0], p2[1] - p1[1]) * 4));
        }
        controlS[segs] = path.s[path.n - 1];
        path.controlS = controlS;
        path.total = path.s[path.n - 1];
        return path;
    }

    private static double[] ctrl(List<TrackSpec.Point> p, int i, boolean closed) {
        int n = p.size();
        if (closed) {
            TrackSpec.Point q = p.get(((i % n) + n) % n);
            return new double[]{q.x(), q.z()};
        }
        if (i < 0) {                                       // reflect the ends so the spline leaves straight
            TrackSpec.Point a = p.get(0), b = p.get(1);
            return new double[]{2 * a.x() - b.x(), 2 * a.z() - b.z()};
        }
        if (i >= n) {
            TrackSpec.Point a = p.get(n - 1), b = p.get(n - 2);
            return new double[]{2 * a.x() - b.x(), 2 * a.z() - b.z()};
        }
        return new double[]{p.get(i).x(), p.get(i).z()};
    }

    private static double knot(double[] a, double[] b) {
        return Math.max(1e-6, Math.sqrt(Math.hypot(b[0] - a[0], b[1] - a[1])));   // centripetal (α = 0.5): no loops, no cusps
    }

    private static double[] cr(double[] p0, double[] p1, double[] p2, double[] p3, double t0, double t1, double t2, double t3, double t) {
        double[] out = new double[2];
        for (int k = 0; k < 2; k++) {
            double a1 = (t1 - t) / (t1 - t0) * p0[k] + (t - t0) / (t1 - t0) * p1[k];
            double a2 = (t2 - t) / (t2 - t1) * p1[k] + (t - t1) / (t2 - t1) * p2[k];
            double a3 = (t3 - t) / (t3 - t2) * p2[k] + (t - t2) / (t3 - t2) * p3[k];
            double b1 = (t2 - t) / (t2 - t0) * a1 + (t - t0) / (t2 - t0) * a2;
            double b2 = (t3 - t) / (t3 - t1) * a2 + (t - t1) / (t3 - t1) * a3;
            out[k] = (t2 - t) / (t2 - t1) * b1 + (t - t1) / (t2 - t1) * b2;
        }
        return out;
    }

    /** A per-point value eased between the control points at raw arc length d. */
    private static double ease(TrackSpec spec, Path path, double d, java.util.function.ToDoubleFunction<TrackSpec.Point> f) {
        List<TrackSpec.Point> p = spec.centerline;
        int n = p.size(), segs = spec.closed() ? n : n - 1;
        int i = 0;
        while (i < segs - 1 && path.controlS[i + 1] <= d) i++;
        double a = path.controlS[i], b = path.controlS[i + 1];
        double t = b > a ? Math.max(0, Math.min(1, (d - a) / (b - a))) : 0;
        double va = f.applyAsDouble(p.get(i)), vb = f.applyAsDouble(p.get((i + 1) % n));
        return va + (vb - va) * smooth(t);
    }

    // ------------------------------------------------------------------ build

    public static BuiltTrack build(TrackSpec spec) {
        Path path = spline(spec);
        boolean closed = spec.closed();
        double total = path.total;
        if (total < 40) throw bad(spec, "the centerline is only " + TrackSpec.fmt(total) + " blocks long");

        // --- the start, the finish, the lap
        double gridDepth = 8 + (spec.grid.slots() + 1) / 2 * spec.grid.spacing() + spec.grid.stagger();
        double startRaw = !Double.isNaN(spec.startAt) ? spec.startAt : closed ? 0 : Math.min(gridDepth + 4, total / 4);
        if (startRaw >= total) throw bad(spec, "start.at " + TrackSpec.fmt(startRaw) + " is past the end (" + TrackSpec.fmt(total) + ")");
        double length, endRaw;
        if (closed) {
            length = total;
            endRaw = startRaw + total;
        } else {
            double fin = !Double.isNaN(spec.finishAt) ? spec.finishAt : total - 60;
            if (fin > total - 20) throw bad(spec, "finish.at must leave 20 blocks to stop after it (the centerline is " + TrackSpec.fmt(total) + " long)");
            if (fin - startRaw < 50) throw bad(spec, "the finish must be at least 50 blocks after the start");
            length = fin - startRaw;
            endRaw = total;
        }

        // --- samples (s from the start line)
        int count;
        double step;
        double firstRaw;
        if (closed) {
            count = (int) Math.round(total / STEP);
            step = total / count;
            firstRaw = startRaw;
        } else {
            count = (int) Math.round(total / STEP) + 1;
            step = total / (count - 1);
            firstRaw = 0;
        }
        double[] sx = new double[count], sz = new double[count], sy = new double[count], hx = new double[count], hz = new double[count];
        double[] ss = new double[count], sw = new double[count], rl = new double[count], rr = new double[count], kap = new double[count];
        double[] raw = new double[count];
        for (int i = 0; i < count; i++) {
            double d = firstRaw + i * step;
            if (closed && d >= total) d -= total;
            if (!closed && d > total) d = total;
            raw[i] = d;
            double[] q = path.at(d);
            sx[i] = q[0];
            sz[i] = q[1];
            ss[i] = closed ? i * step : d - startRaw;
            sw[i] = ease(spec, path, d, TrackSpec.Point::w);
            rl[i] = ease(spec, path, d, TrackSpec.Point::roL);
            rr[i] = ease(spec, path, d, TrackSpec.Point::roR);
            sy[i] = ease(spec, path, d, TrackSpec.Point::y);
        }
        for (int i = 0; i < count; i++) {
            int a = closed ? (i - 1 + count) % count : Math.max(0, i - 1), b = closed ? (i + 1) % count : Math.min(count - 1, i + 1);
            double dx = sx[b] - sx[a], dz = sz[b] - sz[a], l = Math.hypot(dx, dz);
            hx[i] = dx / l;
            hz[i] = dz / l;
        }
        int kk = 4;                                        // curvature over ±2 blocks
        for (int i = 0; i < count; i++) {
            int a = closed ? (i - kk + count) % count : Math.max(0, i - kk), b = closed ? (i + kk) % count : Math.min(count - 1, i + kk);
            double cross = hx[a] * hz[b] - hz[a] * hx[b];
            double span = (closed ? 2 * kk : b - a) * step;
            kap[i] = span > 0 ? -cross / span : 0;           // left turns positive (+x is left of +z)
        }
        // --- corners (car-game review 12-23): kerbs only on corners (the inside from just before the corner to just
        // after it, the outside from the apex to the exit; a plain white edge elsewhere), chevron walls outside the
        // tight ones, braking boards before the slow ones (below)
        List<BuiltTrack.Corner> corners = new ArrayList<>();
        int[][] cornerAt = corners(kap, closed, count, step);
        boolean[] kerbL = new boolean[count], kerbR = new boolean[count];
        int[] chev = new int[count];                       // +1: a chevron wall on the left, -1: on the right
        for (int[] c : cornerAt) {
            int start = c[0], len = c[1], apex = c[2], turnIn = c[3], sign = c[4];
            double maxK = 0;
            for (int k = 0; k < len; k++) maxK = Math.max(maxK, Math.abs(kap[(start + k) % count]));
            double radius = 1 / maxK;
            corners.add(new BuiltTrack.Corner(ss[start], ss[(start + len - 1) % count], ss[(start + apex) % count], ss[(start + turnIn) % count],
                    sign, radius));
            int lead = (int) Math.round(KERB_LEAD / step), exit = (int) Math.round((KERB_EXIT + KERB_EXIT_PER_R * radius) / step);
            for (int k = -lead; k < len + lead; k++) {
                int i = closed ? Math.floorMod(start + k, count) : start + k;
                if (i < 0 || i >= count) continue;
                if (sign > 0) kerbL[i] = true; else kerbR[i] = true;
            }
            for (int k = apex; k < len + exit; k++) {
                int i = closed ? Math.floorMod(start + k, count) : start + k;
                if (i < 0 || i >= count) continue;
                if (sign > 0) kerbR[i] = true; else kerbL[i] = true;
            }
            if (spec.chevrons && radius <= spec.chevronRadius) {
                int cl = (int) Math.round(CHEVRON_LEAD / step);
                for (int k = -cl; k < len + cl; k++) {
                    int i = closed ? Math.floorMod(start + k, count) : start + k;
                    if (i >= 0 && i < count) chev[i] = -sign;
                }
            }
        }
        // blocks: a flight of whole-block steps one every 3 blocks at most. Measured on the off-road cars (12-23):
        // one every 2 is the steepest they all climb and descend (up and down at 3-8 b/s, nobody flips); one every
        // block (45°) stops every car going up and flips them coming down at 5 b/s and more. 1:3 keeps a margin.
        double maxGrade = spec.elevation == TrackSpec.Elevation.SLABS ? 0.5 : 1.0 / 3;
        for (int i = 1; i < count; i++) {
            double g = Math.abs(sy[i] - sy[i - 1]) / step;
            if (g > maxGrade + 1e-9) {
                throw bad(spec, String.format(java.util.Locale.ROOT, "too steep at s=%.0f: grade %.2f (at most %.2f with %s)", ss[i], g, maxGrade,
                        spec.elevation == TrackSpec.Elevation.SLABS ? "slab steps (the cars' 1:2 slab road)" : "block steps"));
            }
        }

        // whole-block steps only where the road runs along x or z: a step across a diagonal road is a jagged staircase
        // of cell corners, which stops even the best climbers (measured: TrackLapTest, the rally sprint)
        if (spec.elevation == TrackSpec.Elevation.BLOCKS) {
            for (int i = 1; i < count; i++) {
                if (Math.floor(sy[i] + 0.5) != Math.floor(sy[i - 1] + 0.5) && Math.max(Math.abs(hx[i]), Math.abs(hz[i])) < 0.9995) {
                    throw bad(spec, String.format(java.util.Locale.ROOT,
                            "a whole-block step at s=%.0f on a road that doesn't run along x or z: put the height change on a straight along an axis", ss[i]));
                }
            }
        }

        // no blind crest: where a climb of a block or more ends, the road runs straight on for CREST_STRAIGHT blocks
        for (int i = 0; i < count; i++) {
            int prev = closed ? (i - 1 + count) % count : i - 1, next = closed ? (i + 1) % count : i + 1;
            if (prev < 0 || next >= count || !(sy[i] > sy[prev] + 1e-6) || sy[next] > sy[i] + 1e-6) continue;
            int from = prev;
            for (int k = 0; k < count; k++) {
                int q = closed ? (from - 1 + count) % count : from - 1;
                if (q < 0 || !(sy[from] > sy[q] + 1e-6)) break;
                from = q;
            }
            if (sy[i] - sy[from] < 1 - 1e-9) continue;
            for (int k = (int) Math.ceil(2.5 / step); k * step <= CREST_STRAIGHT; k++) {   // (κ is measured over ±2 blocks)
                int j = closed ? (i + k) % count : i + k;
                if (j >= count) break;
                if (Math.abs(kap[j]) > STRAIGHT_K) {
                    throw bad(spec, String.format(java.util.Locale.ROOT, "a blind crest at s=%.0f: the road bends %.0f blocks after the top of the climb "
                            + "(keep %.0f blocks straight after a crest)", ss[i], k * step, CREST_STRAIGHT));
                }
            }
        }

        // --- the pit lane region (lap distances)
        TrackSpec.Pit pit = spec.pit;
        double pitFrom = pit == null ? 0 : pit.from() * length, pitTo = pit == null ? 0 : pit.to() * length;
        double pitLen = pit == null ? 0 : ((pitTo - pitFrom) % length + length) % length;
        if (pit != null && pitLen < 80) throw bad(spec, "the pit lane must be at least 80 blocks long");
        double taper = Math.min(PIT_TAPER, pitLen / 4);
        int kerb = spec.kerbs;

        // per sample: the half widths (from the centerline) of road, kerb and the allowed edge each side; pit lane layout
        double[] awL = new double[count], awR = new double[count], pitIn = new double[count], pitOut = new double[count];
        boolean[] pitWall = new boolean[count];
        for (int i = 0; i < count; i++) {
            double kw = sw[i] / 2 + kerb;
            awL[i] = kw + rl[i];
            awR[i] = kw + rr[i];
            pitIn[i] = Double.NaN;
            if (pit != null) {
                double into = ((ss[i] - pitFrom) % length + length) % length;
                if (into <= pitLen) {
                    double edge = Math.min(into, pitLen - into);
                    double full = kw + 1 + pit.width();
                    double out;
                    if (edge >= taper) {
                        pitWall[i] = true;
                        pitIn[i] = kw + 1;
                        out = full;
                    } else {
                        pitIn[i] = kw;
                        out = kw + (full - kw) * smooth(edge / taper);
                    }
                    pitOut[i] = out;
                    if (pit.left()) awL[i] = Math.max(out, kw); else awR[i] = Math.max(out, kw);
                }
            }
        }
        double reach = 0;
        for (int i = 0; i < count; i++) reach = Math.max(reach, Math.max(awL[i], awR[i]));
        reach += 2;

        // --- the cell box
        double x0 = Double.MAX_VALUE, z0 = Double.MAX_VALUE, x1 = -Double.MAX_VALUE, z1 = -Double.MAX_VALUE;
        for (int i = 0; i < count; i++) {
            x0 = Math.min(x0, sx[i]); x1 = Math.max(x1, sx[i]); z0 = Math.min(z0, sz[i]); z1 = Math.max(z1, sz[i]);
        }
        for (TrackSpec.Pad p : spec.pads) {
            x0 = Math.min(x0, p.x0()); x1 = Math.max(x1, p.x1() + 1); z0 = Math.min(z0, p.z0()); z1 = Math.max(z1, p.z1() + 1);
        }
        int pad = (int) Math.ceil(reach) + 3 + spec.groundMargin + 10;   // room for the gantry pillars too
        int minX = (int) Math.floor(x0) - pad, minZ = (int) Math.floor(z0) - pad;
        int sizeX = (int) Math.ceil(x1) + pad - minX + 1, sizeZ = (int) Math.ceil(z1) + pad - minZ + 1;
        int cells = sizeX * sizeZ;
        if ((long) sizeX * sizeZ > 4_000_000) throw bad(spec, "the track is too big (" + sizeX + " × " + sizeZ + " cells)");

        byte[] kinds = new byte[cells];
        boolean[] edgeLine = new boolean[cells];               // a white edge line: the kerb's place where there is no kerb
        float[] hgt = new float[cells];
        Arrays.fill(hgt, Float.NaN);
        int[] nearest = new int[cells];
        Arrays.fill(nearest, -1);
        double overlapGap = Math.max(20, 3 * reach);
        // each cell's nearest sample within reach (the first of equals): sample by sample, only the cells round it
        double[] near = new double[cells];
        Arrays.fill(near, reach * reach);
        for (int i = 0; i < count; i++) {
            int ax = Math.max(0, (int) Math.floor(sx[i] - reach) - minX), bx = Math.min(sizeX - 1, (int) Math.ceil(sx[i] + reach) - minX);
            int az = Math.max(0, (int) Math.floor(sz[i] - reach) - minZ), bz = Math.min(sizeZ - 1, (int) Math.ceil(sz[i] + reach) - minZ);
            for (int cz = az; cz <= bz; cz++) {
                double dz = minZ + cz + 0.5 - sz[i];
                for (int cx = ax, c = cz * sizeX + ax; cx <= bx; cx++, c++) {
                    double dx = minX + cx + 0.5 - sx[i], d2 = dx * dx + dz * dz;
                    if (d2 < near[c]) {
                        near[c] = d2;
                        nearest[c] = i;
                    }
                }
            }
        }
        for (int cz = 0; cz < sizeZ; cz++) {
            for (int cx = 0; cx < sizeX; cx++) {
                double px = minX + cx + 0.5, pz = minZ + cz + 0.5;
                int best = nearest[cz * sizeX + cx];
                if (best < 0) continue;
                int c = cz * sizeX + cx;
                double lat = (px - sx[best]) * hz[best] - (pz - sz[best]) * hx[best];    // + = left (n = (hz, −hx))
                double along = (px - sx[best]) * hx[best] + (pz - sz[best]) * hz[best];
                if (!closed && (best == 0 && along < -0.01 || best == count - 1 && along > 0.01)) {   // past the ends
                    nearest[c] = -1;
                    continue;
                }
                double a = Math.abs(lat), kw = sw[best] / 2 + kerb;
                boolean left = lat > 0;
                double edge = left ? awL[best] : awR[best];
                Kind k;
                if (a <= sw[best] / 2) {
                    k = Kind.ROAD;
                } else if (a <= kw) {
                    boolean kerbed = left ? kerbL[best] : kerbR[best];
                    k = kerbed ? Kind.KERB : Kind.ROAD;
                    edgeLine[c] = !kerbed;
                } else if (a > edge) {
                    k = Kind.NONE;
                } else if (pit != null && !Double.isNaN(pitIn[best]) && left == pit.left()) {
                    k = pitWall[best] && a < pitIn[best] ? Kind.PITWALL : Kind.PIT;
                } else {
                    k = Kind.RUNOFF;
                }
                kinds[c] = (byte) k.ordinal();
                if (k != Kind.NONE) {
                    double y = sy[best];
                    hgt[c] = (float) (spec.elevation == TrackSpec.Elevation.SLABS ? Math.floor(y * 2 + 0.5) / 2 : Math.floor(y + 0.5));
                }
            }
        }
        // another part of the track claiming a cell: the track overlaps itself (no bridges)
        for (int i = 0; i < count; i++) {
            double far = Math.max(awL[i], awR[i]) + 2;
            int ax = Math.max(0, (int) Math.floor(sx[i] - far) - minX), bx = Math.min(sizeX - 1, (int) Math.ceil(sx[i] + far) - minX);
            int az = Math.max(0, (int) Math.floor(sz[i] - far) - minZ), bz = Math.min(sizeZ - 1, (int) Math.ceil(sz[i] + far) - minZ);
            for (int cz = az; cz <= bz; cz++) {
                double pz = minZ + cz + 0.5;
                for (int cx = ax, c = cz * sizeX + ax; cx <= bx; cx++, c++) {
                    if (kinds[c] == Kind.NONE.ordinal()) continue;
                    double px = minX + cx + 0.5, a2 = (px - sx[i]) * hx[i] + (pz - sz[i]) * hz[i], l2 = (px - sx[i]) * hz[i] - (pz - sz[i]) * hx[i];
                    if (Math.abs(a2) > step / 2 * (1 + Math.abs(l2 * kap[i])) + 0.01 || Math.abs(l2) > (l2 > 0 ? awL[i] : awR[i])) continue;
                    int best = nearest[c];
                    if (sDist(ss[i], ss[best], closed, length) <= overlapGap) continue;
                    throw bad(spec, String.format(java.util.Locale.ROOT,
                            "the track overlaps itself at x=%d z=%d (s=%.0f and s=%.0f): move the parts apart or narrow the run-off",
                            minX + cx, minZ + cz, ss[best], ss[i]));
                }
            }
        }

        // --- pads (proving ground aprons): paved where the track isn't
        Map<Integer, String> padBlock = new LinkedHashMap<>();
        for (TrackSpec.Pad p : spec.pads) {
            for (int z = p.z0(); z <= p.z1(); z++) {
                for (int x = p.x0(); x <= p.x1(); x++) {
                    int c = (z - minZ) * sizeX + (x - minX);
                    if ((KINDS[kinds[c]].allowed() || kinds[c] == Kind.PITWALL.ordinal()) && !padBlock.containsKey(c)) continue;
                    if (p.hole()) {
                        kinds[c] = (byte) Kind.NONE.ordinal();
                        hgt[c] = Float.NaN;
                        padBlock.remove(c);
                        continue;
                    }
                    kinds[c] = (byte) Kind.ROAD.ordinal();
                    edgeLine[c] = false;
                    hgt[c] = (float) p.y();
                    padBlock.put(c, p.block());
                    String paint = null;
                    for (TrackSpec.Ring r : spec.rings) {
                        double d = Math.hypot(x + 0.5 - r.x(), z + 0.5 - r.z());
                        if (Math.abs(d - r.r()) <= r.w() / 2) paint = r.block();
                    }
                    if (paint != null) padBlock.put(c, paint);
                }
            }
        }

        // --- checks on the rounded heights, and two parts touching without a barrier
        double maxStep = spec.elevation == TrackSpec.Elevation.SLABS ? 0.5 : 1.0;
        for (int cz = 0; cz < sizeZ; cz++) {
            for (int cx = 0; cx < sizeX; cx++) {
                int c = cz * sizeX + cx;
                if (!KINDS[kinds[c]].allowed()) continue;
                for (int dir = 0; dir < 2; dir++) {
                    int nx = cx + (dir == 0 ? 1 : 0), nz = cz + (dir == 1 ? 1 : 0);
                    if (nx >= sizeX || nz >= sizeZ) continue;
                    int n = nz * sizeX + nx;
                    if (!KINDS[kinds[n]].allowed()) continue;
                    if (Math.abs(hgt[c] - hgt[n]) > maxStep + 1e-6) {
                        throw bad(spec, String.format(java.util.Locale.ROOT, "a %.1f-block step at x=%d z=%d (at most %.1f): ease the height change, or move it out of the bend",
                                Math.abs(hgt[c] - hgt[n]), minX + cx, minZ + cz, maxStep));
                    }
                    if (nearest[c] >= 0 && nearest[n] >= 0 && !padBlock.containsKey(c) && !padBlock.containsKey(n)
                            && sDist(ss[nearest[c]], ss[nearest[n]], closed, length) > overlapGap) {
                        throw bad(spec, String.format(java.util.Locale.ROOT, "two parts of the track touch at x=%d z=%d (s=%.0f and s=%.0f) with no barrier between",
                                minX + cx, minZ + cz, ss[nearest[c]], ss[nearest[n]]));
                    }
                }
            }
        }

        // --- the barrier ring: every cell outside but touching an allowed cell
        float[] barrierBase = new float[cells];
        Arrays.fill(barrierBase, Float.NaN);
        for (int cz = 0; cz < sizeZ; cz++) {
            for (int cx = 0; cx < sizeX; cx++) {
                int c = cz * sizeX + cx;
                Kind k = KINDS[kinds[c]];
                if (k.allowed() || k == Kind.PITWALL) continue;
                float base = Float.NaN;
                for (int dz = -1; dz <= 1; dz++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        int nx = cx + dx, nz = cz + dz;
                        if (nx < 0 || nz < 0 || nx >= sizeX || nz >= sizeZ) continue;
                        int n = nz * sizeX + nx;
                        if (KINDS[kinds[n]].allowed() && !(hgt[n] <= base)) base = hgt[n];
                    }
                }
                if (!Float.isNaN(base)) {
                    kinds[c] = (byte) Kind.BARRIER.ordinal();
                    barrierBase[c] = base;
                }
            }
        }
        for (int c = 0; c < cells; c++) if (kinds[c] == Kind.PITWALL.ordinal()) barrierBase[c] = hgt[c];

        // --- the ground: inside the track and a margin around it, one layer at the lowest surface
        float low = Float.MAX_VALUE;
        for (int c = 0; c < cells; c++) if (!Float.isNaN(hgt[c])) low = Math.min(low, hgt[c]);
        int groundY = (int) Math.floor(low);
        boolean[] footprint = new boolean[cells];
        for (int c = 0; c < cells; c++) footprint[c] = kinds[c] != Kind.NONE.ordinal();
        int[] dist = new int[cells];
        Arrays.fill(dist, Integer.MAX_VALUE);
        ArrayDeque<Integer> queue = new ArrayDeque<>();
        for (int c = 0; c < cells; c++) {
            if (footprint[c]) {
                dist[c] = 0;
                queue.add(c);
            }
        }
        while (!queue.isEmpty()) {
            int c = queue.poll(), cx = c % sizeX, cz = c / sizeX;
            if (dist[c] >= spec.groundMargin) continue;
            for (int dz = -1; dz <= 1; dz++) {
                for (int dx = -1; dx <= 1; dx++) {
                    int nx = cx + dx, nz = cz + dz;
                    if (nx < 0 || nz < 0 || nx >= sizeX || nz >= sizeZ) continue;
                    int n = nz * sizeX + nx;
                    if (dist[n] == Integer.MAX_VALUE) {
                        dist[n] = dist[c] + 1;
                        queue.add(n);
                    }
                }
            }
        }
        boolean[] outside = new boolean[cells];               // reachable from the box's edge without crossing the track
        for (int cx = 0; cx < sizeX; cx++) {
            for (int edge : new int[]{cx, (sizeZ - 1) * sizeX + cx}) if (!footprint[edge] && !outside[edge]) { outside[edge] = true; queue.add(edge); }
        }
        for (int cz = 0; cz < sizeZ; cz++) {
            for (int edge : new int[]{cz * sizeX, cz * sizeX + sizeX - 1}) if (!footprint[edge] && !outside[edge]) { outside[edge] = true; queue.add(edge); }
        }
        while (!queue.isEmpty()) {
            int c = queue.poll(), cx = c % sizeX, cz = c / sizeX;
            int[][] nb = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
            for (int[] d : nb) {
                int nx = cx + d[0], nz = cz + d[1];
                if (nx < 0 || nz < 0 || nx >= sizeX || nz >= sizeZ) continue;
                int n = nz * sizeX + nx;
                if (!footprint[n] && !outside[n]) {
                    outside[n] = true;
                    queue.add(n);
                }
            }
        }
        for (int c = 0; c < cells; c++) {
            if (!footprint[c] && (dist[c] <= spec.groundMargin || !outside[c])) kinds[c] = (byte) Kind.GROUND.ordinal();
        }
        if (spec.groundHull) {
            // the convex hull of the ground so far (each row's first and last cell), filled: no void in a notch
            List<long[]> pts = new ArrayList<>();
            for (int cz = 0; cz < sizeZ; cz++) {
                int first = -1, last = -1;
                for (int cx = 0; cx < sizeX; cx++) {
                    if (kinds[cz * sizeX + cx] != Kind.NONE.ordinal()) { if (first < 0) first = cx; last = cx; }
                }
                if (first >= 0) { pts.add(new long[]{first, cz}); if (last != first) pts.add(new long[]{last, cz}); }
            }
            List<long[]> hull = hull(pts);
            for (int cz = 0; cz < sizeZ; cz++) {
                for (int cx = 0; cx < sizeX; cx++) {
                    int c = cz * sizeX + cx;
                    if (kinds[c] == Kind.NONE.ordinal() && insideHull(hull, cx, cz)) kinds[c] = (byte) Kind.GROUND.ordinal();
                }
            }
        }

        // --- blocks
        // the arc length along each wall (an offset curve: ds (1 − d κ), d its side offset, left +) for the chevrons
        double[] wallL = new double[count], wallR = new double[count];
        for (int i = 1; i < count; i++) {
            wallL[i] = wallL[i - 1] + step * (1 - (awL[i] + 1) * kap[i]);
            wallR[i] = wallR[i - 1] + step * (1 + (awR[i] + 1) * kap[i]);
        }
        List<int[]> chevrons = new ArrayList<>();
        Blocks out = new Blocks();
        double startLine = 0, finishLine = closed ? Double.NaN : length;
        for (int cz = 0; cz < sizeZ; cz++) {
            for (int cx = 0; cx < sizeX; cx++) {
                int c = cz * sizeX + cx, x = minX + cx, z = minZ + cz;
                Kind k = KINDS[kinds[c]];
                switch (k) {
                    case NONE -> { }
                    case GROUND -> out.add(x, groundY - 1, z, spec.groundBlock);
                    case BARRIER, PITWALL -> {
                        int top = (int) Math.ceil(barrierBase[c]);
                        for (int y = groundY - 1; y < top; y++) out.add(x, y, z, spec.fillBlock);
                        int h = k == Kind.PITWALL ? 1 : spec.barrierHeight;
                        double ws = k == Kind.BARRIER ? chevronAt(x, z, nearest[c], chev, sx, sz, hx, hz, kap, wallL, wallR, awL, awR) : Double.NaN;
                        if (!Double.isNaN(ws)) {
                            // a chevron wall: a block higher, red/white stripes 2 wide, the middle row a block ahead so
                            // each stripe is a ">" pointing the way the track goes
                            h = Math.max(3, h);
                            for (int r = 0; r < h; r++) {
                                double off = Math.floor((h - 1) / 2.0 - Math.abs(r - (h - 1) / 2.0) + 0.5);
                                boolean red = Math.floorMod((long) Math.floor((ws - off) / 2), 2) == 0;
                                out.add(x, top + r, z, red ? "red_concrete" : "white_concrete");
                                if (r == 0) chevrons.add(new int[]{x, z, red ? 1 : 0});
                            }
                        } else {
                            for (int y = top; y < top + h; y++) out.add(x, y, z, spec.barrierBlock);
                        }
                    }
                    default -> {
                        double h = hgt[c];
                        boolean half = h != Math.floor(h);
                        String full;
                        int i = nearest[c];
                        if (padBlock.containsKey(c)) {
                            full = padBlock.get(c);
                        } else if (k == Kind.KERB) {
                            full = Math.floorMod((long) Math.floor(ss[i] / 2), 2) == 0 ? "red_concrete" : "white_concrete";
                        } else if (k == Kind.RUNOFF) {
                            full = spec.runoffBlock;
                        } else if (edgeLine[c]) {
                            full = "white_concrete";
                        } else {
                            full = surfaceAt(spec, raw[i]);
                            double along = (x + 0.5 - sx[i]) * hx[i] + (z + 0.5 - sz[i]) * hz[i];
                            double sl = ss[i] + along;
                            if (k == Kind.ROAD && (near(sl, startLine, closed, length) || !closed && near(sl, finishLine, false, length))) {
                                full = ((x + z) & 1) == 0 ? "black_concrete" : "white_concrete";
                            }
                        }
                        if (k == Kind.ROAD && !half && i >= 0 && zoned(spec, raw[i], (x + 0.5 - sx[i]) * hz[i] - (z + 0.5 - sz[i]) * hx[i], sw[i] / 2)
                                && Math.floorMod((long) Math.floor(raw[i] / 2), 2) == 0) full = "yellow_concrete";
                        String top = full;
                        if (half) {
                            top = switch (full) {
                                case "red_concrete" -> "red_nether_brick_slab";
                                case "white_concrete" -> "smooth_quartz_slab";
                                case "black_concrete" -> "polished_blackstone_slab";
                                default -> TrackSpec.slabOf(full);
                            };
                            if (top == null) throw bad(spec, "'" + full + "' has no slab, so it can't be laid at a half height (x=" + x + " z=" + z + "): keep that stretch level or pick another block");
                        }
                        int topCell = (int) Math.floor(half ? h : h - 1);
                        for (int y = groundY - 1; y < topCell; y++) out.add(x, y, z, spec.fillBlock);
                        out.add(x, topCell, z, top);
                    }
                }
            }
        }

        // --- braking boards: 3/2/1 before every slow corner, outside the barrier on the corner's outside, facing the
        // driver: a black panel (5 wide, 7 high) with the number in white, its bottom at the barrier's top, on two posts
        List<BuiltTrack.Board> boards = new ArrayList<>();
        for (BuiltTrack.Corner cn : corners) {
            if (cn.radius() > spec.boardRadius) continue;
            for (int b = 0; b < spec.boards.size(); b++) {
                int number = spec.boards.size() - b;
                double sb = cn.turnIn() - spec.boards.get(b);
                if (!closed && sb < ss[0] + 1) continue;
                int i = sampleAt(sb, ss, closed, length, step, count);
                if (Math.abs(kap[i]) > 1.0 / 60) continue;        // still in the corner before: no board there
                boolean slow = false;                             // just out of another corner, not at speed: none either
                for (BuiltTrack.Corner o : corners) {
                    double since = sb - o.to();
                    if (closed) since = ((since % length) + length) % length;
                    if (o != cn && o.radius() <= BOARD_RADIUS && since >= 0 && since < SPEED_AGAIN) slow = true;
                }
                if (slow && cn.radius() > BOARD_RADIUS) continue;
                boolean left = cn.sign() < 0;                  // the outside of the corner
                double side = left ? 1 : -1, nx = hz[i] * side, nz = -hx[i] * side;
                double cell = 1 / Math.max(Math.abs(nx), Math.abs(nz));   // one cell per column, also on a diagonal
                int[][] cols = null;
                for (int shift = 0; shift <= 4 && cols == null; shift++) {
                    int[][] tryCols = new int[5][];
                    boolean ok = true;
                    for (int j = 0; j < 5 && ok; j++) {
                        double lat = (left ? awL[i] : awR[i]) + 2 + (shift + j) * cell;
                        int x = (int) Math.floor(sx[i] + nx * lat), z = (int) Math.floor(sz[i] + nz * lat);
                        int cx = x - minX, cz = z - minZ;
                        ok = cx >= 0 && cz >= 0 && cx < sizeX && cz < sizeZ && kinds[cz * sizeX + cx] == Kind.GROUND.ordinal();
                        for (BuiltTrack.Board o : boards) for (int[] q : o.cells()) if (q[0] == x && q[1] == z) ok = false;
                        tryCols[j] = new int[]{x, z};
                    }
                    if (ok) cols = tryCols;
                }
                if (cols == null) {
                    throw bad(spec, String.format(java.util.Locale.ROOT, "no room for braking board %d (s=%.0f) outside the barrier before the corner at s=%.0f: "
                            + "leave 5 blocks of ground beside the barrier there", number, sb, cn.turnIn()));
                }
                int top = (int) Math.ceil(Math.floor(sy[i] * 2 + 0.5) / 2) + spec.barrierHeight;
                String[] glyph = DIGITS[number];
                for (int j = 0; j < 5; j++) {
                    int gc = (left ? 4 - j : j) - 1;             // the driver's left to right: the far column is on the left on the left side
                    int x = cols[j][0], z = cols[j][1];
                    if (j == 0 || j == 4) for (int y = groundY; y < top; y++) out.add(x, y, z, "black_concrete");
                    for (int r = 0; r < 7; r++) {                 // r = 0: the top row
                        boolean lit = r >= 1 && r <= 5 && gc >= 0 && gc <= 2 && glyph[r - 1].charAt(gc) == '#';
                        out.add(x, top + 6 - r, z, lit ? "white_concrete" : "black_concrete");
                    }
                }
                boards.add(new BuiltTrack.Board(number, sb, cn.turnIn(), cols));
            }
        }

        // --- lettered boards beside the named lines (proving: "0-100", "SPEED|TRAP"): outside the left barrier,
        // facing the driver, a black panel with white 3x5 letters (a column between letters, a black border), its
        // bottom at the barrier's top, posts at both ends; ground is laid under it where the margin ends
        List<BuiltTrack.Label> labels = new ArrayList<>();
        for (TrackSpec.Line l : spec.lines) {
            if (l.label() == null) continue;
            String[] rows = l.label().split("\\|");
            int len = 0;
            for (String row : rows) len = Math.max(len, row.length());
            int w = 4 * len + 3, h = 6 * rows.length + 1;
            double sl = l.at() - startRaw;
            int i = sampleAt(sl, ss, closed, length, step, count);
            double nx = hz[i], nz = -hx[i];                  // the left side
            double cell = 1 / Math.max(Math.abs(nx), Math.abs(nz));
            int[][] cols = null;
            for (int shift = 0; shift <= 4 && cols == null; shift++) {
                int[][] tryCols = new int[w][];
                boolean ok = true;
                for (int j = 0; j < w && ok; j++) {
                    double lat = awL[i] + 2 + (shift + j) * cell;
                    int x = (int) Math.floor(sx[i] + nx * lat), z = (int) Math.floor(sz[i] + nz * lat);
                    int cx = x - minX, cz = z - minZ;
                    ok = cx >= 0 && cz >= 0 && cx < sizeX && cz < sizeZ
                            && (kinds[cz * sizeX + cx] == Kind.GROUND.ordinal() || kinds[cz * sizeX + cx] == Kind.NONE.ordinal());
                    for (BuiltTrack.Board o : boards) for (int[] q : o.cells()) if (q[0] == x && q[1] == z) ok = false;
                    tryCols[j] = new int[]{x, z};
                }
                if (ok) cols = tryCols;
            }
            if (cols == null) {
                throw bad(spec, String.format(java.util.Locale.ROOT, "no room for the label of line '%s' (s=%.0f) outside the left barrier: "
                        + "leave %d blocks beside the barrier there (or widen the box)", l.name(), l.at(), w + 2));
            }
            int top = (int) Math.ceil(Math.floor(sy[i] * 2 + 0.5) / 2) + spec.barrierHeight;
            for (int j = 0; j < w; j++) {
                int x = cols[j][0], z = cols[j][1], c = (z - minZ) * sizeX + (x - minX);
                if (kinds[c] == Kind.NONE.ordinal()) {
                    kinds[c] = (byte) Kind.GROUND.ordinal();
                    out.add(x, groundY - 1, z, spec.groundBlock);
                }
                int col = w - 1 - j - 2;                        // the driver's left to right: the far column first
                if (j == 0 || j == w - 1) for (int y = groundY; y < top; y++) out.add(x, y, z, "black_concrete");
                for (int r = 0; r < h; r++) {                    // r = 0: the top row
                    boolean lit = false;
                    int line = (r - 1) / 6, gr = (r - 1) % 6;
                    if (r >= 1 && gr < 5 && line < rows.length && col >= 0) {
                        String row = rows[line];
                        int centre = (len - row.length()) * 2;   // centred
                        int k = col - centre;
                        if (k >= 0 && k % 4 < 3 && k / 4 < row.length()) lit = glyph(row.charAt(k / 4))[gr].charAt(k % 4) == '#';
                    }
                    out.add(x, top + h - 1 - r, z, lit ? "white_concrete" : "black_concrete");
                }
            }
            labels.add(new BuiltTrack.Label(l.label(), sl, cols));
        }

        // --- markers (carpets on a level road)
        List<Marker> markers = new ArrayList<>();
        for (TrackSpec.Markers m : spec.markers) {
            int sign = 1;
            for (double d = m.from(); d <= m.to() + 1e-9; d += m.every(), sign = -sign) {
                int i = sampleAt(d - startRaw, ss, closed, length, step, count);
                double px = sx[i] + hz[i] * m.offset() * sign, pz = sz[i] - hx[i] * m.offset() * sign;
                int x = (int) Math.floor(px), z = (int) Math.floor(pz), c = (z - minZ) * sizeX + (x - minX);
                if (kinds[c] != Kind.ROAD.ordinal() || hgt[c] != Math.floor(hgt[c])) {
                    throw bad(spec, "marker '" + m.name() + "' at " + TrackSpec.fmt(d) + " is not on a level road");
                }
                out.add(x, (int) hgt[c], z, m.block());
                markers.add(new Marker(m.name(), x, z));
            }
        }

        // --- gates
        List<Gate> gates = new ArrayList<>();
        List<double[]> lapGates = new ArrayList<>();         // {s, kind ordinal, index}
        lapGates.add(new double[]{0, GateKind.START.ordinal(), 0});
        for (int j = 0; j < spec.sectors.size(); j++) lapGates.add(new double[]{spec.sectors.get(j) * length, GateKind.SECTOR.ordinal(), j + 1});
        if (!closed) lapGates.add(new double[]{length, GateKind.FINISH.ordinal(), 0});
        // checkpoints: spread by 1 + 40·|curvature| (more where it bends), kept 5 blocks from every other gate
        double[] cum = new double[count];
        int lo = 0, hi = count - 1;
        if (!closed) {
            lo = sampleAt(0, ss, false, length, step, count);
            hi = sampleAt(length, ss, false, length, step, count);
        }
        double wsum = 0;
        for (int i = lo; i <= hi; i++) {
            wsum += 1 + 40 * Math.abs(kap[i]);
            cum[i] = wsum;
        }
        for (int j = 0; j < spec.checkpoints; j++) {
            double target = wsum * (j + 0.5) / spec.checkpoints;
            int i = lo;
            while (i < hi && cum[i] < target) i++;
            double s = ss[i];
            for (double[] g : lapGates) if (sDist(g[0], s, closed, length) < 5) s = -1;
            if (s >= 0 && s < length) lapGates.add(new double[]{s, GateKind.CHECKPOINT.ordinal(), 0});
        }
        lapGates.sort((a, b) -> Double.compare(a[0], b[0]));
        int cpIndex = 0;
        for (int o = 0; o < lapGates.size(); o++) {
            double[] g = lapGates.get(o);
            GateKind gk = GateKind.values()[(int) g[1]];
            int index = gk == GateKind.CHECKPOINT ? ++cpIndex : (int) g[2];
            gates.add(gate(gk, index, o, null, g[0], ss, sx, sz, sy, hx, hz, awL, awR, closed, length, step, count));
        }
        for (TrackSpec.Line l : spec.lines) {
            gates.add(gate(GateKind.LINE, 0, -1, l.name(), l.at() - startRaw, ss, sx, sz, sy, hx, hz, awL, awR, closed, length, step, count));
        }
        // lap gates in lap order, then the named lines by distance
        gates.sort((a, b) -> a.order() >= 0 != b.order() >= 0 ? (a.order() >= 0 ? -1 : 1)
                : a.order() >= 0 ? Integer.compare(a.order(), b.order()) : Double.compare(a.s(), b.s()));

        // --- reset poses: just past every reset.each-th lap gate (not the finish)
        List<Pose> resets = new ArrayList<>();
        for (Gate g : gates) {
            if (g.order() < 0 || g.kind() == GateKind.FINISH || g.order() % spec.resetEach != 0) continue;
            // on level ground: a car dropped on a step or a slab slope rocks, slides or is climb-blocked as it's let go;
            // slide forward along the track (up to RESET_SLIDE) to the first level spot
            Pose r = null;
            for (double ahead = RESET_AFTER; ahead <= RESET_AFTER + RESET_SLIDE && r == null; ahead += 1) {
                Pose p = pose(g.s() + ahead, 0, ss, sx, sz, hx, hz, closed, length, step, count, hgt, minX, minZ, sizeX, spec, "reset after gate " + g.order());
                if (level(p, kinds, hgt, minX, minZ, sizeX, sizeZ)) r = p;
            }
            if (r == null) {
                throw bad(spec, String.format(java.util.Locale.ROOT, "no level spot for the reset after gate %d (s=%.0f..%.0f): "
                        + "a reset needs %d blocks of level road around the car; move the slope or the step", g.order(),
                        g.s() + RESET_AFTER, g.s() + RESET_AFTER + RESET_SLIDE, (int) LEVEL_AROUND));
            }
            resets.add(r);
        }

        // --- grid: two columns behind the start line, the pole on the chosen side
        List<Pose> grid = new ArrayList<>();
        for (int slot = 0; slot < spec.grid.slots(); slot++) {
            int row = slot / 2, col = slot % 2;
            double back = 8 + row * spec.grid.spacing() + col * spec.grid.stagger();
            int i = sampleAt(-back, ss, closed, length, step, count);
            double side = (col == 0) == spec.grid.poleLeft() ? 1 : -1;
            Pose p = pose(-back, side * sw[i] / 4, ss, sx, sz, hx, hz, closed, length, step, count, hgt, minX, minZ, sizeX, spec, "grid slot " + (slot + 1));
            int c = ((int) Math.floor(p.z()) - minZ) * sizeX + ((int) Math.floor(p.x()) - minX);
            if (kinds[c] != Kind.ROAD.ordinal()) throw bad(spec, "grid slot " + (slot + 1) + " is not on the road");
            if (!level(p, kinds, hgt, minX, minZ, sizeX, sizeZ)) {
                throw bad(spec, "grid slot " + (slot + 1) + " is on or within " + (int) LEVEL_AROUND
                        + " blocks of a step or a slab slope: keep the grid on level road");
            }
            grid.add(p);
        }

        // --- pit lane centre line
        PitLane pitLane = null;
        if (pit != null) {
            List<double[]> line = new ArrayList<>();
            for (int k = 0; k < count; k++) {
                int i = (sampleAt(pitFrom, ss, true, length, step, count) + k) % count;
                if (Double.isNaN(pitIn[i])) {
                    if (!line.isEmpty()) break;
                    continue;
                }
                double off = (pitIn[i] + pitOut[i]) / 2 * (pit.left() ? 1 : -1);
                line.add(new double[]{sx[i] + hz[i] * off, sz[i] - hx[i] * off});
            }
            pitLane = new PitLane(pitFrom, pitTo, pit.left(), pit.width(), line);
        }

        // --- the start gantry: pillars outside the barriers, a beam 7 above the road, five lamps under it
        List<int[]> lights = new ArrayList<>();
        if (spec.gantry) {
            int i = sampleAt(-1, ss, closed, length, step, count);
            double y0 = Math.floor(sy[i] * 2 + 0.5) / 2;
            int beam = (int) Math.ceil(y0) + 6;
            double l = awL[i] + 3, r = awR[i] + 3;
            List<int[]> beamCells = new ArrayList<>();
            for (double o = -r; o <= l + 1e-9; o += 0.5) {
                int x = (int) Math.floor(sx[i] + hz[i] * o), z = (int) Math.floor(sz[i] - hx[i] * o);
                if (beamCells.isEmpty() || beamCells.get(beamCells.size() - 1)[0] != x || beamCells.get(beamCells.size() - 1)[1] != z) {
                    beamCells.add(new int[]{x, z});
                }
            }
            int[] a = beamCells.get(0), b = beamCells.get(beamCells.size() - 1);
            for (int[] p : new int[][]{a, b}) {
                int c = (p[1] - minZ) * sizeX + (p[0] - minX);
                if (kinds[c] != Kind.GROUND.ordinal() && kinds[c] != Kind.NONE.ordinal()) {
                    throw bad(spec, "a start gantry pillar (x=" + p[0] + " z=" + p[1] + ") stands on another part of the track: move the start line");
                }
            }
            for (int[] p : new int[][]{a, b}) for (int y = groundY; y < beam; y++) out.add(p[0], y, p[1], "polished_blackstone");
            for (int[] p : beamCells) out.add(p[0], beam, p[1], "polished_blackstone");
            for (int j = -2; j <= 2; j++) {
                double o = -j * 2.0;                              // left to right as the driver sees them
                int x = (int) Math.floor(sx[i] + hz[i] * o), z = (int) Math.floor(sz[i] - hx[i] * o);
                out.add(x, beam - 1, z, "redstone_lamp");
                lights.add(new int[]{x, beam - 1, z});
            }
        }

        // --- everything beside the road (last: a track without scenery keeps its blocks and its hash)
        if (!spec.scenery.isEmpty()) {
            new Scenery(spec, new Scenery.Ground(minX, minZ, sizeX, sizeZ, kinds, hgt, barrierBase, nearest, groundY),
                    new Scenery.Road(sx, sy, sz, hx, hz, ss, sw, kap, awL, awR, closed, length, step), out).build();
        }

        // --- samples, edges
        List<Sample> samples = new ArrayList<>(count);
        List<double[]> tr = new ArrayList<>(), tl = new ArrayList<>(), ar = new ArrayList<>(), al = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            samples.add(new Sample(sx[i], sy[i], sz[i], hx[i], hz[i], ss[i], sw[i], kap[i]));
            double kw = sw[i] / 2 + kerb;
            tr.add(new double[]{sx[i] - hz[i] * kw, sz[i] + hx[i] * kw});
            tl.add(new double[]{sx[i] + hz[i] * kw, sz[i] - hx[i] * kw});
            ar.add(new double[]{sx[i] - hz[i] * awR[i], sz[i] + hx[i] * awR[i]});
            al.add(new double[]{sx[i] + hz[i] * awL[i], sz[i] - hx[i] * awL[i]});
        }
        @SuppressWarnings("unchecked") List<double[]>[] edges = new List[]{tr, tl, ar, al};
        int[] kerbBits = new int[count];
        for (int i = 0; i < count; i++) kerbBits[i] = (kerbL[i] ? 1 : 0) | (kerbR[i] ? 2 : 0);
        return new BuiltTrack(spec, length, 0, closed ? Double.NaN : length, samples, gates, resets, grid, pitLane, markers, lights, edges,
                corners, boards, labels, chevrons, kerbBits,
                minX, minZ, sizeX, sizeZ, kinds, hgt, nearest, out.palette(), out.xs(), out.ys(), out.zs(), out.ids());
    }

    /** The board numbers as 3 × 5 glyphs ('#' lit), top row first. */
    /** Andrew's monotone chain, counter-clockwise in (x, z), collinear points dropped. */
    static List<long[]> hull(List<long[]> in) {
        List<long[]> p = new ArrayList<>(in);
        p.sort((a, b) -> a[0] != b[0] ? Long.compare(a[0], b[0]) : Long.compare(a[1], b[1]));
        if (p.size() < 3) return p;
        long[][] h = new long[2 * p.size()][];
        int k = 0;
        for (long[] q : p) {
            while (k >= 2 && cross(h[k - 2], h[k - 1], q) <= 0) k--;
            h[k++] = q;
        }
        for (int i = p.size() - 2, lo = k + 1; i >= 0; i--) {
            long[] q = p.get(i);
            while (k >= lo && cross(h[k - 2], h[k - 1], q) <= 0) k--;
            h[k++] = q;
        }
        return new ArrayList<>(Arrays.asList(h).subList(0, k - 1));
    }

    private static long cross(long[] o, long[] a, long[] b) {
        return (a[0] - o[0]) * (b[1] - o[1]) - (a[1] - o[1]) * (b[0] - o[0]);
    }

    /** Inside or on a counter-clockwise convex polygon. */
    static boolean insideHull(List<long[]> h, long x, long z) {
        if (h.size() < 3) return false;
        long[] q = {x, z};
        for (int i = 0; i < h.size(); i++) if (cross(h.get(i), h.get((i + 1) % h.size()), q) < 0) return false;
        return true;
    }

    /** A 3x5 block letter ('#' lit), or null if there is none for that character. */
    static String[] glyph(char ch) {
        return FONT.get(Character.toUpperCase(ch));
    }

    private static final Map<Character, String[]> FONT = new HashMap<>();
    static {
        String[] src = {
            "0", "###", "#.#", "#.#", "#.#", "###",   "1", ".#.", "##.", ".#.", ".#.", "###",
            "2", "###", "..#", "###", "#..", "###",   "3", "###", "..#", ".##", "..#", "###",
            "4", "#.#", "#.#", "###", "..#", "..#",   "5", "###", "#..", "###", "..#", "###",
            "6", "###", "#..", "###", "#.#", "###",   "7", "###", "..#", ".#.", ".#.", ".#.",
            "8", "###", "#.#", "###", "#.#", "###",   "9", "###", "#.#", "###", "..#", "###",
            "A", ".#.", "#.#", "###", "#.#", "#.#",   "B", "##.", "#.#", "##.", "#.#", "##.",
            "C", "###", "#..", "#..", "#..", "###",   "D", "##.", "#.#", "#.#", "#.#", "##.",
            "E", "###", "#..", "##.", "#..", "###",   "F", "###", "#..", "##.", "#..", "#..",
            "G", "###", "#..", "#.#", "#.#", "###",   "H", "#.#", "#.#", "###", "#.#", "#.#",
            "I", "###", ".#.", ".#.", ".#.", "###",   "J", "..#", "..#", "..#", "#.#", "###",
            "K", "#.#", "#.#", "##.", "#.#", "#.#",   "L", "#..", "#..", "#..", "#..", "###",
            "M", "#.#", "###", "###", "#.#", "#.#",   "N", "##.", "#.#", "#.#", "#.#", "#.#",
            "O", "###", "#.#", "#.#", "#.#", "###",   "P", "###", "#.#", "###", "#..", "#..",
            "Q", "###", "#.#", "#.#", "###", "..#",   "R", "##.", "#.#", "##.", "#.#", "#.#",
            "S", "###", "#..", "###", "..#", "###",   "T", "###", ".#.", ".#.", ".#.", ".#.",
            "U", "#.#", "#.#", "#.#", "#.#", "###",   "V", "#.#", "#.#", "#.#", "#.#", ".#.",
            "W", "#.#", "#.#", "###", "###", "#.#",   "X", "#.#", "#.#", ".#.", "#.#", "#.#",
            "Y", "#.#", "#.#", ".#.", ".#.", ".#.",   "Z", "###", "..#", ".#.", "#..", "###",
            "-", "...", "...", "###", "...", "...",   "/", "..#", "..#", ".#.", "#..", "#..",
            ".", "...", "...", "...", "...", ".#.",   " ", "...", "...", "...", "...", "...",
        };
        for (int k = 0; k < src.length; k += 6) FONT.put(src[k].charAt(0), new String[]{src[k + 1], src[k + 2], src[k + 3], src[k + 4], src[k + 5]});
    }

    private static final String[][] DIGITS = {null,
            {".#.", "##.", ".#.", ".#.", "###"},
            {"###", "..#", "###", "#..", "###"},
            {"###", "..#", ".##", "..#", "###"}};

    /**
     * The corners of the centerline: runs bending tighter than {@link #CORNER_K} the same way, turning at least
     * {@link #CORNER_TURN} radians. Each {start, length, apex offset, turn-in offset, sign (left +1)} in samples; the apex
     * is the middle of the part bending at least 0.8 of its tightest, the turn-in the first sample bending half of it.
     */
    static int[][] corners(double[] kap, boolean closed, int count, double step) {
        int origin = 0;
        if (closed) {
            origin = -1;
            for (int i = 0; i < count && origin < 0; i++) if (Math.abs(kap[i]) <= CORNER_K) origin = i;
            if (origin < 0) return new int[0][];
        }
        List<int[]> out = new ArrayList<>();
        int k = 0;
        while (k < count) {
            int i = (origin + k) % count;
            if (Math.abs(kap[i]) <= CORNER_K) {
                k++;
                continue;
            }
            int sign = kap[i] > 0 ? 1 : -1, len = 0;
            double maxK = 0, turn = 0;
            while (k + len < count) {
                double q = kap[(origin + k + len) % count];
                if (Math.abs(q) <= CORNER_K || (q > 0 ? 1 : -1) != sign) break;
                maxK = Math.max(maxK, Math.abs(q));
                turn += Math.abs(q) * step;
                len++;
            }
            if (turn >= CORNER_TURN) {
                int first = -1, last = -1, turnIn = -1;
                for (int j = 0; j < len; j++) {
                    double q = Math.abs(kap[(i + j) % count]);
                    if (q >= 0.8 * maxK) { if (first < 0) first = j; last = j; }
                    if (q >= 0.5 * maxK && turnIn < 0) turnIn = j;
                }
                out.add(new int[]{i, len, (first + last) / 2, turnIn, sign});
            }
            k += len;
        }
        return out.toArray(new int[0][]);
    }

    /** A barrier cell's distance along its chevron wall, or NaN when it isn't on one (outside a tight corner). */
    private static double chevronAt(int x, int z, int i, int[] chev, double[] sx, double[] sz, double[] hx, double[] hz, double[] kap,
                                    double[] wallL, double[] wallR, double[] awL, double[] awR) {
        if (i < 0 || chev[i] == 0) return Double.NaN;
        double lat = (x + 0.5 - sx[i]) * hz[i] - (z + 0.5 - sz[i]) * hx[i];
        if ((lat > 0 ? 1 : -1) != chev[i]) return Double.NaN;
        double along = (x + 0.5 - sx[i]) * hx[i] + (z + 0.5 - sz[i]) * hz[i];
        return lat > 0 ? wallL[i] + along * (1 - (awL[i] + 1) * kap[i]) : wallR[i] + along * (1 + (awR[i] + 1) * kap[i]);
    }

    /** Distance between two lap positions (around the lap on a circuit). */
    static double sDist(double a, double b, boolean closed, double length) {
        double d = Math.abs(a - b);
        return closed ? Math.min(d, length - d) : d;
    }

    private static boolean near(double s, double line, boolean closed, double length) {
        if (Double.isNaN(line)) return false;
        double d = s - line;
        if (closed) d = ((d % length) + length * 1.5) % length - length / 2;
        return d >= -1 && d < 1;
    }

    /** The sample index nearest lap distance s. */
    static int sampleAt(double s, double[] ss, boolean closed, double length, double step, int count) {
        if (closed) {
            double d = ((s % length) + length) % length;
            return (int) Math.round(d / step) % count;
        }
        int i = (int) Math.round((s - ss[0]) / step);
        return Math.max(0, Math.min(count - 1, i));
    }

    /** In a clipping zone: its paint is every other two blocks along the road (at half heights there is none). */
    private static boolean zoned(TrackSpec spec, double raw, double left, double half) {
        for (TrackSpec.Zone q : spec.zones) {
            double lat = q.left() ? left : -left;
            if (raw >= q.from() && raw <= q.to() && lat >= half - q.depth() && lat <= half) return true;
        }
        return false;
    }

    private static String surfaceAt(TrackSpec spec, double raw) {
        String id = spec.surface;
        for (TrackSpec.Section s : spec.surfaces) if (raw >= s.from() && raw < s.to()) id = s.block();
        return id;
    }

    private static Gate gate(GateKind kind, int index, int order, String name, double s, double[] ss, double[] sx, double[] sz, double[] sy,
                             double[] hx, double[] hz, double[] awL, double[] awR, boolean closed, double length, double step, int count) {
        int i = sampleAt(s, ss, closed, length, step, count);
        double l = awL[i] + GATE_MARGIN, r = awR[i] + GATE_MARGIN;
        double y = sy[i];
        return new Gate(kind, index, order, name, closed ? ((s % length) + length) % length : s,
                sx[i] - hz[i] * r, sz[i] + hx[i] * r, sx[i] + hz[i] * l, sz[i] - hx[i] * l, y - 3, y + 8, hx[i], hz[i]);
    }

    /**
     * True when every allowed cell around a car at this pose (from {@code LEVEL_AROUND} behind the model origin to
     * the longest car's nose plus {@code LEVEL_AROUND}, and as far to each side) is at the pose's height.
     */
    static boolean level(Pose p, byte[] kinds, float[] hgt, int minX, int minZ, int sizeX, int sizeZ) {
        double yaw = Math.toRadians(p.yaw()), fx = -Math.sin(yaw), fz = Math.cos(yaw);
        double side = CAR_HALF_WIDTH + LEVEL_AROUND;
        for (double f = -LEVEL_AROUND; f <= CAR_FRONT + LEVEL_AROUND + 1e-9; f += 0.5) {
            for (double l = -side; l <= side + 1e-9; l += 0.5) {
                int cx = (int) Math.floor(p.x() + fx * f + fz * l) - minX, cz = (int) Math.floor(p.z() + fz * f - fx * l) - minZ;
                if (cx < 0 || cz < 0 || cx >= sizeX || cz >= sizeZ) continue;
                int c = cz * sizeX + cx;
                if (KINDS[kinds[c]].allowed() && Math.abs(hgt[c] - p.y()) > 1e-6) return false;
            }
        }
        return true;
    }

    private static Pose pose(double s, double lateral, double[] ss, double[] sx, double[] sz, double[] hx, double[] hz, boolean closed,
                             double length, double step, int count, float[] hgt, int minX, int minZ, int sizeX, TrackSpec spec, String what) {
        int i = sampleAt(s, ss, closed, length, step, count);
        if (!closed && (s < ss[0] || s > ss[count - 1])) throw bad(spec, what + " is off the end of the centerline");
        double x = sx[i] + hz[i] * lateral, z = sz[i] - hx[i] * lateral;
        float y = hgt[((int) Math.floor(z) - minZ) * sizeX + ((int) Math.floor(x) - minX)];
        if (Float.isNaN(y)) throw bad(spec, what + " is not on the track");
        return new Pose(x, y, z, Math.toDegrees(StrictMath.atan2(-hx[i], hz[i])));
    }

    /** The block list being built: a palette and four parallel int columns, in insertion order. */
    static final class Blocks {
        final Map<String, Integer> pal = new LinkedHashMap<>();
        int[] x = new int[1 << 16], y = new int[1 << 16], z = new int[1 << 16], id = new int[1 << 16];
        int n;

        void add(int bx, int by, int bz, String block) {
            if (n == x.length) {
                x = Arrays.copyOf(x, n * 2); y = Arrays.copyOf(y, n * 2); z = Arrays.copyOf(z, n * 2); id = Arrays.copyOf(id, n * 2);
            }
            Integer p = pal.get(block);
            if (p == null) {
                p = pal.size();
                pal.put(block, p);
            }
            x[n] = bx; y[n] = by; z[n] = bz; id[n] = p;
            n++;
        }

        List<String> palette() { return new ArrayList<>(pal.keySet()); }

        int[] xs() { return Arrays.copyOf(x, n); }

        int[] ys() { return Arrays.copyOf(y, n); }

        int[] zs() { return Arrays.copyOf(z, n); }

        int[] ids() { return Arrays.copyOf(id, n); }
    }
}
