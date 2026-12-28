package fun.cuzzilla.smp.polish.core;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * What a raid changed in a base, as lines in a file that only ever grows: every block as it was before a raider touched it.
 * The line is written before the block changes, so the blocks can always be put back, whichever chunks the server had saved
 * when it died. Pure: text in, blocks out. A last line without its end (the server died writing it) counts as not written:
 * that block hadn't changed yet.
 */
public final class SiegeLog {
    /** The base it is about. A list for a base that isn't there any more is worth nothing. */
    public record Head(UUID owner, String world, int x, int y, int z, long since) {}

    public record At(int x, int y, int z) {}

    public record Read(Head head, Map<At, String> blocks, int broken) {}

    private SiegeLog() {}

    public static String head(Head h) {
        return "base " + h.owner() + " " + h.x() + " " + h.y() + " " + h.z() + " " + h.since() + " " + h.world() + "\n";
    }

    /** This block was {@code data} before. */
    public static String was(At a, String data) { return "+ " + a.x() + " " + a.y() + " " + a.z() + " " + data + "\n"; }

    /** This block is its owner's business again. */
    public static String forget(At a) { return "- " + a.x() + " " + a.y() + " " + a.z() + "\n"; }

    /** Null head: not one of these files, or it died before its first line was there (nothing had changed yet). */
    public static Read read(String text) {
        Head head = null;
        Map<At, String> m = new LinkedHashMap<>();
        int broken = 0, from = 0;
        for (int end; (end = text.indexOf('\n', from)) >= 0; from = end + 1) {
            String l = text.substring(from, end);
            try {
                if (l.startsWith("base ")) {
                    String[] v = l.split(" ", 7);
                    head = new Head(UUID.fromString(v[1]), v[6], Integer.parseInt(v[2]), Integer.parseInt(v[3]), Integer.parseInt(v[4]), Long.parseLong(v[5]));
                    continue;
                }
                String[] v = l.split(" ", 5);
                At a = new At(Integer.parseInt(v[1]), Integer.parseInt(v[2]), Integer.parseInt(v[3]));
                if (v[0].equals("+") && !v[4].isEmpty()) m.putIfAbsent(a, v[4]);
                else if (v[0].equals("-")) m.remove(a);
                else broken++;
            } catch (RuntimeException e) {
                broken++;
            }
        }
        return new Read(head, m, broken);
    }
}
