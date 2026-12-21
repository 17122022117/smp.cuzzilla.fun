package fun.cuzzilla.smp.polish.core;

import java.util.Map;

/**
 * One reload's timeline (ms since it started): when rounds go in, when only the closing movement is left, when the gun
 * may fire again. The rules are TaCZ's (its reload scripts), the seconds come from gun-actions.yml. The SAME class runs
 * on the server (smp-polish core) and in the client's overlay, so both always agree: test_configs.py keeps the two
 * files identical. docs/GUNS-PLAN.md § Actions.
 *
 * A magazine goes in as a whole. A tube takes shells one by one (the M1014 two at a time), and a shot cuts it short:
 * what's in stays, the closing movement plays, then the gun fires.
 */
public final class ReloadPlan {
    public final long[] at;
    public final int[] rounds;
    /** From here only the closing movement is left (sprinting is fine again). */
    public final long finishing;
    public final long end;
    private final long ending;
    /** Loads shell by shell: a shot may cut it. */
    public final boolean tube;

    private ReloadPlan(long[] at, int[] rounds, long finishing, long ending, boolean tube) {
        this.at = at;
        this.rounds = rounds;
        this.finishing = finishing;
        this.ending = ending;
        this.end = finishing + ending;
        this.tube = tube;
    }

    /** times: seconds by name (tools/guns_pack.py reload_times). null = nothing to load. */
    public static ReloadPlan of(Map<String, Double> times, int mag, int cap, int reserve, int magLevel, boolean scoped) {
        int n = Math.min(cap - mag, reserve);
        if (n <= 0) return null;
        boolean empty = mag <= 0;
        if (!times.containsKey("loop")) {
            String pre = empty ? "empty_" : "", lvl = "_" + Math.max(0, Math.min(3, magLevel));
            return whole(n, ms(times, pre + "feed" + lvl), ms(times, pre + "cool" + lvl));
        }
        if (empty && !scoped && times.containsKey("clip_load")) {
            return whole(n, ms(times, "clip_load_feed"), ms(times, "clip_load"));      // the Kar98k's stripper clip
        }
        long intro = ms(times, empty ? "intro_empty" : "intro"), loop = ms(times, "loop"), feed = ms(times, "loop_feed");
        boolean chambers = empty && times.containsKey("intro_empty_feed");   // the empty intro drops one in the chamber
        long step = times.containsKey("loop_2") ? ms(times, "loop_2") : loop;
        int per = times.containsKey("loop_2") ? 2 : 1;
        int left = n - (chambers ? 1 : 0), loops = (left + per - 1) / per, first = chambers ? 1 : 0;
        long[] at = new long[first + loops];
        int[] rounds = new int[at.length];
        if (chambers) {
            at[0] = ms(times, "intro_empty_feed");
            rounds[0] = 1;
        }
        for (int i = 0; i < loops; i++) {
            at[first + i] = intro + feed + i * step;
            rounds[first + i] = Math.min(per, left - i * per);
        }
        long last = at[at.length - 1];
        // full: the last movement is played out; out of shells: straight to the closing movement
        long done = loops == 0 ? Math.max(intro, last) : reserve > n ? last - feed + loop : last;
        return new ReloadPlan(at, rounds, done, ms(times, "ending"), true);
    }

    private static ReloadPlan whole(int n, long feed, long end) {
        return new ReloadPlan(new long[] {feed}, new int[] {n}, feed, end - feed, false);
    }

    private static long ms(Map<String, Double> times, String key) {
        return Math.round(times.getOrDefault(key, 0.0) * 1000);
    }

    /** Cut short at `now` (a shot during a tube reload): nothing more goes in, the closing movement starts now. */
    public ReloadPlan cut(long now) {
        if (!tube || now >= finishing) return this;
        int k = 0;
        while (k < at.length && at[k] <= now) k++;
        return new ReloadPlan(java.util.Arrays.copyOf(at, k), java.util.Arrays.copyOf(rounds, k), now, ending, true);
    }
}
