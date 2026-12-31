package fun.cuzzilla.smp.polish.core.brawl;

import java.util.ArrayList;
import java.util.List;
import java.util.random.RandomGenerator;

/** The monsters in the balls and the villagers, with what they had in 1.4.7. How they think is today's. */
public final class Monsters {
    private Monsters() {}

    /** They notice a player this far away (today a zombie sees 35 blocks). */
    public static final double SIGHT = 16;
    /** Potions a witch throws last three quarters of today's time. */
    public static final double WITCH_TIME = 0.75;

    /** 1, 2 or 4, equally likely. Only the two larger ones hurt. */
    public static int slime(RandomGenerator rnd) {
        return 1 << rnd.nextInt(3);
    }

    /** Whether a slime touching a player hurts: closer than 0.6 of its size, feet to feet (squared distance), and never the smallest. */
    public static boolean slimeTouches(int size, double distanceSquared) {
        double reach = 0.6 * size;
        return size > 1 && distanceSquared < reach * reach;
    }

    /** One zombie in twenty was a villager once. */
    public static boolean villagerZombie(RandomGenerator rnd) {
        return rnd.nextFloat() < 0.05f;
    }

    /** What a zombie holds: nearly always nothing; "iron_sword" or "iron_shovel" one time in a hundred. */
    public static String weapon(RandomGenerator rnd) {
        return rnd.nextFloat() >= 0.01f ? null : rnd.nextInt(3) == 0 ? "iron_sword" : "iron_shovel";
    }

    private static final String[] METAL = {"leather", "golden", "chainmail", "iron", "diamond"}, PIECE = {"helmet", "chestplate", "leggings", "boots"};

    /** Armour of a zombie or skeleton: one in twenty has some, always a helmet, then piece by piece with one chance in four to stop. */
    public static List<String> armour(RandomGenerator rnd) {
        List<String> r = new ArrayList<>();
        if (rnd.nextFloat() >= 0.05f) return r;
        int metal = rnd.nextInt(2);
        for (int i = 0; i < 3; i++) if (rnd.nextFloat() < 0.1f) metal++;
        for (int i = 0; i < PIECE.length; i++) {
            if (i > 0 && rnd.nextFloat() < 0.25f) break;
            r.add(METAL[metal] + "_" + PIECE[i]);
        }
        return r;
    }

    /** What a zombie's blow takes: 4, and more with something in its hand. */
    public static int zombie(String weapon) {
        return 4 + (weapon == null ? 0 : weapon.equals("iron_sword") ? 6 : weapon.equals("iron_shovel") ? 3 : 0);
    }

    /** Skeletons shot worse: sideways noise to add to today's arrow, per block of speed (today's spread is 6, theirs was 12). */
    public static double skeletonNoise() {
        double then = 0.0075 * 12, now = 0.0172275 * 6 / Math.sqrt(6);
        return Math.sqrt(then * then - now * now);
    }

    /** A villager of the Village arena: where it stands when a round starts, and its trade by today's name. */
    public record Villager(double x, double y, double z, String profession) {}

    private static Villager v(double x, double y, double z, String profession) {
        return new Villager(x, y, z, profession);
    }

    public static final List<Villager> VILLAGE = List.of(
            v(2041.7, 67, -1.8, "farmer"), v(2063.6, 67, -10.3, "farmer"), v(2060.5, 67, -9.1, "farmer"), v(2056.5, 67, -7.4, "butcher"),
            v(2060.9, 67.5, -5.5, "farmer"), v(2052.2, 65, -4.5, "cleric"), v(2057.4, 67, -0.2, "farmer"), v(2068.3, 66, -5.2, "farmer"),
            v(2066.9, 67, -12.4, "farmer"), v(2058.4, 65, 9.3, "farmer"), v(2070.5, 65, 1.3, "farmer"));
}
