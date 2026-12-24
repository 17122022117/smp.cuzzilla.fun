package fun.cuzzilla.smp.polish.core.race;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Racing's one go-live switch (operator env {@code RACE_LIVE}, off by default; race/README.md). Until it is on, nothing
 * outside the race server points at racing: no Server Link, no /help line. Pure, so the off and on cases are unit-tested.
 */
public final class Live {
    /** {@code [[race:text]]} in a help line: the text only while racing is live. */
    private static final Pattern PART = Pattern.compile("\\[\\[race:(.*?)]]");

    private Live() {
    }

    /** The env value: "1", "true" or "yes" (any case) is on; anything else, or unset, is off. */
    public static boolean on(String env) {
        if (env == null) return false;
        String v = env.trim().toLowerCase(java.util.Locale.ROOT);
        return v.equals("1") || v.equals("true") || v.equals("yes");
    }

    /** A help line with its racing parts kept (live) or dropped (not yet). */
    public static String text(String line, boolean live) {
        Matcher m = PART.matcher(line);
        StringBuilder out = new StringBuilder();
        while (m.find()) m.appendReplacement(out, live ? Matcher.quoteReplacement(m.group(1)) : "");
        m.appendTail(out);
        return out.toString();
    }

    /** Server Link entries: one marked {@code live: race} only while racing is live. */
    public static List<Map<?, ?>> links(List<Map<?, ?>> entries, boolean live) {
        List<Map<?, ?>> out = new ArrayList<>();
        for (Map<?, ?> e : entries) if (live || !"race".equals(String.valueOf(e.get("live")))) out.add(e);
        return out;
    }
}
