package fun.cuzzilla.smp.polish.core.brawl;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.*;

/** Monsters as the 1.4.7 server made them (its own code), damage of a zombie measured. */
class MonstersTest {
    final Random rnd = new Random(7);

    @Test void slimesComeInThreeSizes() {
        Map<Integer, Integer> n = new TreeMap<>();
        for (int i = 0; i < 9000; i++) n.merge(Monsters.slime(rnd), 1, Integer::sum);
        assertEquals(List.of(1, 2, 4), List.copyOf(n.keySet()));
        for (int c : n.values()) assertEquals(3000, c, 250);
    }

    @Test void zombiesHitFourAndRarelyMore() {
        assertEquals(4, Monsters.zombie(null));
        assertEquals(4, Monsters.zombie("air"));
        assertEquals(10, Monsters.zombie("iron_sword"));
        assertEquals(7, Monsters.zombie("iron_shovel"));
        int armed = 0;
        for (int i = 0; i < 100_000; i++) if (Monsters.weapon(rnd) != null) armed++;
        assertEquals(1000, armed, 150);
    }

    @Test void armourIsRareAndStartsWithAHelmet() {
        int with = 0;
        for (int i = 0; i < 100_000; i++) {
            List<String> a = Monsters.armour(rnd);
            if (a.isEmpty()) continue;
            with++;
            assertTrue(a.get(0).endsWith("_helmet"));
            String metal = a.get(0).split("_")[0];
            assertTrue(a.stream().allMatch(p -> p.startsWith(metal + "_")), "one metal: " + a);
        }
        assertEquals(5000, with, 400);
    }

    @Test void elevenVillagersInsideTheVillage() {
        assertEquals(11, Monsters.VILLAGE.size());
        var village = Arenas.ALL.get(1);
        for (var v : Monsters.VILLAGE) assertTrue(v.x() > village.minX() && v.x() < village.maxX() && v.y() > village.floor());
    }

    /** 1.4.7: closer than 0.6 of its size, feet to feet, and the smallest never. Today's reach is wider: it hit whenever one could be hurt again. */
    @Test
    void aSlimeHurtsOnlyWhenItIsReallyOnYou() {
        assertTrue(Monsters.slimeTouches(2, 1.19 * 1.19));
        assertFalse(Monsters.slimeTouches(2, 1.2 * 1.2 + 1e-9));
        assertTrue(Monsters.slimeTouches(4, 2.39 * 2.39));
        assertFalse(Monsters.slimeTouches(4, 2.41 * 2.41));
        assertFalse(Monsters.slimeTouches(1, 0));
    }
}
