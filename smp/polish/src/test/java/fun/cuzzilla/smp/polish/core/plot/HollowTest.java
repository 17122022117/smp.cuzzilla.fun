package fun.cuzzilla.smp.polish.core.plot;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HollowTest {
    private static Set<String> inside(int x, int y, int z, int thick, Hollow.Solid s) throws Exception {
        Set<String> got = new HashSet<>();
        Hollow.inside(x, y, z, thick, s, (a, b, c) -> got.add(a + "," + b + "," + c));
        return got;
    }

    @Test
    void aBoxThatFitsTheBuildKeepsItsWalls() throws Exception {
        assertEquals(27, inside(5, 5, 5, 0, (x, y, z) -> true).size());
        assertEquals(inside(5, 5, 5, 0, (x, y, z) -> true), inside(5, 5, 5, 1, (x, y, z) -> true));
        assertEquals(Set.of("2,2,2"), inside(5, 5, 5, 2, (x, y, z) -> true));
        assertTrue(inside(5, 5, 5, 3, (x, y, z) -> true).isEmpty());
        assertTrue(inside(5, 5, 2, 0, (x, y, z) -> true).isEmpty());
        assertTrue(inside(1, 1, 1, 0, (x, y, z) -> true).isEmpty());
    }

    @Test
    void theBuildCountsNotTheBox() throws Exception {
        // a 5 x 5 x 5 cube standing in the middle of a 9 x 9 x 9 box
        Set<String> got = inside(9, 9, 9, 0, (x, y, z) -> x > 1 && x < 7 && y > 1 && y < 7 && z > 1 && z < 7);
        assertEquals(27, got.size());
        assertTrue(got.contains("4,4,4") && got.contains("3,3,3") && !got.contains("2,3,3"));
    }

    @Test
    void aClosedRoomIsInsideAndAnOpenOneIsNot() throws Exception {
        Hollow.Solid room = (x, y, z) -> x != 3 || y != 3 || z != 3;                       // one air block in a 7 x 7 x 7
        assertEquals(125, inside(7, 7, 7, 0, room).size());
        Hollow.Solid shaft = (x, y, z) -> x != 3 || z != 3 || y < 3;                       // open to the top: gets walls of its own
        Set<String> got = inside(7, 7, 7, 0, shaft);
        assertTrue(!got.contains("3,3,3") && !got.contains("2,4,3") && !got.contains("3,2,3") && got.contains("1,3,3"));
    }
}
