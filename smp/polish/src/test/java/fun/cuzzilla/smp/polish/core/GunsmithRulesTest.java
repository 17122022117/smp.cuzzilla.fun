package fun.cuzzilla.smp.polish.core;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The survival progression of the SHIPPED Gunsmith recipes (owner: "reasonably hard to craft depending on the power of
 * the weapon"): tier 1 is overworld iron, tier 2 needs the Nether, tier 3 needs netherite, and within a class a higher
 * tier always costs more.
 */
class GunsmithRulesTest {
    static final YamlConfiguration CFG;
    static final Map<String, Map<String, Integer>> PARTS = new LinkedHashMap<>(), TIERS = new LinkedHashMap<>(), CLASSES = new LinkedHashMap<>();

    static {
        try (var in = new InputStreamReader(GunsmithRulesTest.class.getResourceAsStream("/config.yml"), StandardCharsets.UTF_8)) {
            CFG = YamlConfiguration.loadConfiguration(in);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        ConfigurationSection parts = CFG.getConfigurationSection("guns.gunsmith.parts");
        for (String id : parts.getKeys(false)) PARTS.put(id, counts(parts.getConfigurationSection(id + ".cost")));
        section("guns.gunsmith.tiers", TIERS);
        section("guns.gunsmith.classes", CLASSES);
    }

    static void section(String path, Map<String, Map<String, Integer>> into) {
        ConfigurationSection s = CFG.getConfigurationSection(path);
        for (String k : s.getKeys(false)) into.put(k, counts(s.getConfigurationSection(k)));
    }

    static Map<String, Integer> counts(ConfigurationSection s) {
        Map<String, Integer> m = new LinkedHashMap<>();
        if (s != null) for (String k : s.getKeys(false)) m.put(k, s.getInt(k));
        return m;
    }

    static Map<String, Integer> gunRaw(String id) {
        ConfigurationSection g = CFG.getConfigurationSection("guns.list." + id);
        Map<String, Integer> c = GunsmithRules.cost(g.getString("tier"), g.getString("class"), TIERS, CLASSES,
                counts(g.getConfigurationSection("cost")));
        return c == null ? null : GunsmithRules.raw(c, PARTS);
    }

    static int total(Map<String, Integer> m) {
        return m.values().stream().mapToInt(Integer::intValue).sum();
    }

    @Test
    void everySurvivalGunHasARecipeAndDeathmatchOnesDont() {
        for (String id : CFG.getConfigurationSection("guns.list").getKeys(false)) {
            String tier = CFG.getString("guns.list." + id + ".tier");
            String cls = CFG.getString("guns.list." + id + ".class");
            if (tier.equals("dm")) {
                assertNull(gunRaw(id), id);
            } else {
                assertNotNull(gunRaw(id), id);
                assertTrue(CLASSES.containsKey(cls), "class " + cls + " of " + id + " has gunsmith extras");
            }
        }
    }

    @Test
    void tiersFollowTheGame() {
        for (String id : CFG.getConfigurationSection("guns.list").getKeys(false)) {
            String tier = CFG.getString("guns.list." + id + ".tier");
            Map<String, Integer> raw = gunRaw(id);
            if (raw == null) continue;
            switch (tier) {
                case "t1" -> {
                    for (String nether : new String[] {"blaze_rod", "quartz", "netherite_ingot", "netherite_scrap", "diamond"})
                        assertFalse(raw.containsKey(nether), id + " (tier 1) needs " + nether);
                }
                case "t2" -> {
                    assertTrue(raw.containsKey("blaze_rod"), id + " (tier 2) needs the Nether");
                    assertFalse(raw.containsKey("netherite_ingot") || raw.containsKey("netherite_scrap"), id);
                }
                case "t3" -> assertTrue(raw.getOrDefault("netherite_ingot", 0) >= 1 && raw.containsKey("diamond"), id + " (tier 3) needs a netherite ingot");
                default -> fail(id + " tier " + tier);
            }
        }
    }

    @Test
    void aHigherTierOfTheSameClassCostsMore() {
        Map<String, Map<String, Integer>> maxByClassTier = new LinkedHashMap<>(), minByClassTier = new LinkedHashMap<>();
        for (String id : CFG.getConfigurationSection("guns.list").getKeys(false)) {
            String tier = CFG.getString("guns.list." + id + ".tier");
            if (tier.equals("dm")) continue;
            int n = total(gunRaw(id));
            String cls = CFG.getString("guns.list." + id + ".class");
            maxByClassTier.computeIfAbsent(cls, k -> new LinkedHashMap<>()).merge(tier, n, Math::max);
            minByClassTier.computeIfAbsent(cls, k -> new LinkedHashMap<>()).merge(tier, n, Math::min);
        }
        int compared = 0;
        for (String cls : maxByClassTier.keySet()) {
            for (int t = 1; t < 3; t++) {
                Integer lo = maxByClassTier.get(cls).get("t" + t), hi = minByClassTier.get(cls).get("t" + (t + 1));
                if (lo == null || hi == null) continue;
                assertTrue(hi > lo, cls + ": t" + (t + 1) + " (" + hi + " items) must cost more than t" + t + " (" + lo + ")");
                compared++;
            }
        }
        assertTrue(compared >= 4, "enough classes span tiers to mean something: " + compared);
    }

    @Test
    void costMergesTierAndClassOrTakesTheGunsOwn() {
        Map<String, Integer> c = GunsmithRules.cost("t1", "lmg", Map.of("t1", Map.of("barrel", 1, "receiver", 1)),
                Map.of("lmg", Map.of("barrel", 1, "iron_block", 2)), Map.of());
        assertEquals(Map.of("barrel", 2, "receiver", 1, "iron_block", 2), c);
        assertEquals(Map.of("diamond", 9), GunsmithRules.cost("t1", "lmg", Map.of(), Map.of(), Map.of("diamond", 9)));
        assertNull(GunsmithRules.cost("dm", "launcher", Map.of("t1", Map.of()), Map.of(), null));
        assertEquals(Map.of("barrel", 1), GunsmithRules.cost("t1", "unknown", Map.of("t1", Map.of("barrel", 1)), Map.of(), null));
    }

    @Test
    void rawOpensPartsRecursively() {
        Map<String, Map<String, Integer>> parts = Map.of("a", Map.of("iron_ingot", 2, "b", 1), "b", Map.of("gold_ingot", 3));
        assertEquals(Map.of("iron_ingot", 4, "gold_ingot", 6, "stick", 1), GunsmithRules.raw(Map.of("a", 2, "stick", 1), parts));
        assertThrows(IllegalArgumentException.class, () -> GunsmithRules.raw(Map.of("x", 1), Map.of("x", Map.of("x", 1))));
    }

    @Test
    void missingListsOnlyShortfalls() {
        assertEquals(Map.of("b", 2, "c", 1), GunsmithRules.missing(Map.of("a", 1, "b", 3, "c", 1), Map.of("a", 5, "b", 1)));
        assertEquals(Map.of(), GunsmithRules.missing(Map.of("a", 1), Map.of("a", 1)));
    }

    @Test
    void labels() {
        assertEquals("Iron Ingot", GunsmithRules.label("iron_ingot"));
        assertEquals("Any Planks", GunsmithRules.label("#planks"));
        assertEquals("Any Logs", GunsmithRules.label("#minecraft:logs"));
        assertEquals("Spyglass", GunsmithRules.label("spyglass"));
    }

    @Test
    void takingAnAttachmentOffGivesHalfBackAndNeverMoreThanWasPaid() {
        assertEquals(0.5, CFG.getDouble("guns.attachments.refund"), 1e-9);
        assertEquals(Map.of("iron_ingot", 1, "glass_pane", 1), GunsmithRules.refund(Map.of("iron_ingot", 2, "glass_pane", 2, "redstone", 1), 0.5));
        assertEquals(Map.of("iron_ingot", 1), GunsmithRules.refund(Map.of("iron_ingot", 3), 0.5));
        assertEquals(Map.of("iron_ingot", 3), GunsmithRules.refund(Map.of("iron_ingot", 3), 7));
        assertTrue(GunsmithRules.refund(Map.of("iron_ingot", 3), 0).isEmpty());
    }

    /** Owner decisions 2026-12-21 (docs/GUNS-SURVIVAL-REVIEW.md): Kar98 at tier 2, rifle rounds 5 per craft, repair by tier. */
    @Test
    void ownerBalance20261221() {
        assertEquals("t2", CFG.getString("guns.list.kar98.tier"));
        assertEquals(20, CFG.getInt("guns.list.kar98.damage"));
        assertEquals(5, CFG.getInt("guns.ammo.rifle.yield"));
        assertEquals(1, CFG.getInt("guns.gunsmith.parts.mechanism.cost.netherite_ingot"));
        assertEquals(2, CFG.getInt("guns.gunsmith.repair.t1.iron_ingot"));
        assertEquals(1, CFG.getInt("guns.gunsmith.repair.t1.barrel"));
        assertEquals(2, CFG.getInt("guns.gunsmith.repair.t2.quartz"));
        assertEquals(1, CFG.getInt("guns.gunsmith.repair.t3.diamond"));
        assertEquals(800, CFG.getInt("guns.durability.t1"));           // durability unchanged
    }

    /** Skeptic sb: only a left/right click (with or without Shift) makes something; a double-click's extra "collect"
     *  click and keys over an entry (drop, hotbar numbers, the off-hand key, creative middle click) never do. */
    @Test
    void onlyRealClicksMake() {
        for (String c : new String[] {"LEFT", "RIGHT", "SHIFT_LEFT", "SHIFT_RIGHT"}) assertTrue(GunsmithRules.makes(c), c);
        for (String c : new String[] {"DOUBLE_CLICK", "DROP", "CONTROL_DROP", "NUMBER_KEY", "SWAP_OFFHAND", "MIDDLE", "CREATIVE",
                "WINDOW_BORDER_LEFT", "WINDOW_BORDER_RIGHT", "UNKNOWN"}) assertFalse(GunsmithRules.makes(c), c);
    }
}
