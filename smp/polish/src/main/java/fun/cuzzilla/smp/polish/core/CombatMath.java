package fun.cuzzilla.smp.polish.core;

import java.util.Map;

/**
 * 1.8 combat numbers (owner, 2026-12-09; docs/COMBAT-PLAN.md). Pure: no Bukkit. Every constant comes from config;
 * the formulas follow 1.8.9 (via OldCombatMechanics, MPL-2.0, as the reference for the numbers).
 */
public final class CombatMath {
    private CombatMath() {}

    /** A plain 3-vector (velocity, direction). */
    public record Vec(double x, double y, double z) {
        public Vec plus(Vec o) {
            return new Vec(x + o.x, y + o.y, z + o.z);
        }

        public Vec minus(Vec o) {
            return new Vec(x - o.x, y - o.y, z - o.z);
        }

        public Vec times(double k) {
            return new Vec(x * k, y * k, z * k);
        }

        public double length() {
            return Math.sqrt(x * x + y * y + z * z);
        }
    }

    // ------------------------------------------------------------------ damage

    /** Vanilla (1.9+) Sharpness bonus: 0.5 per level + 0.5 (0 at level 0). */
    public static double modernSharpness(int level) {
        return level <= 0 ? 0 : 0.5 * level + 0.5;
    }

    /** Swaps vanilla's Sharpness bonus in a melee hit's base damage for the 1.8 one (perLevel × level). */
    public static double rebaseSharpness(double base, int level, double perLevel) {
        if (level <= 0) return base;
        return Math.max(0, base - modernSharpness(level) + perLevel * level);
    }

    /**
     * Crit conditions as in 1.8: falling, airborne, not climbing / in water / blind / riding. Sprinting does NOT
     * cancel it (modern requires not sprinting). True only when the hit should crit but vanilla didn't (= sprinting).
     */
    public static boolean sprintCrit(boolean sprinting, double fallDistance, boolean onGround, boolean climbing,
                                     boolean inWater, boolean blind, boolean riding) {
        return sprinting && fallDistance > 0 && !onGround && !climbing && !inWater && !blind && !riding;
    }

    /** A crit multiplies the attack-damage attribute part only (enchant bonus untouched), like 1.8 and modern. */
    public static double addCrit(double base, double attributeDamage, double multiplier) {
        return base + attributeDamage * (multiplier - 1);
    }

    /** The item's attack-damage modifier for a 1.8 total (player base attack damage is 1). */
    public static double damageModifier(double total) {
        return total - 1;
    }

    /** Attack-speed modifier keeping an item's vanilla speed when the player's base speed is raised. */
    public static double keepSpeedModifier(double vanillaModifier, double playerBase) {
        return 4.0 + vanillaModifier - playerBase;
    }

    // ------------------------------------------------------------------ armour

    public record Armour(double perPoint, double perToughness, double cap, double breachPerLevel) {}

    /** Share of the hit the armour takes: flat per point + per toughness point, capped; Breach lowers it. */
    public static double armourFactor(double armour, double toughness, int breach, Armour a) {
        double f = Math.min(a.cap(), Math.max(0, armour) * a.perPoint() + Math.max(0, toughness) * a.perToughness());
        return Math.max(0, f * (1 - a.breachPerLevel() * Math.max(0, breach)));
    }

    /**
     * The damage chain after armour, as Bukkit's damage modifiers (reductions negative). {@code pre} = the damage
     * entering the armour step (base + every modifier before it).
     */
    public record Chain(double armour, double resistance, double magic, double absorption) {}

    /**
     * Rebuilds armour → resistance → magic (Protection) → absorption with our armour factor. Resistance and Protection
     * keep vanilla's share (read off vanilla's own numbers), absorption soaks what's left.
     */
    public static Chain rechain(double pre, Chain vanilla, double armourFactor, double absorptionAvailable) {
        double afterVanillaArmour = pre + vanilla.armour();
        double resShare = afterVanillaArmour > 1e-9 ? -vanilla.resistance() / afterVanillaArmour : 0;
        double afterVanillaRes = afterVanillaArmour + vanilla.resistance();
        double magicShare = afterVanillaRes > 1e-9 ? -vanilla.magic() / afterVanillaRes : 0;
        resShare = clamp01(resShare);
        magicShare = clamp01(magicShare);

        double armour = -pre * armourFactor;
        double cur = pre + armour;
        double res = -cur * resShare;
        cur += res;
        double magic = -cur * magicShare;
        cur += magic;
        double abs = -Math.min(Math.max(0, absorptionAvailable), Math.max(0, cur));
        return new Chain(armour, res, magic, abs);
    }

    private static double clamp01(double v) {
        return Math.max(0, Math.min(1, v));
    }

    // ------------------------------------------------------------------ blocking

    /** blocks_attacks reduction: blocked = clamp(base + factor × damage, 0, damage). */
    public static double blocked(double damage, double base, double factor) {
        return Math.max(0, Math.min(damage, base + factor * damage));
    }

    // ------------------------------------------------------------------ knockback

    public record Knockback(double friction, double horizontal, double vertical, double verticalLimit,
                            double extraHorizontal, double extraVertical) {}

