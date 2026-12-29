package fun.cuzzilla.smp.polish.core;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Whose turn it is to be told something (docs/EXPLAIN-AUDIT.md § 5). Three kinds of one-time hints:
 * <ul>
 * <li>NOW answers what the player just did or stops a loss (a grave, a raid, the first car): always at once.</li>
 * <li>LATER is nice to know, and best at the moment it's about (a door, a chest): not in the first minutes after joining,
 *     and only when the last hint is a while ago.</li>
 * <li>TIP has no moment of its own (the vault, the mailbox): like LATER with a longer wait, so the ones that belong to a
 *     moment get theirs first.</li>
 * </ul>
 * There is no queue: a hint that isn't shown isn't marked as seen, and the next door asks again.
 */
public final class HintTurns {
    public enum Kind { NOW, LATER, TIP }

    private final Map<UUID, Long> joined = new HashMap<>(), last = new HashMap<>();

    public void joined(UUID who, long now) {
        joined.put(who, now);
        last.remove(who);
    }

    public void left(UUID who) {
        joined.remove(who);
        last.remove(who);
    }

    /** Something was shown: the next one that can wait does. */
    public void shown(UUID who, long now) { last.put(who, now); }

    public boolean turn(UUID who, Kind kind, long now, long quietMs, long gapMs, long tipGapMs) {
        if (kind == Kind.NOW) return true;
        if (now - joined.getOrDefault(who, now) < quietMs) return false;
        Long at = last.get(who);
        return at == null || now - at >= (kind == Kind.TIP ? tipGapMs : gapMs);
    }
}
