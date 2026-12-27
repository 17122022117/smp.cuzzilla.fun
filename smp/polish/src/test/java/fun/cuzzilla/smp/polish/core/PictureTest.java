package fun.cuzzilla.smp.polish.core;

import fun.cuzzilla.smp.polish.core.PictureShelf.Want;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class PictureTest {
    // ------------------------------------------------------------------ the stream
    private static byte[] noise(long seed) {
        byte[] b = new byte[PictureCodec.TILE];
        new Random(seed).nextBytes(b);
        return b;
    }

    @Test void everyFrameComesBackExactly() throws Exception {
        byte[][][] t = new byte[4][10][];
        for (int i = 0; i < 4; i++)
            for (int f = 0; f < 10; f++) {
                if (i == 0) t[i][f] = noise(1);                                  // never changes
                else if (i == 1) t[i][f] = noise(f);                             // all new every time
                else {                                                          // a small thing moves
                    t[i][f] = noise(i);
                    Arrays.fill(t[i][f], f * 900, f * 900 + 700, (byte) 7);
                }
            }
        var p = PictureCodec.pack(t);
        byte[][][] back = PictureCodec.unpack(p.data(), 4, 10);
        for (int i = 0; i < 4; i++) for (int f = 0; f < 10; f++) assertArrayEquals(t[i][f], back[i][f], i + "/" + f);
        assertEquals((1 + 3 * 10) * PictureCodec.TILE, p.memory(), "a tile that stands still counts once");
        assertSame(back[0][0], back[0][9]);
        assertTrue(p.data().length < 16 * PictureCodec.TILE, "moving a little must not cost whole tiles: " + p.data().length);
    }

    // ------------------------------------------------------------------ what a client holds
    private static final int MB = 1 << 20;

    private static void send(PictureShelf s, int key) {
        assertEquals(key, s.sending());
        s.arrived(key);
        assertTrue(s.plays(key));
    }

    @Test void nearestFirstOneAtATimeWithinTheMemory() {
        var s = new PictureShelf(8 * MB);
        var near = List.of(new Want(1, 4 * MB, 20), new Want(2, 4 * MB, 5), new Want(3, 4 * MB, 21));
        assertEquals(2, s.look(near, 0).send());
        assertFalse(s.plays(2), "not before all of it is there");
        assertEquals(-1, s.look(near, 1000).send(), "one at a time");
        send(s, 2);
        assertEquals(1, s.look(near, 2000).send());
        send(s, 1);
        var p = s.look(near, 3000);
        assertEquals(-1, p.send(), "full, and the third isn't clearly nearer");
        assertTrue(p.drop().isEmpty());
        assertEquals(8 * MB, s.used());
    }

    @Test void walkingAwayAndBackNeedsNothingSent() {
        var s = new PictureShelf(8 * MB);
        var a = List.of(new Want(1, 4 * MB, 5));
        s.look(a, 0);
        send(s, 1);
        s.look(List.of(), 60_000);
        assertTrue(s.plays(1));
        assertEquals(-1, s.look(a, 100_000).send());
        assertTrue(s.plays(1));
        assertEquals(List.of(), s.look(List.of(), 100_000 + PictureShelf.FORGET_MS - 1).drop());
        assertEquals(List.of(1), s.look(List.of(), 100_000 + PictureShelf.FORGET_MS).drop(), "its memory is given back");
        assertEquals(0, s.used());
        assertEquals(1, s.look(a, 300_000).send(), "and it is sent again on the next visit");
    }

    @Test void walkingAwayWhileItIsSentStopsIt() {
        var s = new PictureShelf(8 * MB);
        s.look(List.of(new Want(1, 4 * MB, 5)), 0);
        assertEquals(List.of(1), s.look(List.of(), PictureShelf.GIVE_UP_MS).drop());
        assertEquals(-1, s.sending());
    }

    @Test void unseenOnesMakeRoomFirstThenClearlyFartherOnes() {
        var s = new PictureShelf(8 * MB);
        s.look(List.of(new Want(1, 4 * MB, 5)), 0);
        send(s, 1);
        s.look(List.of(new Want(1, 4 * MB, 30), new Want(2, 4 * MB, 20)), 1000);
        send(s, 2);
        var p = s.look(List.of(new Want(2, 4 * MB, 40), new Want(3, 4 * MB, 5)), 2000);
        assertEquals(List.of(1), p.drop(), "out of sight goes before a far one");
        assertEquals(3, p.send());
        send(s, 3);
        var near = List.of(new Want(2, 4 * MB, 40), new Want(3, 4 * MB, 6), new Want(4, 4 * MB, 5));
        assertEquals(-1, s.look(near, 3000).send(), "a new one stays a while");
        p = s.look(near, 60_000);
        assertEquals(List.of(2), p.drop());
        assertEquals(4, p.send());
        send(s, 4);
    }

    @Test void walkingBetweenTwoWallsNeverSwapsBackAndForth() {
        var s = new PictureShelf(4 * MB);                                          // room for one
        int sends = 0;
        for (int t = 0; t < 600; t++) {
            double x = 10 + 4 * Math.sin(t / 5.0);                               // pacing between them
            var p = s.look(List.of(new Want(1, 4 * MB, x), new Want(2, 4 * MB, 20 - x)), t * 1000L);
            if (p.send() >= 0) {
                sends++;
                s.arrived(p.send());
            }
        }
        assertEquals(1, sends);
    }

    @Test void tooBigRefusedAndDeletedOnes() {
        var s = new PictureShelf(2 * MB);
        assertEquals(2, s.look(List.of(new Want(1, 4 * MB, 1), new Want(2, MB, 9)), 0).send(), "a smaller one behind it still fits");
        s.refuse(2);
        assertEquals(-1, s.look(List.of(new Want(2, MB, 9)), 1000).send(), "not again");
        assertEquals(3, s.look(List.of(new Want(3, MB, 9)), 2000).send());
        s.arrived(3);
        assertTrue(s.forget(3));
        assertFalse(s.forget(3));
        assertFalse(s.plays(3));
        assertEquals(0, s.used());
        assertEquals(-1, new PictureShelf(0).look(List.of(new Want(1, 1, 1)), 0).send(), "a client without room");
    }

    @Test void neverOverTheCapWhateverHappens() {
        var r = new Random(5);
        var s = new PictureShelf(10 * MB);
        for (int t = 0; t < 5000; t++) {
            List<Want> w = new ArrayList<>();
            for (int k = 1; k <= 12; k++) if (r.nextInt(3) > 0) w.add(new Want(k, (1 + k % 4) * MB, r.nextDouble() * 48));
            s.look(w, t * 1000L);
            assertTrue(s.used() <= s.cap());
            if (s.sending() >= 0 && r.nextBoolean()) s.arrived(s.sending());
            if (r.nextInt(50) == 0) s.forget(1 + r.nextInt(12));
        }
    }
}
