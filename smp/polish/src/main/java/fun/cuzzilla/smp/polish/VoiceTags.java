package fun.cuzzilla.smp.polish;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.Team;

/**
 * Who is talking / muted right now, by the gateway's voice relay (it answers every positions post, ~5x a second; talking =
 * says so AND audio flowed, muted covers deafened). Radios use it for "who holds the channel".
 * <p>
 * The mic beside a name tag is drawn by each player's own client since 2026-12-23 (overlay SmpVoiceTags: a pixel icon
 * next to the tag, in the game's name-tag pass, owner: "beside the name, not inside it"). It used to be a glyph in the
 * name itself (TAB tagsuffix %smppolish_voice%, or a team suffix per player on servers without TAB), so it also showed
 * in chat. Nothing of it is in the name any more; {@link #removeOldTeams} clears the old teams a saved scoreboard kept.
 */
final class VoiceTags {
    /** The old per-player teams' prefix (servers without TAB, until 2026-12-23). */
    static final String TEAM_PREFIX = "smpv.";
    private static final List<String> MARKS = List.of("talking", "muted");
    private final Map<String, String> byName = new ConcurrentHashMap<>();

    /** Replace everything with the gateway's answer ({name: "talking" | "muted"}); unknown values are ignored. */
    void update(JsonObject voice) {
        Map<String, String> next = new HashMap<>();
        for (Map.Entry<String, JsonElement> e : voice.entrySet()) {
            try {
                String m = e.getValue().getAsString();
                if (MARKS.contains(m)) next.put(e.getKey(), m);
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

    /** The main scoreboard is saved with the world: drop the old mic teams once (main thread). Returns how many. */
    static int removeOldTeams(Scoreboard sb) {
        int n = 0;
        for (Team t : List.copyOf(sb.getTeams())) {
            if (t.getName().startsWith(TEAM_PREFIX)) {
                t.unregister();
                n++;
            }
        }
        return n;
    }

    static void removeOldTeams() {
        if (Bukkit.getScoreboardManager() != null) removeOldTeams(Bukkit.getScoreboardManager().getMainScoreboard());
    }
}
