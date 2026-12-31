package fun.cuzzilla.smp.polish.core;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * One 1v1 on the KitPvP arena (docs/KITPVP-PLAN.md § Duels): best of n rounds. Pure: the plugin tells it who went down or left and
 * calls {@link #tick} once a server tick; it answers what happens next.
 * <p>
 * Whoever goes down is only counted at the next tick: two in the same tick is a draw, whatever order the blows came in. After that
 * the round is over and nothing counts until the next one starts (an arrow still in the air changes nothing).
 */
public final class Duel {
    public enum Phase { READY, FIGHT, BREAK, OVER }

    /** What this tick brought. COUNT: {@link #count} seconds to go; ROUND_OVER: {@link #lastWinner} (null = a draw). */
    public enum Step { NONE, COUNT, GO, HURRY, ROUND_OVER, NEXT_ROUND, FINISHED }

    public record Rules(int bestOf, long readyMs, long roundMs, long breakMs) {
        public int toWin() { return bestOf / 2 + 1; }

        /** Draws are played again, but not for ever. */
        public int mostRounds() { return bestOf + 2; }
    }

    private static final long HURRY_MS = 10_000;

    public final UUID a, b;
    private final Rules rules;
    private final Set<UUID> down = new HashSet<>();
    private int winsA, winsB, round = 1, count;
    private boolean fought, forfeit, hurried, knocked;
    private double hurtA, hurtB;                                // health lost to the other one, over the whole duel
    private Phase phase = Phase.READY;
    private long until;
    private UUID lastWinner, winner;

    public Duel(UUID a, UUID b, Rules rules, long now) {
        if (a.equals(b)) throw new IllegalArgumentException("a duel needs two");
        this.a = a;
        this.b = b;
        this.rules = rules;
        ready(now);
    }

    private void ready(long now) {
        phase = Phase.READY;
        until = now + rules.readyMs();
        count = (int) Math.ceilDiv(rules.readyMs(), 1000L) + 1;
        down.clear();
        hurried = false;
    }

    public boolean has(UUID id) { return a.equals(id) || b.equals(id); }

    public UUID other(UUID id) { return a.equals(id) ? b : a; }

    public int wins(UUID id) { return a.equals(id) ? winsA : winsB; }

    public Phase phase() { return phase; }

    public int round() { return round; }

    public int count() { return count; }

    public UUID lastWinner() { return lastWinner; }

    /** Who won the duel; null while it runs, for a draw, and for one that was called off. */
    public UUID winner() { return winner; }

    /** Health a player has to have lost to the other one before leaving counts as losing. */
    public static final double REAL_FIGHT = 10;

    /**
     * It counts for the numbers and the weekly board: somebody won, and there was a real fight. A duel somebody left counts only if a
     * blow had already ended a round or the leaver had lost half their health to the other one. So two friends can't take turns leaving
     * for points, and leaving just before the last blow doesn't save anybody (owner, 12-30: the other one wins).
     */
    public boolean counts() {
        return phase == Phase.OVER && winner != null && (!forfeit || knocked || (a.equals(winner) ? hurtB : hurtA) >= REAL_FIGHT);
    }

    /** One of the two lost this much health to the other one. */
    public void hurt(UUID victim, double health) {
        if (phase != Phase.FIGHT || !(health > 0)) return;
        if (a.equals(victim)) hurtA += health;
        else if (b.equals(victim)) hurtB += health;
    }

    public boolean forfeited() { return forfeit; }

    /** Blows count now. A player who is already down this tick can still take the other one along. */
    public boolean fighting() { return phase == Phase.FIGHT; }

    public boolean isDown(UUID id) { return down.contains(id); }

    /** A deadly blow. True when it counts. */
    public boolean down(UUID id) { return phase == Phase.FIGHT && has(id) && down.add(id); }

    /**
     * Left the server or gave up: the other one wins, or nobody if no round had started yet. A duel that was already decided
     * (the break after the last round) stays decided.
     */
    public void leave(UUID id) {
        if (phase == Phase.OVER || !has(id)) return;
        phase = Phase.OVER;
        if (Math.max(winsA, winsB) >= rules.toWin()) {
            winner = winsA > winsB ? a : b;
            return;
        }
        forfeit = true;
        winner = fought ? other(id) : null;
    }

    /** Once a server tick, with what health each has (for a round that runs out of time). */
    public Step tick(long now, double healthA, double healthB) {
        switch (phase) {
            case READY -> {
                if (now >= until) {
                    phase = Phase.FIGHT;
                    until = now + rules.roundMs();
                    fought = true;
                    return Step.GO;
                }
                int left = (int) Math.ceilDiv(until - now, 1000L);
                if (left < count) {
                    count = left;
                    return Step.COUNT;
                }
            }
            case FIGHT -> {
                knocked |= !down.isEmpty();
                if (!down.isEmpty()) return roundOver(now, down.size() == 2 ? null : other(down.iterator().next()));
                if (now >= until) return roundOver(now, Math.abs(healthA - healthB) < 0.5 ? null : healthA > healthB ? a : b);
                if (!hurried && rules.roundMs() > HURRY_MS && until - now <= HURRY_MS) {
                    hurried = true;
                    return Step.HURRY;
                }
            }
            case BREAK -> {
                if (now < until) return Step.NONE;
                boolean last = round >= rules.mostRounds();
                if (Math.max(winsA, winsB) >= rules.toWin() || last) {
                    phase = Phase.OVER;
                    winner = winsA == winsB ? null : winsA > winsB ? a : b;
                    return Step.FINISHED;
                }
                round++;
                ready(now);
                return Step.NEXT_ROUND;
            }
            default -> { }
        }
        return Step.NONE;
    }

    private Step roundOver(long now, UUID who) {
        lastWinner = who;
        if (a.equals(who)) winsA++;
        else if (b.equals(who)) winsB++;
        phase = Phase.BREAK;
        until = now + rules.breakMs();
        return Step.ROUND_OVER;
    }

    /** Health points as hearts, halves rounded up: whoever still stands never shows 0. */
    public static String hearts(double health) {
        int halves = (int) Math.ceil(Math.max(0, health));
        return halves / 2 + (halves % 2 == 1 ? ".5" : "");
    }
}
