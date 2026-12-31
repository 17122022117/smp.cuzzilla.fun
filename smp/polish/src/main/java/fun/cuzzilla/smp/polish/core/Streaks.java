package fun.cuzzilla.smp.polish.core;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * KitPvP arena bookkeeping (docs/KITPVP-PLAN.md): kills, deaths, kill streaks, bounties and who to credit for a death.
 * Pure: the plugin feeds it events and the clock; it answers what to announce and reward. Persisted as plain records.
 * <p>
 * Credit rule: the player's direct killer, else whoever last hit them within {@code tagMillis} (knocked off a ledge,
 * burned, logged out mid-fight). A bounty is up while someone's streak is at least {@code bountyStart}; ending that
 * streak claims it.
 */
public final class Streaks {
    /** Lifetime numbers for the stats page, plus the live streak. */
    public static final class Record {
        public String name = "";
        public long kills, deaths, best, bounties, duelWins, duelLosses;
        public int streak;
        public Map<String, Long> kits = new HashMap<>();

        public String favouriteKit() {
            return kits.entrySet().stream().max(Map.Entry.<String, Long>comparingByValue().thenComparing(Map.Entry.comparingByKey()))
                    .map(Map.Entry::getKey).orElse("");
        }
    }

    /** What one death changed, for the plugin to announce/reward. killer null = nobody gets credit. */
    public record Outcome(UUID victim, UUID killer, int killerStreak, boolean announce, boolean bountyUp,
                          int bountyClaimed, int victimStreakLost) {
    }

    private record Tag(UUID by, long at) {
    }

    private final Map<UUID, Record> records = new LinkedHashMap<>();
    private final Map<UUID, Tag> tags = new HashMap<>();
    private final List<Integer> announceAt;
    private final int every, bountyStart;
    private final long tagMillis;

    /**
     * @param announceAt streak lengths that get a broadcast; past the last one, every {@code every} kills
     * @param bountyStart streak length that puts a bounty on someone (0 = no bounties)
     */
    public Streaks(List<Integer> announceAt, int every, int bountyStart, long tagMillis) {
        this.announceAt = List.copyOf(announceAt);
        this.every = Math.max(1, every);
        this.bountyStart = bountyStart;
        this.tagMillis = tagMillis;
    }

    public Record get(UUID id) {
        return records.computeIfAbsent(id, k -> new Record());
    }

    public Map<UUID, Record> all() {
        return records;
    }

    public void seen(UUID id, String name) {
        get(id).name = name;
    }

    /** A player hit another player (melee or projectile). Self-hits don't tag. */
    public void hit(UUID victim, UUID attacker, long now) {
        if (attacker != null && !attacker.equals(victim)) tags.put(victim, new Tag(attacker, now));
    }

    /** In a fight: hit by a player within the tag window (logging out now counts as a death). */
    public boolean tagged(UUID id, long now) {
        return lastAttacker(id, now) != null;
    }

    public UUID lastAttacker(UUID id, long now) {
        Tag t = tags.get(id);
        return t != null && now - t.at() <= tagMillis ? t.by() : null;
    }

    public boolean announces(int streak) {
        if (announceAt.contains(streak)) return true;
        int last = announceAt.isEmpty() ? 0 : announceAt.get(announceAt.size() - 1);
        return streak > last && (streak - last) % every == 0;
    }

    public boolean wanted(UUID id) {
        return bountyStart > 0 && get(id).streak >= bountyStart;
    }

    /** The current bounty on someone (their streak while wanted, else 0). */
    public int bounty(UUID id) {
        return wanted(id) ? get(id).streak : 0;
    }

    /**
     * A player died. {@code directKiller}: the player who landed the killing blow (null for falls, fire, logouts...).
     */
    public static final long REPEAT_MS = 5 * 60_000L;     // default; kitpvp.streaks.repeat-kill-minutes
    private long repeatMs = REPEAT_MS;

    /** 0 = every kill counts (the e2e tests have only two accounts to fight with). */
    public Streaks repeatWindow(long ms) {
        this.repeatMs = Math.max(0, ms);
        return this;
    }
    private final java.util.Map<String, Long> lastPair = new java.util.HashMap<>();

        public Outcome death(UUID victim, UUID directKiller, long now) {
        UUID killer = directKiller != null && !directKiller.equals(victim) ? directKiller : lastAttacker(victim, now);
        tags.remove(victim);
        Record v = get(victim);
        int lost = v.streak;
        int claimed = wanted(victim) ? lost : 0;
        v.deaths++;
        v.streak = 0;
        if (killer == null) return new Outcome(victim, null, 0, false, false, claimed, lost);   // claimed by nobody: lost
        // farming the same victim (an alt, a friend) pays nothing: one credited kill per pair per REPEAT_MS
        String pair = killer + ">" + victim;
        Long prev = lastPair.get(pair);
        if (prev != null && now - prev < repeatMs) return new Outcome(victim, killer, get(killer).streak, false, false, 0, lost);
        lastPair.put(pair, now);
        if (lastPair.size() > 4096) lastPair.values().removeIf(t -> now - t >= repeatMs);
        Record k = get(killer);
        boolean wasWanted = wanted(killer);
        k.kills++;
        k.streak++;
        k.best = Math.max(k.best, k.streak);
        if (claimed > 0) k.bounties++;
        return new Outcome(victim, killer, k.streak, announces(k.streak), !wasWanted && wanted(killer), claimed, lost);
    }

    public void usedKit(UUID id, String kit) {
        get(id).kits.merge(kit, 1L, Long::sum);
    }

    /** K/D for display: kills when there are no deaths yet. */
    public static double ratio(Record r) {
        return r.deaths == 0 ? r.kills : (double) r.kills / r.deaths;
    }
}
