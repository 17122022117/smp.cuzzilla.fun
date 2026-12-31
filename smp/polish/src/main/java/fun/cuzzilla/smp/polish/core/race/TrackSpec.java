package fun.cuzzilla.smp.polish.core.race;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * One race track file ({@code race/tracks/<id>.yml}, docs/RACING-PLAN.md § Track file), parsed and checked. Pure Java
 * (no Bukkit): {@link TrackBuild} turns it into blocks, gates and poses. Every mistake in a file is an
 * {@link IllegalArgumentException} that names the file, the key and what is wrong; unknown keys are refused (a typo
 * never silently does nothing).
 */
public final class TrackSpec {
    public enum Kind { CIRCUIT, SPRINT, PROVING }

    /** How height changes are built: slab steps (≤ 0.5 per block, every car) or full-block steps (the "best" climbers). */
    public enum Elevation { SLABS, BLOCKS }

    /**
     * What a circuit is built for ({@code format}, default club): which design rules it must meet (TrackRulesTest). CLUB: short and
     * technical, 35-55 s; GRAND: 2000+ blocks for the ×1.2 cars, top speed held on long straights; STREET: between walls,
     * one very long straight; OVAL: pack racing. A sprint's format is only shown.
     */
    public enum Format { CLUB, GRAND, STREET, OVAL }

    public static final Set<String> CLASSES = Set.of("sport", "road", "offroad", "heavy", "one-make");

    /**
     * A centerline control point. {@code w} road width, {@code roL}/{@code roR} run-off width on the driver's left and
     * right; y is the road surface height (the ground a car stands on).
     */
    public record Point(double x, double z, double y, double w, double roL, double roR) {
    }

    /** A stretch of a different surface block, in blocks along the centerline from the first point. */
    public record Section(double from, double to, String block) {
    }

    /**
     * An extra named timing line (proving ground: drag strip marks, speed trap), at a distance along the centerline;
     * {@code label} (or null): block lettering on a board beside the line, outside the left barrier ('|' breaks a line).
     */
    public record Line(String name, double at, String label) {
    }

    /**
     * A flat paved area beside the track (proving ground pads, paddock, paint, ramp steps), cells x0..x1 × z0..z1
     * inclusive, surface y. Later pads cover earlier ones (never the track); a {@code hole} removes earlier pads'
     * cells (they become barrier where they touch an allowed cell: walls along a ramp).
     */
    public record Pad(String name, int x0, int z0, int x1, int z1, double y, String block, boolean hole) {
    }

    /** A painted ring on a pad (skidpad): centre, centre radius, width. */
    public record Ring(String name, double x, double z, double r, double w, String block) {
    }

    /** Marker blocks (slalom cones) laid on the road: from/to along the centerline, every N blocks, alternately ±offset. */
    public record Markers(String name, double from, double to, double every, double offset, String block) {
    }

    /** A drift map's clipping zone: from/to along the centerline, the painted strip of the road along its {@code left} or right edge, that wide. */
    public record Zone(double from, double to, boolean left, double depth) {
    }

    public record Grid(int slots, double spacing, double stagger, boolean poleLeft) {
    }

    public record Pit(double from, double to, boolean left, double width) {
    }

    public record Limits(String offTrack, double cutSecondsTrial, double cutSecondsRace, int warnAfter) {
    }

    public final String id, name, file;
    public final Kind kind;
    public final List<String> classes;
    public final int laps;
    public final String surface;
    public final Elevation elevation;
    public final List<Point> centerline;
    public final int kerbs;
    public final String runoffBlock;
    public final String barrierBlock;
    public final int barrierHeight;
    public final String groundBlock, fillBlock;
    public final int groundMargin;
    /** Ground also fills the track's convex hull (no void showing through an open infield or a notch). */
    public final boolean groundHull;
    public final double startAt, finishAt;          // blocks along the centerline from the first point; finish NaN on a circuit
    public final List<Double> sectors;             // fractions of the lap (start → finish), increasing, in (0, 1)
    public final int checkpoints;
    public final Grid grid;
    public final Pit pit;                           // null = none
    public final Limits limits;
    public final int resetEach;
    public final List<Section> surfaces;
    public final List<Line> lines;
    public final List<Pad> pads;
    public final List<Ring> rings;
    public final List<Markers> markers;
    public final List<Zone> zones;
    public final boolean gantry;
    /** Braking boards before every slow corner: their distances before the turn-in, farthest first (board 3, 2, 1). */
    public final List<Double> boards;
    /** Chevron walls (red/white barrier, a block higher) outside the tight corners. */
    public final boolean chevrons;
    /** Braking boards before corners this tight, chevron walls outside corners this tight (measured radius, blocks). */
    public final double boardRadius, chevronRadius;
    /** One line about the track for its card and menu ("" = none), and what it was built for. */
    public final String about;
    public final Format format;
    /** The time of day a driver sees on this track (ticks, 18000 = midnight); -1 = the server's. */
    public final int time;
    /** Everything beside the road that no car reaches, in the order it is built. */
    public final List<Scenery.Item> scenery;

