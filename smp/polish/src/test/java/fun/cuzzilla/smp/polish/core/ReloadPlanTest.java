package fun.cuzzilla.smp.polish.core;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

/** The reload timeline server and client share, with the shipped timings (gun-actions.yml, from TaCZ). */
class ReloadPlanTest {
    private static final Map<String, Map<String, Object>> GUNS = load();

    @SuppressWarnings("unchecked")
    private static Map<String, Map<String, Object>> load() {
        try {
            return (Map<String, Map<String, Object>>) ((Map<String, Object>) new Yaml().load(
                    Files.readString(Path.of("src/main/resources/gun-actions.yml")))).get("guns");
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Double> times(String id) {
        Map<String, Double> t = new HashMap<>();
        ((Map<String, Number>) GUNS.get(id).get("reload")).forEach((k, v) -> t.put(k, v.doubleValue()));
        return t;
    }

    @Test void magazineGoesInAsAWhole() {
        ReloadPlan p = ReloadPlan.of(times("ak47"), 12, 30, 999, 0, false);
        assertArrayEquals(new long[] {1550}, p.at);
        assertArrayEquals(new int[] {18}, p.rounds);
        assertEquals(2000, p.end);
        assertFalse(p.tube);
        assertSame(p, p.cut(500), "a shot doesn't cut a magazine change");
        assertEquals(2600, ReloadPlan.of(times("ak47"), 0, 30, 999, 0, false).end, "empty: the bolt too");
        assertEquals(2290, ReloadPlan.of(times("ak47"), 1, 40, 999, 3, false).end, "the long magazine's own time");
        assertArrayEquals(new int[] {5}, ReloadPlan.of(times("ak47"), 12, 30, 5, 0, false).rounds, "as many as carried");
        assertNull(ReloadPlan.of(times("ak47"), 30, 30, 999, 0, false));
        assertNull(ReloadPlan.of(times("ak47"), 3, 30, 0, 0, false));
    }

    @Test void shellsGoInOneByOneAndAShotCutsIt() {
        ReloadPlan p = ReloadPlan.of(times("m870"), 4, 6, 999, 0, false);
        assertArrayEquals(new long[] {620, 1290}, p.at);                // intro .37 + .25, then a loop of .67 each
        assertEquals(370 + 2 * 670, p.finishing);
        assertEquals(370 + 2 * 670 + 170, p.end);
        ReloadPlan cut = p.cut(700);
        assertArrayEquals(new long[] {620}, cut.at);
        assertEquals(870, cut.end);
        ReloadPlan empty = ReloadPlan.of(times("m870"), 0, 6, 999, 0, false);
        assertEquals(6, empty.at.length);
        assertEquals(1350, empty.at[0], "the first one drops into the chamber");
        assertEquals(2130 + 250, empty.at[1]);
        ReloadPlan last = ReloadPlan.of(times("m870"), 0, 6, 1, 0, false);
        assertEquals(2130 + 170, last.end, "one shell carried: the intro, then close");
    }

    @Test void theKarLoadsAClipUnlessAScopeIsInTheWay() {
        ReloadPlan clip = ReloadPlan.of(times("kar98"), 0, 5, 999, 0, false);
        assertArrayEquals(new int[] {5}, clip.rounds);
        assertEquals(3000, clip.end);
        ReloadPlan scoped = ReloadPlan.of(times("kar98"), 0, 5, 999, 0, true);
        assertEquals(5, scoped.at.length);
        assertEquals(750 + 5 * 680 + 600, scoped.end);
    }

    @Test void theM1014TakesTwoAtATime() {
        ReloadPlan p = ReloadPlan.of(times("m1014"), 2, 7, 999, 0, false);
        assertArrayEquals(new int[] {2, 2, 1}, p.rounds);
        assertArrayEquals(new long[] {830, 1530, 2230}, p.at);
    }

    @Test void everyGunAddsUp() {
        assertEquals(38, GUNS.size());
        for (String id : GUNS.keySet())
            for (int mag = 0; mag < 8; mag++)
                for (int reserve : new int[] {1, 2, 3, 999})
                    for (int level = 0; level < 4; level++) {
                        ReloadPlan p = ReloadPlan.of(times(id), mag, 8, reserve, level, level % 2 == 0);
                        String what = id + " " + mag + "/8 +" + reserve + " mag" + level;
                        assertEquals(Math.min(8 - mag, reserve), Arrays.stream(p.rounds).sum(), what);
                        for (int i = 0; i < p.at.length; i++) {
                            assertTrue(p.at[i] > (i == 0 ? 200 : p.at[i - 1]) && p.rounds[i] > 0, what);
                            assertTrue(p.at[i] <= p.finishing, what + ": the last one is in before the closing movement");
                        }
                        assertTrue(p.end - p.at[p.at.length - 1] >= 120, what + ": the rounds are in well before it may fire");
                        assertTrue(p.end < 11000, what + ": " + p.end);
                    }
    }
}
