package fun.cuzzilla.smp.polish.core.brawl;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** What everybody has done on the Brawl server, for the tab list and /stats. Practice alone counts for nothing. */
public final class Book {
    /** One player's line; the field names are the file's (brawl-stats.json). */
    public static final class Line {
        public String name = "";
        public int wins, fights, knockedOff, falls;
    }

    private final Map<UUID, Line> lines = new LinkedHashMap<>();
    private boolean dirty;

    public Map<UUID, Line> all() {
        return lines;
    }

    /** Never null; somebody new has zeros and isn't written down for looking. */
    public Line of(UUID id) {
        Line l = lines.get(id);
        return l == null ? new Line() : l;
    }

    public void count(UUID id, String name, Effect.What what) {
        Line l = lines.computeIfAbsent(id, k -> new Line());
        if (name != null && !name.isEmpty()) l.name = name;
        switch (what) {
            case FIGHT -> l.fights++;
            case WIN -> l.wins++;
            case FALL -> l.falls++;
            case KNOCKED_OFF -> l.knockedOff++;
        }
        dirty = true;
    }

    /** Something to save since the last call? */
    public boolean changed() {
        boolean d = dirty;
        dirty = false;
        return d;
    }
}
