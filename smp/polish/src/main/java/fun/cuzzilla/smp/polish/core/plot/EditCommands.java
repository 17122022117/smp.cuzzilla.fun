package fun.cuzzilla.smp.polish.core.plot;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * The WorldEdit commands players get on their plots, word by word (docs/PLOTWORLD-PLAN.md § 2). An allow list: a command, a
 * flag or a kind of argument that isn't written down here never reaches WorldEdit. That matters most for block patterns:
 * WorldEdit's own language can read other places ({@code #offset}, {@code #clipboard@url}), run formulas and carry item data.
 */
public final class EditCommands {
    /** What a command needs before it may run. */
    public enum Kind {
        /** Touches no block: marking corners, the wand. */
        SELECT,
        /** Changes the marked box: all of it must be on the plot they stand on. */
        BOX,
        /** Reads the marked box into the clipboard: only on their own plot. */
        COPY,
        /** Changes blocks around them; WorldEdit is held to the plot they stand on. */
        HERE,
        UNDO, REDO, BRUSH, UNBRUSH
    }

    public enum No {
        UNKNOWN, USAGE, FLAG, BLOCK, BLOCK_OFF, NUMBER;

        public String key() { return "plot-we-" + name().toLowerCase(Locale.ROOT).replace('_', '-'); }
    }

    /** {@code line}: what WorldEdit is given. {@code usage} and {@code word}: for the answer when {@code no} is set. */
    public record Parsed(Kind kind, String line, List<String> args, Set<Character> flags, No no, String usage, String word) {
        public boolean ok() { return no == null; }
    }

    private enum Type { PATTERN, MASK, COUNT, RADII, DIR, COORD, ANGLE, WORD }

    /** One argument; {@code max} for COUNT and RADII; {@code words} for WORD (also allowed instead of the type's own form). */
    private record Arg(Type type, boolean optional, int max, Set<String> words) {}

    private record Spec(Kind kind, String real, String flags, String usage, List<Arg> args) {}

    private static final Set<String> DIRECTIONS = Set.of("me", "forward", "back", "left", "right", "up", "down", "north", "south",
            "east", "west", "f", "b", "l", "r", "u", "d", "n", "s", "e", "w", "northeast", "northwest", "southeast", "southwest",
            "ne", "nw", "se", "sw");
    private static final Set<String> MASK_WORDS = Set.of("#existing", "#solid", "#air");
    private static final Pattern BLOCK = Pattern.compile("(?:(\\d{1,3}(?:\\.\\d{1,3})?)%)?((?:minecraft:)?[a-z0-9_]{1,64})(\\[[a-z0-9_=,]{0,200}])?");
    private static final Pattern TAG = Pattern.compile("(?:\\d{1,3}(?:\\.\\d{1,3})?%)?##(?:minecraft:)?[a-z0-9_/]{1,64}");
    private static final Pattern COORD = Pattern.compile("-?\\d{1,7},-?\\d{1,4},-?\\d{1,7}");
    private static final Pattern RADII = Pattern.compile("\\d{1,3}(?:\\.\\d{1,2})?(?:,\\d{1,3}(?:\\.\\d{1,2})?){0,2}");
    public static final int MAX_RADIUS = 64, MAX_BRUSH = 6, MAX_LINE = 400;

    private static final Map<String, Spec> ALL = new TreeMap<>();

    private static Arg a(Type t) { return new Arg(t, false, 0, Set.of()); }
    private static Arg o(Type t) { return new Arg(t, true, 0, Set.of()); }
    private static Arg n(Type t, int max) { return new Arg(t, false, max, Set.of()); }
    private static Arg on(Type t, int max) { return new Arg(t, true, max, Set.of()); }

    private static void put(String name, Kind k, String flags, String usage, Arg... args) {
        ALL.put(name, new Spec(k, name, flags, usage, List.of(args)));
    }

