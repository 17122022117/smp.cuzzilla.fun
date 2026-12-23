package fun.cuzzilla.smp.polish.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Death recap (QoL batch 4 #16): the last {@link #WINDOW_MS} of damage a player took, summed by source.
 * A hit's amount is what it took off (after armour, capped at the health left), so the parts add up to the life lost.
 */
public final class DeathRecap {
    public static final long WINDOW_MS = 20_000;
    /** An attacker this recent still gets the kill when a fall, the void or lava finishes the job ("doomed by"). */
    public static final long DOOM_MS = 10_000;
    public static final int MAX_PARTS = 4;

    /** One hit. `living` = the source is a player or mob (it can kill), else a cause like "fall". `self` = own doing. */
    public record Hit(long at, String source, boolean living, boolean self, String weapon, double amount) {}

    public record Part(String source, boolean living, double amount, int hits, String weapon) {}

    /** how: "killed" (by a player or mob), "doomed" (finished by a fall/void after a hit), "self", "died" (a cause). */
    public record Recap(String how, String killer, String weapon, List<Part> parts, int moreSources, List<String> timeline) {}

    private DeathRecap() {}

    /** Hits older than the window are dropped (call before adding a hit, and on death). */
    public static void trim(List<Hit> hits, long now) {
        hits.removeIf(h -> now - h.at() > WINDOW_MS);
    }

    public static Recap build(List<Hit> all, long deathAt) {
        List<Hit> hits = new ArrayList<>();
        for (Hit h : all) if (deathAt - h.at() <= WINDOW_MS && h.at() <= deathAt) hits.add(h);
        if (hits.isEmpty()) return new Recap("died", null, null, List.of(), 0, List.of());
        Hit last = hits.get(hits.size() - 1);
        String how, killer, weapon;
        if (last.self()) {
            how = "self"; killer = null; weapon = last.weapon();
        } else if (last.living()) {
            how = "killed"; killer = last.source(); weapon = last.weapon();
        } else {
            Hit doom = null;
            for (int i = hits.size() - 2; i >= 0; i--) {
                Hit h = hits.get(i);
                if (h.living() && !h.self() && deathAt - h.at() <= DOOM_MS) { doom = h; break; }
            }
            if (doom != null) { how = "doomed"; killer = doom.source(); weapon = doom.weapon(); }
            else { how = "died"; killer = last.source(); weapon = null; }
        }
        Map<String, double[]> sum = new LinkedHashMap<>();        // source -> {amount, hits}
        Map<String, String> weapons = new LinkedHashMap<>();
        Map<String, Boolean> living = new LinkedHashMap<>();
        for (Hit h : hits) {
            double[] s = sum.computeIfAbsent(h.source(), k -> new double[2]);
            s[0] += h.amount();
            s[1]++;
            if (h.weapon() != null) weapons.put(h.source(), h.weapon());
            living.put(h.source(), h.living());
        }
        List<Part> parts = new ArrayList<>();
        for (var e : sum.entrySet())
            parts.add(new Part(e.getKey(), living.get(e.getKey()), e.getValue()[0], (int) e.getValue()[1], weapons.get(e.getKey())));
        parts.sort((a, b) -> Double.compare(b.amount(), a.amount()));
        int more = Math.max(0, parts.size() - MAX_PARTS);
        if (more > 0) parts = new ArrayList<>(parts.subList(0, MAX_PARTS));
        List<String> timeline = new ArrayList<>();
        for (Hit h : hits)
            timeline.add(String.format(Locale.ROOT, "-%.1fs  %s  %s%s", (deathAt - h.at()) / 1000.0, hearts(h.amount()),
                    h.source(), h.weapon() == null ? "" : " (" + h.weapon() + ")"));
        if (timeline.size() > 12) timeline = new ArrayList<>(timeline.subList(timeline.size() - 12, timeline.size()));
        return new Recap(how, killer, weapon, parts, more, timeline);
    }

    /** Damage as hearts, halves kept: 7 → "3.5♥", 8 → "4♥", tiny hits show as "0.5♥". */
    public static String hearts(double damage) {
        double h = Math.max(0.5, Math.round(damage) / 2.0);
        return (h == Math.floor(h) ? Integer.toString((int) h) : String.format(Locale.ROOT, "%.1f", h)) + "♥";
    }

    /** "14♥ Steve (5 hits, Diamond Sword)", "3♥ fall". */
    public static String part(Part p) {
        StringBuilder b = new StringBuilder(hearts(p.amount())).append(' ').append(p.source());
        List<String> extra = new ArrayList<>();
        if (p.hits() > 1) extra.add(p.hits() + " hits");
        if (p.weapon() != null) extra.add(p.weapon());
        if (!extra.isEmpty()) b.append(" (").append(String.join(", ", extra)).append(')');
        return b.toString();
    }
}
