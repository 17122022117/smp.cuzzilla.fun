package fun.cuzzilla.smp.polish.core.race;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Who drifts together on the shared copy of each drift map (docs/DRIFT-PLAN.md § Drift together): come and go any time, up to
 * {@code most} on a map; their best finished run since they came to the server; who has stood still too long; and when the others may
 * be told that somebody opened a map. Pure: seconds come from outside.
 */
public final class DriftTogether {
    /** Somebody on a map, for the list. {@code best}: 0 = no finished run yet. */
    public record There(String id, String name, double best) {
    }

    /** Joining: whether they are on it, and whether the others should hear of it. */
    public record Joined(boolean on, boolean tell) {
    }

    private static final class Driver {
        final String name;
        double active;

        Driver(String name, double now) {
            this.name = name;
            this.active = now;
        }
    }

    private final int most;
    private final double afk, quiet;
    /** Map → who is on it, in the order they came. */
    private final Map<String, Map<String, Driver>> on = new HashMap<>();
    private final Map<String, String> mapOf = new HashMap<>();
    /** Player → map → their best run. */
    private final Map<String, Map<String, Double>> best = new HashMap<>();
    private final Map<String, Double> told = new HashMap<>();

    /** {@code afk}: seconds without driving until the place is free again; {@code quiet}: a map isn't announced twice within that many. */
    public DriftTogether(int most, double afk, double quiet) {
        if (most < 1) throw new IllegalArgumentException("room for at least one");
        this.most = most;
        this.afk = afk;
        this.quiet = quiet;
    }

    public int most() {
        return most;
    }

    /** Onto this map (off any other). Full: they stay where they are. Someone on it already stays on it. */
    public Joined join(String map, String id, String name, double now) {
        Map<String, Driver> there = on.computeIfAbsent(map, k -> new LinkedHashMap<>());
        if (there.containsKey(id)) return new Joined(true, false);
        if (there.size() >= most) return new Joined(false, false);
        leave(id);
        boolean opens = there.isEmpty();
        there.put(id, new Driver(name, now));
        mapOf.put(id, map);
        Double last = told.get(map);
        boolean tell = opens && (last == null || now - last >= quiet);
        if (tell) told.put(map, now);
        return new Joined(true, tell);
    }

    /** Off the map; their best stays for when they come back. */
    public void leave(String id) {
        String map = mapOf.remove(id);
        if (map != null) on.get(map).remove(id);
    }

    /** Off the server: nothing of this session is kept. */
    public void quit(String id) {
        leave(id);
        best.remove(id);
    }

    public boolean full(String map) {
        return count(map) >= most;
    }

    public int count(String map) {
        return on.getOrDefault(map, Map.of()).size();
    }

    /** They drove (a pedal, the wheel): not away. */
    public void active(String id, double now) {
        String map = mapOf.get(id);
        if (map != null) on.get(map).get(id).active = now;
    }

    /** Everyone whose place is free again. */
    public List<String> away(double now) {
        List<String> out = new ArrayList<>();
        for (Map<String, Driver> there : on.values())
            there.forEach((id, d) -> {
                if (now - d.active >= afk) out.add(id);
            });
        return out;
    }

    /** A finished run that counts. */
    public void finished(String map, String id, double points) {
        best.computeIfAbsent(id, k -> new HashMap<>()).merge(map, points, Math::max);
    }

    /** Who is on it: the best run first, those without one after them in the order they came. */
    public List<There> there(String map) {
        List<There> out = new ArrayList<>();
        on.getOrDefault(map, Map.of()).forEach((id, d) -> out.add(new There(id, d.name, best.getOrDefault(id, Map.of()).getOrDefault(map, 0.0))));
        out.sort(Comparator.comparingDouble(t -> -t.best()));
        return out;
    }
}
