package fun.cuzzilla.smp.polish.core;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Season 0 landmarks from the old server's Essentials warps. Warps that share a base name (creeperfarmv2,
 * creeperfarmv2_1 ... _7; bamboocity, bamboocity2 ...) AND sit close together become one landmark at the first-set
 * one; everything else stays separate. Pure: the plugin feeds parsed warp files in.
 */
public final class Landmarks {
    private Landmarks() {}

    public record Warp(String name, String world, double x, double y, double z, float yaw, float pitch, String owner) {}

    /** One label + destination; {@code names} are every warp name merged into it (all usable with /museum). */
    public record Landmark(String label, Warp at, List<String> names) {}

    /** "creeperfarmv2_3" → "creeperfarmv2", "bamboocity002" → "bamboocity", "bastionh001" → "bastionh". */
    public static String base(String name) {
        String n = name.toLowerCase(Locale.ROOT).replaceAll("[_\\-\\s]+\\d*$", "");
        String stripped = n.replaceAll("\\d+$", "");
        // keep digits that are part of the name itself, e.g. "creeperfarmv2" (letter right before them is a 'v')
        if (stripped.endsWith("v") && !stripped.equals(n)) return n;
        return stripped.isEmpty() ? n : stripped;
    }

    public static List<Landmark> group(List<Warp> warps, double radius) {
        List<Warp> sorted = new ArrayList<>(warps);
        sorted.sort(Comparator.comparing((Warp w) -> w.name().length()).thenComparing(Warp::name));
        Map<Warp, List<String>> groups = new LinkedHashMap<>();
        for (Warp w : sorted) {
            Warp home = null;
            for (Warp g : groups.keySet())
                if (g.world().equals(w.world()) && base(g.name()).equals(base(w.name()))
                        && dist2(g, w) <= radius * radius) {
                    home = g;
                    break;
                }
            if (home == null) groups.put(w, new ArrayList<>(List.of(w.name())));
            else groups.get(home).add(w.name());
        }
        List<Landmark> out = new ArrayList<>();
        groups.forEach((w, names) -> out.add(new Landmark(names.size() > 1 ? base(w.name()) : w.name(), w, List.copyOf(names))));
        out.sort(Comparator.comparing(Landmark::label));
        return out;
    }

    private static double dist2(Warp a, Warp b) {
        double dx = a.x() - b.x(), dz = a.z() - b.z();
        return dx * dx + dz * dz;
    }

    /** Case-insensitive lookup of a landmark by any of its warp names or its label. */
    public static Landmark find(List<Landmark> all, String name) {
        String n = name.toLowerCase(Locale.ROOT);
        for (Landmark l : all) {
            if (l.label().equalsIgnoreCase(n)) return l;
            for (String w : l.names()) if (w.equalsIgnoreCase(n)) return l;
        }
        return null;
    }
}
