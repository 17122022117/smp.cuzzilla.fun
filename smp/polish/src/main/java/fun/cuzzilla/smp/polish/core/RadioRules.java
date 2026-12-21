package fun.cuzzilla.smp.polish.core;

import java.util.Collection;
import java.util.List;
import java.util.TreeSet;

/**
 * Hand radios (owner 2026-12-21): pure rules, no Bukkit. Open channels 1-99; whoever holds a radio talks on its
 * channel, whoever carries one hears its channel (Radios has the why). The gateway does the routing; this only says
 * which channels a player is on.
 */
public final class RadioRules {
    public static final int MIN = 1, MAX = 99;
    /** Radios one player can listen to at once (four channels is plenty; caps what one client can make the relay send). */
    public static final int MAX_LISTEN = 4;

    private RadioRules() {
    }

    /** A stored channel made safe: anything odd (0, negative, 100+) becomes channel 1. */
    public static int clamp(int ch) {
        return ch < MIN || ch > MAX ? MIN : ch;
    }

    /** Tuning by delta wraps round the dial: 99 + 1 = 1, 3 - 10 = 92 (a real dial has no dead end). */
    public static int tune(int ch, int delta) {
        int span = MAX - MIN + 1;
        return Math.floorMod(clamp(ch) - MIN + delta, span) + MIN;
    }

    /**
     * Who talks: the radio in the main hand wins, else the off hand; 0 = no radio in either hand (or not allowed here).
     * {@code main}/{@code off} are the channels of the radios held there, 0 for none.
     */
    public static int transmit(boolean allowed, int main, int off) {
        if (!allowed) return 0;
        if (main > 0) return clamp(main);
        return off > 0 ? clamp(off) : 0;
    }

    /** What a player hears: every carried radio's channel, distinct, lowest first, at most MAX_LISTEN. */
    public static List<Integer> listen(boolean allowed, Collection<Integer> carried) {
        if (!allowed) return List.of();
        TreeSet<Integer> s = new TreeSet<>();
        for (Integer c : carried) if (c != null && c > 0) s.add(clamp(c));
        return s.stream().limit(MAX_LISTEN).toList();
    }
}
