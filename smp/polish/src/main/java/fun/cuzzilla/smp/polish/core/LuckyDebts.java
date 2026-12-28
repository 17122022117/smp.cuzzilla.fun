package fun.cuzzilla.smp.polish.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * What opened lucky blocks still owe. The result is rolled when the block breaks, and from that moment it is owed: the
 * same write of lucky.yml that forgets the block holds the debt. It is paid once, when its opener is there to get it, and
 * only then does it leave the file. Leaving the server, dying, a server stop or a crash in between only make it wait.
 * <p>
 * After a crash the world can be older than the file. If the broken block is back in the world, nothing was opened:
 * {@link #blockIsBack} forgets the debt, or it would count twice.
 * <p>
 * Traps are owed like loot. The strip shows a trap coming before it lands (it has to), so leaving, hopping into a boat or
 * jumping off a cliff must gain nothing: a trap waits for as long as it takes until its opener stands on dry ground.
 */
public final class LuckyDebts {
    /** {@code block}: "world:x:y:z" of the block that was opened. */
    public record Debt(String id, UUID player, String name, String block, String pick) {}

    /** SPINNING: the show runs. DUE: over (or cut short), to be paid. */
    public enum Phase { SPINNING, DUE }

    public enum Pay { WAIT, AT_BLOCK, AT_PLAYER }

    /** Where the opener is, as far as paying goes. {@code near}: in the block's world and close to it. */
    public record Where(boolean here, boolean alive, boolean playWorld, boolean near, boolean standing) {
        public static final Where GONE = new Where(false, false, false, false, false);
    }

    private static final class Open {
        final Debt debt;
        Phase phase;
        /** Read from the file, not opened since the start: the block may be back. */
        boolean unchecked;
        /** The opener left in between: whatever comes, comes to them, not to the old place. */
        boolean left;

        Open(Debt debt, Phase phase, boolean unchecked) {
            this.debt = debt;
            this.phase = phase;
            this.unchecked = unchecked;
        }
    }

    private final Map<String, Open> open = new LinkedHashMap<>();

    /** From the file, at the start of the server. */
    public void load(Debt d) {
        Open o = new Open(d, Phase.DUE, true);
        o.left = true;
        open.put(d.id(), o);
    }

    public void opened(Debt d) {
        if (open.putIfAbsent(d.id(), new Open(d, Phase.SPINNING, false)) != null) throw new IllegalStateException("opened twice: " + d.id());
    }

    /** The show is over: it can be paid. */
    public void due(String id) {
        Open o = open.get(id);
        if (o != null) o.phase = Phase.DUE;
    }

    /** The opener left the server: their shows are cut, what they are owed waits. */
    public List<Debt> left(UUID player) {
        List<Debt> out = new ArrayList<>();
        for (Open o : open.values()) if (o.debt.player().equals(player)) {
            o.phase = Phase.DUE;
            o.left = true;
            out.add(o.debt);
        }
        return out;
    }

    /** The world came back with the block still in it: it was never opened. */
    public List<Debt> blockIsBack(String block) {
        List<Debt> out = new ArrayList<>();
        open.values().removeIf(o -> {
            if (!o.unchecked || !o.debt.block().equals(block)) return false;
            out.add(o.debt);
            return true;
        });
        return out;
    }

    /** The place was looked at after the start and the block is gone: the debt stands. */
    public void checked(String id) {
        Open o = open.get(id);
        if (o != null) o.unchecked = false;
    }

    public boolean unchecked(String id) {
        Open o = open.get(id);
        return o != null && o.unchecked;
    }

    /** What to do about a debt now. A debt read from the file is only paid once its place was looked at. */
    public Pay ask(String id, Where w) {
        Open o = open.get(id);
        if (o == null || o.phase != Phase.DUE || o.unchecked || !w.here() || !w.alive() || !w.playWorld()) return Pay.WAIT;
        boolean trap = LuckyTable.kind(outcome(o.debt.pick())) == LuckyTable.Kind.BAD;
        if (trap && !w.standing()) return Pay.WAIT;
        if (w.near() && !o.left) return Pay.AT_BLOCK;
        return w.standing() ? Pay.AT_PLAYER : Pay.WAIT;
    }

    /** Paid: true exactly once per debt. */
    public boolean paid(String id) {
        return open.remove(id) != null;
    }

    public boolean owes(UUID player) {
        return open.values().stream().anyMatch(o -> o.debt.player().equals(player));
    }

    /** Oldest first. */
    public List<Debt> all() {
        return open.values().stream().map(o -> o.debt).toList();
    }

    public Phase phase(String id) {
        Open o = open.get(id);
        return o == null ? null : o.phase;
    }

    public void clear() {
        open.clear();
    }

    /** "guns:parts" → "guns". */
    public static String outcome(String pick) {
        int c = pick.indexOf(':');
        return c < 0 ? pick : pick.substring(0, c);
    }
}