    static {
        put("/wand", Kind.SELECT, "", "//wand");
        put("/pos1", Kind.SELECT, "", "//pos1 [x,y,z]", o(Type.COORD));
        put("/pos2", Kind.SELECT, "", "//pos2 [x,y,z]", o(Type.COORD));
        put("/hpos1", Kind.SELECT, "", "//hpos1");
        put("/hpos2", Kind.SELECT, "", "//hpos2");
        put("/size", Kind.SELECT, "", "//size");
        put("/desel", Kind.SELECT, "", "//desel");
        put("/expand", Kind.SELECT, "", "//expand <blocks | vert> [back] [direction]",
                new Arg(Type.COUNT, false, 384, Set.of("vert")), new Arg(Type.COUNT, true, 384, DIRECTIONS), o(Type.DIR));
        put("/contract", Kind.SELECT, "", "//contract <blocks> [back] [direction]",
                n(Type.COUNT, 384), new Arg(Type.COUNT, true, 384, DIRECTIONS), o(Type.DIR));
        put("/shift", Kind.SELECT, "", "//shift <blocks> [direction]", n(Type.COUNT, 384), o(Type.DIR));
        put("/set", Kind.BOX, "", "//set <block>", a(Type.PATTERN));
        put("/replace", Kind.BOX, "", "//replace <old block> <new block>", a(Type.MASK), a(Type.PATTERN));
        put("/walls", Kind.BOX, "", "//walls <block>", a(Type.PATTERN));
        put("/faces", Kind.BOX, "", "//faces <block>", a(Type.PATTERN));
        put("/overlay", Kind.BOX, "", "//overlay <block>", a(Type.PATTERN));
        put("/hollow", Kind.BOX, "", "//hollow [thickness] [block]", on(Type.COUNT, 64), o(Type.PATTERN));
        put("/move", Kind.BOX, "sa", "//move [blocks] [direction] [block left behind] [-s -a]",
                on(Type.COUNT, 128), o(Type.DIR), o(Type.PATTERN));
        put("/stack", Kind.BOX, "sa", "//stack [times] [direction] [-s -a]", on(Type.COUNT, 64), o(Type.DIR));
        put("/smooth", Kind.BOX, "", "//smooth [times, up to 10]", on(Type.COUNT, 10));
        put("/copy", Kind.COPY, "", "//copy");
        put("/cut", Kind.COPY, "", "//cut [block left behind]", o(Type.PATTERN));
        put("/paste", Kind.HERE, "aosn", "//paste [-a -o -s -n]");
        put("/rotate", Kind.SELECT, "", "//rotate <90 | 180 | 270>", a(Type.ANGLE));
        put("/flip", Kind.SELECT, "", "//flip [direction]", o(Type.DIR));
        put("/undo", Kind.UNDO, "", "//undo [times, up to 10]", on(Type.COUNT, 10));
        put("/redo", Kind.REDO, "", "//redo [times, up to 10]", on(Type.COUNT, 10));
        put("/cyl", Kind.HERE, "h", "//cyl <block> <radius> [height] [-h]", a(Type.PATTERN), n(Type.RADII, MAX_RADIUS), on(Type.COUNT, 256));
        put("/hcyl", Kind.HERE, "", "//hcyl <block> <radius> [height]", a(Type.PATTERN), n(Type.RADII, MAX_RADIUS), on(Type.COUNT, 256));
        put("/sphere", Kind.HERE, "rh", "//sphere <block> <radius> [-r -h]", a(Type.PATTERN), n(Type.RADII, MAX_RADIUS));
        put("/hsphere", Kind.HERE, "r", "//hsphere <block> <radius> [-r]", a(Type.PATTERN), n(Type.RADII, MAX_RADIUS));
        put("/pyramid", Kind.HERE, "h", "//pyramid <block> <size> [-h]", a(Type.PATTERN), n(Type.COUNT, MAX_RADIUS));
        put("/hpyramid", Kind.HERE, "", "//hpyramid <block> <size>", a(Type.PATTERN), n(Type.COUNT, MAX_RADIUS));
        ALL.put("/mask", new Spec(Kind.SELECT, "gmask", "", "//mask [block to work on; nothing = everything]", List.of(o(Type.MASK))));
        put("brush", Kind.BRUSH, "h", "/brush <sphere | cylinder> <block> [radius, up to 6] [height], or /brush none",
                new Arg(Type.WORD, false, 0, Set.of("sphere", "cylinder", "none")), o(Type.PATTERN), on(Type.RADII, MAX_BRUSH), on(Type.COUNT, 13));
    }

    private EditCommands() {}

    /** Command names as the game lists them ("/set" is typed "//set"). */
    public static Set<String> names() { return ALL.keySet(); }

    /** "//Set stone" -> "/set"; "/brush x" -> "brush"; "/fastasyncworldedit:/set" -> "fastasyncworldedit:/set". */
    public static String label(String typed) {
        String m = typed.startsWith("/") ? typed.substring(1) : typed;
        int i = m.indexOf(' ');
        return (i < 0 ? m : m.substring(0, i)).toLowerCase(Locale.ROOT);
    }

