package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TrackSlotsTest {
    @Test void aTrackKeepsItsSlotAndNewOnesTakeTheFreeOnes() {
        Map<String, Integer> first = TrackSlots.assign(Map.of(), List.of("foundry", "proving", "ridgeway"));
        assertEquals(Map.of("foundry", 0, "proving", 1, "ridgeway", 2), first);
        Map<String, Integer> next = TrackSlots.assign(first, List.of("alpha", "foundry", "ridgeway"));
        assertEquals(0, next.get("foundry"));
        assertEquals(2, next.get("ridgeway"));
        assertEquals(1, next.get("alpha"), "the slot proving left");
        Map<String, Integer> dup = TrackSlots.assign(Map.of("a", 0, "b", 0), List.of("a", "b"));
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
        assertNotNull(TrackSlots.tooBig(new int[] {0, 0, 0, 2000, 5, 10}));
    }
}
