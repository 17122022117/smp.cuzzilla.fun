package fun.cuzzilla.smp.polish.core.brawl;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/** What falls beside an arena is cleared away with it: chunks never unload here, so it would lie there all evening. */
class SweepTest {
    @Test void everyFallingItemBelongsToItsArenaAndToNoOther() {
        Random rnd = new Random(3);
        for (var a : Arenas.ALL) for (int i = 0; i < 20_000; i++) {
            double x = Drops.spot(a.middle(), rnd).x();
            for (var b : Arenas.ALL) assertEquals(a == b, b.owns(x), a.id() + " item at x " + x + ", asked " + b.id());
        }
    }

    @Test void theRoomsBelongToNoArena() {
        for (var a : Arenas.ALL) for (int x = -80; x <= 80; x++) assertFalse(a.owns(x), a.id() + " " + x);
    }
}
