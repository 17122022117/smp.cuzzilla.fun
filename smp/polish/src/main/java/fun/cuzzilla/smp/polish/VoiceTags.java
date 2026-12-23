package fun.cuzzilla.smp.polish;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.Team;

/**
 * The voice mark in the name tag (owner, 2026-12-09, Donut-SMP style): a mic after the name while someone talks, a struck
 * mic while they're muted or deafened. The game draws it as part of the name tag, so it moves with the player (the old
 * client-drawn icon above heads lagged). The gateway's voice relay says who talks with every positions post
 * (VoicePositions, ~5x a second). Glyphs: the client's built-in icon pack (client/icons), U+E103 mic, U+E104 struck mic.
 * <p>
 * TAB owns the scoreboard teams on every server (since 2026-12-23), so the mark is %smppolish_voice% in TAB's tagsuffix.
 * A server without TAB (none today; the fallback): a team per player on every scoreboard in use (the arenas give each
 * player their own sidebar board), suffix only.
 */
final class VoiceTags {
    static final String TEAM_PREFIX = "smpv.";
    private final Map<String, String> byName = new ConcurrentHashMap<>();
    /** What each scoreboard shows right now (name -> mark, "" = none), so only changes send team packets. */
    private final Map<Scoreboard, Map<String, String>> shown = new WeakHashMap<>();

    /** Replace everything with the gateway's answer ({name: "talking" | "muted"}); unknown values are ignored. */
    void update(JsonObject voice) {
        Map<String, String> next = new HashMap<>();
        for (Map.Entry<String, JsonElement> e : voice.entrySet()) {
            try {
                String m = e.getValue().getAsString();
                if (glyph(m) != null) next.put(e.getKey(), m);
            } catch (RuntimeException ignored) {
                // one odd value must not drop the rest
            }
        }
        byName.keySet().retainAll(next.keySet());
        byName.putAll(next);
    }

    String mark(Player p) {
        return byName.get(p.getName());
    }

    static String glyph(String mark) {
        if (mark == null) return null;
        return switch (mark) {
            case "talking" -> "";
            case "muted" -> "";
            default -> null;
        };
    }

    /** For TAB's tagsuffix (legacy hex colours): " " + coloured mic, or nothing. */
    static String placeholder(String mark) {
        String g = glyph(mark);
        if (g == null) return "";
        return ("talking".equals(mark) ? " &#8fd19e" : " &#9aa3a8") + g;
    }

    static Component suffix(String mark) {
        String g = glyph(mark);
        if (g == null) return Component.empty();
        return Component.space().append(Component.text(g, "talking".equals(mark) ? Brand.GLOW : Brand.IRON));
    }

    /** Servers without TAB: keep every scoreboard's per-player team suffix in step. Main thread. */
    void applyTeams(Iterable<? extends Player> online) {
        Set<Scoreboard> boards = new HashSet<>();
        boards.add(Bukkit.getScoreboardManager().getMainScoreboard());
        Map<String, String> want = new HashMap<>();
        for (Player p : online) {
            boards.add(p.getScoreboard());
            String m = mark(p);
            want.put(p.getName(), m == null ? "" : m);
        }
        for (Scoreboard sb : boards) {
            Map<String, String> has = shown.computeIfAbsent(sb, k -> new HashMap<>());
            for (Map.Entry<String, String> w : want.entrySet()) {
                if (w.getValue().equals(has.get(w.getKey()))) continue;
                Team t = sb.getTeam(TEAM_PREFIX + w.getKey());
                if (t == null) t = sb.registerNewTeam(TEAM_PREFIX + w.getKey());
                if (!t.hasEntry(w.getKey())) t.addEntry(w.getKey());
                t.suffix(suffix(w.getValue().isEmpty() ? null : w.getValue()));
                has.put(w.getKey(), w.getValue());
            }
            for (String gone : Set.copyOf(has.keySet())) {
                if (want.containsKey(gone)) continue;
                Team t = sb.getTeam(TEAM_PREFIX + gone);
                if (t != null) t.unregister();
                has.remove(gone);
            }
        }
    }
}
