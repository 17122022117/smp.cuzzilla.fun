package fun.cuzzilla.smp.polish.core;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * What counts (docs/COUNTERS.md § Fair): the one gate in front of every counter, record and title, so a new feature can't
 * forget a rule. The caller brings the facts, this says yes or why not; "why not" is for tests and logs, players are
 * never told. Pure.
 */
public final class FairRules {
    public enum Verdict {
        OK, AFK, MODE, WORLD, UNNATURAL, FARM, SELF, FRIENDS, NEW_VICTIM, VICTIM_AFK, SAME_ADDRESS, AGAIN;

        public boolean ok() { return this == OK; }
    }

    public static final long MINUTE = 60_000, HOUR = 60 * MINUTE, DAY = 24 * HOUR;
    /** Clean mob kills an hour; the same victim: this long apart, this often a day; a victim's play this season. */
    public static final int MOBS_AN_HOUR = 300, SAME_A_DAY = 3;
    public static final long SAME_APART = 10 * MINUTE, VICTIM_PLAYED = 2 * HOUR;

    private FairRules() {}

    /** Whoever does something. {@code season}: in a season world of the smp itself (not the test plot, a side server, the museum). */
    public record Doer(boolean season, boolean survival, boolean afk) {}

    public static Verdict doer(Doer d) {
        if (!d.season()) return Verdict.WORLD;
        if (!d.survival()) return Verdict.MODE;
        return d.afk() ? Verdict.AFK : Verdict.OK;
    }

    /** {@code friendsUntil}: when their friendship ended (0: never were); {@code played}: ms this season. */
    public record Victim(boolean self, boolean friends, long friendsUntil, long played, boolean afk, boolean sameAddress) {}

    /** Counts one mob or player kill when it is fair, and remembers it for the limits. Lives as long as the server runs. */
    public static final class Kills {
        private record Hour(long from, int n) {}
        private record Pair(UUID by, UUID victim) {}
        private record Same(long last, long day, int n) {}

        private final Map<UUID, Hour> mobs = new HashMap<>();
        private final Map<Pair, Same> players = new HashMap<>();

        /** {@code natural}: spawned by the world itself, not a spawner, an egg, breeding, a split or a plugin. */
        public Verdict mob(UUID by, Doer d, boolean natural, long now) {
            Verdict v = doer(d);
            if (!v.ok()) return v;
            if (!natural) return Verdict.UNNATURAL;
            Hour h = mobs.get(by);
            if (h == null || now - h.from() >= HOUR) h = new Hour(now, 0);
            if (h.n() >= MOBS_AN_HOUR) return Verdict.FARM;
            mobs.put(by, new Hour(h.from(), h.n() + 1));
            return Verdict.OK;
        }

        /** {@code today}: {@link Days#day}. */
        public Verdict player(UUID by, UUID victim, Doer d, Victim x, long now, long today) {
            Verdict v = doer(d);
            if (!v.ok()) return v;
            if (x.self()) return Verdict.SELF;
            if (x.friends() || x.friendsUntil() > 0 && now - x.friendsUntil() < DAY) return Verdict.FRIENDS;
            if (x.sameAddress()) return Verdict.SAME_ADDRESS;
            if (x.afk()) return Verdict.VICTIM_AFK;
            if (x.played() < VICTIM_PLAYED) return Verdict.NEW_VICTIM;
            Pair p = new Pair(by, victim);
            Same s = players.get(p);
            if (s != null && now - s.last() < SAME_APART) return Verdict.AGAIN;
            int n = s == null || s.day() != today ? 0 : s.n();
            if (n >= SAME_A_DAY) return Verdict.AGAIN;
            players.put(p, new Same(now, today, n + 1));
            return Verdict.OK;
        }
    }
}