    /**
     * 1.8 hurt knockback (every hit with a source): the old velocity divided by friction, pushed away from the source
     * (dx, dz = source minus victim) and up, vertical capped. {@code resistance} 0..1 scales the push.
     */
    public static Vec hurt(Vec v, double dx, double dz, double resistance, Knockback k) {
        double mag = Math.sqrt(dx * dx + dz * dz);
        if (mag < 1e-4) { // on top of each other: vanilla picks a random direction; a tiny fixed one is fine
            dx = 0.01;
            dz = 0;
            mag = 0.01;
        }
        double push = 1 - clamp01(resistance);
        double x = v.x() / k.friction() - dx / mag * k.horizontal() * push;
        double y = v.y() / k.friction() + k.vertical() * push;
        double z = v.z() / k.friction() - dz / mag * k.horizontal() * push;
        if (y > k.verticalLimit()) y = k.verticalLimit();
        return new Vec(x, y, z);
    }

    /** 1.8 extra knockback: sprint (1) + Knockback enchant levels, along the attacker's facing. */
    public static Vec extra(Vec v, float attackerYawDeg, double levels, double resistance, Knockback k) {
        if (levels <= 0) return v;
        double yaw = Math.toRadians(attackerYawDeg);
        double push = 1 - clamp01(resistance);
        return v.plus(new Vec(-Math.sin(yaw) * levels * k.extraHorizontal() * push, k.extraVertical() * push,
                Math.cos(yaw) * levels * k.extraHorizontal() * push));
    }

    /** Modern's hurt push strength (a float 0.4 widened to double), before knockback resistance. */
    public static final double HURT_STRENGTH = 0.4f;

    /**
     * Paper reports the hurt push and the attack's extra push with the same cause (ENTITY_ATTACK) when the hit has a
     * direct entity; only the strength tells them apart: hurt = 0.4 × (1 − resistance), extra = 0.5 × levels × (1 − resistance).
     */
    public static boolean isHurtPush(double strength, double resistance) {
        return Math.abs(strength - HURT_STRENGTH * (1 - clamp01(resistance))) < 1e-6;
    }

    /** Modern passes the extra knockback as strength = levels × 0.5: back to levels (sprint + enchant). */
    public static double extraLevels(double modernStrength) {
        return Math.round(modernStrength / 0.5 * 100) / 100.0;
    }

    // ------------------------------------------------------------------ regen

    public record Regen(long intervalMs, double amount, float exhaustion, int minFood) {}

    /** 1.8 natural regen: due when fed enough, hurt, and the interval has passed since the last heal. */
    public static boolean regenDue(long lastMs, long nowMs, int food, double health, double max, Regen r) {
        return food >= r.minFood() && health > 0 && health < max && nowMs - lastMs >= r.intervalMs();
    }

    // ------------------------------------------------------------------ projectiles

    /** Look direction from yaw/pitch (Minecraft convention). */
    public static Vec look(float yawDeg, float pitchDeg) {
        double yaw = Math.toRadians(yawDeg), pitch = Math.toRadians(pitchDeg);
        return new Vec(-Math.sin(yaw) * Math.cos(pitch), -Math.sin(pitch), Math.cos(yaw) * Math.cos(pitch));
    }

    /**
     * 1.8 launch: the look direction plus a small gaussian wobble (g = three standard-normal samples × spread), times
     * the speed. No shooter momentum (1.8 didn't add it).
     */
    public static Vec launch(float yawDeg, float pitchDeg, double speed, double spread, double g1, double g2, double g3) {
        Vec d = look(yawDeg, pitchDeg);
        Vec w = d.plus(new Vec(g1 * spread, g2 * spread, g3 * spread));
        return w.times(speed);
    }

    /** 1.8 shoot offset: the projectile starts 0.16 blocks to the side of the eye and 0.1 below it. */
    public static Vec shootOffset(float yawDeg, double side, double down) {
        double yaw = Math.toRadians(yawDeg);
        return new Vec(-Math.cos(yaw) * side, -down, -Math.sin(yaw) * side);
    }

    public record BowBoost(double maxForce, double minPitch, double horizontal, double punchHorizontal, double vertical) {}

    /** A weak shot aimed steeply at your own feet is a bow boost. */
    public static boolean isBowBoost(double force, double pitchDeg, BowBoost b) {
        return force <= b.maxForce() && pitchDeg >= b.minPitch();
    }

    /** The launch: the way you face, further with Punch, plus a hop. Keeps your current horizontal speed. */
    public static Vec bowBoostVelocity(Vec v, float yawDeg, int punch, BowBoost b) {
        double yaw = Math.toRadians(yawDeg);
        double h = b.horizontal() + b.punchHorizontal() * Math.max(0, punch);
        return new Vec(v.x() - Math.sin(yaw) * h, Math.max(v.y(), 0) + b.vertical(), v.z() + Math.cos(yaw) * h);
    }

    // ------------------------------------------------------------------ table

    /** 1.8 total melee damage for an item key, or NaN if the table doesn't list it. */
    public static double tableDamage(Map<String, Double> table, String itemKey) {
        Double d = table.get(itemKey);
        return d == null ? Double.NaN : d;
    }
}
