package fun.cuzzilla.smp.polish.core;

import fun.cuzzilla.smp.polish.core.LuckyTable.Cell;
import fun.cuzzilla.smp.polish.core.LuckyTable.Tier;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** The lucky block's table, rolls and rules (docs/LUCKY-PLAN.md), and the shipped table read from config.yml. */
class LuckyTableTest {
    static YamlConfiguration config() throws Exception {
        try (var in = new InputStreamReader(LuckyTableTest.class.getResourceAsStream("/config.yml"), StandardCharsets.UTF_8)) {
            return YamlConfiguration.loadConfiguration(in);
        }
    }

    static Map<String, Integer> shipped() throws Exception {
        ConfigurationSection t = config().getConfigurationSection("lucky-blocks.table");
        Map<String, Integer> w = new LinkedHashMap<>();
        for (String k : t.getKeys(false)) w.put(k, t.getInt(k));
        return w;
    }

    @Test void theShippedTableIsWholeAndNamesEveryOutcomeOnce() throws Exception {
        Map<String, Integer> w = shipped();
        assertEquals(List.of(), LuckyTable.problems(w));
        assertEquals(LuckyTable.OUTCOMES.keySet(), w.keySet(), "every outcome has a weight, none unknown");
        assertEquals(LuckyTable.OUTCOMES.keySet(), LuckyTable.TIERS.keySet(), "every outcome has a tier");
        Map<Tier, Integer> tiers = LuckyTable.tierChances(w);
        assertEquals(Map.of(Tier.TRAP, 45, Tier.COMMON, 31, Tier.UNCOMMON, 15, Tier.RARE, 5, Tier.EPIC, 1, Tier.JACKPOT, 3), tiers);
    }

    /**
     * Owner 2026-12-21: "addictive but not necessarily worth it, like CS2 cases": on average less comes out than goes in.
     * Values in iron ingots (gold 2, diamond 16, ...), the recipe = 4 gold blocks + 2 diamonds + pearl + dropper +
     * amethyst block = 113. The average must stay between 35 and 50 % of that (owner 2026-12-26: bought in numbers, not
     * expecting a profit; it was 50 to 80 %).
     */
    @Test void onAverageLessComesOutThanGoesIn() throws Exception {
        YamlConfiguration c = config();
        Map<String, Double> price = Map.ofEntries(Map.entry("iron_ingot", 1.0), Map.entry("gold_ingot", 2.0), Map.entry("diamond", 16.0),
                Map.entry("golden_carrot", 2.0), Map.entry("experience_bottle", 1.0), Map.entry("ender_pearl", 6.0),
                Map.entry("golden_apple", 17.0), Map.entry("coal", 0.3), Map.entry("netherite_ingot", 60.0), Map.entry("totem_of_undying", 60.0));
        double cost = 4 * 9 * 2 + 2 * 16 + 6 + 1 + 2;
        Map<String, Double> value = new HashMap<>();
        ConfigurationSection loot = c.getConfigurationSection("lucky-blocks.loot");
        for (String id : loot.getKeys(false)) {
            double v = 0;
            ConfigurationSection s = loot.getConfigurationSection(id);
            for (String item : s.getKeys(false)) {
                List<Integer> r = s.getIntegerList(item);
                assertTrue(price.containsKey(item), "no price for " + item);
                v += (r.get(0) + r.get(r.size() - 1)) / 2.0 * price.get(item);
            }
            value.put(id, v);
        }
        value.put("books", c.getInt("lucky-blocks.books") * 30.0);                       // a level-30 book ~ 30
        value.put("discs", c.getInt("lucky-blocks.discs") * 35.0);                       // disc 10 + trim template 25
        value.put("tool", 78 + c.getInt("lucky-blocks.tool-diamonds") * 16.0);         // diamond tool + level-30 enchant
        value.put("guns", 25.0);
        value.put("cars", 27.0);                                                         // a part ~ 25, wheels ~ 36, service ~ 20
        value.put("gadget", 10.0);
        value.put("loader", 3 * 9 * 16.0 + 60 + 7 + 4);                                  // 3 diamond blocks, netherite, an eye, obsidian
        value.put("sheep", 8.0);
        value.put("dead-bush", 2.0);
        double ev = LuckyTable.expectedValue(shipped(), value);
        assertTrue(ev < cost * 0.5 && ev > cost * 0.35, "average return " + ev + " of " + cost);
    }

    @Test void problemsNameWhatIsWrong() {
        assertEquals(List.of("unknown outcome nope", "negative weight for coal", "weights add up to 49, not 100"),
                LuckyTable.problems(linked("nope", 50, "coal", -1)));
        assertEquals(List.of(), LuckyTable.problems(linked("coal", 100)));
    }

