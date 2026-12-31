package fun.cuzzilla.smp.polish.core.brawl;

import java.util.List;
import java.util.Map;

/**
 * What the eight fighters wear and carry, as in the original map. No Bukkit: names are today's item and enchantment ids.
 * Everything is unbreakable (the original starts its gear at a huge negative damage, which is the same thing).
 */
public final class Kits {
    private Kits() {}

    /** @param refill handed out again after every lost life (stacks that get used up) */
    public record Item(String material, int count, Map<String, Integer> enchants, boolean refill) {}

    /** Dyed leather; colours as 0xRRGGBB. {@code tunicExtra}: enchantments of the tunic. */
    public record Kit(Fighter fighter, int tunic, int trousers, int boots, Map<String, Integer> tunicExtra,
                      List<Item> hotbar, int jump, int speed) {
        /** What the fighter wears, for the 1.4.7 numbers. */
        public Hits147.Gear gear() {
            return new Hits147.Gear(POINTS,
                    Hits147.protectionValue(BOOTS.get("protection")) + Hits147.protectionValue(tunicExtra.getOrDefault("protection", 0)),
                    Hits147.featherFallingValue(BOOTS.get("feather_falling")), tunicExtra.getOrDefault("thorns", 0));
        }

        /** How this fighter hits with what they hold in this slot (an empty hand and a bow are 1). */
        public Hits147.Weapon weapon(int slot) {
            if (slot < 0 || slot >= hotbar.size()) return Hits147.Weapon.FIST;
            Item i = hotbar.get(slot);
            return new Hits147.Weapon(damage(i.material()), i.enchants().getOrDefault("sharpness", 0),
                    i.enchants().getOrDefault("knockback", 0), i.enchants().getOrDefault("fire_aspect", 0));
        }
    }

    /** Leather tunic 3, trousers 2, boots 1. Masks have none. */
    public static final int POINTS = 6;
    public static final Map<String, Integer> BOOTS = Map.of("feather_falling", 10, "protection", 4);

    /** What an item does by itself in 1.4.7; everything that is no tool hits like a fist. */
    public static int damage(String material) {
        return switch (material) {
            case "iron_shovel" -> 3;
            case "wooden_sword" -> 4;
            case "diamond_sword" -> 7;
            default -> 1;
        };
    }

    private static Item item(String material, int count, boolean refill, Object... ench) {
        java.util.LinkedHashMap<String, Integer> m = new java.util.LinkedHashMap<>();
        for (int i = 0; i < ench.length; i += 2) m.put((String) ench[i], (Integer) ench[i + 1]);
        return new Item(material, count, java.util.Collections.unmodifiableMap(m), refill);
    }

    /** Arrows for the endless bows. */
    private static final Item ARROW = item("arrow", 1, true);
    private static final Item HARM = item("splash_harming_1", 64, true), DECAY = item("splash_wither_1", 64, true);

    private static Kit kit(Fighter f, int t, int tr, int b, Map<String, Integer> extra, int jump, int speed, Item... hotbar) {
        return new Kit(f, t, tr, b, extra, List.of(hotbar), jump, speed);
    }

    private static final Map<Fighter, Kit> ALL = new java.util.EnumMap<>(Map.of(
            Fighter.SKELETON, kit(Fighter.SKELETON, 0xd2d2d2, 0xd2d2d2, 0xd2d2d2, Map.of(), 2, 0,
                    item("bow", 1, false, "punch", 1, "infinity", 1), ARROW),
            Fighter.ZOMBIE, kit(Fighter.ZOMBIE, 0x00d2d2, 0x2800a0, 0x505050, Map.of(), 2, 0,
                    item("iron_shovel", 1, false, "knockback", 2, "sharpness", 2)),
            Fighter.SPIDER, kit(Fighter.SPIDER, 0x39312a, 0x39312a, 0x39312a, Map.of(), 4, 2,
                    item("spider_eye", 1, false, "knockback", 1, "sharpness", 2)),
            Fighter.CREEPER, kit(Fighter.CREEPER, 0x32ff32, 0x32ff32, 0x32ff32, Map.of(), 2, 0,
                    item("gunpowder", 1, false, "knockback", 1), HARM, HARM, HARM, HARM),
            Fighter.ENDERMAN, kit(Fighter.ENDERMAN, 0x000000, 0x000000, 0x000000, Map.of(), 2, 0,
                    item("ender_eye", 1, false, "knockback", 1, "sharpness", 3), item("ender_pearl", 64, true)),
            Fighter.BLAZE, kit(Fighter.BLAZE, 0xffdc00, 0xffdc00, 0xffdc00, Map.of(), 6, 0,
                    item("blaze_rod", 1, false, "knockback", 1, "fire_aspect", 1), item("bow", 1, false, "infinity", 1, "flame", 1), ARROW),
            Fighter.CACTUS, kit(Fighter.CACTUS, 0x009600, 0x009600, 0x009600, Map.of("protection", 3, "thorns", 2), 2, 0,
                    item("wooden_sword", 1, false, "knockback", 1, "sharpness", 1)),
            Fighter.WITHER, kit(Fighter.WITHER, 0x282828, 0x282828, 0x282828, Map.of("protection", 3), 6, 0,
                    item("bow", 1, false, "infinity", 1, "knockback", 1), DECAY, DECAY, DECAY, DECAY, ARROW)));

    public static Kit of(Fighter f) {
        return ALL.get(f);
    }
}
