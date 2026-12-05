package fun.cuzzilla.smp.polish.core;

import java.util.List;

/**
 * Anti-nuisance caps on player-written text (owner, batch 2). The vanilla client can't get near these; they stop
 * modified clients from writing huge signs/books (oversized books in a chest or shulker can make a chunk crash
 * clients or the server: "book banning").
 */
public final class TextLimits {
    private TextLimits() {}

    public static boolean signOk(List<String> lines, int maxPerLine) {
        if (lines.size() > 4) return false;
        for (String l : lines) if (l != null && l.length() > maxPerLine) return false;
        return true;
    }

    public static boolean bookOk(List<String> pages, int maxPages, int maxPerPage, int maxTotal) {
        if (pages.size() > maxPages) return false;
        long total = 0;
        for (String p : pages) {
            int n = p == null ? 0 : p.length();
            if (n > maxPerPage) return false;
            total += n;
        }
        return total <= maxTotal;
    }
}
