package fun.cuzzilla.smp.polish.core.brawl;

import fun.cuzzilla.smp.polish.core.brawl.Arenas.Arena;
import org.junit.jupiter.api.Test;

import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** Fighters, falling items and arenas are the original's. */
class TablesTest {
    @Test void everyFighterHasAKitAndAWayToHurt() {
        for (Fighter f : Fighter.values()) {
            Kits.Kit k = Kits.of(f);
            assertNotNull(k, f.name());
            assertEquals(f, k.fighter());
            assertTrue(k.hotbar().size() <= 9);
            assertTrue(k.jump() == 2 || k.jump() == 4 || k.jump() == 6);
            boolean bow = k.hotbar().stream().anyMatch(i -> i.material().equals("bow"));
            assertEquals(bow, k.hotbar().stream().anyMatch(i -> i.material().equals("arrow")), f + ": endless bows need one arrow");
            for (Kits.Item i : k.hotbar()) assertEquals(i.count() > 1 || i.material().equals("arrow"), i.refill(), f + " " + i);
        }
        assertEquals(new Hits147.Weapon(3, 2, 2, 0), Kits.of(Fighter.ZOMBIE).weapon(0));
        assertEquals(new Hits147.Weapon(1, 0, 1, 1), Kits.of(Fighter.BLAZE).weapon(0));
        assertEquals(new Hits147.Weapon(1, 0, 1, 0), Kits.of(Fighter.WITHER).weapon(0));
        assertEquals(Hits147.Weapon.FIST, Kits.of(Fighter.ZOMBIE).weapon(5));
        assertEquals(4 * 64, Kits.of(Fighter.CREEPER).hotbar().stream().filter(i -> i.material().equals("splash_harming_1")).mapToInt(Kits.Item::count).sum());
        assertEquals(new Hits147.Gear(6, 5, 88, 0), Kits.of(Fighter.ZOMBIE).gear());
        assertEquals(new Hits147.Gear(6, 8, 88, 2), Kits.of(Fighter.CACTUS).gear());
    }

    @Test void fourteenKindsEquallyLikelyInTheRightRhythm() {
        Random r = new Random(1);
        Map<Drops, Integer> n = new EnumMap<>(Drops.class);
        int least = 999, most = 0;
        for (int i = 0; i < 28_000; i++) {
            n.merge(Drops.roll(r), 1, Integer::sum);
            int w = Drops.wait(r);
            least = Math.min(least, w);
            most = Math.max(most, w);
        }
        assertEquals(14, n.size());
        for (var e : n.entrySet()) assertEquals(2000, e.getValue(), 250, e.getKey().name());
        assertEquals(50, least);
        assertEquals(79, most);
        assertEquals(5, n.keySet().stream().filter(d -> d.mob() != null).count());
        // measured: 37 items in 120 s
        assertEquals(37, 2400 / 64.5, 1);
    }

    @Test void itemsFallAroundTheMiddle() {
        Random r = new Random(2);
        Arenas.Point m = Arenas.ALL.get(4).middle();
        double near = 0;
        for (int i = 0; i < 5000; i++) {
            Drops.Spot s = Drops.spot(m, r);
            assertTrue(Math.abs(s.x() - m.x()) <= 50 && Math.abs(s.z() - m.z()) <= 50 && Math.abs(s.y() - m.y()) <= 1);
            if (Math.abs(s.x() - m.x()) < 25) near++;
        }
        assertEquals(0.75, near / 5000, 0.03, "a triangle, not a square");
    }

    @Test void arenas() {
        assertEquals(6, Arenas.ALL.size());
        Set<Object> all = new HashSet<>();
        for (Arena a : Arenas.ALL) {
            assertEquals(4, a.spawns().size());
            for (Arenas.Point p : a.spawns()) {
                assertTrue(all.add(p));
                assertTrue(p.x() > a.minX() && p.x() < a.maxX(), a.id());
                assertTrue(a.above().y() > p.y() + 10, a.id());
            }
            for (int i = 0; i < 4; i++) assertTrue(all.add(a.podium(i)));
            for (int c = 1; c <= 4; c++) for (int l = 1; l <= 5; l++) assertTrue(all.add(a.lamp(c, l)));
            // measured: with P1's first lost life the lamp at z 6 goes out, with P3's the one at -10
            assertEquals(new Arenas.Point(a.offset() + 5, 78, 6), a.lamp(1, 5));
            assertEquals(new Arenas.Point(a.offset() + 5, 78, -10), a.lamp(3, 5));
            assertEquals(new Arenas.Point(a.offset() + 5, 78, -14), a.lamp(4, 1));
        }
    }

    @Test void podiums() {
        assertEquals(new Arenas.Point(1071, 81, 17), Arenas.ALL.get(0).podium(0));
        assertEquals(new Arenas.Point(1071, 81, -16), Arenas.ALL.get(0).podium(3));
        assertEquals(new Arenas.Point(6083, 82, -18), Arenas.ALL.get(5).podium(3));
    }

    @Test void platesAndButtons() {
        assertEquals(List.of(1, 2, 3, 4, 0), List.of(Arenas.colourPlate(-7, 3), Arenas.colourPlate(-7, 1), Arenas.colourPlate(-7, -1),
                Arenas.colourPlate(-7, -3), Arenas.colourPlate(-6, 3)));
        assertEquals(Fighter.SKELETON, Arenas.fighterPlate(-7, -17));
        assertEquals(Fighter.CREEPER, Arenas.fighterPlate(-7, -23));
        assertEquals(Fighter.WITHER, Arenas.fighterPlate(-7, -31));
        assertNull(Arenas.fighterPlate(-7, -18));
        assertNull(Arenas.fighterPlate(-7, -33));
        assertEquals(0, Arenas.button(48, 65, -40));
        assertEquals(5, Arenas.button(48, 65, -45));
        assertEquals(-1, Arenas.button(48, 65, -38));
        assertEquals(-2, Arenas.button(48, 65, -39));
    }

    @Test
    void nobodyLandsInSomebodyElsesHeadAfterARound() {
        for (Arenas.Point room : java.util.List.of(Arenas.LOBBY, Arenas.FIGHTERS, Arenas.ARENA_ROOM)) {
            java.util.Set<Arenas.Point> taken = new java.util.LinkedHashSet<>();
            for (int i = 0; i < 15; i++) assertTrue(taken.add(Arenas.beside(room, taken::contains)));
            assertEquals(room, taken.iterator().next(), "alone: the original's spot");
            for (Arenas.Point q : taken) {
                assertTrue(Math.abs(q.z() - room.z()) <= 2 && q.x() - room.x() <= 2 && q.x() >= room.x() && q.y() == room.y(), q + " is free floor");
                assertEquals(0, Arenas.colourPlate(q.x(), q.z()));
            }
            assertEquals(room, Arenas.beside(room, q -> true), "full: never nowhere");
        }
    }
}