    /** A drift map ({@code mode: drift}): its cars get the drift handling (DriftSpec); no races, no time trial. */
    public final boolean drift;

    private TrackSpec(B b) {
        drift = b.drift;
        id = b.id; name = b.name; file = b.file; kind = b.kind; classes = List.copyOf(b.classes); laps = b.laps;
        surface = b.surface; elevation = b.elevation; centerline = List.copyOf(b.centerline); kerbs = b.kerbs;
        runoffBlock = b.runoffBlock; barrierBlock = b.barrierBlock; barrierHeight = b.barrierHeight;
        groundBlock = b.groundBlock; fillBlock = b.fillBlock; groundMargin = b.groundMargin; groundHull = b.groundHull;
        startAt = b.startAt; finishAt = b.finishAt; sectors = List.copyOf(b.sectors); checkpoints = b.checkpoints;
        grid = b.grid; pit = b.pit; limits = b.limits; resetEach = b.resetEach; surfaces = List.copyOf(b.surfaces);
        lines = List.copyOf(b.lines); pads = List.copyOf(b.pads); rings = List.copyOf(b.rings);
        markers = List.copyOf(b.markers); zones = List.copyOf(b.zones); gantry = b.gantry; boards = List.copyOf(b.boards); chevrons = b.chevrons;
        boardRadius = b.boardRadius; chevronRadius = b.chevronRadius; about = b.about; format = b.format; time = b.time;
        scenery = List.copyOf(b.scenery);
    }

    public boolean closed() { return kind == Kind.CIRCUIT; }

    // ------------------------------------------------------------------ blocks

    /** Road blocks (the cars' road list, CARS-PLAN § Numbers) → the bottom slab of the same look, for half heights. */
    static final Map<String, String> ROAD_SLAB;
    /** Off-road surface blocks (rally roads, run-off, ground) → the slab used at half heights (slabs are road to a car). */
    static final Map<String, String> OFFROAD_SLAB;
    /** Full cubes accepted for barriers, fill and ground besides the two lists above. */
    static final Set<String> SOLID;

    static {
        Map<String, String> r = new LinkedHashMap<>();
        r.put("smooth_stone", "smooth_stone_slab");
        r.put("stone_bricks", "stone_brick_slab");
        r.put("polished_andesite", "polished_andesite_slab");
        r.put("polished_diorite", "polished_diorite_slab");
        r.put("polished_granite", "polished_granite_slab");
        r.put("polished_blackstone", "polished_blackstone_slab");
        r.put("polished_deepslate", "polished_deepslate_slab");
        r.put("polished_tuff", "polished_tuff_slab");
        r.put("deepslate_tiles", "deepslate_tile_slab");
        r.put("bricks", "brick_slab");
        r.put("mud_bricks", "mud_brick_slab");
        for (String c : new String[]{"gray", "light_gray", "black", "white", "red", "cyan", "blue", "yellow", "orange", "green", "lime",
                "brown", "purple", "magenta", "pink", "light_blue"}) {
            r.put(c + "_concrete", null);                // no concrete slab exists: flat stretches only
        }
        ROAD_SLAB = Collections.unmodifiableMap(r);
        Map<String, String> o = new LinkedHashMap<>();
        o.put("gravel", "andesite_slab");
        o.put("grass_block", "mossy_cobblestone_slab");
        o.put("dirt", "mud_brick_slab");
        o.put("coarse_dirt", "mud_brick_slab");
        o.put("podzol", "spruce_slab");
        o.put("rooted_dirt", "mud_brick_slab");
        o.put("moss_block", "mossy_cobblestone_slab");
        o.put("sand", "sandstone_slab");
        o.put("red_sand", "red_sandstone_slab");
        OFFROAD_SLAB = Collections.unmodifiableMap(o);
        SOLID = Set.of("stone", "andesite", "diorite", "granite", "tuff", "deepslate", "cobblestone", "blackstone", "hay_block",
                "oak_log", "spruce_log", "birch_log", "dark_oak_log", "stripped_oak_log", "oak_planks", "spruce_planks",
                "white_wool", "red_wool", "black_wool", "terracotta", "packed_mud", "redstone_lamp", "iron_block",
                "quartz_block", "smooth_quartz", "sea_lantern", "glowstone", "obsidian");
    }

