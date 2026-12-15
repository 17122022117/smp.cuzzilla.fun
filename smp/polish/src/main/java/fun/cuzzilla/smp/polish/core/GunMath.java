package fun.cuzzilla.smp.polish.core;

import java.util.Map;
import java.util.SplittableRandom;

/**
 * Guns: the numbers (owner 2026-12-14, docs/GUNS-PLAN.md). Pure: no Bukkit. Every constant comes from config (`guns:`)
 * so the owner can tune on the deathmatch server without a rebuild; GunMathTest pins the balance targets (TTK per
 * armour set, boss multiplier, "a pistol never kills a wither").
 */
public final class GunMath {
    private GunMath() {}

    /** One gun's stats. Damage in half-hearts (HP), angles in degrees, distances in blocks, times in ms. */
    public record Spec(String id, String tier, double damage, double headMult, int pellets, int rpm, boolean auto, int mag,
                       int reloadMs, int reloadEmptyMs, double pen, double falloffStart, double falloffEnd,
                       double falloffMin, double range, double spreadHip, double spreadAds, double recoilV,
                       double recoilH, String ammo, double zoom, Tube tube) {
        public long intervalMs() {
            return rpm <= 0 ? Long.MAX_VALUE / 4 : 60000L / rpm;
        }
    }

    /**
     * A tube-fed gun (pump/semi shotguns, the Kar98k): rounds go in one by one, timed like its animations (intro, one
     * loop per round, end), and a shot with rounds in the tube ends the reload (CoD). Empty + {@code chambers}: the
     * longer empty intro puts the first round straight into the chamber.
     */
    public record Tube(int introMs, int introEmptyMs, boolean chambers, int shellMs, int endMs) {
        /** When (ms after the start) each round goes in: as many as fit and are carried. */
        public long[] inserts(int mag, int cap, int reserve) {
            int n = Math.max(0, Math.min(cap - mag, reserve));
            long[] out = new long[n];
            boolean empty = mag == 0;
            long t = empty ? introEmptyMs : introMs;
            int i = 0;
            if (n > 0 && empty && chambers) out[i++] = t;
            for (; i < n; i++) {
                t += shellMs;
                out[i] = t;
            }
            return out;
        }

        /** The whole reload: the last round, then the end animation. */
        public long totalMs(int mag, int cap, int reserve) {
            long[] in = inserts(mag, cap, reserve);
            return (in.length == 0 ? (mag == 0 ? introEmptyMs : introMs) : in[in.length - 1]) + endMs;
        }
    }

    /** How armour and enchantments soften a bullet. */
    public record Armour(double perPoint, double perToughness, double cap, double perEpf, double epfCap,
                         int projectileEpfWeight) {}

    /** What a bullet hits: armour points + toughness (attributes), Protection / Projectile Protection levels summed
     *  over the worn pieces, and whether it's a boss. */
    public record Target(double armour, double toughness, int protection, int projectileProtection, boolean boss) {
        public static final Target BARE = new Target(0, 0, 0, 0, false);
    }

    /** Distance falloff: full damage up to start, linear down to min at end, min beyond. */
    public static double falloff(Spec s, double dist) {
        if (dist <= s.falloffStart() || s.falloffEnd() <= s.falloffStart()) return 1;
        if (dist >= s.falloffEnd()) return s.falloffMin();
        double t = (dist - s.falloffStart()) / (s.falloffEnd() - s.falloffStart());
        return 1 + (s.falloffMin() - 1) * t;
    }

    /** The part of a bullet's damage that armour lets through (0..1). Penetration scales the armour part only. */
    public static double armourFactor(Armour a, Target t, double pen) {
        double armour = Math.min(a.cap(), a.perPoint() * t.armour() + a.perToughness() * t.toughness());
        double afterArmour = 1 - armour * (1 - clamp01(pen));
        int epf = t.protection() + a.projectileEpfWeight() * t.projectileProtection();
        double afterEnchants = 1 - Math.min(a.epfCap(), a.perEpf() * epf);
        return afterArmour * afterEnchants;
    }

    /** One pellet's damage on a target. */
    public static double damage(Spec s, Armour a, Target t, double dist, boolean head, double bossMult) {
        double d = s.damage() * falloff(s, dist) * (head ? s.headMult() : 1) * armourFactor(a, t, s.pen());
        return t.boss() ? d * bossMult : d;
    }

