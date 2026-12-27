package fun.cuzzilla.smp.polish.core;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.random.RandomGenerator;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Everything a player sees of a result is rolled once, with the result (review 2026-12-27: a pickaxe on the card, a shovel paid). */
class LuckyPickTest {
    static final List<String> TOOLS = List.of("diamond_pickaxe", "diamond_axe", "diamond_shovel", "diamond_sword");

    static LuckyPick.Stock stock() throws Exception {
        YamlConfiguration c = LuckyTableTest.config();
        Map<String, List<int[]>> loot = new LinkedHashMap<>();
        ConfigurationSection s = c.getConfigurationSection("lucky-blocks.loot");
        for (String id : s.getKeys(false)) loot.put(id, s.getConfigurationSection(id).getKeys(false).stream()
                .map(i -> s.getIntegerList(id + "." + i)).map(r -> new int[]{r.get(0), r.get(1)}).toList());
        return new LuckyPick.Stock() {
            @Override public List<int[]> loot(String id) { return loot.getOrDefault(id, List.of()); }
            @Override public List<String> any(String kind) {
                return switch (kind) {
                    case "tool" -> TOOLS;
                    case "guns" -> List.of("parts", "ammo", "grenades");
                    case "cars" -> List.of("part", "wheels", "service");
                    case "gadget" -> List.of("glider", "radio");
                    case "ammo" -> List.of("pistol", "rifle");
                    case "grenade" -> List.of("frag", "flash", "smoke");
                    case "car-part" -> List.of("chassis", "engine", "body");
                    default -> List.of(kind + "_a", kind + "_b", kind + "_c");
                };
            }
            @Override public int count(String kind) { return kind.equals("disc") ? 2 : 3; }
            @Override public String tier(String of, RandomGenerator r) { return "t" + (1 + r.nextInt(3)); }
        };
    }

    @Test void everyOutcomeOfTheTableIsWholeAndStaysWhatItIs() throws Exception {
        LuckyPick.Stock st = stock();
        Random r = new Random(3);
        for (String id : LuckyTableTest.shipped().keySet()) for (int i = 0; i < 200; i++) {
            String whole = LuckyPick.complete(id, r, st).toString();
            assertEquals(id, LuckyDebts.outcome(whole));
            assertEquals(whole, LuckyPick.of(whole).toString(), "through the file and back");
            assertEquals(whole, LuckyPick.complete(whole, r, st).toString(), "nothing is rolled twice");
        }
    }

    @Test void whatIsRolledAlong() throws Exception {
        LuckyPick.Stock st = stock();
        Random r = new Random(4);
        Set<String> tools = new HashSet<>();
        for (int i = 0; i < 400; i++) {
            tools.add(LuckyPick.complete("tool", r, st).with().get(0));
            int n = LuckyPick.complete("diamonds", r, st).number(0);
            assertTrue(n >= 10 && n <= 16);
            LuckyPick m = LuckyPick.complete("metals", r, st);
            assertTrue(m.number(0) >= 32 && m.number(0) <= 48 && m.number(1) >= 24 && m.number(1) <= 40);
            assertEquals(4, LuckyPick.complete("discs", r, st).with().size());
        }
        assertEquals(Set.copyOf(TOOLS), tools);
    }

    @Test void anOldDebtOrAWrongDetailGetsNewOnes() throws Exception {
        LuckyPick.Stock st = stock();
        Random r = new Random(5);
        assertTrue(TOOLS.contains(LuckyPick.complete("tool", r, st).with().get(0)));
        assertTrue(TOOLS.contains(LuckyPick.complete("tool:stick", r, st).with().get(0)));
        assertTrue(LuckyPick.complete("guns:ammo", r, st).toString().matches("guns:ammo:(pistol|rifle)"));
        assertTrue(LuckyPick.complete("cars:part", r, st).toString().matches("cars:part:(chassis|engine|body)_t[123]"));
        assertTrue(LuckyPick.complete("guns:grenades:frag", r, st).toString().matches("guns:grenades:\\w+,\\w+,\\w+"));
        assertTrue(LuckyPick.complete("diamonds:x", r, st).toString().matches("diamonds:\\d+"));
        assertEquals("gadget:radio", LuckyPick.complete("gadget:radio", r, st).toString());
        assertTrue(LuckyPick.complete("gadget:elevators", r, st).toString().matches("gadget:(glider|radio)"), "switched off here since");
    }
}
