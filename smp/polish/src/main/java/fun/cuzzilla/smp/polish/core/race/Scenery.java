package fun.cuzzilla.smp.polish.core.race;

import fun.cuzzilla.smp.polish.core.race.BuiltTrack.Kind;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Everything beside a track that no car reaches (docs/RACING-PLAN.md § Track file, {@code scenery:}): hills and mesas,
 * water, trees, rocks, city blocks, grandstands, signs, lamps, rock arches, tunnels, towers, and paint on the road.
 * It only builds on ground cells (outside the barriers), above the road out of a car's reach, or repaints road cells
 * with other road blocks, so the track, its limits and its gates stay exactly what {@link TrackBuild} made them.
 * Deterministic: positions and shapes come from hashes of the cell and the item's {@code seed}. Pure Java.
 */
final class Scenery {
    /** Lowest free height over the road under anything that spans it, blocks. */
    static final int CLEAR = 6;

    /** One entry of the file's {@code scenery:} list, checked: numbers and words by key (every key has a value). */
    record Item(String type, int[] rect, double from, double to, int side, Map<String, Double> n, Map<String, String> s) {
        double num(String k) { return n.get(k); }

        int whole(String k) { return (int) Math.round(n.get(k)); }

        String word(String k) { return s.get(k); }
    }

    /** The cell map, as TrackBuild holds it ({@code base}: the road height a barrier stands on). */
    record Ground(int minX, int minZ, int sizeX, int sizeZ, byte[] kinds, float[] hgt, float[] base, int[] nearest, int y) {
    }

    /** The centerline samples and the allowed half widths. */
    record Road(double[] x, double[] y, double[] z, double[] hx, double[] hz, double[] s, double[] w, double[] kap, double[] left, double[] right,
                boolean closed, double length, double step) {
    }

    // ------------------------------------------------------------------ the file's keys

    /** A number key: default, lowest, highest. */
    private record Num(double def, double min, double max) {
    }

    private static final Map<String, Map<String, Num>> NUMS = new TreeMap<>();
    private static final Map<String, Map<String, String>> WORDS = new TreeMap<>();
    /** Types that need a place along the road ({@code from}, {@code to}). */
    private static final Set<String> STRETCH = Set.of("stand", "tunnel", "dashes", "strip", "shops", "wall", "flags");

    /** Paint on the road: other road blocks, so nothing changes for a car. */
    private static final Set<String> PAINT = Set.of("dashes", "strip", "zebra");

    private static void type(String name, Map<String, Num> nums, Map<String, String> words) {
        NUMS.put(name, nums);
        WORDS.put(name, words);
    }

    static {
        Num seed = new Num(1, 0, 1e6);
        type("terrain", Map.of("height", new Num(10, 0, 70), "start", new Num(4, 0, 80), "ramp", new Num(30, 1, 120), "scale", new Num(60, 8, 400),
                "floor", new Num(0, 0, 0.95), "steps", new Num(0, 0, 12), "seed", seed), Map.of("look", "grass"));
        type("water", Map.of("start", new Num(8, 1, 90), "shore", new Num(3, 0, 20), "wobble", new Num(0, 0, 60), "seed", seed), Map.of("block", "water", "bed", "sand", "beach", "sand"));
        type("trees", Map.of("every", new Num(9, 4, 60), "start", new Num(4, 1, 90), "end", new Num(1000, 4, 1000), "share", new Num(0.8, 0, 1), "min", new Num(8, 3, 30),
                "max", new Num(14, 3, 30), "seed", seed), Map.of("kind", "pine"));
        type("rocks", Map.of("every", new Num(40, 6, 200), "start", new Num(4, 1, 90), "share", new Num(0.7, 0, 1), "size", new Num(3, 1, 10), "seed", seed),
                Map.of("block", "andesite"));
        type("city", Map.of("lot", new Num(20, 9, 48), "street", new Num(5, 1, 16), "start", new Num(3, 1, 60), "min", new Num(12, 4, 120), "max", new Num(48, 4, 180),
                "lit", new Num(0.3, 0, 1), "x", new Num(0, -4000, 4000), "z", new Num(0, -4000, 4000), "spread", new Num(300, 20, 2000), "seed", seed), Map.of("look", "night"));
        type("stand", Map.of("rows", new Num(8, 3, 16), "roof", new Num(1, 0, 1), "seed", seed), Map.of());
        type("sign", Map.of("at", new Num(0, 0, 1e6), "height", new Num(8, CLEAR, 60), "out", new Num(3, 1, 80), "scale", new Num(1, 1, 3), "posts", new Num(0, 0, 1)),
                Map.of("text", "-", "look", "neon", "place", "over", "panel", "black_concrete"));
        type("lamps", Map.of("every", new Num(24, 6, 200), "height", new Num(8, CLEAR, 20)), Map.of("post", "polished_blackstone", "light", "sea_lantern"));
        type("edge", Map.of("every", new Num(6, 1, 100)), Map.of("light", "sea_lantern"));
        type("arch", Map.of("at", new Num(0, 0, 1e6), "depth", new Num(7, 2, 30), "rise", new Num(16, 8, 50), "foot", new Num(12, 4, 40), "thick", new Num(4, 2, 16)),
                Map.of("look", "mesa"));
        type("tunnel", Map.of("height", new Num(8, CLEAR + 1, 16), "cover", new Num(0, 0, 24), "lamps", new Num(10, 4, 60)),
                Map.of("block", "stone_bricks", "light", "sea_lantern", "top", "grass_block"));
        type("tower", Map.of("x", new Num(0, -4000, 4000), "z", new Num(0, -4000, 4000), "height", new Num(36, 8, 200), "radius", new Num(5, 2, 20)),
                Map.of("look", "lighthouse"));
        type("dashes", Map.of("on", new Num(4, 1, 40), "off", new Num(8, 1, 80), "lanes", new Num(2, 2, 5)), Map.of("block", "white_concrete"));
        type("strip", Map.of("in", new Num(0, 0, 20), "width", new Num(1, 1, 20)), Map.of("block", "white_concrete"));
        type("zebra", Map.of("at", new Num(0, 0, 1e6), "length", new Num(10, 2, 40), "bar", new Num(2, 1, 6), "gap", new Num(2, 1, 6), "in", new Num(0, 0, 20)), Map.of("block", "white_concrete"));
        type("overpass", Map.of("at", new Num(0, 0, 1e6), "depth", new Num(10, 4, 24), "height", new Num(9, CLEAR, 30), "reach", new Num(30, 4, 90)),
                Map.of("block", "light_gray_concrete", "rail", "white_concrete"));
        type("shops", Map.of("start", new Num(10, 2, 60), "width", new Num(21, 11, 40), "deep", new Num(10, 5, 24), "gap", new Num(3, 0, 40), "seed", seed),
                Map.of("text", "SHOP", "pave", "polished_andesite"));
        type("wall", Map.of("start", new Num(3, 2, 60), "height", new Num(5, 1, 16), "post", new Num(8, 2, 60)), Map.of("block", "light_gray_concrete", "posts", "gray_concrete"));
        type("flags", Map.of("every", new Num(16, 4, 200), "start", new Num(3, 2, 60), "height", new Num(12, CLEAR, 30), "seed", seed), Map.of());
    }

    private static final Map<String, Set<String>> CHOICES = Map.of(
            "terrain.look", Set.of("grass", "mesa", "rock"), "trees.kind", Set.of("pine", "round", "dead", "cypress"),
            "sign.look", Set.of("neon", "plain"), "sign.place", Set.of("over", "beside"), "arch.look", Set.of("mesa", "steel", "neon", "rock"),
            "tower.look", Set.of("lighthouse", "spire", "mast"), "city.look", Set.of("night", "day"));

    /** What scenery may be made of besides {@link TrackSpec#fullCube}: glowing cubes and water. */
    private static final Set<String> EXTRA = Set.of("water", "verdant_froglight", "ochre_froglight", "pearlescent_froglight", "shroomlight", "prismarine",
            "dark_prismarine", "red_sandstone", "sandstone");