    /** Hits needed to take a target from hp to 0 (every pellet of a shot landing on the body, or on the head). */
    public static int shotsToKill(Spec s, Armour a, Target t, double dist, boolean head, double hp, double bossMult) {
        double perShot = damage(s, a, t, dist, head, bossMult) * Math.max(1, s.pellets());
        if (perShot <= 0) return Integer.MAX_VALUE;
        return (int) Math.ceil(hp / perShot - 1e-9);
    }

    /** Time to kill in seconds, every shot landing: the first shot is free, then one interval per shot. */
    public static double ttk(Spec s, Armour a, Target t, double dist, boolean head, double hp, double bossMult) {
        int n = shotsToKill(s, a, t, dist, head, hp, bossMult);
        return n == Integer.MAX_VALUE ? Double.POSITIVE_INFINITY : (n - 1) * s.intervalMs() / 1000.0;
    }

    // ------------------------------------------------------------------ firing rules

    /**
     * Fire-rate check with a little slack for network jitter: a token bucket that refills at the gun's rate, holds at
     * most `burst` shots. Returns the new bucket state; `ok` says whether this shot may happen.
     */
    public record Bucket(double tokens, long at, boolean ok) {
        public static Bucket fresh(long now) {
            return new Bucket(1, now, true);
        }

        public Bucket shoot(Spec s, long now, double burst) {
            double refill = s.rpm() <= 0 ? 0 : (now - at) / (double) s.intervalMs();
            double have = Math.min(burst, tokens + Math.max(0, refill));
            if (have >= 0.999) return new Bucket(have - 1, now, true);
            return new Bucket(have, now, false);
        }
    }

    /** Whether the client's aim is close enough to what the server last saw (rotations arrive a tick apart). */
    public static boolean aimPlausible(float clientYaw, float clientPitch, float serverYaw, float serverPitch, double maxDeg) {
        double dy = Math.abs(wrap(clientYaw - serverYaw));
        double dp = Math.abs(clientPitch - serverPitch);
        return dy <= maxDeg && dp <= maxDeg;
    }

    static double wrap(double deg) {
        double d = deg % 360;
        if (d >= 180) d -= 360;
        if (d < -180) d += 360;
        return d;
    }

    /** Ticks to rewind other players for a shot, from the shooter's ping (capped: a laggy shooter doesn't get to
     *  shoot people around corners). */
    public static int rewindTicks(int pingMs, int capMs) {
        int ms = Math.max(0, Math.min(pingMs, capMs));
        return (int) Math.round(ms / 50.0);
    }

    /**
     * A pellet's direction: the aim (yaw/pitch, degrees) deviated by up to `spread` degrees, deterministically from
     * (seed, pellet) so a replay gives the same shot. Returns a unit vector in Minecraft's axes.
     */
    public static double[] direction(float yaw, float pitch, double spread, long seed, int pellet) {
        SplittableRandom r = new SplittableRandom(seed * 31 + pellet);
        double ang = r.nextDouble() * Math.PI * 2;
        double rad = Math.sqrt(r.nextDouble()) * spread;   // uniform over the disc
        double y = Math.toRadians(yaw + Math.cos(ang) * rad);
        double p = Math.toRadians(pitch + Math.sin(ang) * rad);
        double xz = Math.cos(p);
        return new double[] {-Math.sin(y) * xz, -Math.sin(p), Math.cos(y) * xz};
    }

    /** Ray vs axis-aligned box (slab test). Returns the distance along the ray to the entry point, or -1. */
    public static double rayBox(double ox, double oy, double oz, double dx, double dy, double dz,
                                double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        double tMin = 0, tMax = Double.MAX_VALUE;
        double[] o = {ox, oy, oz}, d = {dx, dy, dz}, lo = {minX, minY, minZ}, hi = {maxX, maxY, maxZ};
        for (int i = 0; i < 3; i++) {
            if (Math.abs(d[i]) < 1e-12) {
                if (o[i] < lo[i] || o[i] > hi[i]) return -1;
                continue;
            }
            double t1 = (lo[i] - o[i]) / d[i], t2 = (hi[i] - o[i]) / d[i];
            if (t1 > t2) { double x = t1; t1 = t2; t2 = x; }
            tMin = Math.max(tMin, t1);
            tMax = Math.min(tMax, t2);
            if (tMin > tMax) return -1;
        }
        return tMin;
    }

    /** Headshot: the hit point is in the top `headFraction` of the box (players: the head is the top 0.5 of 1.8). */
    public static boolean head(double hitY, double minY, double maxY, double headFraction) {
        return hitY >= maxY - (maxY - minY) * headFraction;
    }

