package fun.cuzzilla.smp.polish.core;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * When a base alarm goes off (docs/BASE-PROTECTION.md § 3b). Pure: the clock comes in with every call. Four rules:
 * <ul>
 * <li><b>Passing through isn't visiting.</b> A stranger counts once they have spent {@code foot} on the land; {@code ride} while
 *     they sit in something or glide.</li>
 * <li><b>Shops are for strangers.</b> Next to a shop no time counts, and in a base with one they get {@code shop} for the way
 *     there and back. Only who looks around longer than that is reported.</li>
 * <li><b>Once per visit.</b> A visit ends when they were outside for {@code away}: hopping over the border, relogging or dying
 *     doesn't start a new one, so nobody is reported twice within that time.</li>
 * <li><b>One message at a time.</b> At most one every {@code gap}: whoever comes in between is in the next one, as a number.
 *     After {@code perHour} of them no more go out by Discord for a while.</li>
 * </ul>
 */
public final class AlarmWatch {
    /** All in ms. */
    public record Config(long foot, long ride, long shop, long away, long gap, int perHour) { }

    /** Tell them now: how many people, and whether it may go out by Discord. */
    public record Alert(int people, boolean dm) { }

    /** Looked at twice a second; a longer hole than this is a stalled server, not somebody's time on the land. */
    private static final long STEP = 2000;
    private static final long HOUR = 3_600_000;

    private static final class Visit {
        boolean inside, told, atShop;
        long seen, loose;
    }

    private static final class Land {
        final Map<UUID, Visit> visits = new HashMap<>();
        final Deque<Long> sent = new ArrayDeque<>();
        long last;
        boolean any;
        int waiting;
    }

    private final Map<UUID, Land> lands = new HashMap<>();

    private Land land(UUID owner) { return lands.computeIfAbsent(owner, k -> new Land()); }

    private static Visit visit(Land l, UUID who, long now, long away) {
        Visit v = l.visits.get(who);
        if (v == null || !v.inside && now - v.seen >= away) l.visits.put(who, v = new Visit());
        return v;
    }

    /**
     * This stranger is on the land right now.
     *
     * @param atShop next to a shop
     * @param shops  there is a shop on this land
     * @param rides  sits in or on something, or glides
     * @return true when this makes them somebody to report (once per visit)
     */
    public boolean seen(UUID owner, UUID who, long now, boolean atShop, boolean shops, boolean rides, Config c) {
        Land l = land(owner);
        l.visits.values().removeIf(x -> !x.inside && now - x.seen >= c.away());
        Visit v = visit(l, who, now, c.away());
        if (v.inside && !atShop) v.loose += Math.min(STEP, Math.max(0, now - v.seen));
        v.inside = true;
        v.atShop = atShop;
        v.seen = now;
        if (v.told || atShop || v.loose < (shops ? Math.max(c.shop(), c.foot()) : rides ? c.ride() : c.foot())) return false;
        v.told = true;
        l.waiting++;
        return true;
    }

    /** They are off the land (walked out, logged off, teleported). */
    public void left(UUID owner, UUID who, long now) {
        Land l = lands.get(owner);
        Visit v = l == null ? null : l.visits.get(who);
        if (v == null || !v.inside) return;
        v.inside = false;
        v.seen = now;
    }

    /** A raid is on, and that has an alarm of its own: this raider is known, and nothing is left to say. */
    public void raid(UUID owner, UUID who, long now, Config c) {
        Land l = land(owner);
        Visit v = visit(l, who, now, c.away());
        v.inside = v.told = true;
        v.atShop = false;
        v.seen = now;
        l.waiting = 0;
    }

    /** Does the alarm show this stranger to the owner's side? The same people it reports, while they are there, and never next to a shop:
     *  a customer is left alone in both ways. */
    public boolean shows(UUID owner, UUID who) {
        Land l = lands.get(owner);
        Visit v = l == null ? null : l.visits.get(who);
        return v != null && v.inside && v.told && !v.atShop;
    }

    /** What there is to tell about this base now, or null. */
    public Alert due(UUID owner, long now, Config c) {
        Land l = lands.get(owner);
        if (l == null || l.waiting == 0 || l.any && now - l.last < c.gap()) return null;
        while (!l.sent.isEmpty() && now - l.sent.peek() >= HOUR) l.sent.poll();
        boolean dm = l.sent.size() < c.perHour();
        if (dm) l.sent.add(now);
        int n = l.waiting;
        l.waiting = 0;
        l.any = true;
        l.last = now;
        return new Alert(n, dm);
    }

    /** People nobody was told of yet. */
    public int waiting(UUID owner) { return lands.containsKey(owner) ? lands.get(owner).waiting : 0; }

    /** Switched off, moved or gone: nothing is left to say. Who was reported stays known, so switching it off and on reports
     *  nobody twice. */
    public void hush(UUID owner) {
        Land l = lands.get(owner);
        if (l != null) l.waiting = 0;
    }

    public void clear() { lands.clear(); }
}