    /** Reads one entry; {@code where} names it in messages. */
    static Item parse(String where, Object o) {
        TrackSpec.R r = new TrackSpec.R(where, o);
        String type = r.str("type", null);
        if (!NUMS.containsKey(type)) throw r.bad("type", "'" + type + "' is not one of " + NUMS.keySet());
        int[] rect = null;
        if (r.has("rect")) {
            List<?> q = r.list("rect");
            if (q.size() != 4 || !q.stream().allMatch(v -> v instanceof Integer)) throw r.bad("rect", "must be [x0, z0, x1, z1] whole numbers");
            rect = new int[]{(Integer) q.get(0), (Integer) q.get(1), (Integer) q.get(2), (Integer) q.get(3)};
            if (rect[2] < rect[0] || rect[3] < rect[1]) throw r.bad("rect", "x1 ≥ x0, z1 ≥ z0");
        }
        double from = r.num("from", Double.NaN, -1000, 1e6), to = r.num("to", Double.NaN, 0, 1e6);
        if (Double.isNaN(from) != Double.isNaN(to)) throw r.bad("from", "from and to go together");
        if (STRETCH.contains(type) && Double.isNaN(from)) throw r.bad("from", "a " + type + " needs from and to along the road");
        String side = r.str("side", "both");
        int sd = switch (side) {
            case "both" -> 0;
            case "left" -> 1;
            case "right" -> -1;
            default -> throw r.bad("side", "must be left, right or both");
        };
        Map<String, Double> n = new TreeMap<>();
        for (Map.Entry<String, Num> e : new TreeMap<>(NUMS.get(type)).entrySet()) {
            n.put(e.getKey(), r.num(e.getKey(), e.getValue().def, e.getValue().min, e.getValue().max));
        }
        Map<String, String> s = new TreeMap<>();
        for (Map.Entry<String, String> e : new TreeMap<>(WORDS.get(type)).entrySet()) {
            String k = e.getKey(), v = r.str(k, e.getValue());
            Set<String> ch = CHOICES.get(type + "." + k);
            if (ch != null) {
                if (!ch.contains(v)) throw r.bad(k, "'" + v + "' is not one of " + new TreeSet<>(ch));
            } else if (k.equals("text")) {
                for (char c : v.toCharArray()) if (TrackBuild.glyph(c) == null) throw r.bad(k, "'" + c + "' has no block letter (A-Z, 0-9, - / . and space)");
            } else if (!TrackSpec.fullCube(v) && !EXTRA.contains(v)) {
                throw r.bad(k, "'" + v + "' is not a block scenery can use");
            }
            s.put(k, v);
        }
        if (PAINT.contains(type) && !TrackSpec.roadBlock(s.get("block"))) throw r.bad("block", "paint must be one of the cars' road blocks");
        if (type.equals("stand") && sd == 0) throw r.bad("side", "a stand needs a side");
        if (type.equals("sign") && s.get("place").equals("beside") && sd == 0) throw r.bad("side", "a sign beside the road needs a side");
        r.done();
        return new Item(type, rect, from, to, sd, n, s);
    }

    // ------------------------------------------------------------------ building

    private static final Kind[] KINDS = Kind.values();
    private final TrackSpec spec;
    private final Ground g;
    private final Road rd;
    private final TrackBuild.Blocks out;
    private final int sizeX, sizeZ, cells;
    /** Per ground cell: how far the nearest barrier is (blocks) and which cell that is; 0 and itself on the track. */
    private final float[] dist;
    private final int[] src;
    /** Per ground cell: the height its surface has (the first free cell's y). */
    private final int[] top;
    /** Taken: boards, posts and scenery built before; nothing else goes there. */
    private final boolean[] busy;
    /** The track's own boards (braking, lettered) and gantry pillars, alone. */
    private final boolean[] boards;
    private final boolean[] water;

    Scenery(TrackSpec spec, Ground g, Road rd, TrackBuild.Blocks out) {
        this.spec = spec;
        this.g = g;
        this.rd = rd;
        this.out = out;
        sizeX = g.sizeX;
        sizeZ = g.sizeZ;
        cells = sizeX * sizeZ;
        boolean[] on = new boolean[cells];
        for (int c = 0; c < cells; c++) on[c] = built(c);
        dist = new float[cells];
        src = new int[cells];
        distances(on, dist, src);
        top = new int[cells];
        Arrays.fill(top, g.y);
        busy = new boolean[cells];
        water = new boolean[cells];
        for (int i = 0; i < out.n; i++) {
            int c = (out.z[i] - g.minZ) * sizeX + out.x[i] - g.minX;
            if (out.y[i] >= g.y && ground(c)) busy[c] = true;        // boards, labels, gantry pillars
        }
        boards = busy.clone();
    }

    private boolean ground(int c) { return g.kinds[c] == Kind.GROUND.ordinal(); }

    /** Part of the track itself: road, kerb, run-off, pit, barrier. */
    private boolean built(int c) { return g.kinds[c] != Kind.GROUND.ordinal() && g.kinds[c] != Kind.NONE.ordinal(); }

    /** Two-pass distances (3-4 chamfer) to the nearest marked cell, and that cell. */
    private void distances(boolean[] on, float[] d, int[] from) {
        float a = 1, b = 1.4142f;
        for (int c = 0; c < cells; c++) {
            d[c] = on[c] ? 0 : 1e9f;
            from[c] = on[c] ? c : -1;
        }
        for (int pass = 0; pass < 2; pass++) {
            for (int z = 0; z < sizeZ; z++) {
                for (int x = 0; x < sizeX; x++) {
                    int c = z * sizeX + x;
                    near(d, from, c, x - 1, z, a);
                    near(d, from, c, x - 1, z - 1, b);
                    near(d, from, c, x, z - 1, a);
                    near(d, from, c, x + 1, z - 1, b);
                }
            }
            for (int z = sizeZ - 1; z >= 0; z--) {
                for (int x = sizeX - 1; x >= 0; x--) {
                    int c = z * sizeX + x;
                    near(d, from, c, x + 1, z, a);
                    near(d, from, c, x + 1, z + 1, b);
                    near(d, from, c, x, z + 1, a);
                    near(d, from, c, x - 1, z + 1, b);
                }
            }
        }
    }

    private void near(float[] d, int[] from, int c, int x, int z, float w) {
        if (x < 0 || z < 0 || x >= sizeX || z >= sizeZ) return;
        int n = z * sizeX + x;
        if (d[n] + w < d[c]) {
            d[c] = d[n] + w;
            from[c] = from[n];
        }
    }