    /** Spec from a config map (keys as in config.yml `guns.list.<id>`), defaults for anything missing. */
    public static Spec spec(String id, Map<String, Object> m) {
        return new Spec(id, str(m, "tier", "t1"), num(m, "damage", 4), num(m, "head", 2), (int) num(m, "pellets", 1),
                (int) num(m, "rpm", 300), bool(m, "auto"), (int) num(m, "mag", 10), (int) num(m, "reload-ms", 2000),
                (int) num(m, "reload-empty-ms", (int) num(m, "reload-ms", 2000)), num(m, "pen", 0.2),
                num(m, "falloff-start", 20), num(m, "falloff-end", 40), num(m, "falloff-min", 0.6),
                num(m, "range", 120), num(m, "spread-hip", 1.5), num(m, "spread-ads", 0.3), num(m, "recoil-v", 1.2),
                num(m, "recoil-h", 0.4), str(m, "ammo", "pistol"), num(m, "zoom", 1.25), tube(m.get("tube")));
    }

    /**
     * The gun with its attachments' multipliers applied (docs/GUNS-PLAN.md § Attachments; config guns.attachments). Keys:
     * damage, recoil-v, recoil-h, spread-hip, spread-ads, mag, reload (both reload times). Missing keys = 1.
     */
    public static Spec withMods(Spec s, Map<String, Double> m) {
        if (m == null || m.isEmpty()) return s;
        double reload = m.getOrDefault("reload", 1.0);
        return new Spec(s.id(), s.tier(), s.damage() * m.getOrDefault("damage", 1.0), s.headMult(), s.pellets(), s.rpm(), s.auto(),
                Math.max(1, (int) Math.round(s.mag() * m.getOrDefault("mag", 1.0))), (int) Math.round(s.reloadMs() * reload),
                (int) Math.round(s.reloadEmptyMs() * reload), s.pen(), s.falloffStart(), s.falloffEnd(), s.falloffMin(), s.range(),
                s.spreadHip() * m.getOrDefault("spread-hip", 1.0), s.spreadAds() * m.getOrDefault("spread-ads", 1.0),
                s.recoilV() * m.getOrDefault("recoil-v", 1.0), s.recoilH() * m.getOrDefault("recoil-h", 1.0), s.ammo(), s.zoom(), s.tube());
    }

    /** Several attachments: their multipliers multiply. */
    public static Map<String, Double> combine(java.util.Collection<Map<String, Double>> all) {
        Map<String, Double> out = new java.util.HashMap<>();
        for (Map<String, Double> m : all) m.forEach((k, v) -> out.merge(k, v, (a, b) -> a * b));
        return out;
    }

    /** Which balance kind an attachment counts as: scope/sight, silencer/brake/bayonet, grip, laser, stock, mag1..3. */
    public static String kind(String id, String typeAndLevel) {
        String type = typeAndLevel.contains("/") ? typeAndLevel.substring(0, typeAndLevel.indexOf('/')) : typeAndLevel;
        return switch (type) {
            case "scope" -> id.startsWith("scope") ? "scope" : "sight";
            case "muzzle" -> id.contains("silencer") ? "silencer" : id.startsWith("bayonet") ? "bayonet" : "brake";
            case "extended_mag" -> "mag" + (typeAndLevel.contains("/") ? typeAndLevel.substring(typeAndLevel.indexOf('/') + 1) : "1");
            default -> type;
        };
    }

    /** A gun's {@code tube:} map (null: a magazine gun). */
    static Tube tube(Object o) {
        if (!(o instanceof Map<?, ?> raw)) return null;
        @SuppressWarnings("unchecked") Map<String, Object> m = (Map<String, Object>) raw;
        int intro = (int) num(m, "intro", 500);
        return new Tube(intro, (int) num(m, "intro-empty", intro), bool(m, "chambers"), (int) num(m, "shell", 650), (int) num(m, "end", 700));
    }

    private static double num(Map<String, Object> m, String k, double d) {
        Object v = m.get(k);
        return v instanceof Number n ? n.doubleValue() : d;
    }

    private static boolean bool(Map<String, Object> m, String k) {
        return Boolean.TRUE.equals(m.get(k));
    }

    private static String str(Map<String, Object> m, String k, String d) {
        Object v = m.get(k);
        return v == null ? d : String.valueOf(v);
    }

    private static double clamp01(double v) {
        return Math.max(0, Math.min(1, v));
    }
}
