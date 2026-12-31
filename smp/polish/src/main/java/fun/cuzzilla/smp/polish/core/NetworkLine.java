package fun.cuzzilla.smp.polish.core;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * The tab list's network line (owner 2026-12-23), counts only, no names: "6 online: 3 smp · 1 kitpvp · 1 deathmatch · 1 brawl".
 * smp-return (Velocity) sends the counts per server (velocity-return NetworkCounts: byte 1, short n, n x (UTF name,
 * short count)); this decodes them and renders the line in TAB's legacy hex colours. Pure logic, unit-tested.
 */
public final class NetworkLine {
    public static final String TEXT = "&#e9ecef", IRON = "&#9aa3a8", MOSS = "&#4f7a52", GLOW = "&#8fd19e";

    private NetworkLine() {}

    /** Counts per Velocity server name, in the order sent; null for anything that isn't a version-1 message. */
    public static Map<String, Integer> decode(byte[] data) {
        if (data == null) return null;
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(data))) {
            if (in.readByte() != 1) return null;
            int n = in.readShort();
            if (n < 0 || n > 256) return null;
            Map<String, Integer> out = new LinkedHashMap<>();
            for (int i = 0; i < n; i++) {
                String name = in.readUTF();
                int count = in.readShort();
                out.put(name, Math.max(0, count));
            }
            return in.read() == -1 ? out : null;            // trailing bytes: not ours
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /**
     * The line. Servers in {@code order} come first in that order, any other server after them (alphabetical, raw
     * name); a server with nobody on it and every {@code hidden} one is left out. {@code self} (this server's Velocity
     * name) is drawn in the glow colour: "you are here".
     */
    public static String render(Map<String, Integer> counts, List<String> order, Map<String, String> labels,
                                Collection<String> hidden, String self) {
        List<String> names = new ArrayList<>();
        for (String s : order) if (counts.containsKey(s)) names.add(s);
        for (String s : new TreeMap<>(counts).keySet()) if (!names.contains(s)) names.add(s);
        int total = 0;
        List<String> parts = new ArrayList<>();
        for (String s : names) {
            int n = counts.get(s);
            if (n <= 0 || hidden.contains(s)) continue;
            total += n;
            String label = labels.getOrDefault(s, s);
            parts.add(TEXT + n + " " + (s.equals(self) ? GLOW : IRON) + label);
        }
        if (total == 0) return null;
        return TEXT + total + " " + IRON + "online: " + String.join("  " + MOSS + "·  ", parts);
    }

    /** No counts from Velocity (an old smp-return, or the first moment after joining): this server's own number. */
    public static String fallback(int here) {
        return TEXT + here + " " + IRON + "online";
    }

    /** The line for this moment: fresh counts rendered, else the fallback. */
    public static String line(Map<String, Integer> counts, long receivedAt, long now, long staleMs, List<String> order,
                              Map<String, String> labels, Set<String> hidden, String self, int here) {
        if (counts != null && now - receivedAt <= staleMs) {
            String l = render(counts, order, labels, hidden, self);
            if (l != null) return l;
        }
        return fallback(here);
    }
}
