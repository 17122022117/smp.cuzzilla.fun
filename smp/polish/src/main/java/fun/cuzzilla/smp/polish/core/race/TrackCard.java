package fun.cuzzilla.smp.polish.core.race;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * What a track's card in the race menu says (race/tracks/&lt;id&gt;.card.json, docs/DRIFT-PLAN.md § Race menu): one line of text, how hard it is
 * (1-3) and its place in the row. A track without the file gets a plain card at the end.
 */
public record TrackCard(String blurb, int difficulty, int order) {
    public static final TrackCard PLAIN = new TrackCard("", 0, Integer.MAX_VALUE);

    public static TrackCard parse(String json) {
        JsonObject o = JsonParser.parseString(json).getAsJsonObject();
        int d = o.has("difficulty") ? o.get("difficulty").getAsInt() : 0;
        if (d < 0 || d > 3) throw new IllegalArgumentException("difficulty " + d + " is not 1 to 3");
        return new TrackCard(o.has("blurb") ? o.get("blurb").getAsString() : "", d, o.has("order") ? o.get("order").getAsInt() : Integer.MAX_VALUE);
    }

    /** "●●○", or "" when nobody said. */
    public String dots() {
        return difficulty == 0 ? "" : "●".repeat(difficulty) + "○".repeat(3 - difficulty);
    }
}
