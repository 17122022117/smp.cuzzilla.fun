package fun.cuzzilla.smp.polish.core;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Whom a base turret may shoot, when, and how hard (docs/BASE-TURRETS.md § 2). A turret's shot names nobody, so friends' fire
 * and the bases' own guard can't stop it: everything is decided here, before it is fired. Pure.
 */
public final class TurretRules {
    /** @param stopHealth a stranger outside a raid is never brought below this
     *  @param shotMs     one player is hit at most once in this time, by whichever turret
     *  @param back       how far it shoots at a raider who hit it ({@code backMs} ago at most); nobody further away can hurt it
     *  @param lead       seconds it is behind somebody who runs across, further away than its own range */
    public record Config(double range, double back, long backMs, double lead, long warnMs, long againMs, long shopMs, double stopHealth, double damage, double monsterDamage, long shotMs) {}

    public enum Who { NOBODY, MONSTER, STRANGER, RAIDER }

    /** A person near a turret. {@code plays}: alive, in survival or adventure, visible to others; {@code leaving}: holds the mine button to squeeze past a block or
     *  to get out, and stands still for it; {@code calmMs}: how long they have been on this land and away from any shop on it. */
    public record Person(boolean plays, boolean onLand, boolean ours, boolean raider, boolean inCar, boolean leaving, boolean atShop, boolean hasShop, long calmMs) {}

    /** A creature. {@code neutral}: only fights back; {@code kept}: has a name, a leash, a rider or somebody is healing it. */
    public record Creature(boolean hostile, boolean neutral, boolean boss, boolean kept, boolean onLand, boolean alive) {}

    private TurretRules() {}

    public static Who who(Person p, boolean strangers, Config c) {
        if (!p.plays() || !p.onLand() || p.ours() || p.inCar() || p.leaving()) return Who.NOBODY;
        if (p.raider()) return Who.RAIDER;
        if (!strangers || p.atShop() || p.hasShop() && p.calmMs() < c.shopMs()) return Who.NOBODY;
        return Who.STRANGER;
    }

    public static Who who(Creature m) {
        return m.hostile() && m.alive() && m.onLand() && !m.neutral() && !m.boss() && !m.kept() ? Who.MONSTER : Who.NOBODY;
    }

    /** {@code foe}: a raider who hit this turret a moment ago. */
    public record Target<T>(T it, Who who, double dist, boolean foe) {
        public Target(T it, Who who, double dist) { this(it, who, dist, false); }
    }

    /** From here a turret can be hurt, and from here it shoots back: one distance for both, measured the same way. */
    public static boolean inReach(double dist, Config c) { return dist <= Math.max(c.range(), c.back()); }

    /** Further away it aims finer: at 48 blocks it hits somebody who stands there as often as at the end of its own range. {@code across}: how
     *  fast they run sideways, blocks a second: out there running makes it miss, from twice its range on in full. */
    public static double spread(double spread, double dist, double across, Config c) {
        if (dist <= c.range()) return spread;
        double off = across * c.lead() * Math.min(1, dist / c.range() - 1);
        return spread * c.range() / dist + Math.toDegrees(Math.atan2(off, dist));
    }

    /** The part of a step that goes across the line from here to there (on the ground; a jump doesn't count). */
    public static double across(double toX, double toZ, double stepX, double stepZ) {
        double far = Math.hypot(toX, toZ);
        return far < 1e-6 ? 0 : Math.abs(toX * stepZ - toZ * stepX) / far;
    }

    /** The order they are tried in: raiders, strangers, monsters, each nearest first; whoever is out of range isn't in it. A raider who hit it is in range
     *  as far as it shoots back. */
    public static <T> List<Target<T>> order(List<Target<T>> all, Config c) {
        List<Target<T>> l = new ArrayList<>(all);
        l.removeIf(t -> t.who() == Who.NOBODY || (t.foe() ? !inReach(t.dist(), c) : t.dist() > c.range()));
        l.sort(Comparator.comparing((Target<T> t) -> t.who()).reversed().thenComparingDouble(Target::dist));
        return l;
    }

    /** What a shot does before armour is counted. */
    public static double damage(Who w, Config c) { return w == Who.MONSTER ? c.monsterDamage() : c.damage(); }

    /** What is left of a hit ({@code dmg}: after armour) on somebody with this health; 0 = don't shoot. */
    public static double allowed(Who w, double dmg, double health, Config c) {
        return w == Who.STRANGER ? Math.max(0, Math.min(dmg, health - c.stopHealth())) : dmg;
    }

    /** What all turrets of the server know about people: who was warned, who was hit when. */
    public static final class Watch {
        private record Key(UUID owner, UUID who) {}
        private static final class Warned { long since, seen; }
        private final Map<Key, Warned> warned = new HashMap<>();
        private final Map<UUID, Long> hit = new HashMap<>();

        /** A turret of this base has a stranger in plain sight now. How long until it may shoot (0 = now). */
        public long warn(UUID owner, UUID who, long now, Config c) {
            Warned w = warned.get(new Key(owner, who));
            if (w == null || now - w.seen > c.againMs()) {
                w = new Warned();
                w.since = now;
                warned.put(new Key(owner, who), w);
            }
            w.seen = now;
            return Math.max(0, w.since + c.warnMs() - now);
        }

        /** May this player be hit now? Counts it as done. */
        public boolean hit(UUID who, long now, Config c) {
            Long t = hit.get(who);
            if (t != null && now - t < c.shotMs() - 25) return false;          // (half a tick: two looks of one turret are never a hair too close)
            hit.put(who, now);
            return true;
        }

        public boolean mayHit(UUID who, long now, Config c) {
            Long t = hit.get(who);
            return t == null || now - t >= c.shotMs() - 25;
        }

        public void forget(long now, Config c) {
            warned.values().removeIf(w -> now - w.seen > c.againMs());
            hit.values().removeIf(t -> now - t > 10_000);
        }

        public void clear() { warned.clear(); hit.clear(); }
    }

    /** Yaw and pitch (degrees) from one point to another. */
    public static float[] aim(double dx, double dy, double dz) {
        return new float[]{(float) Math.toDegrees(Math.atan2(-dx, dz)), (float) -Math.toDegrees(Math.atan2(dy, Math.hypot(dx, dz)))};
    }

    /** Where it stands, seen from the base block: "12 NE"; "base block" right beside it. */
    public static String where(int dx, int dz) {
        long d = Math.round(Math.hypot(dx, dz));
        if (d <= 5) return "base block";
        return d + " " + new String[]{"S", "SW", "W", "NW", "N", "NE", "E", "SE"}[Math.floorMod((int) Math.round(Math.toDegrees(Math.atan2(-dx, dz)) / 45), 8)];
    }

    /** One step of the head towards where it should look, at most this many degrees. */
    public static float turn(float from, float to, float most) {
        float d = (to - from) % 360;
        if (d > 180) d -= 360;
        if (d < -180) d += 360;
        return from + Math.max(-most, Math.min(most, d));
    }

    /** Where a line from the middle of a block leaves it: distance along this unit direction, from {@code y0} above the block's floor. */
    public static double leaves(double y0, double dx, double dy, double dz) {
        double t = Double.MAX_VALUE;
        if (Math.abs(dx) > 1e-9) t = Math.min(t, 0.5 / Math.abs(dx));
        if (Math.abs(dz) > 1e-9) t = Math.min(t, 0.5 / Math.abs(dz));
        if (dy > 1e-9) t = Math.min(t, (1 - y0) / dy);
        if (dy < -1e-9) t = Math.min(t, y0 / -dy);
        return t;
    }
}
