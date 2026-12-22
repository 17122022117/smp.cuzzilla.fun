package fun.cuzzilla.smp.polish.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * What "/help &lt;whatever a friend typed&gt;" means. Page names are few (guns, social, lucky, ...) and nobody remembers
 * them: "/help gun", "/help mailbox", "/help radio", "/help deathmatch" used to answer "no help for that". Now: the page
 * with that name; else the page a config alias names; else a page whose name starts like it ("gun", "luck"); else the
 * lines, on the page that has the most of them, that mention the word (so "/help mailbox" answers with the mailbox
 * line, not a wall of text). Pure: no Bukkit.
 */
public final class HelpLookup {
    private HelpLookup() {
    }

    /** A page, and the lines of it to show (empty = the whole page). */
    public record Hit(String page, List<String> lines) {
        public boolean wholePage() {
            return lines.isEmpty();
        }
    }

    /** At most this many matching lines are shown for a word; more than that and the whole page is the better answer. */
    public static final int MAX_LINES = 3;

    /**
     * @param pages   page name → its lines, in the order of help.yml
     * @param aliases lower-case word → page name (config help.aliases), for words the pages don't contain
     * @param index   a page that only lists the other pages (never the answer to a word search); may be null
     * @return null when nothing fits
     */
    public static Hit find(Map<String, List<String>> pages, Map<String, String> aliases, String index, String typed) {
        String q = typed == null ? "" : typed.trim().toLowerCase(Locale.ROOT);
        while (q.startsWith("/")) q = q.substring(1);
        if (q.startsWith("help ")) q = q.substring(5).trim();
        if (q.isEmpty()) return null;
        String page = named(pages, q);
        if (page == null && aliases != null) {
            String a = aliases.get(q);
            if (a == null && q.endsWith("s")) a = aliases.get(q.substring(0, q.length() - 1));
            if (a != null) page = named(pages, a.toLowerCase(Locale.ROOT));
        }
        if (page == null && q.length() >= 3) {
            for (String name : pages.keySet()) {
                String n = name.toLowerCase(Locale.ROOT);
                if (n.startsWith(q) || q.startsWith(n)) { page = name; break; }      // "gun" → guns, "lucky blocks" → lucky
            }
        }
        if (page != null) return new Hit(page, List.of());
        if (q.length() < 3) return null;
        Hit best = null;
        // lines that explain first; a "/help x: ..." pointer line only when nothing explains the word
        for (boolean pointers : new boolean[] {false, true}) {
            for (String word : words(q)) {
                for (Map.Entry<String, List<String>> e : pages.entrySet()) {
                    if (e.getKey().equalsIgnoreCase(index)) continue;
                    List<String> lines = new ArrayList<>();
                    for (String l : e.getValue())
                        if (l.startsWith("/help ") == pointers && l.toLowerCase(Locale.ROOT).contains(word)) lines.add(l);
                    if (!lines.isEmpty() && (best == null || lines.size() > best.lines().size())) best = new Hit(e.getKey(), lines);
                }
                if (best != null) break;                                  // the whole phrase first, then its words
            }
            if (best != null) break;
        }
        if (best == null) return null;
        return best.lines().size() > MAX_LINES ? new Hit(best.page(), List.of()) : best;
    }

    private static String named(Map<String, List<String>> pages, String q) {
        for (String name : pages.keySet()) if (name.equalsIgnoreCase(q)) return name;
        return null;
    }

    /** The phrase itself, its singular ("mailboxes" → "mailbox", "radios" → "radio"), then each word of it (3+ letters). */
    private static List<String> words(String q) {
        List<String> out = new ArrayList<>();
        out.add(q);
        if (q.endsWith("es") && q.length() > 4) out.add(q.substring(0, q.length() - 2));
        if (q.endsWith("s") && q.length() > 3) out.add(q.substring(0, q.length() - 1));
        if (q.contains(" ")) for (String w : q.split("\\s+")) if (w.length() >= 3) out.add(w);
        return out;
    }
}
