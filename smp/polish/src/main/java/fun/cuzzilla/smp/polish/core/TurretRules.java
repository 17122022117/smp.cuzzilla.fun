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
     *  @param shotMs     one player is hit at most once in this time, by whichever turret */
    public record Config(double range, long warnMs, long againMs, long shopMs, double stopHealth, double damage, double monsterDamage, long shotMs) {}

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

    public record Target<T>(T it, Who who, double dist) {}

    /** The order they are tried in: raiders, strangers, monsters, each nearest first; whoever is out of range isn't in it. */
    public static <T> List<Target<T>> order(List<Target<T>> all, Config c) {
        List<Target<T>> l = new ArrayList<>(all);
        l.removeIf(t -> t.who() == Who.NOBODY || t.dist() > c.range());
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
