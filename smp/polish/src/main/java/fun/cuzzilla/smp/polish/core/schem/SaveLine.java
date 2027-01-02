package fun.cuzzilla.smp.polish.core.schem;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The decisions behind "save my build": who may, how big, one at a time per player, one being read at a time on the
 * server (the others wait in line). Ownership is asked when the save is ordered and again at every step until the file
 * leaves: a plot that changes hands halfway saves nothing. Main thread only.
 */
public final class SaveLine {
    /** The gateway's limits (schematics.py MAX_SIDE, MAX_VOLUME, MAX_UPLOAD), refused here before any block is read. */
    public static final int MAX_SIDE = 256;
    public static final int MAX_VOLUME = 2_097_152;
    public static final int MAX_FILE = 4 * 1024 * 1024;
    /** Between two saves of one player: a full-size one costs a second or two of CPU. */
    public static final long GAP_MS = 10_000;

    /** Why not: each is a message, "build-" + the name in lower case with dashes. */
    public enum No {
        BUSY, SLOW_DOWN, TOO_WIDE, TOO_BIG, NOT_YOURS,        // when ordered
        PLOT_CHANGED,                                         // on the way
        EMPTY, TOO_DETAILED, UNREADABLE;                      // what was read

        public String key() { return "build-" + name().toLowerCase(java.util.Locale.ROOT).replace('_', '-'); }
    }

    public enum Stage { WAITING, READING, SENDING }

    public static final class Order {
        public final UUID player;
        public final String world, name;
        public final BlockBox box;
        private Stage stage = Stage.WAITING;

        Order(UUID player, String world, BlockBox box, String name) {
            this.player = player;
            this.world = world;
            this.box = box;
            this.name = name;
        }

        public Stage stage() { return stage; }
    }

    /** Exactly one of the two is set. */
    public record Answer(Order order, No no) {}

    private final List<Order> line = new ArrayList<>();
    private final Map<UUID, Long> last = new HashMap<>();
    private PlotOwners owners;

    /** The plots of this server; null = none, saving is off. */
    public void owners(PlotOwners owners) { this.owners = owners; }
    public boolean open() { return owners != null; }

    public Answer ask(UUID player, String world, BlockBox box, String name, long now) {
        No no = fits(player, world, box);
        if (no != null) return new Answer(null, no);
        if (of(player) != null) return new Answer(null, No.BUSY);
        Long before = last.get(player);
        if (before != null && now - before < GAP_MS) return new Answer(null, No.SLOW_DOWN);
        last.values().removeIf(t -> now - t >= GAP_MS);
        last.put(player, now);
        Order o = new Order(player, world, box, name);
        line.add(o);
        return new Answer(o, null);
    }

    /** Could this box be saved at all? Asked before anyone types a name; null = yes. */
    public No fits(UUID player, String world, BlockBox box) {
        if (!mine(player, world, box)) return No.NOT_YOURS;
        if (box.sizeX() > MAX_SIDE || box.sizeY() > MAX_SIDE || box.sizeZ() > MAX_SIDE) return No.TOO_WIDE;
        return box.volume() > MAX_VOLUME ? No.TOO_BIG : null;
    }

    private boolean mine(UUID player, String world, BlockBox box) {
        return owners != null && owners.owns(player, world, box);
    }

    /** The order being read (the oldest one that hasn't left yet), or null. */
    public Order next() {
        for (Order o : line) if (o.stage != Stage.SENDING) {
            o.stage = Stage.READING;
            return o;
        }
        return null;
    }

    /** Still in line and still their plot? Ended here with PLOT_CHANGED if not; null = go on. */
    public No check(Order o) {
        if (mine(o.player, o.world, o.box)) return null;
        done(o);
        return No.PLOT_CHANGED;
    }

    /** False when it was dropped meanwhile (the player left). */
    public boolean alive(Order o) { return line.contains(o); }

    /** The last look before the file leaves. From here on, leaving the game doesn't stop it. */
    public No send(Order o) {
        No no = check(o);
        if (no == null) o.stage = Stage.SENDING;
        return no;
    }

    public void done(Order o) { line.remove(o); }

    /** The player left: a save that isn't on its way yet is dropped. */
    public void left(UUID player) {
        line.removeIf(o -> o.player.equals(player) && o.stage != Stage.SENDING);
    }

    private Order of(UUID player) {
        for (Order o : line) if (o.player.equals(player)) return o;
        return null;
    }

    public int size() { return line.size(); }
}