    /** The nearest sample of a cell's nearest barrier cell, or -1. */
    private int sample(int c) {
        if (src[c] < 0) return -1;
        int i = g.nearest[src[c]];
        if (i >= 0) return i;
        // a barrier cell past the reach of the samples: a neighbour on the track knows
        int x = src[c] % sizeX, z = src[c] / sizeX;
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                int nx = x + dx, nz = z + dz;
                if (nx >= 0 && nz >= 0 && nx < sizeX && nz < sizeZ && g.nearest[nz * sizeX + nx] >= 0) return g.nearest[nz * sizeX + nx];
            }
        }
        return -1;
    }

    private int sideOf(int c, int i) {
        double px = g.minX + c % sizeX + 0.5 - rd.x[i], pz = g.minZ + c / sizeX + 0.5 - rd.z[i];
        return px * rd.hz[i] - pz * rd.hx[i] > 0 ? 1 : -1;
    }

    private static boolean within(double s, double from, double to) { return from <= to ? s >= from && s <= to : s >= from || s <= to; }

    /** Is this cell in the item's part of the map (its rect, its stretch and side of the road)? */
    private boolean in(Item it, int c) {
        if (it.rect != null) {
            int x = g.minX + c % sizeX, z = g.minZ + c / sizeX;
            if (x < it.rect[0] || x > it.rect[2] || z < it.rect[1] || z > it.rect[3]) return false;
        }
        if (Double.isNaN(it.from) && it.side == 0) return true;
        int i = sample(c);
        if (i < 0) return false;
        if (!Double.isNaN(it.from) && !within(rd.s[i], it.from, it.to)) return false;
        return it.side == 0 || sideOf(c, i) == it.side;
    }

    void build() {
        // places that must stay level come first, so the hills leave them alone
        boolean[] level = new boolean[cells];
        for (Item it : spec.scenery) {
            switch (it.type) {
                case "stand" -> {
                    double deep = 6 + it.num("rows");
                    for (int c = 0; c < cells; c++) if (ground(c) && dist[c] <= deep && in(it, c)) level[c] = true;
                }
                case "city" -> {
                    for (int c = 0; c < cells; c++) if (ground(c) && in(it, c)) level[c] = true;
                }
                case "shops" -> {
                    double deep = it.num("start") + it.num("deep") + 3;
                    for (int c = 0; c < cells; c++) if (ground(c) && dist[c] <= deep && in(it, c)) level[c] = true;
                }
                case "tower" -> disc(it.num("x"), it.num("z"), it.num("radius") + 3, (c, r) -> level[c] = true);
                default -> { }
            }
        }
        for (Item it : spec.scenery) if (it.type.equals("water")) water(it, level);
        terrain(level);
        for (Item it : spec.scenery) {
            switch (it.type) {
                case "city" -> city(it);
                case "stand" -> stand(it);
                case "tower" -> tower(it);
                case "tunnel" -> tunnel(it);
                case "arch" -> arch(it);
                case "overpass" -> overpass(it);
                case "sign" -> sign(it);
                case "shops" -> shops(it);
                case "wall" -> wall(it);
                case "flags" -> flags(it);
                case "lamps" -> lamps(it);
                case "edge" -> edge(it);
                case "dashes", "strip", "zebra" -> paint(it);
                default -> { }
            }
        }
        for (Item it : spec.scenery) if (it.type.equals("rocks")) rocks(it);
        for (Item it : spec.scenery) if (it.type.equals("trees")) trees(it);
    }

    // ------------------------------------------------------------------ hashes and noise

    static int hash(int a, int b, int seed) {
        int h = a * 0x9E3779B1 ^ Integer.rotateLeft(b * 0x85EBCA77, 13) ^ seed * 0xC2B2AE3D;
        h ^= h >>> 15;
        h *= 0x27D4EB2F;
        h ^= h >>> 13;
        h *= 0x165667B1;
        return h ^ h >>> 16;
    }

    /** 0 (in) to 1 (out). */
    static double unit(int a, int b, int seed) { return (hash(a, b, seed) >>> 1) / 2147483648.0; }

    private static double smooth(double t) {
        t = Math.max(0, Math.min(1, t));
        return t * t * (3 - 2 * t);
    }

    private static double noise(double x, double z, double scale, int seed) {
        double u = x / scale, v = z / scale;
        int a = (int) Math.floor(u), b = (int) Math.floor(v);
        double fu = smooth(u - a), fv = smooth(v - b);
        double p = unit(a, b, seed), q = unit(a + 1, b, seed), r = unit(a, b + 1, seed), t = unit(a + 1, b + 1, seed);
        return (p + (q - p) * fu) * (1 - fv) + (r + (t - r) * fu) * fv;
    }

    /** Two octaves, 0 to 1. */
    private static double hills(double x, double z, double scale, int seed) {
        return 0.7 * noise(x, z, scale, seed) + 0.3 * noise(x, z, scale / 2.7, seed + 7);
    }

    // ------------------------------------------------------------------ helpers

    private void put(int x, int y, int z, String block) {
        int cx = x - g.minX, cz = z - g.minZ;
        if (cx < 0 || cz < 0 || cx >= sizeX || cz >= sizeZ) return;      // never outside the track's own box
        out.add(x, y, z, block);
    }

    private int cell(double x, double z) {
        int cx = (int) Math.floor(x) - g.minX, cz = (int) Math.floor(z) - g.minZ;
        return cx < 0 || cz < 0 || cx >= sizeX || cz >= sizeZ ? -1 : cz * sizeX + cx;
    }

    private interface Disc {
        void cell(int c, double r);
    }

    private void disc(double x, double z, double radius, Disc f) {
        for (int dz = (int) -Math.ceil(radius); dz <= Math.ceil(radius); dz++) {
            for (int dx = (int) -Math.ceil(radius); dx <= Math.ceil(radius); dx++) {
                double r = Math.sqrt(dx * dx + dz * dz);
                int c = cell(x + dx, z + dz);
                if (r <= radius && c >= 0) f.cell(c, r);
            }
        }
    }

    private int x(int c) { return g.minX + c % sizeX; }

    private int z(int c) { return g.minZ + c / sizeX; }

    private int at(double s) { return TrackBuild.sampleAt(s, rd.s, rd.closed, rd.length, rd.step, rd.s.length); }

    private int roadY(int i) { return (int) Math.ceil(Math.floor(rd.y[i] * 2 + 0.5) / 2); }

    private IllegalArgumentException bad(Item it, String why) { return new IllegalArgumentException(spec.file + ": scenery " + it.type + ": " + why); }

    /** A block of banded rock, by height: thin pale bands between broad red ones. */
    static String strata(int y, int wobble) {
        return switch (Math.floorMod(y + wobble, 13)) {
            case 0, 1, 2 -> "terracotta";
            case 3 -> "white_terracotta";
            case 4, 5 -> "orange_terracotta";
            case 6 -> "yellow_terracotta";
            case 7, 8, 9 -> "red_terracotta";
            case 10 -> "light_gray_terracotta";
            default -> "orange_terracotta";
        };
    }

    // ------------------------------------------------------------------ the land

    private void water(Item it, boolean[] level) {
        double start = it.num("start"), shore = it.num("shore");
        for (int c = 0; c < cells; c++) {
            if (!ground(c) || level[c] || busy[c] || dist[c] < start || !in(it, c)) continue;
            if (dist[c] < start + it.num("wobble") * hills(x(c), z(c), 45, it.whole("seed"))) continue;
            water[c] = true;
            busy[c] = true;
            put(x(c), g.y - 2, z(c), it.word("bed"));
            put(x(c), g.y - 1, z(c), it.word("block"));
        }
        if (shore <= 0) return;
        float[] d = new float[cells];
        distances(water, d, new int[cells]);
        for (int c = 0; c < cells; c++) {
            if (ground(c) && !water[c] && d[c] <= shore) put(x(c), g.y - 1, z(c), it.word("beach"));
        }
    }

    private void terrain(boolean[] level) {
        List<Item> items = new ArrayList<>();
        for (Item it : spec.scenery) if (it.type.equals("terrain")) items.add(it);
        if (items.isEmpty()) return;
        float[] dw = new float[cells];
        distances(water, dw, new int[cells]);
        float[] dl = new float[cells];
        distances(level, dl, new int[cells]);
        double[] h = new double[cells];
        int[] by = new int[cells];
        for (int c = 0; c < cells; c++) {
            if (!ground(c) || water[c]) continue;
            // an embankment: beside a raised road the land is as high as the road and falls away from it
            float b = src[c] < 0 ? Float.NaN : g.base[src[c]];
            double road = Float.isNaN(b) ? 0 : Math.max(0, Math.floor(b) - g.y);
            double bank = road * (1 - smooth(dist[c] / (4 + 5 * road))) * smooth(dw[c] / (3 + 2 * road));
            double over = tunnelRise(c);                          // the hill a covered tunnel runs through
            bank = Math.max(bank, (road + over) * (1 - smooth((dist[c] - 2) / (2.4 * (road + over) + 1))) * smooth(dw[c] / 14));
            double best = 0;
            for (int k = 0; k < items.size(); k++) {
                Item it = items.get(k);
                if (!in(it, c)) continue;
                double a = (dist[c] - it.num("start")) / it.num("ramp");
                if (a <= 0) continue;
                double n = hills(x(c), z(c), it.num("scale"), it.whole("seed"));
                double fl = it.num("floor");
                n = Math.max(0, (n - fl) / (1 - fl));
                double steps = it.num("steps"), v;
                if (steps > 0) {                                  // terraces: steep walls, flat tops
                    v = it.num("height") * smooth(n * 2.2) * smooth(a * 1.6);
                    v = steps * Math.floor(v / steps + 0.35 * noise(x(c), z(c), 9, 77));
                } else {
                    v = it.num("height") * n * smooth(a);
                }
                v *= smooth(dw[c] / 14) * smooth(dl[c] / 10);
                if (v > best) {
                    best = v;
                    by[c] = k;
                }
            }
            h[c] = busy[c] || level[c] ? Math.min(road, bank) : bank + best;
        }
        // soften the seams where two parts of the road meet (terraces keep their edges)
        for (int pass = 0; pass < 3; pass++) {
            double[] f = h.clone();
            for (int z = 1; z < sizeZ - 1; z++) {
                for (int x = 1; x < sizeX - 1; x++) {
                    int c = z * sizeX + x;
                    if (!ground(c) || water[c] || busy[c] || items.get(by[c]).num("steps") > 0) continue;
                    double sum = 0;
                    int cnt = 0;
                    for (int n : new int[]{c, c - 1, c + 1, c - sizeX, c + sizeX}) if (ground(n)) { sum += f[n]; cnt++; }
                    h[c] = sum / cnt;
                }
            }
        }
        for (int c = 0; c < cells; c++) if (ground(c) && !water[c]) top[c] = g.y + (int) Math.floor(h[c] + 0.5);
        for (int cz = 0; cz < sizeZ; cz++) {
            for (int cx = 0; cx < sizeX; cx++) {
                int c = cz * sizeX + cx;
                if (!ground(c) || top[c] <= g.y) continue;
                int low = top[c];
                for (int[] q : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                    int nx = cx + q[0], nz = cz + q[1];
                    boolean land = nx >= 0 && nz >= 0 && nx < sizeX && nz < sizeZ && ground(nz * sizeX + nx);
                    low = Math.min(low, land ? top[nz * sizeX + nx] : g.y);
                }
                String look = items.get(by[c]).word("look");
                boolean steep = top[c] - low > 2;
                for (int y = Math.max(g.y, low - 1); y < top[c]; y++) {
                    int under = top[c] - 1 - y;
                    String block = switch (look) {
                        case "mesa" -> under == 0 && !steep ? "red_sand" : strata(y - g.y, (int) (3 * noise(x(c), z(c), 40, 5)));
                        case "rock" -> under == 0 && !steep ? spec.groundBlock : unit(x(c), z(c) * 31 + y, 9) < 0.25 ? "andesite" : "stone";
                        default -> under == 0 ? spec.groundBlock : steep && under > 1 ? "stone" : "dirt";
                    };
                    // sand and gravel fall when something beside them changes: only as a skin on something solid
                    if (block.equals("red_sand") && y == Math.max(g.y, low - 1) && y > g.y) put(x(c), y - 1, z(c), "red_sandstone");
                    put(x(c), y, z(c), block);
                }
            }
        }
    }

    /** How much higher than the road the land beside a covered tunnel is, easing off past its mouths. */
    private double tunnelRise(int c) {
        double best = 0;
        for (Item it : spec.scenery) {
            if (!it.type.equals("tunnel") || it.num("cover") <= 0) continue;
            int i = sample(c);
            if (i < 0) continue;
            double len = it.to >= it.from ? it.to - it.from : it.to - it.from + rd.length, mid = it.from + len / 2;
            double off = Math.abs(rd.closed ? ((rd.s[i] - mid) % rd.length + rd.length * 1.5) % rd.length - rd.length / 2 : rd.s[i] - mid) - len / 2;
            best = Math.max(best, (it.num("height") + 1 + 0.2 * it.num("cover")) * (1 - smooth((off + 6) / 12)));
        }
        return best;
    }

    private void trees(Item it) {
        int every = it.whole("every"), seed = it.whole("seed");
        String kind = it.word("kind");
        int reach = kind.equals("cypress") ? 1 : kind.equals("dead") ? 1 : 3;
        for (int bz = 0; bz * every < sizeZ; bz++) {
            for (int bx = 0; bx * every < sizeX; bx++) {
                if (unit(bx, bz, seed) >= it.num("share") * (0.55 + 0.9 * noise(bx * every, bz * every, 70, seed + 3))) continue;
                int cx = bx * every + (int) (unit(bx, bz, seed + 1) * every), cz = bz * every + (int) (unit(bx, bz, seed + 2) * every);
                if (cx < reach || cz < reach || cx >= sizeX - reach || cz >= sizeZ - reach) continue;
                int c = cz * sizeX + cx;
                if (!ground(c) || busy[c] || dist[c] < it.num("start") + reach || dist[c] > it.num("end") || !in(it, c)) continue;
                boolean free = true;
                for (int dz = -reach; dz <= reach && free; dz++) {
                    for (int dx = -reach; dx <= reach && free; dx++) {
                        int n = c + dz * sizeX + dx;
                        free = ground(n) && (!busy[n] || water[n]) && Math.abs(top[n] - top[c]) <= 3;
                    }
                }
                if (!free) continue;
                int hgt = it.whole("min") + (int) (unit(bx, bz, seed + 4) * (it.num("max") - it.num("min") + 1));
                tree(kind, x(c), top[c], z(c), hgt, hash(bx, bz, seed + 5));
            }
        }
    }

    private void tree(String kind, int x, int y, int z, int h, int rnd) {
        String leaf = switch (kind) {
            case "pine", "cypress" -> "spruce_leaves[persistent=true]";
            default -> (rnd & 3) == 0 ? "birch_leaves[persistent=true]" : "oak_leaves[persistent=true]";
        };
        String log = switch (kind) {
            case "pine", "cypress" -> "spruce_log";
            case "dead" -> "stripped_oak_log";
            default -> (rnd & 3) == 0 ? "birch_log" : "oak_log";
        };
        if (kind.equals("dead")) {
            for (int i = 0; i < h; i++) put(x, y + i, z, log);
            int s = (rnd & 4) == 0 ? 1 : -1;
            boolean ax = (rnd & 8) == 0;
            put(x + (ax ? s : 0), y + h - 2, z + (ax ? 0 : s), log);
            put(x - (ax ? s : 0), y + h - 4, z - (ax ? 0 : s), log);
            return;
        }
        int bare = kind.equals("pine") ? 2 + (rnd >>> 4 & 1) : kind.equals("cypress") ? 1 : Math.max(3, h - 5);
        for (int i = 0; i < h - 1; i++) put(x, y + i, z, log);
        for (int i = bare; i <= h; i++) {
            double r = switch (kind) {
                case "pine" -> i == h ? 0 : Math.min(3.2, 0.6 + (h - i) * 0.33 + ((h - i) % 2 == 0 ? 0 : 0.7));
                case "cypress" -> i == h ? 0 : 1.1;
                default -> i == h ? 1.2 : i == bare ? 1.6 : 2.9 - 0.2 * Math.abs(i - (bare + h) / 2.0);
            };
            int q = (int) Math.floor(r);
            for (int dz = -q; dz <= q; dz++) {
                for (int dx = -q; dx <= q; dx++) {
                    double d2 = dx * dx + dz * dz;
                    if (d2 > r * r + 0.3 || dx == 0 && dz == 0 && i < h - 1) continue;
                    if (i > bare && d2 < (r - 1.4) * (r - 1.4)) continue;      // nothing inside the crown: nobody sees it
                    put(x + dx, y + i, z + dz, leaf);
                }
            }
        }
    }

    private void rocks(Item it) {
        int every = it.whole("every"), seed = it.whole("seed");
        String block = it.word("block");
        for (int bz = 0; bz * every < sizeZ; bz++) {
            for (int bx = 0; bx * every < sizeX; bx++) {
                if (unit(bx, bz, seed) >= it.num("share")) continue;
                int cx = bx * every + (int) (unit(bx, bz, seed + 1) * every), cz = bz * every + (int) (unit(bx, bz, seed + 2) * every);
                if (cx >= sizeX || cz >= sizeZ) continue;
                int c = cz * sizeX + cx;
                double r = it.num("size") * (0.6 + 0.8 * unit(bx, bz, seed + 3));
                if (!ground(c) || busy[c] || dist[c] < it.num("start") + r || !in(it, c)) continue;
                double sx = 0.8 + 0.5 * unit(bx, bz, seed + 4), sz = 0.8 + 0.5 * unit(bx, bz, seed + 5);
                int q = (int) Math.ceil(r * 1.3);
                for (int dz = -q; dz <= q; dz++) {
                    for (int dx = -q; dx <= q; dx++) {
                        double e = 1 - (dx * dx / (sx * sx) + dz * dz / (sz * sz)) / (r * r);
                        if (e <= 0) continue;
                        int n = cell(x(c) + dx, z(c) + dz);
                        if (n < 0 || !ground(n) || busy[n]) continue;
                        int up = (int) Math.round(Math.sqrt(e) * r * 0.9 + 0.4 * unit(dx, dz, bx * 31 + bz));
                        for (int y = top[n]; y < top[c] + up; y++) put(x(n), y, z(n), block);
                        busy[n] = true;
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ the city

    private void city(Item it) {
        int lot = it.whole("lot"), pitch = lot + it.whole("street");
        for (int bz = 0; bz * pitch < sizeZ; bz++) {
            for (int bx = 0; bx * pitch < sizeX; bx++) lot(it, bx * pitch, bz * pitch, Math.min(lot, sizeX - bx * pitch), Math.min(lot, sizeZ - bz * pitch));
        }
    }

    /** One building on this lot if all of it is free, else its four quarters try (down to 8 blocks). */
    private void lot(Item it, int cx, int cz, int w, int d) {
        if (w < 8 || d < 8) return;
        boolean free = true;
        for (int z = cz; z < cz + d && free; z++) {
            for (int x = cx; x < cx + w && free; x++) {
                int c = z * sizeX + x;
                free = ground(c) && !busy[c] && dist[c] >= it.num("start") && in(it, c);
            }
        }
        if (!free) {
            int w2 = (w - 1) / 2, d2 = (d - 1) / 2;
            lot(it, cx, cz, w2, d2);
            lot(it, cx + w - w2, cz, w2, d2);
            lot(it, cx, cz + d - d2, w2, d2);
            lot(it, cx + w - w2, cz + d - d2, w2, d2);
            return;
        }
        int seed = it.whole("seed"), x0 = g.minX + cx, z0 = g.minZ + cz, rnd = hash(x0, z0, seed);
        double far = Math.sqrt(Math.pow(x0 + w / 2.0 - it.num("x"), 2) + Math.pow(z0 + d / 2.0 - it.num("z"), 2)) / it.num("spread");
        double tall = (1 - 0.75 * smooth(far)) * (0.35 + 0.65 * unit(x0, z0, seed + 1));
        int h = (int) (it.num("min") + (it.num("max") - it.num("min")) * tall * Math.min(1, Math.min(w, d) / 14.0));
        building(x0, z0, w, d, h, rnd, it.num("lit"), it.word("look").equals("day"));
        for (int z = cz; z < cz + d; z++) for (int x = cx; x < cx + w; x++) busy[z * sizeX + x] = true;
    }

    private static final String[] WALLS = {"gray_concrete", "polished_deepslate", "black_concrete", "polished_blackstone", "cyan_terracotta", "deepslate_tiles"};
    private static final String[] DAY_WALLS = {"white_concrete", "light_gray_concrete", "bricks", "polished_diorite", "smooth_sandstone", "white_terracotta"};
    private static final String[] GLOW = {"ochre_froglight", "ochre_froglight", "sea_lantern", "pearlescent_froglight", "verdant_froglight"};

    /** A tower with lit windows: walls only (nobody gets inside), a roof, a crown on some. */
    private void building(int x0, int z0, int w, int d, int h, int rnd, double lit, boolean day) {
        String[] walls = day ? DAY_WALLS : WALLS;
        String wall = walls[(rnd >>> 3 & 0xFF) % walls.length], glow = day ? "light_blue_concrete" : GLOW[(rnd >>> 11 & 0xFF) % GLOW.length];
        int style = (rnd >>> 19 & 0xFF) % 3, y0 = g.y;
        // some towers step back near the top
        int step = h > 24 && (rnd >>> 27 & 1) == 0 && Math.min(w, d) >= 14 ? h - h / 3 : h;
        for (int y = 0; y < h; y++) {
            int in = y >= step ? 3 : 0, x1 = x0 + in, z1 = z0 + in, wx = w - 2 * in, wz = d - 2 * in;
            for (int k = 0; k < 2 * (wx + wz) - 4; k++) {
                int x, z, u;
                if (k < wx) { x = k; z = 0; u = k; }
                else if (k < wx + wz - 1) { x = wx - 1; z = k - wx + 1; u = z; }
                else if (k < 2 * wx + wz - 2) { x = 2 * wx + wz - 3 - k; z = wz - 1; u = x; }
                else { x = 0; z = 2 * (wx + wz) - 4 - k; u = z; }
                boolean corner = (x == 0 || x == wx - 1) && (z == 0 || z == wz - 1);
                boolean window = !corner && y > 1 && y < h - 1 && switch (style) {
                    case 0 -> u % 3 != 0 && y % 4 >= 2;                 // rows of double windows
                    case 1 -> u % 2 == 1 && y % 5 != 0;                 // tall strips
                    default -> y % 4 == 2;                              // bands
                };
                String b = wall;
                if (window) {
                    int room = switch (style) {
                        case 0 -> hash(u / 3 + 100 * (k < wx ? 0 : k < wx + wz ? 1 : k < 2 * wx + wz ? 2 : 3), y / 4, rnd);
                        case 1 -> hash(k, y / 5, rnd);
                        default -> hash(k / 4, y / 4, rnd);
                    };
                    b = (room >>> 1) / 2147483648.0 < lit ? glow : day ? "cyan_terracotta" : "blue_terracotta";
                }
                put(x1 + x, y0 + y, z1 + z, b);
            }
        }
        if (step < h) for (int x = 0; x < w; x++) for (int z = 0; z < d; z++) if (x < 3 || z < 3 || x >= w - 3 || z >= d - 3) put(x0 + x, y0 + step - 1, z0 + z, wall);
        int in = step < h ? 3 : 0;
        boolean crown = (rnd & 7) == 0;
        for (int x = in; x < w - in; x++) {
            for (int z = in; z < d - in; z++) {
                boolean rim = x == in || z == in || x == w - in - 1 || z == d - in - 1;
                put(x0 + x, y0 + h - 1, z0 + z, rim && crown ? glow : wall);
            }
        }
        if (h > 40) {                                             // a mast with a red light
            for (int y = h; y < h + 7; y++) put(x0 + w / 2, y0 + y, z0 + d / 2, "polished_blackstone");
            put(x0 + w / 2, y0 + h + 7, z0 + d / 2, "shroomlight");
        }
    }

    // ------------------------------------------------------------------ along the road

    private static final String[] CROWD = {"white_wool", "red_wool", "black_wool", "gray_concrete", "light_blue_concrete", "yellow_concrete", "lime_concrete", "white_concrete"};

    private void stand(Item it) {
        int rows = it.whole("rows"), seed = it.whole("seed");
        for (int c = 0; c < cells; c++) {
            if (!ground(c) || busy[c] || dist[c] < 3 || dist[c] >= 3 + rows + 2 || !in(it, c)) continue;
            int row = (int) (dist[c] - 3), y0 = top[c], x = x(c), z = z(c), i = sample(c);
            boolean aisle = ((int) Math.floor(rd.s[i])) % 14 == 0;
            busy[c] = true;
            if (row >= rows) {                                        // the back wall
                int h = 2 + rows + (it.num("roof") > 0 ? 5 : 1);
                for (int y = 0; y < h; y++) put(x, y0 + y, z, "gray_concrete");
                continue;
            }
            int h = 2 + row;
            for (int y = 0; y < h; y++) put(x, y0 + y, z, y == h - 1 && aisle ? "smooth_stone" : "light_gray_concrete");
            if (!aisle && unit(x, z, seed) < 0.62) put(x, y0 + h, z, CROWD[(hash(x, z, seed + 1) >>> 1) % CROWD.length]);
            if (it.num("roof") > 0 && row >= rows / 3) put(x, y0 + 2 + rows + 5, z, "polished_blackstone");
            if (it.num("roof") > 0 && row == rows / 3 && ((int) Math.floor(rd.s[i])) % 8 == 0) put(x, y0 + 2 + rows + 4, z, "sea_lantern");
        }
    }

    /** A board of the track stands on this side within the next 20 blocks: a post here would hide it from the driver. */
    private boolean boardAhead(double s, int side) {
        for (double d = 1; d <= 20; d++) {
            int i = at(s + d);
            for (double o = (side > 0 ? rd.left[i] : rd.right[i]) + 1.5; o <= (side > 0 ? rd.left[i] : rd.right[i]) + 10; o += 0.5) {
                int q = cell(rd.x[i] + rd.hz[i] * side * o, rd.z[i] - rd.hx[i] * side * o);
                if (q >= 0 && boards[q]) return true;
            }
        }
        return false;
    }

    private void lamps(Item it) {
        double every = it.num("every"), from = Double.isNaN(it.from) ? rd.s[0] : it.from, to = Double.isNaN(it.from) ? rd.s[rd.s.length - 1] : it.to;
        if (to < from) to += rd.length;
        int n = 0;
        for (double s = from; s <= to; s += every, n++) {
            int i = at(s);
            for (int side : new int[]{1, -1}) {
                if (it.side != 0 && it.side != side) continue;
                if (it.side == 0 && every < 40 && n % 2 == (side > 0 ? 0 : 1)) continue;      // both sides: alternately
                double nx = rd.hz[i] * side, nz = -rd.hx[i] * side, edge = side > 0 ? rd.left[i] : rd.right[i];
                int c = -1;
                for (double o = edge + 1.5; o < edge + 5 && c < 0; o += 0.5) {
                    int q = cell(rd.x[i] + nx * o, rd.z[i] + nz * o);
                    if (q >= 0 && ground(q) && !busy[q] && dist[q] >= 1) c = q;
                    else if (q >= 0 && ground(q) && busy[q]) break;
                }
                if (c < 0 || boardAhead(s, side)) continue;
                busy[c] = true;
                int y0 = roadY(i), h = it.whole("height");
                for (int y = top[c]; y < y0 + h; y++) put(x(c), y, z(c), it.word("post"));
                double px = x(c) + 0.5, pz = z(c) + 0.5;
                for (int k = 0; k <= 3; k++) put((int) Math.floor(px - nx * k), y0 + h, (int) Math.floor(pz - nz * k), it.word("post"));
                for (int k = 2; k <= 3; k++) put((int) Math.floor(px - nx * k), y0 + h - 1, (int) Math.floor(pz - nz * k), it.word("light"));
            }
        }
    }

    /** Lights set into the barrier's top row, every N blocks (the road's edge at night). */
    private void edge(Item it) {
        int every = it.whole("every");
        for (int c = 0; c < cells; c++) {
            if (g.kinds[c] != Kind.BARRIER.ordinal() || !in(it, c)) continue;
            int i = sample(c);
            if (i < 0 || Math.floorMod((int) Math.floor(rd.s[i]), every) != 0) continue;
            put(x(c), (int) Math.ceil(g.base[c]) + spec.barrierHeight - 1, z(c), it.word("light"));
        }
    }

    /** Painted lane dashes between {@code lanes} lanes: road blocks on the road. */
    /** Dashed lines between lanes, a strip along the road's edge ({@code in} blocks from it), or bars across a stretch. */
    private void paint(Item it) {
        double from = it.type.equals("zebra") ? it.num("at") : it.from, to = it.type.equals("zebra") ? from + it.num("length") : it.to;
        String block = it.word("block"), slab = block.equals("white_concrete") ? "smooth_quartz_slab" : TrackSpec.slabOf(block);
        for (int c = 0; c < cells; c++) {
            if (g.kinds[c] != Kind.ROAD.ordinal() || g.nearest[c] < 0) continue;
            int i = g.nearest[c];
            if (!within(rd.s[i], from, to)) continue;
            double px = x(c) + 0.5 - rd.x[i], pz = z(c) + 0.5 - rd.z[i], lat = px * rd.hz[i] - pz * rd.hx[i], s = rd.s[i] + px * rd.hx[i] + pz * rd.hz[i];
            if (!painted(it, lat, s, rd.w[i])) continue;
            float h = g.hgt[c];
            boolean half = h != Math.floor(h);
            if (half && slab == null) throw bad(it, "'" + block + "' has no slab for a slope (x=" + x(c) + " z=" + z(c) + ")");
            put(x(c), (int) Math.ceil(h) - 1, z(c), half ? slab : block);
        }
    }

    /** {@code lat}: blocks to the left of the road's middle; {@code s}: along it; {@code w}: the road's width there. */
    private static boolean painted(Item it, double lat, double s, double w) {
        double edge = w / 2 - Math.abs(lat) - it.n.getOrDefault("in", 0.0);           // blocks in from the road's edge
        switch (it.type) {
            case "strip" -> { return (it.side == 0 || it.side == (lat > 0 ? 1 : -1)) && edge >= 0 && edge < it.num("width"); }
            case "zebra" -> {
                double bar = it.num("bar"), period = bar + it.num("gap");
                return edge >= 0 && ((lat + bar / 2) % period + period) % period < bar;
            }
            default -> {
                double period = it.num("on") + it.num("off");
                if (((s - it.from) % period + period) % period >= it.num("on")) return false;
                int lanes = it.whole("lanes");
                for (int k = 1; k < lanes; k++) {
                    double line = w * ((double) k / lanes - 0.5);
                    if (lat >= line - 0.5 && lat < line + 0.5) return true;
                }
                return false;
            }
        }
    }

    /**
     * A road on pillars straight across this one, {@code reach} blocks past the barriers on both sides, then down a bank of earth
     * (one block in two) to the ground or the edge of the map; the pillars stand outside the barriers.
     */
    private void overpass(Item it) {
        int i = at(it.num("at")), deck = roadY(i) + it.whole("height");
        double depth = it.num("depth"), l = rd.left[i] + it.num("reach"), r = rd.right[i] + it.num("reach");
        int q = (int) Math.ceil(Math.max(l, r) + 2 * it.num("height") + depth);
        for (int dz = -q; dz <= q; dz++) {
            for (int dx = -q; dx <= q; dx++) {
                double px = Math.floor(rd.x[i]) + dx + 0.5, pz = Math.floor(rd.z[i]) + dz + 0.5, rx = px - rd.x[i], rz = pz - rd.z[i];
                double along = rx * rd.hx[i] + rz * rd.hz[i], lat = rx * rd.hz[i] - rz * rd.hx[i], end = Math.max(lat - l, -r - lat), beside = Math.abs(along) - depth / 2;
                int c = cell(px, pz), bx = (int) Math.floor(px), bz = (int) Math.floor(pz);
                if (c < 0) continue;
                boolean rail = beside > -1;
                if (end > 0) {
                    int road = deck + 1 - (int) Math.ceil(end / 2), h = road - Math.max(0, (int) Math.ceil(beside));
                    if (!ground(c) || water[c] || busy[c] || h < top[c]) continue;
                    busy[c] = true;
                    for (int y = top[c]; y < h; y++) put(bx, y, bz, "dirt");
                    put(bx, h, bz, beside > 0 ? spec.groundBlock : rail ? it.word("rail") : spec.surface);
                    if (beside <= 0 && rail) put(bx, h + 1, bz, it.word("rail"));
                    top[c] = h + 1;
                    continue;
                }
                if (beside > 0) continue;
                put(bx, deck, bz, it.word("block"));
                put(bx, deck + 1, bz, rail ? it.word("rail") : spec.surface);
                if (rail) put(bx, deck + 2, bz, it.word("rail"));
                if (!ground(c)) continue;
                busy[c] = true;
                double past = Math.abs(lat) - (lat > 0 ? rd.left[i] : rd.right[i]);
                if (past % 16 >= 1.5 && past % 16 < 4.5 && beside < -1) for (int y = top[c]; y < deck; y++) put(bx, y, bz, it.word("block"));
            }
        }
    }

    /** How far along its stretch a cell beside the road is, blocks from {@code from}. */
    private double into(Item it, int c, int i) {
        double s = rd.s[i] + (x(c) + 0.5 - rd.x[i]) * rd.hx[i] + (z(c) + 0.5 - rd.z[i]) * rd.hz[i] - it.from;
        return rd.closed && s < 0 ? s + rd.length : s;
    }

    private static final String[] SHOP_WALLS = {"white_concrete", "bricks", "smooth_sandstone", "light_gray_concrete", "white_terracotta", "polished_diorite"};
    private static final String[] AWNING = {"red", "blue", "yellow", "green", "orange", "cyan"};

    /**
     * Low shops in a row, their fronts to the road, on a paved strip: a window front under a striped awning and the name on the roof, one
     * word of {@code text} each, by turns. A FUEL one has a roof on posts in front, over its pumps. They follow the road round a bend.
     */
    private void shops(Item it) {
        String[] names = it.word("text").trim().split(" +");
        int start = it.whole("start"), wide = it.whole("width"), deep = it.whole("deep"), pitch = wide + it.whole("gap"), h = 6;
        double len = it.to >= it.from ? it.to - it.from : it.to - it.from + rd.length;
        for (String n : names) if (4 * n.length() + 1 > wide) throw bad(it, "'" + n + "' is too long for a shop " + wide + " wide");
        for (int c = 0; c < cells; c++) {
            if (!ground(c) || busy[c] || dist[c] < 2 || dist[c] >= start + deep || !in(it, c)) continue;
            int i = sample(c), u = (int) Math.floor(into(it, c, i)), n = u < 0 ? 0 : u / pitch, a = u - n * pitch, k = (int) Math.floor(dist[c]) - start, y0 = top[c], x = x(c), z = z(c);
            if (u < 0 || (n + 1) * pitch > len + it.whole("gap")) continue;
            busy[c] = true;
            put(x, y0 - 1, z, it.word("pave"));
            if (a >= wide) continue;
            String name = names[n % names.length], colour = AWNING[Math.floorMod(hash(n, 3, it.whole("seed")), AWNING.length)], wall = SHOP_WALLS[Math.floorMod(hash(n, 5, it.whole("seed")), SHOP_WALLS.length)];
            if (k < 0) {
                if (name.equals("FUEL") && k >= -7 && k < -1) {
                    boolean rim = a == 0 || a == wide - 1 || k == -7 || k == -2, post = (a == 2 || a == wide - 3) && (k == -6 || k == -3);
                    put(x, y0 + h - 1, z, rim ? colour + "_concrete" : "white_concrete");
                    if (post) for (int y = 0; y < h - 1; y++) put(x, y0 + y, z, "white_concrete");
                    if (k == -4 && (a == wide / 2 - 2 || a == wide / 2 + 2)) for (int y = 0; y < 2; y++) put(x, y0 + y, z, y == 0 ? "gray_concrete" : colour + "_concrete");
                } else if (k == -1) put(x, y0 + 4, z, (a % 2 == 0 ? colour : "white") + "_wool");
                continue;
            }
            boolean front = k == 0, side = a == 0 || a == wide - 1 || k == deep - 1;
            if (front || side) for (int y = 0; y < h; y++) {
                boolean window = front && y >= 1 && y <= 3 && a >= 1 && a < wide - 1 && a % 4 != 0, door = front && y < 3 && (a == wide / 2 || a == wide / 2 + 1);
                put(x, y0 + y, z, door ? "spruce_planks" : window ? "light_blue_concrete" : wall);
            }
            put(x, y0 + h, z, front || side ? wall : "gray_concrete");
            if (!front) continue;
            int left = sideOf(c, i) > 0 ? a : wide - 1 - a, col = left - (wide - 4 * name.length() + 1) / 2, plate = 4 * name.length() + 1;     // read from the road
            if (col < -1 || col >= plate - 1) continue;
            for (int r = 0; r < 7; r++) {                         // r = 0: the top row
                boolean lit = r >= 1 && r <= 5 && col >= 0 && col % 4 < 3 && TrackBuild.glyph(name.charAt(col / 4))[r - 1].charAt(col % 4) == '#';
                put(x, y0 + h + 7 - r, z, (lit ? "white" : colour) + "_concrete");
            }
        }
    }

    /** A plain wall along the road, {@code start} blocks behind the barrier, a post every {@code post} blocks a block higher. */
    private void wall(Item it) {
        for (int c = 0; c < cells; c++) {
            if (!ground(c) || busy[c] || Math.floor(dist[c]) != it.whole("start") || !in(it, c)) continue;
            busy[c] = true;
            boolean post = Math.floorMod((int) Math.floor(into(it, c, sample(c))), it.whole("post")) == 0;
            for (int y = 0; y < it.whole("height") + (post ? 1 : 0); y++) put(x(c), top[c] + y, z(c), it.word(post ? "posts" : "block"));
        }
    }

    /** Flags on poles beside the road, each in another colour. */
    private void flags(Item it) {
        double to = it.to >= it.from ? it.to : it.to + rd.length;
        int n = 0;
        for (double s = it.from; s <= to; s += it.num("every"), n++) {
            int i = at(s);
            for (int side : new int[]{1, -1}) {
                if (it.side != 0 && it.side != side) continue;
                double o = (side > 0 ? rd.left[i] : rd.right[i]) + 1 + it.num("start"), px = rd.x[i] + rd.hz[i] * side * o, pz = rd.z[i] - rd.hx[i] * side * o;
                int c = cell(px, pz), h = it.whole("height");
                if (c < 0 || !ground(c) || busy[c] || water[c]) continue;
                busy[c] = true;
                for (int y = 0; y < h; y++) put(x(c), top[c] + y, z(c), "smooth_quartz");
                String cloth = AWNING[Math.floorMod(n + it.whole("seed"), AWNING.length)] + "_wool";
                // it flies away from the road, so nothing hangs over it
                for (int a = 1; a <= 4; a++) for (int b = 1; b <= 3; b++)
                    put((int) Math.floor(px + rd.hz[i] * side * a), top[c] + h - b, (int) Math.floor(pz - rd.hx[i] * side * a), cloth);
            }
        }
    }

    private void tunnel(Item it) {
        int h = it.whole("height"), cover = it.whole("cover"), lamps = it.whole("lamps");
        double len = it.to >= it.from ? it.to - it.from : it.to - it.from + rd.length;
        for (int c = 0; c < cells; c++) {
            Kind k = KINDS[g.kinds[c]];
            boolean wall = k == Kind.BARRIER, beside = ground(c) && dist[c] <= 2.5 && !busy[c] && cover > 0;
            if (!k.allowed() && !wall && !beside) continue;
            int i = k.allowed() ? g.nearest[c] : sample(c);
            if (i < 0 || !within(rd.s[i], it.from, it.to)) continue;
            int road = (int) Math.ceil(k.allowed() ? g.hgt[c] : wall ? g.base[c] : g.base[src[c]]), roof = road + h;
            if (wall) for (int y = road + spec.barrierHeight; y < roof; y++) put(x(c), y, z(c), it.word("block"));
            if (beside) {
                for (int y = top[c]; y < roof; y++) put(x(c), y, z(c), it.word("block"));
                top[c] = roof + 1;
                busy[c] = true;
            }
            put(x(c), roof, z(c), it.word("block"));
            double px = x(c) + 0.5 - rd.x[i], pz = z(c) + 0.5 - rd.z[i], lat = px * rd.hz[i] - pz * rd.hx[i];
            double into = it.to >= it.from || rd.s[i] >= it.from ? rd.s[i] - it.from : rd.s[i] - it.from + rd.length;
            if (k.allowed() && Math.abs(Math.abs(lat) - rd.w[i] / 4) < 0.8 && (int) Math.floor(into) % lamps < 3) put(x(c), roof - 1, z(c), it.word("light"));
            if (cover > 0) {
                // the hill over it: rounded across and toward both mouths
                double half = (rd.left[i] + rd.right[i]) / 2 + 3, across = Math.min(1, Math.abs(lat) / half);
                int up = (int) Math.round(cover * smooth(Math.min(into, len - into) / Math.min(24, len / 3)) * (1 - 0.7 * across * across) + 1.5 * noise(x(c), z(c), 8, 3));
                for (int y = roof + 1; y <= roof + up; y++) put(x(c), y, z(c), y == roof + up ? it.word("top") : "stone");
            }
        }
    }

    /** A span over the road: a rock arch, a steel or a neon portal. */
    private void arch(Item it) {
        int i = at(it.num("at"));
        double depth = it.num("depth"), rise = it.num("rise"), foot = it.num("foot"), thick = it.num("thick");
        double wl = rd.left[i] + foot, wr = rd.right[i] + foot;
        int road = roadY(i);
        String look = it.word("look");
        boolean rock = look.equals("mesa") || look.equals("rock");
        int q = (int) Math.ceil(Math.max(wl, wr) + depth + 4);
        for (int dz = -q; dz <= q; dz++) {
            for (int dx = -q; dx <= q; dx++) {
                double px = Math.floor(rd.x[i]) + dx + 0.5, pz = Math.floor(rd.z[i]) + dz + 0.5, rx = px - rd.x[i], rz = pz - rd.z[i];
                double along = rx * rd.hx[i] + rz * rd.hz[i], lat = rx * rd.hz[i] - rz * rd.hx[i];
                double u = Math.abs(lat) / (lat > 0 ? wl : wr), rough = rock ? 1.6 * noise(px, pz, 5, 11) : 0;
                if (Math.abs(along) > depth / 2 + rough + (rock ? 3 * u * u : 0) || u > 1.0001) continue;
                int c = cell(px, pz);
                if (c < 0) continue;
                double under = rock ? rise * (1 - u * u) : u * (lat > 0 ? wl : wr) > (lat > 0 ? wl : wr) - 2.01 ? 0 : rise;
                int lo = road + (int) Math.round(under), hi = road + (int) Math.round((rock ? rise * (1 - 0.8 * u * u) : rise) + thick + rough);
                if (built(c)) {
                    if (lo < road + CLEAR) throw bad(it, "the arch at " + TrackSpec.fmt(it.num("at")) + " is only " + (lo - road) + " blocks over the road at its edge (keep " + CLEAR + "): raise it or widen its foot");
                } else if (ground(c)) {
                    lo = lo <= road + 1 ? Math.min(top[c], road) : lo;
                    busy[c] = true;
                }
                for (int y = lo; y < hi; y++) {
                    boolean skin = !rock && (y == lo || y == hi - 1);
                    put((int) Math.floor(px), y, (int) Math.floor(pz), switch (look) {
                        case "mesa" -> strata(y - g.y, (int) (3 * noise(px, pz, 40, 5)));
                        case "rock" -> unit((int) px, y * 31 + (int) pz, 9) < 0.25 ? "andesite" : "stone";
                        case "neon" -> skin && Math.abs(Math.abs(along) - Math.floor(depth / 2)) < 0.6 ? "verdant_froglight" : "black_concrete";
                        default -> skin ? "white_concrete" : "gray_concrete";
                    });
                }
            }
        }
    }

    private void tower(Item it) {
        double r = it.num("radius");
        int h = it.whole("height");
        int cc = cell(it.num("x"), it.num("z"));
        if (cc < 0 || !ground(cc) || dist[cc] < r + 2) throw bad(it, "no free ground for it at x=" + TrackSpec.fmt(it.num("x")) + " z=" + TrackSpec.fmt(it.num("z")));
        int y0 = top[cc];
        String look = it.word("look");
        if (look.equals("mast")) {
            for (int y = 0; y < h; y++) for (int k = 0; k < 4; k++) {
                double a = r * (1 - (double) y / h);
                put((int) Math.floor(it.num("x") + ((k & 1) == 0 ? -a : a)), y0 + y, (int) Math.floor(it.num("z") + ((k & 2) == 0 ? -a : a)), y / 6 % 2 == 0 ? "red_concrete" : "white_concrete");
            }
            put((int) Math.floor(it.num("x")), y0 + h, (int) Math.floor(it.num("z")), "shroomlight");
        } else {
            boolean house = look.equals("lighthouse");
            for (int y = 0; y < h; y++) {
                int fy = y;
                double q = house ? r * (1 - 0.4 * y / h) : r * (1 - 0.85 * Math.pow((double) y / h, 1.4));
                disc(it.num("x"), it.num("z"), q, (c, d) -> {
                    if (d < q - 1.5 && fy < h - 1) return;                  // hollow
                    String b = house ? (fy / 6 % 2 == 0 ? "white_concrete" : "green_concrete")
                            : Math.floorMod(fy, 8) == 7 ? "verdant_froglight" : "black_concrete";
                    put(x(c), y0 + fy, z(c), b);
                });
            }
            if (house) {
                // the gallery, the lamp room and its cap
                double q = r * 0.6;
                disc(it.num("x"), it.num("z"), q + 2, (c, d) -> put(x(c), y0 + h, z(c), "polished_blackstone"));
                for (int y = 1; y <= 4; y++) {
                    int fy = y;
                    disc(it.num("x"), it.num("z"), q, (c, d) -> put(x(c), y0 + h + fy, z(c), "verdant_froglight"));
                }
                disc(it.num("x"), it.num("z"), q + 1, (c, d) -> put(x(c), y0 + h + 5, z(c), "polished_blackstone"));
                disc(it.num("x"), it.num("z"), q - 1, (c, d) -> put(x(c), y0 + h + 6, z(c), "polished_blackstone"));
            } else {
                for (int y = 0; y < 10; y++) put((int) Math.floor(it.num("x")), y0 + h + y, (int) Math.floor(it.num("z")), y == 9 ? "shroomlight" : "polished_blackstone");
            }
        }
        disc(it.num("x"), it.num("z"), r + 1, (c, d) -> busy[c] = true);
    }

    /**
     * Block letters on a panel: over the road on two posts, facing the drivers, or beside it, facing the road. The
     * wordmark's parts keep their brand colours (docs/BRANDING.md: "SMP." in the glow green).
     */
    private void sign(Item it) {
        String text = it.word("text");
        int k = it.whole("scale"), w = (4 * text.length() + 1) * k + 2, h = 7 * k, i = at(it.num("at"));
        boolean over = it.word("place").equals("over");
        double hx = rd.hx[i], hz = rd.hz[i], ux, uz, ox, oz;
        int y0 = (over ? roadY(i) : g.y) + it.whole("height");
        if (over) {                                                 // the driver's left to right
            double o = (w - 1) / 2.0 + (rd.left[i] - rd.right[i]) / 2;
            ux = -hz; uz = hx;
            ox = rd.x[i] - ux * o; oz = rd.z[i] - uz * o;
        } else {                                                    // seen from the road, facing that side
            int side = it.side;
            double o = (side > 0 ? rd.left[i] : rd.right[i]) + 1 + it.num("out");
            ux = hx * side; uz = hz * side;
            ox = rd.x[i] + hz * side * o - ux * (w - 1) / 2.0; oz = rd.z[i] - hx * side * o - uz * (w - 1) / 2.0;
        }
        double cell = 1 / Math.max(Math.abs(ux), Math.abs(uz));        // one column a cell, also on a diagonal
        double nx = over ? hx : hz * it.side, nz = over ? hz : -hx * it.side;   // away from whoever reads it
        int bx = Math.abs(nx) >= Math.abs(nz) ? (int) Math.signum(nx) : 0, bz = bx == 0 ? (int) Math.signum(nz) : 0;
        int green = text.startsWith("SMP.") ? 4 : 0;
        boolean neon = it.word("look").equals("neon");
        for (int j = 0; j < w; j++) {
            int x = (int) Math.floor(ox + ux * j * cell), z = (int) Math.floor(oz + uz * j * cell);
            for (int r = 0; r < h; r++) {                             // r = 0: the top row
                int col = j - 1 - k, gr = r / k - 1;
                boolean lit = false;
                int letter = 0;
                if (col >= 0 && gr >= 0 && gr < 5) {
                    letter = col / k / 4;
                    int gc = col / k % 4;
                    lit = letter < text.length() && gc < 3 && TrackBuild.glyph(text.charAt(letter))[gr].charAt(gc) == '#';
                }
                String b = !lit ? it.word("panel") : letter < green ? (neon ? "verdant_froglight" : "lime_concrete") : neon ? "sea_lantern" : "white_concrete";
                put(x, y0 + h - 1 - r, z, b);
                put(x + bx, y0 + h - 1 - r, z + bz, it.word("panel"));   // a plain back: no mirrored letters from behind
            }
        }
        if (!over && it.num("posts") > 0) {                         // (without them it hangs on nothing: seen from a car beside it)
            for (int j : new int[]{1, w - 2}) {
                int x = (int) Math.floor(ox + ux * j * cell) + bx, z = (int) Math.floor(oz + uz * j * cell) + bz, c = cell(x, z);
                if (c < 0 || !ground(c)) throw bad(it, "no ground for a post at x=" + x + " z=" + z);
                busy[c] = true;
                for (int y = top[c]; y < y0; y++) put(x, y, z, "polished_blackstone");
            }
        }
        if (!over) return;
        // two posts outside the barriers and a beam under the panel
        for (int side : new int[]{1, -1}) {
            double o = (side > 0 ? rd.left[i] : rd.right[i]) + 2.5;
            int x = (int) Math.floor(rd.x[i] + hz * side * o), z = (int) Math.floor(rd.z[i] - hx * side * o), c = cell(x, z);
            if (c < 0 || !ground(c)) throw bad(it, "no ground for a post at x=" + x + " z=" + z + " (sign at " + TrackSpec.fmt(it.num("at")) + ")");
            busy[c] = true;
            for (int y = Math.min(top[c], roadY(i)); y < y0; y++) put(x, y, z, "polished_blackstone");
        }
        for (double o = -rd.right[i] - 2.5; o <= rd.left[i] + 2.5; o += 0.5) {
            put((int) Math.floor(rd.x[i] + hz * o), y0 - 1, (int) Math.floor(rd.z[i] - hx * o), "polished_blackstone");
        }
    }
}
