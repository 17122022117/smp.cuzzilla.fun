package fun.cuzzilla.smp.polish.core.race;

import java.util.HashMap;
import java.util.Map;

/**
 * "Sneak again to retire" in a running race, counted in PRESSES of the sneak key, never in dismount attempts: while
 * Shift is held the server tries to dismount the rider every tick, so one press arrives as a run of attempts (e2e
 * 2026-12-23: one press on our client asked AND retired in the same second). With the client's input known
 * ({@link #input}: PlayerInputEvent) a second press is a new key-down after the asking one. Without it (an exit sent
 * by the car protocol or the test bot), attempts closer than {@link #SAME_PRESS_MS} are one press. Pure.
 */
public final class LeaveAsk {
    /** Without input events: attempts closer than this are one press (a held key repeats every tick, 50 ms). */
    public static final long SAME_PRESS_MS = 250;
    /** The second press must come within this of the first. */
    public static final long AGAIN_MS = 2000;

    public enum Answer { ASK, SAME_PRESS, LEAVE }

    private static final class State {
        long askedAt = Long.MIN_VALUE, lastAttempt = Long.MIN_VALUE;
        int presses, askPress;
        boolean down, sawInput;
    }

    private final Map<Object, State> who = new HashMap<>();

    /** The sneak key went down or up (the client's input). */
    public void input(Object key, boolean sneak) {
        State s = who.computeIfAbsent(key, k -> new State());
        if (sneak && !s.down) s.presses++;
        s.down = sneak;
        s.sawInput = true;
    }

    /** One dismount attempt by {@code key} at {@code now} (ms). */
    public Answer attempt(Object key, long now) {
        State s = who.computeIfAbsent(key, k -> new State());
        boolean asked = s.askedAt != Long.MIN_VALUE && now - s.askedAt <= AGAIN_MS;
        boolean newPress;
        if (s.sawInput) {
            newPress = s.presses != s.askPress;
        } else {
            newPress = s.lastAttempt == Long.MIN_VALUE || now - s.lastAttempt >= SAME_PRESS_MS;
        }
        s.lastAttempt = now;
        if (asked && newPress) {
            s.askedAt = Long.MIN_VALUE;
            return Answer.LEAVE;
        }
        if (asked) return Answer.SAME_PRESS;
        if (!newPress && !s.sawInput) return Answer.SAME_PRESS;   // (still the same held press, after the window)
        s.askedAt = now;
        s.askPress = s.presses;
        return Answer.ASK;
    }

    public void forget(Object key) {
        who.remove(key);
    }
}
