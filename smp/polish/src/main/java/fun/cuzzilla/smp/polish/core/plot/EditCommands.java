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

    /**
     * {@code args}: one entry for every argument the command knows, "" where none was given ("//hollow glass" has no
     * thickness). {@code blocks}: the arguments that name blocks, for {@link #parts}. {@code usage} and {@code word}: for the
     * answer when {@code no} is set.
     */
    public record Parsed(Kind kind, String name, List<String> args, List<String> blocks, Set<Character> flags, No no, String usage, String word) {
        public boolean ok() { return no == null; }
        public int count(int i, int otherwise) { return args.get(i).isEmpty() ? otherwise : Integer.parseInt(args.get(i)); }
    }

    private enum Type { PATTERN, MASK, COUNT, RADII, DIR, COORD, ANGLE, WORD }

    /** One argument; {@code max} for COUNT and RADII; {@code words} for WORD (also allowed instead of the type's own form). */
    private record Arg(Type type, boolean optional, int max, Set<String> words) {}

    private record Spec(Kind kind, String name, String flags, String usage, List<Arg> args) {}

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
        put("/paste", Kind.HERE, "aos", "//paste [-a -o -s]");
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
        ALL.put("/mask", new Spec(Kind.SELECT, "/mask", "", "//mask [block to work on; nothing = everything]", List.of(o(Type.MASK))));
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
        if (s == null || typed.length() > MAX_LINE) return new Parsed(null, "", List.of(), List.of(), Set.of(), No.UNKNOWN, "", label);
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
        List<String> bound = new ArrayList<>(), blocks = new ArrayList<>();
        Parsed why = null;                          // what the first word that fitted nowhere did wrong
        for (Arg a : s.args) {
            if (next == args.size()) {
                if (!a.optional) return bad(s, No.USAGE, "");
                bound.add("");
                continue;
            }
            Parsed no = check(s, a, args.get(next), known, allowed);
            bound.add(no == null ? args.get(next) : "");
            if (no == null) {
                String w = args.get(next).startsWith("!") ? args.get(next).substring(1) : args.get(next);
                if ((a.type == Type.PATTERN || a.type == Type.MASK) && !MASK_WORDS.contains(w)) blocks.add(w);
                next++;
                why = null;
            } else if (!a.optional || no.no == No.NUMBER) return no;
            else if (why == null || why.no == No.USAGE) why = no;
        }
        if (next < args.size()) return why != null ? why : bad(s, No.USAGE, args.get(next));
        return new Parsed(s.kind, s.name, List.copyOf(bound), List.copyOf(blocks), Set.copyOf(flags), null, s.usage, "");
    }

    /** One block of a pattern or mask: {@code name} without "minecraft:", {@code states} without brackets, may be empty. */
    public record Part(double weight, boolean tag, String name, String states) {}

    /** A checked pattern or mask in pieces ({@code #solid} and the like, and a leading "!", are the caller's). */
    public static List<Part> parts(String word) {
        List<Part> out = new ArrayList<>();
        for (String p : split(word)) {
            double weight = 1;
            int pc = p.indexOf('%');
            if (pc >= 0) {
                weight = Double.parseDouble(p.substring(0, pc));
                p = p.substring(pc + 1);
            }
            boolean tag = p.startsWith("##");
            p = (tag ? p.substring(2) : p).replaceFirst("^minecraft:", "");
            int b = p.indexOf('[');
            out.add(new Part(weight, tag, b < 0 ? p : p.substring(0, b), b < 0 ? "" : p.substring(b + 1, p.length() - 1)));
        }
        return out;
    }

    /** At the commas that aren't inside brackets. */
    private static List<String> split(String w) {
        List<String> out = new ArrayList<>();
        int from = 0, depth = 0;
        for (int i = 0; i < w.length(); i++) {
            char c = w.charAt(i);
            if (c == '[') depth++;
            else if (c == ']') depth--;
            else if (c == ',' && depth == 0) {
                out.add(w.substring(from, i));
                from = i + 1;
            }
        }
        out.add(w.substring(from));
        return out;
    }

    private static Parsed bad(Spec s, No no, String word) {
        return new Parsed(s.kind, s.name, List.of(), List.of(), Set.of(), no, s.usage, word);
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
        for (String part : split(w)) {
            if (TAG.matcher(part).matches()) {
                if (mask && !part.contains("%")) continue;      // a tag can name a block that is turned off: masks only
                return bad(s, No.BLOCK, part);
            }
            var m = BLOCK.matcher(part);
            if (!m.matches() || mask && m.group(1) != null || m.group(1) != null && Double.parseDouble(m.group(1)) <= 0)
                return bad(s, No.BLOCK, part);
            String name = m.group(2).replace("minecraft:", "");
            if (!known.test(name)) return bad(s, No.BLOCK, name);
            if (!mask && !allowed.test(name)) return bad(s, No.BLOCK_OFF, name);
        }
        return null;
    }

    /**
     * Tab-completion for the last word of {@code rest} (everything after the command and its space): whole words, at most
     * {@link #MAX_OFFERS}. Only what {@link #parse} would take.
     */
    public static List<String> complete(String label, String rest, java.util.Collection<String> blocks) {
        Spec s = ALL.get(label);
        if (s == null || rest.length() > MAX_LINE) return List.of();
        String r = rest.toLowerCase(Locale.ROOT);
        String[] words = r.split("\\s+", -1);
        String w = words[words.length - 1];
        int at = 0;
        for (int i = 0; i < words.length - 1; i++) if (!words[i].isEmpty() && !words[i].matches("-[a-z]+")) at++;
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
        // the words before may have left optional arguments out: offer this place and every one behind it that could follow
        for (int i = at; i < s.args.size(); i++) {
            Arg a = s.args.get(i);
            if (a.type == Type.WORD || a.type == Type.COUNT) offer(out, w, a.words.contains("n") ? LONG_DIRECTIONS : a.words);
            if (a.type == Type.DIR) offer(out, w, LONG_DIRECTIONS);
            if (a.type == Type.ANGLE) offer(out, w, List.of("90", "180", "270"));
            if (a.type == Type.PATTERN || a.type == Type.MASK) offerBlocks(out, w, a.type == Type.MASK, blocks);
            if (!a.optional) break;
        }
        return List.copyOf(out);
    }

    public static final int MAX_OFFERS = 60;
    private static final List<String> LONG_DIRECTIONS = List.of("up", "down", "north", "south", "east", "west", "back", "left", "right");

    private static void offer(java.util.Collection<String> out, String w, java.util.Collection<String> words) {
        for (String x : new java.util.TreeSet<>(words)) if (x.startsWith(w) && out.size() < MAX_OFFERS) out.add(x);
    }

    private static void offerBlocks(java.util.Collection<String> out, String w, boolean mask, java.util.Collection<String> blocks) {
        if (mask) offer(out, w, MASK_WORDS);
        String part = split(w).getLast(), before = w.substring(0, w.length() - part.length());
        int name = Math.max(part.indexOf('%') + 1, mask && before.isEmpty() && part.startsWith("!") ? 1 : 0);
        before += part.substring(0, name);
        part = part.substring(name);
        if (part.isEmpty() && before.isEmpty() || part.contains("[")) return;      // (not the whole block list for nothing typed)
        for (String b : new java.util.TreeSet<>(blocks)) if (b.startsWith(part) && out.size() < MAX_OFFERS) out.add(before + b);
        for (String b : new java.util.TreeSet<>(blocks)) if (b.contains(part) && out.size() < MAX_OFFERS) out.add(before + b);
    }
}
