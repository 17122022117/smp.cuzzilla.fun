package fun.cuzzilla.smp.polish.core;

import fun.cuzzilla.smp.polish.core.BaseRules.Area;
import fun.cuzzilla.smp.polish.core.BaseRules.Bed;
import fun.cuzzilla.smp.polish.core.BaseRules.Other;
import fun.cuzzilla.smp.polish.core.BaseRules.Verdict;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class BaseRulesTest {
    static final UUID ME = new UUID(0, 1), FRIEND = new UUID(0, 2), OTHER = new UUID(0, 3);

    static Verdict check(Area a, List<Other> bases, List<Bed> beds) {
        return BaseRules.check(ME, a, 0.5, 0.5, 150, 48, bases, beds, (x, y) -> x.equals(FRIEND) || y.equals(FRIEND));
    }

    static Area at(int x, int z, int r) { return new Area("world", x, z, r); }

    @Test void theSquareIsWholeBlocksAndFullHeight() {
        Area a = at(1000, -1000, 48);
        assertTrue(a.contains("world", 1048, -1048));
        assertTrue(a.contains("world", 952, -952));
        assertFalse(a.contains("world", 1049, -1000));
        assertFalse(a.contains("world", 1000, -1049));
        assertFalse(a.contains("world_nether", 1000, -1000));
    }

    @Test void spawnCountsFromTheEdgeOfTheSquare() {
        assertEquals(Verdict.SPAWN, check(at(0, 0, 48), List.of(), List.of()));
        assertEquals(Verdict.SPAWN, check(at(198, 0, 48), List.of(), List.of()));      // its edge: 149.5 away
        assertEquals(Verdict.OK, check(at(199, 0, 48), List.of(), List.of()));         // 150.5
        assertEquals(Verdict.SPAWN, check(at(214, 0, 64), List.of(), List.of()), "bigger reaches further");
        assertEquals(Verdict.SPAWN, check(at(-196, 0, 48), List.of(), List.of()));
    }

    @Test void friendsMayTouchOthersNeedABlockBetween() {
        Area a = at(1000, 1000, 48);
        List<Other> friend = List.of(new Other(FRIEND, at(1097, 1000, 48))), other = List.of(new Other(OTHER, at(1097, 1000, 48)));
        assertEquals(0, a.gap(friend.get(0).area()));
        assertEquals(Verdict.OK, check(a, friend, List.of()));
        assertEquals(Verdict.OTHER_BASE, check(a, other, List.of()));
        assertEquals(Verdict.OK, check(a, List.of(new Other(OTHER, at(1098, 1000, 48))), List.of()));
        assertEquals(Verdict.FRIENDS_BASE, check(a, List.of(new Other(FRIEND, at(1096, 1000, 48))), List.of()));
        assertEquals(Verdict.FRIENDS_BASE, check(at(1000, 1000, 64), friend, List.of()), "growing into it is an overlap too");
        assertEquals(Verdict.OK, check(a, List.of(new Other(ME, at(1000, 1000, 48))), List.of()), "my own is no obstacle");
        assertEquals(Verdict.OK, check(a, List.of(new Other(OTHER, new Area("world_nether", 1000, 1000, 48))), List.of()));
    }

    @Test void aStrangersBedKeepsABaseAway() {
        Area a = at(1000, 1000, 48);
        assertEquals(Verdict.BED, check(a, List.of(), List.of(new Bed(OTHER, "world", 1048, 1048))));
        assertEquals(Verdict.OK, check(a, List.of(), List.of(new Bed(OTHER, "world", 1049, 1000))));
        assertEquals(Verdict.OK, check(a, List.of(), List.of(new Bed(FRIEND, "world", 1000, 1000), new Bed(ME, "world", 1000, 1000))));
        assertEquals(Verdict.BED, check(at(1000, 1000, 64), List.of(), List.of(new Bed(OTHER, "world", 1064, 1000))));
    }
}
