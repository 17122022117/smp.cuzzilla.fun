package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.*;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

class TrackSlotsTest {
    /** A straight highway's bounds: 2.4 km along x. */
    private static final int[] ROAD = {-40, -2, -90, 2390, 40, 90};

    private static Map<String, Boolean> squares(String... ids) {
        Map<String, Boolean> m = new LinkedHashMap<>();
        for (String id : ids) m.put(id, false);
        return m;
    }

    @Test void aLongTrackMovesNoOtherOneWhateverItsName() {
        // the race server's own stamp when the highways came: every slot in it stays, or a track is built again on the live server
        Map<String, Integer> live = new TreeMap<>(Map.of("foundry", 0, "proving", 1, "quarry_dash", 2, "ridgeway", 3, "cauldron", 4, "cedar_pass", 5));
        live.putAll(Map.of("coldlight", 6, "dockyard", 7, "night_shift", 8, "old_town", 9, "rust_canyon", 10, "the_lot", 11));
        Map<String, Boolean> now = new TreeMap<>(squares(live.keySet().toArray(new String[0])));
        now.put("bayline", false);
        now.put("long_mile", TrackSlots.isLong(ROAD));
        Map<String, Integer> next = TrackSlots.assign(live, now);
        live.forEach((id, slot) -> assertEquals(slot, next.get(id), id));
        assertEquals(12, next.get("bayline"));
        assertEquals(TrackSlots.FIRST_LONG, next.get("long_mile"));
        assertEquals(next, TrackSlots.assign(next, now), "and again on the next start");
    }

    @Test void aTrackThatNeedsTheOtherKindOfSlotGetsOne() {
        assertEquals(TrackSlots.FIRST_LONG, TrackSlots.assign(Map.of("a", 3), Map.of("a", true)).get("a"));
        assertEquals(0, TrackSlots.assign(Map.of("a", TrackSlots.FIRST_LONG), Map.of("a", false)).get("a"));
        assertNotEquals(TrackSlots.assign(Map.of(), Map.of("a", true, "b", true)).get("a"), TrackSlots.assign(Map.of(), Map.of("a", true, "b", true)).get("b"));
    }

    @Test void longCopiesLieApartFromEachOtherAndFromEverySquare() {
        assertNull(TrackSlots.tooBig(ROAD));
        assertNotNull(TrackSlots.tooBig(new int[] {0, 0, 0, 5000, 5, 100}));
        assertNotNull(TrackSlots.tooBig(new int[] {0, 0, 0, 2000, 5, 600}));
        int m = TrackSlots.MARGIN;
        for (int n = 0; n < 2; n++)
            for (int c = 0; c < 6; c++) {
                int[] o = TrackSlots.offset(TrackSlots.FIRST_LONG + n, c, ROAD);
                int x0 = ROAD[0] + o[0], x1 = ROAD[3] + o[0], z0 = ROAD[2] + o[2], z1 = ROAD[5] + o[2];
                assertEquals(TrackSlots.BASE_Y, o[1]);
                assertTrue(x0 >= TrackSlots.SLOT + m, "east of the lobby");
                assertTrue(z1 < -TrackSlots.DEEP, "on the other side of the squares, which begin at z = " + m);
                assertTrue(x0 >= TrackSlots.SLOT + n * TrackSlots.LONG + m && x1 < TrackSlots.SLOT + (n + 1) * TrackSlots.LONG, "in its own column");
                assertTrue(z0 >= -TrackSlots.DEEP * (c + 2) + m && z1 < -TrackSlots.DEEP * (c + 1), "in its own strip");
            }
    }

    @Test void aTrackKeepsItsSlotAndNewOnesTakeTheFreeOnes() {
        Map<String, Integer> first = TrackSlots.assign(Map.of(), squares("foundry", "proving", "ridgeway"));
        assertEquals(Map.of("foundry", 0, "proving", 1, "ridgeway", 2), first);
        Map<String, Integer> next = TrackSlots.assign(first, squares("alpha", "foundry", "ridgeway"));
        assertEquals(0, next.get("foundry"));
        assertEquals(2, next.get("ridgeway"));
        assertEquals(1, next.get("alpha"), "the slot proving left");
        Map<String, Integer> dup = TrackSlots.assign(Map.of("a", 0, "b", 0), squares("a", "b"));
        assertNotEquals(dup.get("a"), dup.get("b"), "two tracks never share a slot");
    }

    @Test void copiesAndTracksNeverOverlapAndTheLobbyStaysAlone() {
        int[] b = TrackBuildTest.loop.bounds();
        assertNull(TrackSlots.tooBig(b));
        int[][] boxes = new int[6][];
        int i = 0;
        for (int slot = 0; slot < 2; slot++)
            for (int copy = 0; copy < 3; copy++) {
                int[] o = TrackSlots.offset(slot, copy, b);
                boxes[i++] = new int[] {b[0] + o[0], b[2] + o[2], b[3] + o[0], b[5] + o[2]};
                assertEquals(TrackSlots.BASE_Y, o[1]);
                assertTrue(b[0] + o[0] >= TrackSlots.SLOT, "east of the lobby's slot");
            }
        for (int a = 0; a < boxes.length; a++)
            for (int c = a + 1; c < boxes.length; c++) {
                boolean apart = boxes[a][2] + TrackSlots.MARGIN < boxes[c][0] || boxes[c][2] + TrackSlots.MARGIN < boxes[a][0]
                        || boxes[a][3] + TrackSlots.MARGIN < boxes[c][1] || boxes[c][3] + TrackSlots.MARGIN < boxes[a][1];
                assertTrue(apart, a + " and " + c);
            }
        assertNotNull(TrackSlots.tooBig(new int[] {0, 0, 0, 2000, 5, 2000}), "too long for a square, too deep for a long slot");
    }
}
