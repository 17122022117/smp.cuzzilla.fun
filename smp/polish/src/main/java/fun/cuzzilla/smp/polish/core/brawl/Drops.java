package fun.cuzzilla.smp.polish.core.brawl;

import java.util.random.RandomGenerator;

/** The items that fall during a fight: 14 kinds, equally likely, anywhere around the middle, so many are lost to the void. */
public enum Drops {
    BALL_CREEPER, BALL_SLIME, BALL_ZOMBIE, BALL_SKELETON, BALL_WITCH,
    GOLDEN_APPLE, ENCHANTED_APPLE, HAMMER, INVISIBILITY, SPEED, HEALING, STRENGTH, FIRE_RESISTANCE, BOMB;

    /** Ticks an item lies around. */
    public static final int LIFE = 300;
    /** Blocks from the middle, each way. */
    public static final int RANGE = 50;
    /** A hammer breaks with its second hit. */
    public static final int HAMMER_HITS = 2;

    public record Spot(double x, double y, double z) {}

    public String id() {
        return name().toLowerCase(java.util.Locale.ROOT);
    }

    /** The mob in a ball, or null. */
    public String mob() {
        return name().startsWith("BALL_") ? id().substring(5) : null;
    }

    /** Its name in the texts: the five balls are one kind. */
    public String kind() {
        return mob() != null ? "ball" : id().replace('_', '-');
    }

    public static Drops roll(RandomGenerator rnd) {
        return values()[rnd.nextInt(values().length)];
    }

    /** Ticks until the next one: 50 to 79. */
    public static int wait(RandomGenerator rnd) {
        return 50 + rnd.nextInt(30);
    }

    /** Near the middle more often than at the edge, one block up or down. */
    public static Spot spot(Arenas.Point middle, RandomGenerator rnd) {
        return new Spot(middle.x() + (rnd.nextDouble() - rnd.nextDouble()) * RANGE,
                middle.y() + rnd.nextInt(3) - 1,
                middle.z() + (rnd.nextDouble() - rnd.nextDouble()) * RANGE);
    }
}
