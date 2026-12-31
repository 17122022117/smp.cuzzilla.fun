package fun.cuzzilla.smp.polish.core.brawl;

import fun.cuzzilla.smp.polish.core.brawl.Arenas.Point;
import fun.cuzzilla.smp.polish.core.brawl.Towers.Side;
import fun.cuzzilla.smp.polish.core.brawl.Towers.Tower;
import fun.cuzzilla.smp.polish.core.brawl.Towers.Want.Kind;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** Tower Control changes what it changed on the original (block by block after every plate, December 2026). */
class TowersTest {
    static Tower tower(String id) {
        return Towers.ALL.stream().filter(t -> t.id().equals(id)).findFirst().orElseThrow();
    }

    /** A made-up world: every block is its own name, so a move is visible. */
    static Map<Point, String> look(Tower t, Side holder) {
        Map<Point, String> m = new HashMap<>();
        Towers.wants(t, holder).forEach((at, w) -> m.put(at, w.kind() == Kind.LIKE ? w.from().toString() : w.kind().name()));
        return m;
    }

    static int changed(Map<Point, String> a, Map<Point, String> b) {
        assertEquals(a.keySet(), b.keySet());
        return (int) a.keySet().stream().filter(k -> !a.get(k).equals(b.get(k))).count();
    }

    @Test void untouchedLooksLikeTheMap() {
        for (Tower t : Towers.ALL) look(t, null).forEach((at, w) -> assertEquals(at.toString(), w, t.id()));
    }

    @Test void theBridgeRaisesTheStepsOfItsSide() {
        var gold = look(tower("bridge"), Side.GOLD);
        for (int x = 6015; x <= 6022; x++) {
            assertEquals(new Point(x, 60, -5).toString(), gold.get(new Point(x, 61, -5)));
            assertEquals("PISTON_HEAD", gold.get(new Point(x, 60, -5)));
            assertEquals(new Point(x, 60, -3).toString(), gold.get(new Point(x, 60, -3)));
        }
        // measured: the column under the plate one lower, from y 62 down to 50
        assertEquals("AIR", gold.get(new Point(6029, 62, -5)));
        assertEquals(new Point(6029, 62, -5).toString(), gold.get(new Point(6029, 61, -5)));
        assertEquals(new Point(6029, 51, -5).toString(), gold.get(new Point(6029, 50, -5)));
        assertNull(gold.get(new Point(6029, 49, -5)), "the piston stays");
        assertNull(gold.get(new Point(6029, 63, -5)), "the piston stays");
    }

    @Test void nestAndHealthBelongToWhoeverHoldsTheSniperTower() {
        Tower t = tower("sniper");
        Towers s = new Towers();
        assertFalse(s.heals(t, Side.GOLD), "measured: nothing until somebody took it");
        assertFalse(s.heals(t, Side.IRON));
        assertTrue(s.take(t, Side.IRON));
        assertFalse(s.take(t, Side.IRON), "a second step changes nothing");
        assertTrue(s.heals(t, Side.IRON));
        assertFalse(s.heals(t, Side.GOLD));
        assertTrue(s.take(t, Side.GOLD));
        assertTrue(s.heals(t, Side.GOLD));
        assertFalse(s.heals(t, Side.IRON));
        assertEquals(new Point(6071, 68, -9), t.health().get(Side.GOLD));
        s.reset();
        assertFalse(s.heals(t, Side.GOLD));
        assertNull(s.holder(t));
    }

    @Test void theLavaTowerLightsAnXOfItsMetal() {
        Tower t = tower("lava");
        var gold = look(t, Side.GOLD);
        assertEquals(10, gold.size());
        assertEquals(5, changed(look(t, null), gold));
        assertEquals(new Point(6025, 43, -5).toString(), gold.get(new Point(6023, 45, -11)));
        assertEquals(new Point(6025, 43, -3).toString(), look(t, Side.IRON).get(new Point(6023, 45, 3)));
        assertEquals(10, changed(gold, look(t, Side.IRON)), "measured: one X goes, the other comes");
    }

    @Test void noTwoTowersShareABlock() {
        Set<Point> all = new HashSet<>();
        for (Tower t : Towers.ALL) for (Point at : Towers.wants(t, null).keySet()) assertTrue(all.add(at), t.id() + " " + at);
    }

    @Test void goingBackAndForthEndsWhereItBegan() {
        for (Tower t : Towers.ALL) assertEquals(0, changed(look(t, Side.GOLD), look(t, Side.GOLD)));
        assertEquals(26, changed(look(tower("bonus"), Side.GOLD), look(tower("bonus"), Side.IRON)), "both columns, 13 each");
    }
}
