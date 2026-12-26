package fun.cuzzilla.smp.polish.core;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Who is friends with whom, and every rule about it (docs/FRIENDS-BASES-PLAN.md § 1-2). Pure: no Bukkit, the time comes in
 * with each call; Friends.java keeps it in friends.yml. Main thread only.
 * <ul>
 * <li>Friendship is mutual. A request waits {@link #REQUEST_MS}; a refused one blocks that asker for {@link #REFUSED_MS}
 *   (not the other way round); when both ask they are friends at once.</li>
 * <li>{@link #shielded}: friends can't hurt each other unless both switched friendly fire on. When the shield ends (the
 *   friendship did, or the second switch went on) it holds {@link #GRACE_MS} longer, so nobody can unfriend and hit in
 *   the same second. A pair that could already hurt each other gets no such time: ending the friendship is no way out
 *   of a fight both agreed to.</li>
 * <li>Friends of friends get nothing: every question here is about one pair.</li>
 * </ul>
 */
public final class FriendBook {
    public static final long REQUEST_MS = 7L * 24 * 3600_000, REFUSED_MS = 24L * 3600_000, GRACE_MS = 10_000;
    /** Unanswered requests one player may have out (each is one line at someone's login). */
    public static final int MAX_OUT = 20;

    public enum Result { ASKED, FRIENDS, ALREADY, PENDING, REFUSED, FULL, SELF, DENIED, WITHDRAWN, ENDED, NONE }

    /** A player's own switches. */
    public enum Switch { HIDE, FIRE, QUIET }

    /** What someone missed while offline, per other player: only the last thing counts. */
    public enum News { FRIENDS, ENDED }

    /** From one player to another (a request, a refusal). */
    public record Ask(UUID from, UUID to) {}

    /** Two players, in no order. */
    public record Pair(UUID a, UUID b) {
        public Pair {
            if (a.compareTo(b) > 0) {
                UUID t = a;
                a = b;
                b = t;
            }
        }
    }

    private final Map<UUID, Set<UUID>> friends = new HashMap<>();
    /** request -> when it was made. */
    private final Map<Ask, Long> requests = new LinkedHashMap<>();
    /** refused request -> until when that asker can't ask again. */
    private final Map<Ask, Long> refused = new HashMap<>();
    /** pair -> still shielded until. */
    private final Map<Pair, Long> grace = new HashMap<>();
    private final Map<Switch, Set<UUID>> switches = new HashMap<>();
    private final Map<UUID, Map<UUID, News>> news = new HashMap<>();

    public FriendBook() {
        for (Switch s : Switch.values()) switches.put(s, new HashSet<>());
    }

    // ------------------------------------------------------------------ questions

    public boolean areFriends(UUID a, UUID b) {
        return a != null && b != null && friends.getOrDefault(a, Set.of()).contains(b);
    }

    public Set<UUID> friendsOf(UUID a) {
        return Set.copyOf(friends.getOrDefault(a, Set.of()));
    }

    public boolean on(Switch s, UUID who) {
        return switches.get(s).contains(who);
    }

    /** Can't {@code by} hurt {@code victim} right now? The same both ways. */
    public boolean shielded(UUID victim, UUID by, long now) {
        if (victim == null || by == null || victim.equals(by)) return false;
        if (areFriends(victim, by) && !bothFire(victim, by)) return true;
        Long until = grace.get(new Pair(victim, by));
        return until != null && now < until;
    }

    /** Both switched friendly fire on (what holds once the grace is over). */
    public boolean bothFire(UUID a, UUID b) {
        return on(Switch.FIRE, a) && on(Switch.FIRE, b);
    }

    /** Open requests to this player: who -> when. */
    public Map<UUID, Long> incoming(UUID to, long now) {
        Map<UUID, Long> out = new LinkedHashMap<>();
        requests.forEach((r, at) -> { if (r.to().equals(to) && live(at, now)) out.put(r.from(), at); });
        return out;
    }

    /** Open requests of this player: to whom -> when. */
    public Map<UUID, Long> outgoing(UUID from, long now) {
        Map<UUID, Long> out = new LinkedHashMap<>();
        requests.forEach((r, at) -> { if (r.from().equals(from) && live(at, now)) out.put(r.to(), at); });
        return out;
    }

    /** How long until {@code from} may ask {@code to} again (0 = now). */
    public long refusedFor(UUID from, UUID to, long now) {
        Long until = refused.get(new Ask(from, to));
        return until == null ? 0 : Math.max(0, until - now);
    }

    private static boolean live(long at, long now) {
        return now - at < REQUEST_MS;
    }

    private boolean asked(UUID from, UUID to, long now) {
        Long at = requests.get(new Ask(from, to));
        return at != null && live(at, now);
    }

    // ------------------------------------------------------------------ changes

    public Result ask(UUID from, UUID to, long now) {
        if (from.equals(to)) return Result.SELF;
        if (areFriends(from, to)) return Result.ALREADY;
        if (asked(to, from, now)) {                     // both want it (even after an old refusal of theirs)
            befriend(from, to);
            return Result.FRIENDS;
        }
        if (refusedFor(from, to, now) > 0) return Result.REFUSED;
        if (asked(from, to, now)) return Result.PENDING;
        if (outgoing(from, now).size() >= MAX_OUT) return Result.FULL;
        requests.put(new Ask(from, to), now);
        return Result.ASKED;
    }

    public Result accept(UUID to, UUID from, long now) {
        if (areFriends(to, from)) return Result.ALREADY;
        if (!asked(from, to, now)) return Result.NONE;
        befriend(from, to);
        return Result.FRIENDS;
    }

    public Result deny(UUID to, UUID from, long now) {
        if (!asked(from, to, now)) return Result.NONE;
        requests.remove(new Ask(from, to));
        refused.put(new Ask(from, to), now + REFUSED_MS);
        return Result.DENIED;
    }

    /** Takes one's own request back. */
    public Result withdraw(UUID from, UUID to, long now) {
        boolean open = asked(from, to, now);
        requests.remove(new Ask(from, to));
        return open ? Result.WITHDRAWN : Result.NONE;
    }

    private void befriend(UUID a, UUID b) {
        for (Ask r : List.of(new Ask(a, b), new Ask(b, a))) {
            requests.remove(r);
            refused.remove(r);
        }
        friends.computeIfAbsent(a, k -> new HashSet<>()).add(b);
        friends.computeIfAbsent(b, k -> new HashSet<>()).add(a);
    }

    public Result end(UUID by, UUID other, long now) {
        if (!areFriends(by, other)) return Result.NONE;
        boolean shield = shielded(by, other, now);
        unlink(by, other);
        unlink(other, by);
        if (shield) grace.put(new Pair(by, other), now + GRACE_MS);
        return Result.ENDED;
    }

    private void unlink(UUID a, UUID b) {
        Set<UUID> s = friends.get(a);
        if (s == null) return;
        s.remove(b);
        if (s.isEmpty()) friends.remove(a);
    }

    /** Sets a switch. For {@link Switch#FIRE}: the friends for whom that changed something (they have theirs on too). */
    public Set<UUID> set(Switch s, UUID who, boolean on, long now) {
        if (on(s, who) == on) return Set.of();
        Set<UUID> changed = new HashSet<>();
        if (s == Switch.FIRE) for (UUID f : friendsOf(who)) if (on(Switch.FIRE, f)) changed.add(f);
        if (on) {
            for (UUID f : changed) grace.put(new Pair(who, f), now + GRACE_MS);
            switches.get(s).add(who);
        } else {
            switches.get(s).remove(who);
        }
        return changed;
    }

    // ------------------------------------------------------------------ news for someone who was away

    public void tell(UUID who, UUID about, News what) {
        news.computeIfAbsent(who, k -> new LinkedHashMap<>()).put(about, what);
    }

    /** What they missed, once. */
    public Map<UUID, News> takeNews(UUID who) {
        Map<UUID, News> n = news.remove(who);
        return n == null ? Map.of() : n;
    }

    // ------------------------------------------------------------------ upkeep + storage

    /** Drops what ran out. */
    public void prune(long now) {
        requests.values().removeIf(at -> !live(at, now));
        refused.values().removeIf(until -> until <= now);
        grace.values().removeIf(until -> until <= now);
    }

    public void clear() {
        friends.clear();
        requests.clear();
        refused.clear();
        grace.clear();
        news.clear();
        switches.values().forEach(Set::clear);
    }

    /** Everyone this book mentions (whose names are worth keeping). */
    public Set<UUID> everyone() {
        Set<UUID> all = new HashSet<>(friends.keySet());
        for (Collection<Ask> c : List.of(requests.keySet(), refused.keySet())) for (Ask a : c) {
            all.add(a.from());
            all.add(a.to());
        }
        news.forEach((who, m) -> { all.add(who); all.addAll(m.keySet()); });
        switches.values().forEach(all::addAll);
        return all;
    }

    /** Each friendship once. */
    public List<Pair> pairs() {
        Set<Pair> out = new java.util.LinkedHashSet<>();
        friends.forEach((a, s) -> s.forEach(b -> out.add(new Pair(a, b))));
        return new ArrayList<>(out);
    }

    public Map<Ask, Long> requests() { return Map.copyOf(requests); }
    public Map<Ask, Long> refusals() { return Map.copyOf(refused); }
    public Map<Pair, Long> graces() { return Map.copyOf(grace); }
    public Set<UUID> switched(Switch s) { return Set.copyOf(switches.get(s)); }
    public Map<UUID, Map<UUID, News>> news() { return Map.copyOf(news); }

    // (loading)
    public void putFriends(UUID a, UUID b) { if (!a.equals(b)) befriend(a, b); }
    public void putRequest(Ask r, long at) { if (!r.from().equals(r.to()) && !areFriends(r.from(), r.to())) requests.put(r, at); }
    public void putRefusal(Ask r, long until) { refused.put(r, until); }
    public void putGrace(Pair p, long until) { grace.put(p, until); }
    public void putSwitch(Switch s, UUID who) { switches.get(s).add(who); }
}