    static Map<String, Integer> linked(Object... kv) {
        Map<String, Integer> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], (Integer) kv[i + 1]);
        return m;
    }

    @Test void rollsFollowTheWeightsAndSkipWhatCantHappen() throws Exception {
        Random r = new Random(7);
        Map<String, Integer> w = shipped();
        Map<String, Integer> seen = new HashMap<>();
        int n = 200_000;
        for (int i = 0; i < n; i++) seen.merge(LuckyTable.roll(r, w, Set.of()), 1, Integer::sum);
        for (var e : w.entrySet()) assertEquals(e.getValue() / 100.0, seen.getOrDefault(e.getKey(), 0) / (double) n, 0.004, e.getKey());
        for (int i = 0; i < 2000; i++) assertNotEquals("guns", LuckyTable.roll(r, w, Set.of("guns")));
        assertNull(LuckyTable.roll(r, linked("coal", 100), Set.of("coal")));
        assertNull(LuckyTable.roll(r, linked("coal", 0), Set.of()));
        assertEquals("coal", LuckyTable.roll(r, linked("nope", 50, "coal", 50), Set.of()), "unknown ids never come up");
    }

    @Test void amountsStayInTheirRange() {
        Random r = new Random(1);
        Set<Integer> got = new HashSet<>();
        for (int i = 0; i < 500; i++) got.add(LuckyTable.amount(r, 3, 5));
        assertEquals(Set.of(3, 4, 5), got);
        assertEquals(4, LuckyTable.amount(r, 4, 4));
        int x = LuckyTable.amount(r, 9, 7);
        assertTrue(x >= 7 && x <= 9);
    }

    @Test void theCooldownCountsFromTheLastOpening() {
        assertEquals(0, LuckyTable.waitMillis(null, 5000, 10_000));
        assertEquals(4000, LuckyTable.waitMillis(1000L, 7000, 10_000));
        assertEquals(0, LuckyTable.waitMillis(1000L, 11_000, 10_000));
        assertEquals(0, LuckyTable.waitMillis(1000L, 50_000, 10_000));
    }

    @Test void kindsTiersAndAnnouncements() {
        assertTrue(LuckyTable.announced("netherite") && LuckyTable.announced("totem") && LuckyTable.announced("sheep")
                && LuckyTable.announced("confetti") && LuckyTable.announced("dead-bush"));
        assertFalse(LuckyTable.announced("diamonds") || LuckyTable.announced("tnt") || LuckyTable.announced("nope"));
        assertEquals(LuckyTable.Kind.BAD, LuckyTable.kind("lava"));
        assertEquals(Tier.JACKPOT, LuckyTable.tier("netherite"));
        assertEquals(Tier.EPIC, LuckyTable.tier("tool"));
        assertEquals(Tier.TRAP, LuckyTable.tier("pit"));
        assertTrue(LuckyTable.better("coal", null));
        assertTrue(LuckyTable.better("diamonds", "metals"));
        assertFalse(LuckyTable.better("metals", "diamonds"));
        assertFalse(LuckyTable.better("food", "metals"), "equal tiers keep the first pull");
        assertTrue(LuckyTable.better("metals", "nope"));
        assertFalse(LuckyTable.better("nope", "metals"));
        assertEquals(10, LuckyTable.total(List.of(3, 7)));
        assertEquals(0, LuckyTable.expectedValue(Map.of(), Map.of()));
    }

    @Test void theSpinEndsOnTheResultAfterANearMiss() {
        Random r = new Random(3);
        for (Tier t : Tier.values()) {
            List<Tier> s = LuckyTable.spin(t, 12, r);
            assertEquals(12, s.size());
            assertEquals(t, s.get(11), "settles on the real tier");
            Tier tease = s.get(10);
            switch (t) {
                case TRAP -> assertEquals(Tier.RARE, tease);
                case COMMON -> assertEquals(Tier.UNCOMMON, tease);
                case UNCOMMON -> assertEquals(Tier.RARE, tease);
                case RARE -> assertEquals(Tier.EPIC, tease);
                case EPIC, JACKPOT -> assertEquals(Tier.EPIC, tease);
            }
            for (int i = 1; i < 10; i++) assertNotEquals(s.get(i - 1), s.get(i), "every tick shows a new colour");
            for (int i = 0; i < 10; i++) assertNotEquals(Tier.JACKPOT, s.get(i), "the spin never flashes gold: gold means gold");
        }
        assertEquals(2, LuckyTable.spin(Tier.COMMON, 1, r).size());
    }

    @Test void theLavaRingLeavesOneWayOutWhereYouLook() {
        List<Cell> ring = LuckyTable.lavaRing(0, -1);                 // facing north
        assertEquals(15, ring.size());
        assertFalse(ring.contains(new Cell(0, 0, -2)));
        assertTrue(ring.contains(new Cell(0, 0, 2)) && ring.contains(new Cell(-2, 0, -2)));
        assertFalse(LuckyTable.lavaRing(1, 0).contains(new Cell(2, 0, 0)));
        assertFalse(LuckyTable.lavaRing(1, 1).contains(new Cell(2, 0, 0)), "a diagonal facing opens the x side");
        assertFalse(LuckyTable.lavaRing(0, 0).contains(new Cell(0, 0, 2)));
        for (Cell c : ring) assertTrue(Math.max(Math.abs(c.dx()), Math.abs(c.dz())) == 2 && c.dy() == 0);
    }

    @Test void theCageWallsYouInWithRoomToStand() {
        List<Cell> cage = LuckyTable.cage();
        assertEquals(16 + 9, cage.size());
        assertFalse(cage.contains(new Cell(0, 0, 0)) || cage.contains(new Cell(0, 1, 0)), "your own column stays free");
        assertTrue(cage.contains(new Cell(0, 2, 0)), "a roof");
    }

    @Test void thePitIsDeepWithWaterAtTheBottom() {
        assertEquals(9 * 9, LuckyTable.pitShaft(10).size());
        assertTrue(LuckyTable.pitShaft(10).contains(new Cell(0, -9, 0)));
        assertFalse(LuckyTable.pitShaft(10).contains(new Cell(0, -10, 0)));
        assertEquals(9, LuckyTable.pitWater(10).size());
        assertTrue(LuckyTable.pitWater(10).stream().allMatch(c -> c.dy() == -10));
    }

    @Test void theLaunchReachesTheWantedHeight() {
        for (double h : new double[]{3, 12, 20}) assertEquals(h, LuckyTable.peak(LuckyTable.launchSpeed(h)), 0.05);
        assertEquals(0, LuckyTable.peak(0));
        assertTrue(LuckyTable.launchSpeed(12) > 1.0 && LuckyTable.launchSpeed(12) < 2.0);
    }
}
