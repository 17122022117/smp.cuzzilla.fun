package fun.cuzzilla.smp.polish.core.brawl;

import java.util.random.RandomGenerator;

/**
 * How a hit works in Minecraft 1.4.7: whole numbers, no cooldown, random Sharpness and protection. Written from the rules
 * (docs/BRAWL-PLAN.md § Hits) and checked against blows measured on an original 1.4.7 server (Hits147Test).
 * The 1.8 numbers of the other arenas are {@code CombatMath}'s and stay as they are.
 */
public final class Hits147 {
    private Hits147() {}

    /** What a hit is; decides whether armour and protection count. */
    public enum Source {
        MELEE(true, true), ARROW(true, true), THORNS(true, true), BLAST(true, true), LAVA(true, true),
        MAGIC(false, true), BURNING(false, true), WITHER(false, true), FALL(false, true),
        VOID(false, true);

        final boolean armour, protection;

        Source(boolean armour, boolean protection) {
            this.armour = armour;
            this.protection = protection;
        }
    }

    // ------------------------------------------------------------------ dealing

    /** {@code damage}: what the item does by itself (1 for a fist and for anything that is no tool). */
    public record Weapon(int damage, int sharpness, int knockback, int fireAspect) {
        public static final Weapon FIST = new Weapon(1, 0, 0, 0);
    }

    /** The most Sharpness can add. Every hit rolls 1 to this. */
    public static int sharpnessMax(int level) {
        return level <= 0 ? 0 : (int) Math.floor(level * 2.75f);
    }

    /**
     * One blow. {@code strength}, {@code weakness}: levels of the effects (0 = none; the witch hands out Weakness).
     * {@code falling}: a critical hit, which adds 0 to half the damage + 1 at random (not half on top, that came later).
     */
    public static int melee(Weapon w, int strength, int weakness, boolean falling, RandomGenerator rnd) {
        int n = strong(w, strength, weakness);
        int sharp = sharpnessMax(w.sharpness());
        if (n <= 0 && sharp == 0) return 0;
        if (falling) n += rnd.nextInt(n / 2 + 2);
        return sharp > 0 ? n + 1 + rnd.nextInt(sharp) : n;
    }

    /** Whether the blow happens at all: somebody weak with bare hands doesn't even push. */
    public static boolean lands(Weapon w, int strength, int weakness) {
        return strong(w, strength, weakness) > 0 || w.sharpness() > 0;
    }

    private static int strong(Weapon w, int strength, int weakness) {
        return w.damage() + (strength > 0 ? 3 << strength - 1 : 0) - (weakness > 0 ? 2 << weakness - 1 : 0);
    }

    /** A creeper's blast: today's number has 7 where the original had 8. */
    public static int blast(double today) {
        return today <= 0 ? 0 : (int) ((today - 1) * 8 / 7 + 1 + 1e-6);
    }

    /** An arrow: by its speed on impact (blocks a tick, 3 off a fully drawn bow). A full draw is "critical". */
    public static int arrow(double speed, boolean full, RandomGenerator rnd) {
        int n = (int) Math.ceil(speed * 2);
        return full ? n + rnd.nextInt(n / 2 + 2) : n;
    }

    /** Splash potions of Healing and Harming: closeness 0 to 1 (1 = hit by the bottle itself). Level I = 6, each level doubles. */
    public static int instant(int level, double closeness) {
        return (int) (closeness * (6 << (level - 1)) + 0.5);
    }

    /** How close a splash is: full on a direct hit, else down to nothing at four blocks. */
    public static double closeness(double distance, boolean direct) {
        return direct ? 1 : distance >= 4 ? 0 : 1 - distance / 4;
    }

    /** Falling hurts beyond three blocks. High jumpers get no discount: that came later. */
    public static int fall(double blocks) {
        return Math.max(0, (int) Math.ceil(blocks - 3));
    }

    /** Thorns: chance 15 % per level, 1 to 4 back. 0 = nothing this time. */
    public static int thorns(int level, RandomGenerator rnd) {
        if (level <= 0 || rnd.nextFloat() >= 0.15f * level) return 0;
        return 1 + rnd.nextInt(4);
    }

    // ------------------------------------------------------------------ taking

    /**
     * What somebody wears. {@code points}: armour points (dyed leather: tunic 3, trousers 2, boots 1; a mask has none).
     * {@code protection}, {@code featherFalling}: the enchantments' values, summed over all pieces ({@link #protectionValue}).
     */
    public record Gear(int points, int protection, int featherFalling, int thorns) {
        public static final Gear NONE = new Gear(0, 0, 0, 0);
    }

    public static int protectionValue(int level) {
        return level <= 0 ? 0 : (int) Math.floor((6 + level * level) / 3f * 0.75f);
    }

