package fun.cuzzilla.smp.polish.core.race;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;

/** The hype line above the drift points: which text from which score on (docs/DRIFT-PLAN.md § On screen; config race.drift-points.lines). Pure. */
public final class DriftLines {
    public static final DriftLines NONE = new DriftLines(new TreeMap<>());

    /** The brand's green, when the config has no colour. */
    public static final int GLOW = 0x8FD19E;

    private final TreeMap<Long, String> lines;

    private DriftLines(TreeMap<Long, String> lines) {
        this.lines = lines;
    }

    /** Score → text, later layers over earlier ones (the public config, then the private ones). An empty text takes the line away; what is no score is told and left out. */
    public static DriftLines read(List<Map<String, String>> layers, Consumer<String> warn) {
        TreeMap<Long, String> all = new TreeMap<>();
        for (Map<String, String> layer : layers)
            for (var e : layer.entrySet()) {
                long from;
                try {
                    from = Long.parseLong(e.getKey());
                } catch (NumberFormatException x) {
                    from = -1;
                }
                if (from < 0) warn.accept("race.drift-points.lines: '" + e.getKey() + "' is no score, its line is left out");
                else if (e.getValue() == null || e.getValue().isBlank()) all.remove(from);
                else all.put(from, e.getValue().strip());
            }
        return new DriftLines(all);
    }

    /** Score → RGB from "#rrggbb", the second layer over the first; what is none is told and left out. */
    public static TreeMap<Long, Integer> colours(Map<String, String> pub, Map<String, String> own, Consumer<String> warn) {
        Map<String, String> all = new java.util.LinkedHashMap<>(pub);
        all.putAll(own);
        TreeMap<Long, Integer> out = new TreeMap<>();
        for (var e : all.entrySet())
            if (e.getKey().matches("\\d{1,12}") && e.getValue() != null && e.getValue().matches("#[0-9a-fA-F]{6}")) out.put(Long.parseLong(e.getKey()), Integer.parseInt(e.getValue().substring(1), 16));
            else warn.accept("race.drift-points.colours: '" + e.getKey() + ": " + e.getValue() + "' is no score with a #rrggbb colour, it is left out");
        return out;
    }

    /** Which of these scores' lines no private layer has in its own words. */
    public static List<Long> missing(List<Long> wanted, Map<String, String> pub, List<Map<String, String>> priv) {
        return wanted.stream().filter(n -> {
            String k = Long.toString(n);
            return priv.stream().map(l -> l.get(k)).allMatch(t -> t == null || t.isBlank() || t.equals(pub.get(k)));
        }).toList();
    }

    /** The line at this score (empty: none). */
    public String at(double score) {
        var e = lines.floorEntry((long) Math.max(0, score));
        return e == null ? "" : e.getValue();
    }

    /** The line while nobody slides. */
    public String start() {
        return at(0);
    }

    public Map<Long, String> all() {
        return java.util.Collections.unmodifiableMap(lines);
    }
}
