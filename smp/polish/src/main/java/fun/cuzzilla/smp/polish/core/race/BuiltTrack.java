package fun.cuzzilla.smp.polish.core.race;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * A track as {@link TrackBuild} made it from a {@link TrackSpec}: the blocks (relative to the track's origin), the
 * centerline samples, the gates, the cell map (what each column is: road, kerb, run-off, pit, wall), the reset and grid
 * poses and the pit lane. Immutable; the same file always gives the same track ({@link #hash}).
 *
 * <p>Frames: Minecraft's (x east, y up, z south; yaw 0 faces +z, yaw 90 faces −x). A y is a surface height: the ground
 * a car stands on (a full road block at cell y−1 has its top at y; a slab at cell y−0.5 has its top at y). The query
 * methods ({@link #onTrack}, {@link #allowed}, {@link #kind}) read the cell map, i.e. exactly what was built, so the
 * timing and the blocks can never disagree.
 */
public final class BuiltTrack {
    /** What a column of the track is. Road and kerb are "on track"; road, kerb, run-off and pit are "allowed". */
    public enum Kind {
        NONE('.'), GROUND(','), ROAD('#'), KERB('k'), RUNOFF('o'), PIT('p'), PITWALL('w'), BARRIER('B');

        public final char code;

        Kind(char code) { this.code = code; }

        public boolean onTrack() { return this == ROAD || this == KERB; }

        public boolean allowed() { return this == ROAD || this == KERB || this == RUNOFF || this == PIT; }
    }

    /** One centerline sample: position (y = surface height), unit heading, distance along, road width, curvature (1/blocks, left +). */
    public record Sample(double x, double y, double z, double hx, double hz, double s, double width, double curvature) {
        /** Minecraft yaw of the heading, degrees. */
        public double yaw() { return Math.toDegrees(StrictMath.atan2(-hx, hz)); }
    }

    public enum GateKind { START, FINISH, SECTOR, CHECKPOINT, LINE }

    /**
     * A timing gate: a vertical plane across the track at distance {@code s}, from the point {@code (x0,z0)} on the
     * driver's right to {@code (x1,z1)} on the left, between heights {@code yMin} and {@code yMax}, crossed forward
     * along {@code (fx,fz)}. {@code order}: its place in the lap (0 = the start line; a lap needs every gate in order).
     * {@code index}: its number among gates of its kind (sector 1, 2 …; checkpoint 1, 2 …). {@code name}: lines only.
     */
    public record Gate(GateKind kind, int index, int order, String name, double s,
                       double x0, double z0, double x1, double z1, double yMin, double yMax, double fx, double fz) {
        /**
         * Where the move p0 → p1 crosses this gate forward: the fraction of the move (0..1) at the crossing, or −1 if it
         * doesn't (misses the gate's span, is parallel, goes backward, or is outside its heights at the crossing).
         */
        public double cross(double px0, double py0, double pz0, double px1, double py1, double pz1) {
            return crossing(px0, py0, pz0, px1, py1, pz1, false);
        }

        /** Like {@link #cross}, for a move backward through the gate (wrong way). */
        public double crossBack(double px0, double py0, double pz0, double px1, double py1, double pz1) {
            return crossing(px0, py0, pz0, px1, py1, pz1, true);
        }

        private double crossing(double px0, double py0, double pz0, double px1, double py1, double pz1, boolean back) {
            double cx = (x0 + x1) * 0.5, cz = (z0 + z1) * 0.5;
            double d0 = (px0 - cx) * fx + (pz0 - cz) * fz, d1 = (px1 - cx) * fx + (pz1 - cz) * fz;
            if (back ? !(d0 >= 0 && d1 < 0) : !(d0 < 0 && d1 >= 0)) return -1;
            double t = d0 / (d0 - d1);
            double ix = px0 + (px1 - px0) * t, iz = pz0 + (pz1 - pz0) * t, iy = py0 + (py1 - py0) * t;
            double lx = x1 - x0, lz = z1 - z0, len2 = lx * lx + lz * lz;
            double u = ((ix - x0) * lx + (iz - z0) * lz) / len2;
            if (u < 0 || u > 1 || iy < yMin || iy > yMax) return -1;
            return t;
        }

        public double width() { return Math.hypot(x1 - x0, z1 - z0); }
    }

    /** A place to put a car: the ground point under it and its yaw (Minecraft degrees). */
    public record Pose(double x, double y, double z, double yaw) {
    }

    /** The pit lane: between {@code from} and {@code to} along the lap (may wrap past the line), its centre line. */
    public record PitLane(double from, double to, boolean left, double width, List<double[]> line) {
    }

    /** A marker (slalom cone) cell. */
    public record Marker(String name, int x, int z) {
    }

    /**
     * A corner of the centerline (TrackBuild: bending tighter than radius 130 one way): from, to, its apex and its
     * turn-in (the first point bending half its tightest) as distances along the lap, its direction (left +1, right
     * −1) and its tightest radius as the generator measures it (over ±2 blocks).
     */
    public record Corner(double from, double to, double apex, double turnIn, int sign, double radius) {
    }

    /** A braking board (3, 2 or 1) at distance {@code s}, before the corner turning in at {@code corner}; its 5 cells (x, z). */
    public record Board(int number, double s, double corner, int[][] cells) {
    }

    /** A lettered board beside a named line ({@code text}, '|' between lines) at distance {@code s}; its cells (x, z). */
    public record Label(String text, double s, int[][] cells) {
    }

    private static final Kind[] KINDS = Kind.values();

    public final TrackSpec spec;
    public final double length;               // lap length (circuit) or start → finish (sprint), blocks along the centerline
    public final List<Sample> samples;        // s from the start line (circuit) or the first point (sprint), every SAMPLE_STEP
    public final List<Gate> gates;            // in lap order: start first, finish (sprint) last
    public final List<Pose> resets;           // one per gate (each reset.each-th), just past it
    public final List<Pose> grid;             // slot 1 (pole) first
    public final PitLane pit;                 // null = none
    public final List<Marker> markers;
    public final List<int[]> startLights;     // gantry lamp cells (x, y, z), the 5 start lights left to right; empty = none
    /** The boundaries as polylines (x, z): on track (road + kerbs) and allowed (inside the barriers), right and left edges. */
    public final List<double[]> trackRight, trackLeft, allowedRight, allowedLeft;
    /** The corners in lap order, the braking boards, the chevron wall cells (x, z, 1 = red at the bottom). */
    public final List<Corner> corners;
    public final List<Board> boards;
    /** The lettered boards beside the named lines. */
    public final List<Label> labels;
    public final List<int[]> chevrons;
    /** Per sample: 1 = a kerb on the left, 2 = on the right (a white edge line elsewhere). */
    final int[] kerbs;
    final double startS;                      // the start line's distance along the samples (sprint), 0 on a circuit
    final double finishS;                     // the finish line's distance along the samples (sprint)

    // the cell map over the bounding box
    final int minX, minZ, sizeX, sizeZ;
    final byte[] kinds;                       // Kind ordinal per cell
    final float[] surfaceY;                   // quantised surface height per cell (NaN = none)
    final int[] nearest;                      // nearest sample per footprint cell, -1 elsewhere

    // the blocks
    final List<String> palette;
    int[] bx, by, bz, bid;                    // null once {@link #dropBlocks} let them go
    private int[] bounds;
    private final int count;
    private int[] lookup;                     // block index + 1 per hash place (open addressing), 0 = free
    private String hash;

    BuiltTrack(TrackSpec spec, double length, double startS, double finishS, List<Sample> samples, List<Gate> gates,
               List<Pose> resets, List<Pose> grid, PitLane pit, List<Marker> markers, List<int[]> startLights,
               List<double[]>[] edges, List<Corner> corners, List<Board> boards, List<Label> labels, List<int[]> chevrons, int[] kerbs, int minX, int minZ, int sizeX, int sizeZ, byte[] kinds, float[] surfaceY,
               int[] nearest, List<String> palette, int[] bx, int[] by, int[] bz, int[] bid) {
        this.spec = spec;
        this.length = length;
        this.startS = startS;
        this.finishS = finishS;
        this.samples = List.copyOf(samples);
        this.gates = List.copyOf(gates);
        this.resets = List.copyOf(resets);
        this.grid = List.copyOf(grid);
        this.pit = pit;
        this.markers = List.copyOf(markers);
        this.startLights = List.copyOf(startLights);
        this.trackRight = List.copyOf(edges[0]);
        this.trackLeft = List.copyOf(edges[1]);
        this.allowedRight = List.copyOf(edges[2]);
        this.allowedLeft = List.copyOf(edges[3]);
        this.corners = List.copyOf(corners);
        this.boards = List.copyOf(boards);
        this.labels = List.copyOf(labels);
        this.chevrons = List.copyOf(chevrons);
        this.kerbs = kerbs;
        this.minX = minX;
        this.minZ = minZ;
        this.sizeX = sizeX;
        this.sizeZ = sizeZ;
        this.kinds = kinds;
        this.surfaceY = surfaceY;
        this.nearest = nearest;
        this.palette = List.copyOf(palette);
        this.bx = bx;
        this.by = by;
        this.bz = bz;
        this.bid = bid;
        this.count = bid.length;
    }

    // ------------------------------------------------------------------ queries (timing)

    private int cell(double x, double z) {
        int cx = (int) Math.floor(x) - minX, cz = (int) Math.floor(z) - minZ;
        return cx < 0 || cz < 0 || cx >= sizeX || cz >= sizeZ ? -1 : cz * sizeX + cx;
    }

    /** What the column at (x, z) is. */
    public Kind kind(double x, double z) {
        int c = cell(x, z);
        return c < 0 ? Kind.NONE : KINDS[kinds[c]];
    }

    /** On the road or a kerb. */
    public boolean onTrack(double x, double z) { return kind(x, z).onTrack(); }

    /** Inside the barriers: road, kerb, run-off or pit lane. */
    public boolean allowed(double x, double z) { return kind(x, z).allowed(); }

    /** The surface height a car stands on at (x, z) (allowed cells), NaN elsewhere. */
    public double surfaceY(double x, double z) {
        int c = cell(x, z);
        return c < 0 ? Double.NaN : surfaceY[c];
    }

    /** The nearest centerline sample to (x, z) (searched over every sample when (x, z) is off the track's footprint). */
    public Sample nearestSample(double x, double z) {
        int c = cell(x, z);
        if (c >= 0 && nearest[c] >= 0) return samples.get(nearest[c]);
        Sample best = samples.get(0);
        double bd = Double.MAX_VALUE;
        for (Sample s : samples) {
            double d = (s.x - x) * (s.x - x) + (s.z - z) * (s.z - z);
            if (d < bd) {
                bd = d;
                best = s;
            }
        }
        return best;
    }

    /**
     * How far along the track (x, z) is: on a circuit 0..length from the start line, on a sprint from the start line
     * (negative behind it). The nearest sample's distance plus the offset along its heading.
     */
    public double distanceAlong(double x, double z) {
        Sample s = nearestSample(x, z);
        double d = s.s + (x - s.x) * s.hx + (z - s.z) * s.hz;
        if (spec.closed()) {
            d %= length;
            if (d < 0) d += length;
            return d;
        }
        return d - startS;
    }

    /** The gates of one kind, in lap order. */
    public List<Gate> gates(GateKind kind) {
        List<Gate> out = new ArrayList<>();
        for (Gate g : gates) if (g.kind == kind) out.add(g);
        return out;
    }

    // ------------------------------------------------------------------ blocks

    public int blockCount() { return count; }

    public interface BlockSink {
        void block(int x, int y, int z, String id);
    }

    /** Every block, in a fixed order (by column, bottom up; decoration last). */
    public void forEachBlock(BlockSink sink) {
        for (int i = 0; i < count; i++) sink.block(bx[i], by[i], bz[i], palette.get(bid[i]));
    }

    /** Blocks {@code from} (in) to {@code to} (out) of the same order, by palette number: what the world is built from, a few ms a tick. */
    public void blocks(int from, int to, IdSink sink) {
        for (int i = from; i < to; i++) sink.block(bx[i], by[i], bz[i], bid[i]);
    }

    public interface IdSink {
        void block(int x, int y, int z, int id);
    }

    public List<String> palette() { return palette; }

    /**
     * Lets the block list go (16 bytes a block: ~28 MB on a large circuit) once the world holds it. The cell map, gates,
     * hash and bounds stay; {@link #blockAt}, {@link #forEachBlock} and {@link #blocks} no longer work.
     */
    public synchronized void dropBlocks() {
        hash();
        bounds();
        bx = by = bz = bid = lookup = null;
    }

    private static long key(int x, int y, int z) {
        return ((long) x & 0x3FFFFFF) << 38 | ((long) z & 0x3FFFFFF) << 12 | ((long) y & 0xFFF);
    }

    private static int spread(long k) {
        k *= 0x9E3779B97F4A7C15L;
        return (int) (k ^ k >>> 32);
    }

    /** The block placed at a cell (the last one placed there), or null (air). */
    public synchronized String blockAt(int x, int y, int z) {
        if (lookup == null) {
            int size = Integer.highestOneBit(Math.max(16, bid.length)) * 4;
            int[] t = new int[size];
            for (int i = 0; i < bid.length; i++) {
                int h = spread(key(bx[i], by[i], bz[i])) & size - 1;
                while (t[h] != 0 && !(bx[t[h] - 1] == bx[i] && by[t[h] - 1] == by[i] && bz[t[h] - 1] == bz[i])) h = h + 1 & size - 1;
                t[h] = i + 1;
            }
            lookup = t;
        }
        for (int h = spread(key(x, y, z)) & lookup.length - 1; lookup[h] != 0; h = h + 1 & lookup.length - 1) {
            int i = lookup[h] - 1;
            if (bx[i] == x && by[i] == y && bz[i] == z) return palette.get(bid[i]);
        }
        return null;
    }

    /** The cell bounding box: {minX, minY, minZ, maxX, maxY, maxZ} over every block. */
    public synchronized int[] bounds() {
        if (bounds != null) return bounds.clone();
        int[] b = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
        for (int i = 0; i < bid.length; i++) {
            b[0] = Math.min(b[0], bx[i]); b[1] = Math.min(b[1], by[i]); b[2] = Math.min(b[2], bz[i]);
            b[3] = Math.max(b[3], bx[i]); b[4] = Math.max(b[4], by[i]); b[5] = Math.max(b[5], bz[i]);
        }
        bounds = b;
        return b.clone();
    }

    /**
     * SHA-256 (hex) over every block and every gate, pose and length: the plugin's rebuild stamp and the reference
     * laps' check that they belong to this exact track.
     */
    public synchronized String hash() {
        if (hash != null) return hash;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            StringBuilder sb = new StringBuilder();
            for (String p : palette) sb.append(p).append(';');
            md.update(sb.toString().getBytes(StandardCharsets.UTF_8));
            byte[] buf = new byte[16];
            for (int i = 0; i < bid.length; i++) {
                int[] v = {bx[i], by[i], bz[i], bid[i]};
                for (int k = 0; k < 4; k++) {
                    buf[k * 4] = (byte) (v[k] >>> 24); buf[k * 4 + 1] = (byte) (v[k] >>> 16);
                    buf[k * 4 + 2] = (byte) (v[k] >>> 8); buf[k * 4 + 3] = (byte) v[k];
                }
                md.update(buf);
            }
            sb.setLength(0);
            sb.append(Double.doubleToLongBits(length));
            for (Gate g : gates) sb.append(g).append(';');
            for (Pose p : resets) sb.append(p).append(';');
            for (Pose p : grid) sb.append(p).append(';');
            md.update(sb.toString().getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte x : md.digest()) hex.append(String.format(Locale.ROOT, "%02x", x));
            return hash = hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // ------------------------------------------------------------------ dump (tools/race_track_render.py)

    private static String f(double v) { return String.format(Locale.ROOT, "%.2f", v); }

    /** The track as JSON for the renderer: cell map rows (one character per cell, {@link Kind#code}), gates, poses, pit, samples. */
    public String toJson() {
        StringBuilder sb = new StringBuilder(sizeX * sizeZ + 100_000);
        sb.append("{\"id\":\"").append(spec.id).append("\",\"name\":\"").append(spec.name.replace("\"", "'"))
                .append("\",\"kind\":\"").append(spec.kind.name().toLowerCase(Locale.ROOT)).append("\",\"format\":\"").append(spec.format.name().toLowerCase(Locale.ROOT)).append("\",\"about\":\"").append(spec.about.replace("\"", "'"))
                .append("\",\"classes\":[\"").append(String.join("\",\"", spec.classes)).append("\"],\"laps\":").append(spec.laps).append(",\"time\":").append(spec.time)
                .append(",\"length\":").append(f(length))
                .append(",\"hash\":\"").append(hash()).append("\",\"blocks\":").append(count)
                .append(",\"minX\":").append(minX).append(",\"minZ\":").append(minZ)
                .append(",\"sizeX\":").append(sizeX).append(",\"sizeZ\":").append(sizeZ).append(",\"rows\":[");
        for (int z = 0; z < sizeZ; z++) {
            if (z > 0) sb.append(',');
            sb.append('"');
            for (int x = 0; x < sizeX; x++) sb.append(KINDS[kinds[z * sizeX + x]].code);
            sb.append('"');
        }
        // the top block of every allowed cell, as one character per cell from a palette ('.' = none)
        List<String> tops = new ArrayList<>();
        StringBuilder topRows = new StringBuilder();
        for (int z = 0; z < sizeZ; z++) {
            topRows.append(z > 0 ? ",\"" : "\"");
            for (int x = 0; x < sizeX; x++) {
                float h = surfaceY[z * sizeX + x];
                String id = Float.isNaN(h) ? null : blockAt(minX + x, (int) Math.ceil(h) - 1, minZ + z);
                if (id == null) {
                    topRows.append('.');
                    continue;
                }
                int i = tops.indexOf(id);
                if (i < 0) {
                    i = tops.size();
                    tops.add(id);
                }
                topRows.append((char) ('A' + Math.min(i, 57)));
            }
            topRows.append('"');
        }
        sb.append("],\"tops\":[");
        for (int i = 0; i < tops.size(); i++) sb.append(i > 0 ? "," : "").append('"').append(tops.get(i)).append('"');
        sb.append("],\"topRows\":[").append(topRows);
        sb.append("],\"heights\":[");
        for (int z = 0; z < sizeZ; z++) {
            if (z > 0) sb.append(',');
            sb.append('[');
            for (int x = 0; x < sizeX; x++) {
                if (x > 0) sb.append(',');
                float h = surfaceY[z * sizeX + x];
                sb.append(Float.isNaN(h) ? "null" : f(h));
            }
            sb.append(']');
        }
        sb.append("],\"gates\":[");
        for (int i = 0; i < gates.size(); i++) {
            Gate g = gates.get(i);
            if (i > 0) sb.append(',');
            sb.append("{\"kind\":\"").append(g.kind.name().toLowerCase(Locale.ROOT)).append("\",\"index\":").append(g.index)
                    .append(",\"order\":").append(g.order).append(",\"name\":").append(g.name == null ? "null" : "\"" + g.name + "\"")
                    .append(",\"s\":").append(f(g.s)).append(",\"x0\":").append(f(g.x0)).append(",\"z0\":").append(f(g.z0))
                    .append(",\"x1\":").append(f(g.x1)).append(",\"z1\":").append(f(g.z1)).append('}');
        }
        sb.append("],\"resets\":").append(poses(resets)).append(",\"grid\":").append(poses(grid));
        sb.append(",\"pit\":");
        if (pit == null) {
            sb.append("null");
        } else {
            sb.append("{\"from\":").append(f(pit.from)).append(",\"to\":").append(f(pit.to)).append(",\"line\":").append(points(pit.line)).append('}');
        }
        sb.append(",\"markers\":[");
        for (int i = 0; i < markers.size(); i++) sb.append(i > 0 ? "," : "").append('[').append(markers.get(i).x).append(',').append(markers.get(i).z).append(']');
        sb.append("],\"samples\":[");
        for (int i = 0; i < samples.size(); i++) {
            Sample s = samples.get(i);
            if (i > 0) sb.append(',');
            sb.append('[').append(f(s.x)).append(',').append(f(s.y)).append(',').append(f(s.z)).append(',').append(f(s.s))
                    .append(',').append(f(s.width)).append(',').append(String.format(Locale.ROOT, "%.4f", s.curvature)).append(',').append(kerbs[i]).append(']');
        }
        sb.append("],\"corners\":[");
        for (int i = 0; i < corners.size(); i++) {
            Corner c = corners.get(i);
            sb.append(i > 0 ? "," : "").append('[').append(f(c.from)).append(',').append(f(c.to)).append(',').append(f(c.apex)).append(',')
                    .append(f(c.turnIn)).append(',').append(c.sign).append(',').append(f(c.radius)).append(']');
        }
        sb.append("],\"boards\":[");
        for (int i = 0; i < boards.size(); i++) {
            Board b = boards.get(i);
            sb.append(i > 0 ? "," : "").append("{\"n\":").append(b.number).append(",\"s\":").append(f(b.s)).append(",\"cells\":[");
            for (int j = 0; j < b.cells.length; j++) sb.append(j > 0 ? "," : "").append('[').append(b.cells[j][0]).append(',').append(b.cells[j][1]).append(']');
            sb.append("]}");
        }
        sb.append("],\"labels\":[");
        for (int i = 0; i < labels.size(); i++) {
            Label b = labels.get(i);
            sb.append(i > 0 ? "," : "").append("{\"text\":\"").append(b.text).append("\",\"s\":").append(f(b.s)).append(",\"cells\":[");
            for (int j = 0; j < b.cells.length; j++) sb.append(j > 0 ? "," : "").append('[').append(b.cells[j][0]).append(',').append(b.cells[j][1]).append(']');
            sb.append("]}");
        }
        sb.append("],\"chevrons\":[");
        for (int i = 0; i < chevrons.size(); i++) {
            int[] c = chevrons.get(i);
            sb.append(i > 0 ? "," : "").append('[').append(c[0]).append(',').append(c[1]).append(',').append(c[2]).append(']');
        }
        sb.append("]}");
        return sb.toString();
    }

    private static String poses(List<Pose> ps) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < ps.size(); i++) {
            Pose p = ps.get(i);
            sb.append(i > 0 ? "," : "").append('[').append(f(p.x)).append(',').append(f(p.y)).append(',').append(f(p.z)).append(',').append(f(p.yaw)).append(']');
        }
        return sb.append(']').toString();
    }

    private static String points(List<double[]> ps) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < ps.size(); i++) sb.append(i > 0 ? "," : "").append('[').append(f(ps.get(i)[0])).append(',').append(f(ps.get(i)[1])).append(']');
        return sb.append(']').toString();
    }
}