    /**
     * @param typed   the whole line, with its first slash
     * @param known   a block's name without "minecraft:"
     * @param allowed the blocks not turned off here
     */
    public static Parsed parse(String typed, Predicate<String> known, Predicate<String> allowed) {
        String label = label(typed);
        Spec s = ALL.get(label);
        if (s == null || typed.length() > MAX_LINE) return new Parsed(null, "", List.of(), Set.of(), No.UNKNOWN, "", label);
        List<String> args = new ArrayList<>();
        Set<Character> flags = new java.util.TreeSet<>();
        String[] words = typed.strip().split("\\s+");
        for (int i = 1; i < words.length; i++) {
            String w = words[i].toLowerCase(Locale.ROOT);
            if (w.length() > 1 && w.charAt(0) == '-' && Character.isLetter(w.charAt(1))) {
                for (char c : w.substring(1).toCharArray()) {
                    if (s.flags.indexOf(c) < 0) return bad(s, No.FLAG, w);
                    flags.add(c);
                }
            } else args.add(w);
        }
        int next = 0;
        Parsed why = null;                          // what the first word that fitted nowhere did wrong
        for (Arg a : s.args) {
            if (next == args.size()) {
                if (!a.optional) return bad(s, No.USAGE, "");
                continue;
            }
            Parsed no = check(s, a, args.get(next), known, allowed);
            if (no == null) {
                next++;
                why = null;
            } else if (!a.optional || no.no == No.NUMBER) return no;
            else if (why == null || why.no == No.USAGE) why = no;
        }
        if (next < args.size()) return why != null ? why : bad(s, No.USAGE, args.get(next));
        StringBuilder line = new StringBuilder(s.real);
        for (String x : args) line.append(' ').append(x);
        if (!flags.isEmpty()) {
            line.append(" -");
            flags.forEach(line::append);
        }
        return new Parsed(s.kind, line.toString(), List.copyOf(args), Set.copyOf(flags), null, s.usage, "");
    }

    private static Parsed bad(Spec s, No no, String word) {
        return new Parsed(s.kind, "", List.of(), Set.of(), no, s.usage, word);
    }

    private static Parsed check(Spec s, Arg a, String w, Predicate<String> known, Predicate<String> allowed) {
        if (a.words.contains(w)) return null;
        return switch (a.type) {
            case WORD -> bad(s, No.USAGE, w);
            case DIR -> DIRECTIONS.contains(w) ? null : bad(s, No.USAGE, w);
            case COORD -> COORD.matcher(w).matches() ? null : bad(s, No.USAGE, w);
            case ANGLE -> Set.of("90", "180", "270", "-90", "-180", "-270", "0").contains(w) ? null : bad(s, No.USAGE, w);
            case COUNT -> !w.matches("\\d{1,9}") ? bad(s, No.USAGE, w)
                    : Integer.parseInt(w) >= 1 && Integer.parseInt(w) <= a.max ? null : bad(s, No.NUMBER, w);
            case RADII -> {
                if (!RADII.matcher(w).matches()) yield bad(s, No.USAGE, w);
                for (String r : w.split(",")) if (Double.parseDouble(r) > a.max) yield bad(s, No.NUMBER, w);
                yield null;
            }
            case PATTERN -> blocks(s, w, false, known, allowed);
            case MASK -> blocks(s, w.startsWith("!") ? w.substring(1) : w, true, known, allowed);
        };
    }

    /** "50%stone,oak_stairs[facing=north]": every part one known block (or a tag), nothing else. */
    private static Parsed blocks(Spec s, String w, boolean mask, Predicate<String> known, Predicate<String> allowed) {
        if (mask && MASK_WORDS.contains(w)) return null;
        int from = 0, depth = 0;
        for (int i = 0; i <= w.length(); i++) {
            char c = i == w.length() ? ',' : w.charAt(i);
            if (c == '[') depth++;
            else if (c == ']') depth--;
            else if (c == ',' && (depth == 0 || i == w.length())) {
                String part = w.substring(from, i);
                from = i + 1;
                if (TAG.matcher(part).matches()) {
                    if (mask) continue;                         // a tag can name a block that is turned off: masks only
                    return bad(s, No.BLOCK, part);
                }
                var m = BLOCK.matcher(part);
                if (!m.matches() || mask && m.group(1) != null) return bad(s, No.BLOCK, part);
                String name = m.group(2).replace("minecraft:", "");
                if (!known.test(name)) return bad(s, No.BLOCK, name);
                if (!mask && !allowed.test(name)) return bad(s, No.BLOCK_OFF, name);
            }
        }
        return null;
    }

    /** Tab-completion: only words this list would take (WorldEdit offers its whole pattern language). */
    public static boolean suggests(String word, Predicate<String> known, Predicate<String> allowed) {
        String w = word.toLowerCase(Locale.ROOT);
        if (DIRECTIONS.contains(w) || MASK_WORDS.contains(w) || w.matches("\\d{1,3}") || w.equals("vert")) return true;
        if (TAG.matcher(w).matches()) return true;
        String part = w.substring(depthComma(w) + 1);
        var m = BLOCK.matcher(part.endsWith("[") ? part.substring(0, part.length() - 1) : part);
        if (!m.matches()) return false;
        String name = m.group(2).replace("minecraft:", "");
        return known.test(name) && allowed.test(name);
    }

    /** The last comma outside brackets; -1 = none. */
    private static int depthComma(String w) {
        int depth = 0;
        for (int i = w.length() - 1; i >= 0; i--) {
            char c = w.charAt(i);
            if (c == ']') depth++;
            else if (c == '[') depth--;
            else if (c == ',' && depth <= 0) return i;
        }
        return -1;
    }
}