    static boolean fullCube(String id) {
        return ROAD_SLAB.containsKey(id) || OFFROAD_SLAB.containsKey(id) || SOLID.contains(id);
    }

    static boolean roadBlock(String id) { return ROAD_SLAB.containsKey(id); }

    /** The block to lay at a half height for a surface block (null: it has none). */
    static String slabOf(String id) {
        return ROAD_SLAB.containsKey(id) ? ROAD_SLAB.get(id) : OFFROAD_SLAB.get(id);
    }

    // ------------------------------------------------------------------ parsing

    /** Parses a track file's text. {@code file}: its name for messages (e.g. "harbour.yml"); the id must match it. */
    public static TrackSpec parse(String yaml, String file) {
        Object root;
        try {
            root = new Yaml(new SafeConstructor(new LoaderOptions())).load(yaml);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException(file + ": not valid YAML: " + firstLine(e.getMessage()));
        }
        if (!(root instanceof Map<?, ?> m)) throw new IllegalArgumentException(file + ": must be a map of keys");
        return fromMap(m, file);
    }

    private static String firstLine(String s) {
        if (s == null) return "?";
        int n = s.indexOf('\n');
        return n < 0 ? s : s.substring(0, n);
    }

    /** Whether one of its signs says exactly this. */
    public boolean sign(String text) {
        return scenery.stream().anyMatch(i -> i.type().equals("sign") && text.equals(i.word("text")));
    }

    private static final class B {
        String id, name, file;
        Kind kind;
        boolean drift;
        List<String> classes = new ArrayList<>();
        int laps = 1;
        String surface;
        Elevation elevation = Elevation.SLABS;
        List<Point> centerline = new ArrayList<>();
        int kerbs = 1;
        String runoffBlock = "gravel";
        String barrierBlock = "white_concrete";
        int barrierHeight = 2;
        String groundBlock = "grass_block", fillBlock = "stone";
        int groundMargin = 12;
        boolean groundHull;
        double startAt = Double.NaN, finishAt = Double.NaN;
        List<Double> sectors = new ArrayList<>();
        int checkpoints;
        Grid grid = new Grid(8, 8, 4, true);
        Pit pit;
        Limits limits = new Limits("all-wheels", 0.2, 0.5, 3);
        int resetEach = 1;
        List<Section> surfaces = new ArrayList<>();
        List<Line> lines = new ArrayList<>();
        List<Pad> pads = new ArrayList<>();
        List<Ring> rings = new ArrayList<>();
        List<Markers> markers = new ArrayList<>();
        List<Zone> zones = new ArrayList<>();
        boolean gantry = true;
        List<Double> boards = new ArrayList<>();
        boolean chevrons;
        double boardRadius, chevronRadius;
        String about;
        Format format;
        int time;
        List<Scenery.Item> scenery = new ArrayList<>();
    }

    /** Reads checked keys of one map; every key not asked for is an error at {@link #done}. */
    static final class R {
        final String where;
        final Map<?, ?> m;
        final Set<Object> used = new java.util.HashSet<>();

        R(String where, Object o) {
            this.where = where;
            if (!(o instanceof Map<?, ?> mm)) throw new IllegalArgumentException(where + ": must be a map");
            m = mm;
        }

        IllegalArgumentException bad(String key, String why) { return new IllegalArgumentException(where + "." + key + ": " + why); }

        boolean has(String k) { return m.containsKey(k); }

