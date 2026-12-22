package fun.cuzzilla.smp.polish.core;

import fun.cuzzilla.smp.polish.core.DeathmatchRules.Block;
import fun.cuzzilla.smp.polish.core.DeathmatchRules.Point;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class DeathmatchRulesTest {
    static final List<Point> SPAWNS = List.of(new Point(-20, 0, 0), new Point(20, 0, 0), new Point(0, 0, 20));

    @Test void spawnIsFarthestFromTheNearestEnemy() {
        assertEquals(new Point(20, 0, 0), DeathmatchRules.pickSpawn(SPAWNS, List.of(new Point(-18, 0, 0)), 0));
        // two enemies: the spot whose NEAREST enemy is farthest
        Point p = DeathmatchRules.pickSpawn(SPAWNS, List.of(new Point(-18, 0, 0), new Point(18, 0, 0)), 0);
        assertEquals(new Point(0, 0, 20), p);
    }

    @Test void emptyServerRotates() {
        assertEquals(SPAWNS.get(0), DeathmatchRules.pickSpawn(SPAWNS, List.of(), 0));
        assertEquals(SPAWNS.get(1), DeathmatchRules.pickSpawn(SPAWNS, List.of(), 1));
        assertEquals(SPAWNS.get(2), DeathmatchRules.pickSpawn(SPAWNS, List.of(), -1));
        assertNull(DeathmatchRules.pickSpawn(List.of(), List.of(), 0));
    }

    @Test void deployCountdownRoundsUpAndStops() {
        assertEquals(10, DeathmatchRules.deployLeft(10_000, 0));
        assertEquals(10, DeathmatchRules.deployLeft(10_000, 1), "9.999 s left still reads 10");
        assertEquals(1, DeathmatchRules.deployLeft(10_000, 9_999));
        assertEquals(0, DeathmatchRules.deployLeft(10_000, 10_000));
        assertEquals(0, DeathmatchRules.deployLeft(10_000, 99_000), "never negative");
    }

    @Test void autoDeployWhenTimeIsUpButNotWhileTheResultShows() {
        assertFalse(DeathmatchRules.autoDeploy(10_000, 9_999, false));
        assertTrue(DeathmatchRules.autoDeploy(10_000, 10_000, false));
        assertFalse(DeathmatchRules.autoDeploy(10_000, 50_000, true), "the round's result: everyone deploys at the next start");
    }

    @Test void onlySomeoneWhoIsThereIsPutOnTheMapByTheClock() {
        long start = 100_000, now = 110_000, recent = 30_000;
        assertFalse(DeathmatchRules.present(null, start, now, recent), "never touched anything since joining: held");
        assertTrue(DeathmatchRules.present(start + 1, start, now, recent), "a key or click in this wait");
        assertTrue(DeathmatchRules.present(start - 5_000, start, now, recent), "fighting until they died a moment ago");
        assertFalse(DeathmatchRules.present(start - 40_000, start, now, recent), "idle since before the last life: no free kill");
    }

    @Test void cameraStaysWhereYouDiedUnlessThatIsNowhere() {
        Point fallback = new Point(0.5, 64, -27.5);
        Point died = new Point(3, 64, 4);
        assertEquals(died, DeathmatchRules.camera(died, true, 64, fallback));
        assertEquals(new Point(3, 73, 4), DeathmatchRules.camera(new Point(3, 73, 4), true, 64, fallback), "the roof is fine");
        assertEquals(fallback, DeathmatchRules.camera(new Point(3, 10, 4), true, 64, fallback), "fell out of the map");
        assertEquals(fallback, DeathmatchRules.camera(died, false, 64, fallback), "outside the border");
        assertEquals(fallback, DeathmatchRules.camera(null, true, 64, fallback), "never died: just joined");
    }

    @Test void roundEndsOnKillsOrTime() {
        assertEquals("kills", DeathmatchRules.roundOver(Map.of("a", 30), 30, 0, 1, 600_000));
        assertNull(DeathmatchRules.roundOver(Map.of("a", 29), 30, 0, 1, 600_000));
        assertEquals("time", DeathmatchRules.roundOver(Map.of(), 30, 0, 600_000, 600_000));
        assertNull(DeathmatchRules.roundOver(Map.of("a", 99), 0, 0, 1, 0), "0 = no limit");
    }

    @Test void rankingByKillsThenDeathsThenName() {
        var kills = Map.of("bob", 5, "amy", 5, "cat", 9, "dan", 5);
        var deaths = Map.of("bob", 1, "amy", 3, "dan", 1);
        assertEquals(List.of("cat", "bob", "dan", "amy"), DeathmatchRules.ranking(kills, deaths));
    }

    @Test void codStyleRegen() {
        assertEquals(10, DeathmatchRules.regen(10, 20, 1000, 3000, 4000, 6, 0.5), 1e-9, "hit 2 s ago: nothing");
        assertEquals(13, DeathmatchRules.regen(10, 20, 1000, 6000, 4000, 6, 0.5), 1e-9);
        assertEquals(20, DeathmatchRules.regen(19, 20, 0, 9000, 4000, 6, 0.5), 1e-9, "capped at max");
    }

    @Test void placeholderArenaIsClosedSymmetricAndHasSpawnsOnTheFloor() {
        List<Block> blocks = DeathmatchRules.placeholder();
        Set<String> floor = new HashSet<>(), wall = new HashSet<>();
        for (Block b : blocks) {
            if (b.y() == -1) floor.add(b.x() + "," + b.z());
            if (Math.abs(b.x()) == 30 || Math.abs(b.z()) == 30) wall.add(b.x() + "," + b.z());
        }
        assertEquals(61 * 61, floor.size(), "a full floor");
        assertEquals(4 * 60, wall.size(), "walls all the way round");
        List<Point> spawns = DeathmatchRules.placeholderSpawns();
        assertTrue(spawns.size() >= 12);
        Set<String> solid = new HashSet<>();
        for (Block b : blocks) if (b.y() >= 0 && !b.type().equals("air")) solid.add(b.x() + "," + b.y() + "," + b.z());
        for (Point s : spawns) {
            int x = (int) Math.floor(s.x()), z = (int) Math.floor(s.z());
            assertTrue(Math.abs(x) < 30 && Math.abs(z) < 30, "inside the walls: " + s);
            assertFalse(solid.contains(x + ",0," + z) || solid.contains(x + ",1," + z), "not inside cover: " + s);
        }
    }
}
