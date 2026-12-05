package fun.cuzzilla.smp.polish.core;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AnimTest {
    @Test void gifDelaysFollowBrowsersAndTheFloor() {
        assertArrayEquals(new int[] {100, 100, 200, 100}, Anim.delays(new int[] {0, 1, 20, 4}, 100));
        assertArrayEquals(new int[] {50, 70}, Anim.delays(new int[] {5, 7}, 50));
    }

    @Test void frameAtLoops() {
        int[] d = {100, 200, 300};
        assertEquals(0, Anim.frameAt(d, 0));
        assertEquals(0, Anim.frameAt(d, 99));
        assertEquals(1, Anim.frameAt(d, 100));
        assertEquals(2, Anim.frameAt(d, 599));
        assertEquals(0, Anim.frameAt(d, 600));
        assertEquals(1, Anim.frameAt(d, 600 * 1000L + 150));
        assertEquals(2, Anim.frameAt(d, -1), "never negative");
        assertEquals(0, Anim.frameAt(new int[] {0, 0}, 5));
        assertEquals(600, Anim.total(d));
    }

    @Test void thinningKeepsTheLoopLength() {
        int[] d = new int[100];
        java.util.Arrays.fill(d, 50);
        var t = Anim.thin(d, 64);
        assertTrue(t.keep().length <= 64);
        assertEquals(5000, Anim.total(t.delays()));
        assertEquals(0, t.keep()[0]);
        var same = Anim.thin(new int[] {10, 20}, 64);
        assertArrayEquals(new int[] {0, 1}, same.keep());
        assertArrayEquals(new int[] {10, 20}, same.delays());
    }

    @Test void imageFramePerTickListsCollapse() {
        var s = Anim.collapse(List.of("0.png", "0.png", "2.png", "3.png", "3.png", "3.png", "0.png"), 50);
        assertEquals(List.of("0.png", "2.png", "3.png", "0.png"), s.images());
        assertArrayEquals(new int[] {100, 50, 150, 50}, s.delays());
    }

    @Test void atLeastMergesShortFramesWithoutChangingTheLoop() {
        var t = Anim.atLeast(new int[] {50, 50, 150, 20, 30, 40}, 100);
        // 50+50 → 100; 150 stays; 20+30+40 = 90 is still short at the end, so it joins the 150
        assertArrayEquals(new int[] {0, 2}, t.keep());
        assertArrayEquals(new int[] {100, 240}, t.delays());
        assertEquals(340, Anim.total(t.delays()));
        for (int d : t.delays()) assertTrue(d >= 100);
        var tail = Anim.atLeast(new int[] {200, 30}, 100);
        assertArrayEquals(new int[] {0}, tail.keep());
        assertArrayEquals(new int[] {230}, tail.delays());
    }
}
