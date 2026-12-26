package fun.cuzzilla.smp.polish.core.plot;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Who owns which plot and who may build there. Changed on the main thread only; the questions (WorldEdit asks them from
 * its own threads) read one immutable copy, so an answer is never half of a change. A plot, once claimed, stays its owner's.
 */
public final class PlotBook {
    public static final int EACH = 2, MAX_FRIENDS = 16;

    public record Plot(PlotGrid.Cell cell, UUID owner, Map<UUID, String> friends) {
        public Plot {
            friends = Map.copyOf(friends);
        }
        public boolean mayBuild(UUID who) { return owner.equals(who) || friends.containsKey(who); }
    }

    private record Pages(Map<PlotGrid.Cell, Plot> plots, Map<UUID, List<Plot>> byOwner, Map<UUID, String> names) {}

    private volatile Pages now = new Pages(Map.of(), Map.of(), Map.of());
    private int next;

    // ------------------------------------------------------------------ questions (any thread)
    public Plot at(int x, int z) {
        PlotGrid.Cell c = PlotGrid.at(x, z);
        return c == null ? null : now.plots.get(c);
    }

    public Plot get(PlotGrid.Cell c) { return now.plots.get(c); }

    public boolean mayBuild(UUID who, int x, int z) {
        Plot p = at(x, z);
        return p != null && p.mayBuild(who);
    }

    /** Oldest first: "home" is the first, "home 2" the second. */
    public List<Plot> of(UUID owner) { return now.byOwner.getOrDefault(owner, List.of()); }

    /** Every plot they may build on: their own, then the ones they were added to. */
    public List<Plot> buildable(UUID who) {
        List<Plot> out = new ArrayList<>(of(who));
        for (Plot p : now.plots.values()) if (!p.owner.equals(who) && p.friends.containsKey(who)) out.add(p);
        return out;
    }

    public Collection<Plot> all() { return now.plots.values(); }

    public String name(UUID who) { return now.names.getOrDefault(who, "?"); }

    /** Someone who has been here, by name (any case); null = never seen. */
    public UUID find(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        for (Map.Entry<UUID, String> e : now.names.entrySet()) if (e.getValue().toLowerCase(Locale.ROOT).equals(n)) return e.getKey();
        return null;
    }

    // ------------------------------------------------------------------ changes (main thread)
    /** They are here under this name; true when that is news. The name is theirs alone from now on. */
    public boolean seen(UUID who, String name) {
        if (name.equals(now.names.get(who))) return false;
        Map<UUID, String> names = new HashMap<>(now.names);
        names.values().removeIf(v -> v.equalsIgnoreCase(name));
        names.put(who, name);
        now = new Pages(now.plots, now.byOwner, Map.copyOf(names));
        return true;
    }

    /** The next free square; null = they have {@link #EACH} already. */
    public Plot claim(UUID owner) {
        if (of(owner).size() >= EACH) return null;
        while (now.plots.containsKey(PlotGrid.nth(next))) next++;
        Plot p = new Plot(PlotGrid.nth(next++), owner, Map.of());
        put(p);
        return p;
    }

    public enum Change { DONE, NO_PLOT, YOURSELF, ALREADY, NOT_ADDED, FULL }

    /** A friend may build on all of the owner's plots (one list per player: nobody has to remember which plot). */
    public Change add(UUID owner, UUID friend, String name) {
        List<Plot> mine = of(owner);
        if (mine.isEmpty()) return Change.NO_PLOT;
        if (owner.equals(friend)) return Change.YOURSELF;
        if (mine.getFirst().friends.containsKey(friend)) return Change.ALREADY;
        if (mine.getFirst().friends.size() >= MAX_FRIENDS) return Change.FULL;
        for (Plot p : mine) {
            Map<UUID, String> f = new HashMap<>(p.friends);
            f.put(friend, name);
            put(new Plot(p.cell, owner, f));
        }
        return Change.DONE;
    }

    public Change remove(UUID owner, UUID friend) {
        List<Plot> mine = of(owner);
        if (mine.isEmpty() || !mine.getFirst().friends.containsKey(friend)) return Change.NOT_ADDED;
        for (Plot p : mine) {
            Map<UUID, String> f = new HashMap<>(p.friends);
            f.remove(friend);
            put(new Plot(p.cell, owner, f));
        }
        return Change.DONE;
    }

    /** A second plot starts with the first one's friends. */
    public Plot claimLikeFirst(UUID owner) {
        List<Plot> before = of(owner);
        Plot p = claim(owner);
        if (p == null || before.isEmpty() || before.getFirst().friends.isEmpty()) return p;
        p = new Plot(p.cell, owner, before.getFirst().friends);
        put(p);
        return p;
    }

    private void put(Plot p) {
        Map<PlotGrid.Cell, Plot> plots = new LinkedHashMap<>(now.plots);
        plots.put(p.cell, p);                       // (an existing key keeps its place: oldest first)
        publish(plots, now.names);
    }

    private void publish(Map<PlotGrid.Cell, Plot> plots, Map<UUID, String> names) {
        Map<UUID, List<Plot>> by = new HashMap<>();
        for (Plot p : plots.values()) by.computeIfAbsent(p.owner, u -> new ArrayList<>()).add(p);
        by.replaceAll((u, l) -> List.copyOf(l));
        now = new Pages(java.util.Collections.unmodifiableMap(plots), by, names);
    }

    // ------------------------------------------------------------------ the file (plots.json)
    public String write() {
        JsonObject o = new JsonObject();
        o.addProperty("size", PlotGrid.SIZE);
        o.addProperty("road", PlotGrid.ROAD);
        JsonObject names = new JsonObject();
        now.names.forEach((u, n) -> names.addProperty(u.toString(), n));
        o.add("names", names);
        JsonArray plots = new JsonArray();
        for (Plot p : now.plots.values()) {
            JsonObject j = new JsonObject();
            j.addProperty("x", p.cell.x());
            j.addProperty("z", p.cell.z());
            j.addProperty("owner", p.owner.toString());
            JsonObject f = new JsonObject();
            p.friends.forEach((u, n) -> f.addProperty(u.toString(), n));
            j.add("friends", f);
            plots.add(j);
        }
        o.add("plots", plots);
        return o.toString();
    }

    /** Throws on anything odd: a damaged list must stop the server from handing out taken plots, never start empty. */
    public static PlotBook read(String json) {
        JsonObject o = JsonParser.parseString(json).getAsJsonObject();
        if (o.get("size").getAsInt() != PlotGrid.SIZE || o.get("road").getAsInt() != PlotGrid.ROAD)
            throw new IllegalStateException("plots.json was made for another plot size");
        PlotBook b = new PlotBook();
        Map<UUID, String> names = names(o.getAsJsonObject("names"));
        Map<PlotGrid.Cell, Plot> plots = new LinkedHashMap<>();
        for (JsonElement e : o.getAsJsonArray("plots")) {
            JsonObject j = e.getAsJsonObject();
            Plot p = new Plot(new PlotGrid.Cell(j.get("x").getAsInt(), j.get("z").getAsInt()),
                    UUID.fromString(j.get("owner").getAsString()), names(j.getAsJsonObject("friends")));
            if (plots.put(p.cell, p) != null) throw new IllegalStateException("two owners for plot " + p.cell);
        }
        b.publish(plots, Map.copyOf(names));
        return b;
    }

    private static Map<UUID, String> names(JsonObject o) {
        Map<UUID, String> m = new HashMap<>();
        for (Map.Entry<String, JsonElement> e : o.entrySet()) m.put(UUID.fromString(e.getKey()), e.getValue().getAsString());
        return m;
    }
}