        Object raw(String k) { used.add(k); return m.get(k); }

        double num(String k, Double def, double min, double max) {
            Object o = raw(k);
            if (o == null) {
                if (def == null) throw bad(k, "missing");
                return def;
            }
            if (!(o instanceof Number n)) throw bad(k, "must be a number, not '" + o + "'");
            double v = n.doubleValue();
            if (!(v >= min && v <= max)) throw bad(k, "must be " + fmt(min) + " to " + fmt(max) + ", not " + fmt(v));
            return v;
        }

        int integer(String k, Integer def, int min, int max) {
            Object o = raw(k);
            if (o == null) {
                if (def == null) throw bad(k, "missing");
                return def;
            }
            if (!(o instanceof Integer n)) throw bad(k, "must be a whole number, not '" + o + "'");
            if (n < min || n > max) throw bad(k, "must be " + min + " to " + max + ", not " + n);
            return n;
        }

        String str(String k, String def) {
            Object o = raw(k);
            if (o == null) {
                if (def == null) throw bad(k, "missing");
                return def;
            }
            if (!(o instanceof String s) || s.isBlank()) throw bad(k, "must be text");
            return s;
        }

        boolean bool(String k, boolean def) {
            Object o = raw(k);
            if (o == null) return def;
            if (!(o instanceof Boolean b)) throw bad(k, "must be true or false");
            return b;
        }

        List<?> list(String k) {
            Object o = raw(k);
            if (o == null) return List.of();
            if (!(o instanceof List<?> l)) throw bad(k, "must be a list");
            return l;
        }

        void done() {
            for (Object k : m.keySet()) if (!used.contains(k)) throw new IllegalArgumentException(where + ": unknown key '" + k + "'");
        }
    }

    static String fmt(double v) {
        return v == Math.rint(v) && Math.abs(v) < 1e9 ? Long.toString((long) v) : String.format(Locale.ROOT, "%.3f", v);
    }

    private static String block(R r, String k, String def, boolean roadOnly) {
        String id = r.str(k, def).toLowerCase(Locale.ROOT).replace("minecraft:", "");
        if (roadOnly ? !roadBlock(id) : !fullCube(id)) {
            throw r.bad(k, "'" + id + "' is not " + (roadOnly ? "one of the cars' road blocks " + ROAD_SLAB.keySet()
                    : "a full block the generator knows (road blocks, " + OFFROAD_SLAB.keySet() + ", " + new java.util.TreeSet<>(SOLID) + ")"));
        }
        return id;
    }

