package fun.cuzzilla.smp.polish.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One player's portal links (QoL batch 4 #2): arrival portal key → the portal they came from. At most {@link #MAX}
 * links, least recently used first out. Not thread-safe: used on the main thread only.
 */
public final class PortalLinks {
    public static final int MAX = 16;
    private final LinkedHashMap<String, String> links = new LinkedHashMap<>(16, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, String> e) { return size() > MAX; }
    };

    public void link(String arrival, String source) {
        if (arrival == null || source == null || arrival.equals(source)) return;
        links.put(arrival, source);
    }

    public String get(String arrival) { return links.get(arrival); }

    public void forget(String arrival) { links.remove(arrival); }

    public int size() { return links.size(); }

    /** "arrival>source" lines, oldest first (for the data file). */
    public List<String> lines() {
        List<String> out = new ArrayList<>();
        for (var e : links.entrySet()) out.add(e.getKey() + ">" + e.getValue());
        return out;
    }

    public static PortalLinks of(List<String> lines) {
        PortalLinks l = new PortalLinks();
        for (String s : lines) {
            int i = s == null ? -1 : s.indexOf('>');
            if (i <= 0 || i == s.length() - 1) continue;
            String a = s.substring(0, i), b = s.substring(i + 1);
            if (PortalFrame.Frame.parse(a) != null && PortalFrame.Frame.parse(b) != null) l.link(a, b);
        }
        return l;
    }
}