    public static int featherFallingValue(int level) {
        return level <= 0 ? 0 : (int) Math.floor((6 + level * level) / 3f * 2.5f);
    }

    /** What a hit did. {@code fresh}: a hit of its own (red flash, push); not fresh: only the difference to a weaker one just before. */
    public record Result(boolean counts, boolean fresh, int lost) {
        static final Result NOTHING = new Result(false, false, 0);
    }

    /** The part of a player that takes hits: how long they are safe, the last hit, and fractions carried over. */
    public static final class Body {
        static final int SAFE = 20;
        private int safe, last, carry;

        /** Once per tick. */
        public void tick() {
            if (safe > 0) safe--;
        }

        public void reset() {
            safe = last = carry = 0;
        }

        /** Any healing, a potion or half a heart of regeneration, ended the protection: the next hit counts in full. */
        public void healed() {
            safe = SAFE / 2;
        }

        /**
         * @param resistance level of the Resistance effect, 0 = none; V blocks everything, the void too
         * @param blocking   a sword held up: half, rounded up; not against what ignores armour
         */
        public Result hit(int damage, Source src, Gear gear, int resistance, boolean blocking, RandomGenerator rnd) {
            int n;
            boolean fresh = safe <= SAFE / 2;
            if (fresh) {
                n = damage;
                safe = SAFE;
            } else {
                if (damage <= last) return Result.NOTHING;
                n = damage - last;
            }
            last = damage;
            if (src.armour && blocking) n = 1 + n >> 1;
            if (src.armour) n = share(n, 25 - gear.points());
            if (resistance > 0) n = share(n, 25 - 5 * resistance);
            if (n > 0 && src.protection) {
                int value = Math.min(25, gear.protection() + (src == Source.FALL ? gear.featherFalling() : 0));
                if (value > 0) n = share(n, 25 - Math.min(20, (value + 1 >> 1) + rnd.nextInt((value >> 1) + 1)));
            }
            return new Result(true, fresh, Math.max(0, n));
        }

        /** n × parts / 25; what is left over counts towards the next hit. */
        private int share(int n, int parts) {
            int sum = n * Math.max(0, parts) + carry;
            carry = sum % 25;
            return sum / 25;
        }
    }

    // ------------------------------------------------------------------ pushes

    /**
     * A player's speed as the server knows it (blocks a tick). Hits add up in it; ground and air slow it down.
     *
     * <p>In the original a push reaches the victim either in full or after one tick of slowing down, depending on nothing
     * but who joined the server first (measured, both ways). {@code soften} picks one of the two for everybody.
     */
    public static final class Motion {
        static final double PUSH = 0.4f, GROUND = 0.6 * 0.91, AIR = 0.91, REST = -0.0784000015258789;
        public double x, y = REST, z;

        public void reset() {
            x = z = 0;
            y = REST;
        }

        /** Once per tick: what a player's body does by itself. */
        public void tick(boolean ground) {
            double f = ground ? GROUND : AIR;
            x = small(x * f);
            z = small(z * f);
            y = ground && y <= 0 ? REST : (y - 0.08) * 0.98;
        }

        private static double small(double v) {
            return Math.abs(v) < 0.005 ? 0 : v;
        }

        /** Every fresh hit with somebody behind it: away from ({@code dx}, {@code dz} = attacker minus victim) and up. */
        public void hurt(double dx, double dz) {
            double d = Math.sqrt(dx * dx + dz * dz);
            if (d < 1e-2) {
                dx = 0.01;
                dz = 0;
                d = 0.01;
            }
            x = x / 2 - dx / d * PUSH;
            z = z / 2 - dz / d * PUSH;
            y = Math.min(y / 2 + PUSH, PUSH);
        }

        /** Sprinting (1) + Knockback levels: on top, where the attacker looks. */
        public void extra(float yaw, int levels) {
            if (levels <= 0) return;
            double r = Math.toRadians(yaw);
            x += -Math.sin(r) * levels * 0.5;
            z += Math.cos(r) * levels * 0.5;
            y += 0.1;
        }

        /** Punch: where the arrow flew. */
        public void punch(double ax, double az, int level) {
            double d = Math.sqrt(ax * ax + az * az);
            if (level <= 0 || d == 0) return;
            x += ax / d * level * 0.6;
            z += az / d * level * 0.6;
            y += 0.1;
        }

        /** More than this never arrived, each way by itself: a limit of the old protocol that a hammer reaches (measured). */
        static final double MOST = 3.9;

        /** What the victim is told: x, y, z. */
        public double[] sent(boolean soften, boolean ground) {
            Motion m = new Motion();
            m.x = x;
            m.y = y;
            m.z = z;
            if (soften) m.tick(ground);
            return new double[]{Math.clamp(m.x, -MOST, MOST), Math.clamp(m.y, -MOST, MOST), Math.clamp(m.z, -MOST, MOST)};
        }
    }
}