    static TrackSpec fromMap(Map<?, ?> m, String file) {
        String stem = file.endsWith(".yml") ? file.substring(0, file.length() - 4) : file;
        R r = new R(file, m);
        B b = new B();
        b.file = file;
        b.id = r.str("id", null);
        if (!b.id.matches("[a-z][a-z0-9_]{1,31}")) throw r.bad("id", "must be a-z, 0-9 and _, 2-32 long");
        if (!b.id.equals(stem)) throw r.bad("id", "'" + b.id + "' must match the file name '" + stem + "'");
        b.name = r.str("name", null);
        String kind = r.str("kind", null);
        try {
            b.kind = Kind.valueOf(kind.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw r.bad("kind", "must be circuit, sprint or proving, not '" + kind + "'");
        }
        String mode = r.str("mode", "race");
        if (!mode.equals("race") && !mode.equals("drift")) throw r.bad("mode", "must be race or drift, not '" + mode + "'");
        b.drift = mode.equals("drift");
        if (b.drift && b.kind != Kind.PROVING) throw r.bad("mode", "a drift map is of kind proving (no laps, no boards) until the points are built");
        for (Object o : r.list("classes")) {
            String c = String.valueOf(o).toLowerCase(Locale.ROOT).replace("off-road", "offroad");
            if (!CLASSES.contains(c)) throw r.bad("classes", "'" + o + "' is not one of " + new java.util.TreeSet<>(CLASSES));
            if (!b.classes.contains(c)) b.classes.add(c);
        }
        if (b.classes.isEmpty()) throw r.bad("classes", "list at least one class");
        b.laps = r.integer("laps", b.kind == Kind.CIRCUIT ? 3 : 1, 1, 50);
        if (b.kind != Kind.CIRCUIT && b.laps != 1) throw r.bad("laps", "only a circuit has laps");
        String elev = r.str("elevation", "slabs");
        b.elevation = switch (elev) {
            case "slabs" -> Elevation.SLABS;
            case "blocks" -> Elevation.BLOCKS;
            default -> throw r.bad("elevation", "must be slabs or blocks");
        };
        boolean offroadOnly = b.classes.stream().allMatch(c -> c.equals("offroad") || c.equals("one-make"));
        if (b.elevation == Elevation.BLOCKS && !offroadOnly) {
            throw r.bad("elevation", "1-block steps only on a track for the offroad class (road cars stall at a block)");
        }
        // a rally road may be dirt or gravel; every other track drives on the cars' road blocks
        String surf = r.str("surface", null).toLowerCase(Locale.ROOT).replace("minecraft:", "");
        if (!(roadBlock(surf) || offroadOnly && OFFROAD_SLAB.containsKey(surf))) {
            throw r.bad("surface", "'" + surf + "' is not one of the cars' road blocks " + ROAD_SLAB.keySet()
                    + (offroadOnly ? " or an off-road block " + OFFROAD_SLAB.keySet() : ""));
        }
        b.surface = surf;
        b.kerbs = r.integer("kerbs", 1, 0, 3);

        double defRo = 6;
        if (r.has("runoff")) {
            R ro = new R(file + ".runoff", r.raw("runoff"));
            defRo = ro.num("width", 6.0, 0, 60);
            b.runoffBlock = block(ro, "block", "gravel", false);
            ro.done();
        }
        if (r.has("barrier")) {
            R ba = new R(file + ".barrier", r.raw("barrier"));
            b.barrierBlock = block(ba, "block", b.barrierBlock, false);
            b.barrierHeight = ba.integer("height", 2, 1, 4);
            ba.done();
        }
        if (r.has("ground")) {
            R g = new R(file + ".ground", r.raw("ground"));
            b.groundBlock = block(g, "block", b.groundBlock, false);
            b.fillBlock = block(g, "fill", b.fillBlock, false);
            b.groundMargin = g.integer("margin", b.groundMargin, 0, 96);
            b.groundHull = g.bool("hull", false);
            g.done();
        }

        List<?> cl = r.list("centerline");
        int min = b.kind == Kind.CIRCUIT ? 4 : 2;
        if (cl.size() < min) throw r.bad("centerline", "needs at least " + min + " points");
        for (int i = 0; i < cl.size(); i++) {
            R p = new R(file + ".centerline[" + i + "]", cl.get(i));
            double x = p.num("x", null, -4000, 4000), z = p.num("z", null, -4000, 4000);
            double y = p.num("y", i == 0 ? 0.0 : b.centerline.get(i - 1).y(), -64, 128);
            double w = p.num("w", i == 0 ? null : b.centerline.get(i - 1).w(), 3, 40);
            double l = defRo, rr = defRo;
            Object ro = p.raw("ro");
            if (ro instanceof Number n) {
                l = rr = n.doubleValue();
            } else if (ro instanceof List<?> lr && lr.size() == 2 && lr.get(0) instanceof Number a && lr.get(1) instanceof Number c) {
                l = a.doubleValue();
                rr = c.doubleValue();
            } else if (ro != null) {
                throw p.bad("ro", "must be a number or [left, right]");
            } else if (i > 0) {
                l = b.centerline.get(i - 1).roL();
                rr = b.centerline.get(i - 1).roR();
            }
            if (!(l >= 0 && l <= 60 && rr >= 0 && rr <= 60)) throw p.bad("ro", "run-off must be 0 to 60 each side");
            if (p.raw("bank") instanceof Number n && n.doubleValue() != 0) throw p.bad("bank", "banking is not built yet (only 0)");
            p.done();
            b.centerline.add(new Point(x, z, y, w, l, rr));
        }
        for (int i = 1; i < b.centerline.size(); i++) {
            Point a = b.centerline.get(i - 1), c = b.centerline.get(i);
            if (Math.hypot(c.x() - a.x(), c.z() - a.z()) < 2) throw r.bad("centerline", "points " + (i - 1) + " and " + i + " are closer than 2 blocks");
        }

        if (r.has("start")) {
            R s = new R(file + ".start", r.raw("start"));
            b.startAt = s.num("at", 0.0, 0, 1e6);
            s.done();
        }
        if (r.has("finish")) {
            if (b.kind == Kind.CIRCUIT) throw r.bad("finish", "a circuit finishes on its start line");
            R s = new R(file + ".finish", r.raw("finish"));
            b.finishAt = s.num("at", null, 0, 1e6);
            s.done();
        }
        double last = 0;
        for (Object o : r.list("sectors")) {
            if (!(o instanceof Number n) || !(n.doubleValue() > last && n.doubleValue() < 1)) {
                throw r.bad("sectors", "must be increasing fractions between 0 and 1");
            }
            last = n.doubleValue();
            b.sectors.add(last);
        }
        b.checkpoints = r.integer("checkpoints", b.kind == Kind.PROVING ? 0 : 12, 0, 200);
        if (r.has("grid")) {
            R g = new R(file + ".grid", r.raw("grid"));
            String pole = g.str("pole", "left");
            if (!pole.equals("left") && !pole.equals("right")) throw g.bad("pole", "must be left or right");
            b.grid = new Grid(g.integer("slots", 8, 1, 16), g.num("spacing", 8.0, 4, 30), g.num("stagger", 4.0, 0, 15), pole.equals("left"));
            g.done();
        }
        if (r.has("pit")) {
            R p = new R(file + ".pit", r.raw("pit"));
            String side = p.str("side", "left");
            if (!side.equals("left") && !side.equals("right")) throw p.bad("side", "must be left or right");
            b.pit = new Pit(p.num("from", null, 0, 1), p.num("to", null, 0, 1), side.equals("left"), p.num("width", 6.0, 4, 12));
            p.done();
            if (b.kind != Kind.CIRCUIT) throw r.bad("pit", "only a circuit has a pit lane");
        }
        if (r.has("limits")) {
            R l = new R(file + ".limits", r.raw("limits"));
            String off = l.str("off-track", "all-wheels");
            if (!off.equals("all-wheels")) throw l.bad("off-track", "only all-wheels is defined");
            if (l.has("cut-seconds"))
                throw l.bad("cut-seconds", "is split in two now: cut-seconds-trial (time trial and records, 0.2) and cut-seconds-race (0.5)");
            b.limits = new Limits(off, l.num("cut-seconds-trial", 0.2, 0, 30), l.num("cut-seconds-race", 0.5, 0, 30),
                    l.integer("warn-after", 3, 0, 20));
            l.done();
        }
        if (r.has("reset")) {
            R l = new R(file + ".reset", r.raw("reset"));
            b.resetEach = l.integer("each", 1, 1, 10);
            l.done();
        }
        for (Object o : r.list("surfaces")) {
            R s = new R(file + ".surfaces[" + b.surfaces.size() + "]", o);
            double f = s.num("from", null, 0, 1e6), t = s.num("to", null, 0, 1e6);
            String id = s.str("block", null);
            if (!(roadBlock(id) || offroadOnly && OFFROAD_SLAB.containsKey(id))) throw s.bad("block", "'" + id + "' can't be a road surface here");
            if (!(t > f)) throw s.bad("to", "must be after from");
            s.done();
            b.surfaces.add(new Section(f, t, id));
        }
        for (Object o : r.list("lines")) {
            R s = new R(file + ".lines[" + b.lines.size() + "]", o);
            String label = s.str("label", "");
            if (!label.isEmpty()) {
                for (String row : label.split("\\|", -1)) {
                    if (row.isEmpty() || row.length() > 6) throw s.bad("label", "each line (split by |) needs 1 to 6 characters");
                    for (char ch : row.toCharArray()) {
                        if (TrackBuild.glyph(ch) == null) throw s.bad("label", "'" + ch + "' has no block letter (A-Z, 0-9, - / . and space)");
                    }
                }
            }
            b.lines.add(new Line(s.str("name", null), s.num("at", null, 0, 1e6), label.isEmpty() ? null : label));
            s.done();
        }
        for (Object o : r.list("pads")) {
            R s = new R(file + ".pads[" + b.pads.size() + "]", o);
            List<?> rect = s.list("rect");
            if (rect.size() != 4 || !rect.stream().allMatch(v -> v instanceof Integer)) throw s.bad("rect", "must be [x0, z0, x1, z1] whole numbers");
            int x0 = (Integer) rect.get(0), z0 = (Integer) rect.get(1), x1 = (Integer) rect.get(2), z1 = (Integer) rect.get(3);
            if (x1 < x0 || z1 < z0 || (long) (x1 - x0 + 1) * (z1 - z0 + 1) > 250_000) throw s.bad("rect", "x1 ≥ x0, z1 ≥ z0, at most 250000 cells");
            double y = s.num("y", 0.0, -64, 128);
            if (y * 2 != Math.rint(y * 2)) throw s.bad("y", "must be a whole or half block");
            boolean hole = s.bool("hole", false);
            b.pads.add(new Pad(s.str("name", null), x0, z0, x1, z1, y, hole ? null : block(s, "block", b.surface, true), hole));
            s.done();
        }
        for (Object o : r.list("rings")) {
            R s = new R(file + ".rings[" + b.rings.size() + "]", o);
            b.rings.add(new Ring(s.str("name", null), s.num("x", null, -4000, 4000), s.num("z", null, -4000, 4000),
                    s.num("r", null, 3, 200), s.num("w", 1.0, 1, 4), block(s, "block", "white_concrete", true)));
            s.done();
        }
        for (Object o : r.list("markers")) {
            R s = new R(file + ".markers[" + b.markers.size() + "]", o);
            double f = s.num("from", null, 0, 1e6), t = s.num("to", null, 0, 1e6), every = s.num("every", null, 4, 100);
            String id = s.str("block", "orange_carpet");
            if (!id.endsWith("_carpet")) throw s.bad("block", "markers are carpets (a car rolls over them)");
            b.markers.add(new Markers(s.str("name", null), f, t, every, s.num("offset", 0.0, -20, 20), id));
            s.done();
        }
        for (Object o : r.list("zones")) {
            R s = new R(file + ".zones[" + b.zones.size() + "]", o);
            if (!b.drift) throw r.bad("zones", "only a drift map has clipping zones");
            double f = s.num("from", null, 0, 1e6), t = s.num("to", null, 0, 1e6);
            String side = s.str("side", null);
            if (!side.equals("left") && !side.equals("right")) throw s.bad("side", "must be left or right");
            if (!(t > f)) throw s.bad("to", "must be after from");
            b.zones.add(new Zone(f, t, side.equals("left"), s.num("depth", 4.0, 2, 12)));
            s.done();
        }
        b.gantry = r.bool("gantry", b.kind != Kind.PROVING);
        // readability (car-game review 12-23): 3/2/1 boards before the slow corners, chevrons outside the tight ones
        if (r.has("boards")) {
            double prev = Double.MAX_VALUE;
            List<?> bl = r.list("boards");
            if (bl.size() > 3) throw r.bad("boards", "at most 3 boards (3, 2, 1)");
            for (Object o : bl) {
                if (!(o instanceof Number n) || !(n.doubleValue() >= 8 && n.doubleValue() <= 150 && n.doubleValue() < prev)) {
                    throw r.bad("boards", "must be distances before the corner, 8 to 150 blocks, farthest first");
                }
                prev = n.doubleValue();
                b.boards.add(prev);
            }
        } else if (b.kind != Kind.PROVING) {
            b.boards.addAll(List.of(60.0, 40.0, 20.0));
        }
        b.chevrons = r.bool("chevrons", b.kind != Kind.PROVING);
        b.boardRadius = r.num("board-radius", TrackBuild.BOARD_RADIUS, 8, 60);
        b.chevronRadius = r.num("chevron-radius", TrackBuild.CHEVRON_RADIUS, 8, 130);
        b.about = r.str("about", "-").strip();
        if (b.about.equals("-")) b.about = "";
        if (b.about.length() > 40) throw r.bad("about", "one line of at most 40 characters, not " + b.about.length());
        String format = r.str("format", "club");
        try {
            b.format = Format.valueOf(format.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw r.bad("format", "must be club, grand, street or oval, not '" + format + "'");
        }
        b.time = r.integer("time", -1, -1, 23999);
        for (Object o : r.list("scenery")) b.scenery.add(Scenery.parse(file + ".scenery[" + b.scenery.size() + "]", o));
        r.done();
        return new TrackSpec(b);
    }
}
