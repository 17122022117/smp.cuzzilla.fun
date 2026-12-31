package fun.cuzzilla.smp.polish.core.race;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The go-live switches of racing, the plots and Brawl (operator env {@code RACE_LIVE}, {@code PLOTS_LIVE}, {@code BRAWL_LIVE}, off by default;
 * race/README.md, plots/README.md, brawl/README.md). Until one is on, nothing outside that server points at it: no Server Link, no /help line. Pure, so the off and on cases are unit-tested.
 */
public final class Live {
    /** {@code [[race:text]]}, {@code [[plots:text]]}, {@code [[brawl:text]]} in a help line: the text only while that server is live; {@code [[medals:text]]}: while race.medals is on; {@code [[duels:text]]}: kitpvp.duels.enabled. */
    private static final Pattern PART = Pattern.compile("\\[\\[(race|plots|brawl|medals|duels):(.*?)]]");

    private Live() {
    }

    /** The env value: "1", "true" or "yes" (any case) is on; anything else, or unset, is off. */
    public static boolean on(String env) {
        if (env == null) return false;
        String v = env.trim().toLowerCase(java.util.Locale.ROOT);
        return v.equals("1") || v.equals("true") || v.equals("yes");
    }

    /** A help line with the parts of the servers in {@code live} kept and the others' dropped. */
    public static String text(String line, Set<String> live) {
        Matcher m = PART.matcher(line);
        StringBuilder out = new StringBuilder();
        while (m.find()) m.appendReplacement(out, live.contains(m.group(1)) ? Matcher.quoteReplacement(m.group(2)) : "");
        m.appendTail(out);
        return out.toString();
    }

    /** Server Link entries: one marked {@code live: race} (or plots, brawl) only while that server is live. */
    public static List<Map<?, ?>> links(List<Map<?, ?>> entries, Set<String> live) {
        List<Map<?, ?>> out = new ArrayList<>();
        for (Map<?, ?> e : entries) if (e.get("live") == null || live.contains(String.valueOf(e.get("live")))) out.add(e);
        return out;
    }
}
