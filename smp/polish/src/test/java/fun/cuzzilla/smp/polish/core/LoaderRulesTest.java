package fun.cuzzilla.smp.polish.core;

import fun.cuzzilla.smp.polish.core.LoaderRules.Loader;
import fun.cuzzilla.smp.polish.core.LoaderRules.Verdict;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LoaderRulesTest {
    static final UUID A = UUID.randomUUID(), B = UUID.randomUUID();

    static Loader at(UUID o, String w, int x, int z) {
        return new Loader(o, "n", w, x, 64, z, 0);
    }

    @Test void oneLoaderPerChunkEvenAcrossOwners() {
        List<Loader> l = List.of(at(A, "world", 3, 3));
        assertEquals(Verdict.SAME_CHUNK, LoaderRules.place(l, B, "world", 15, 0, 2, 10));     // same chunk 0,0
        assertEquals(Verdict.SAME_CHUNK, LoaderRules.place(l, B, "world", -0, 15, 2, 10));
        assertEquals(Verdict.OK, LoaderRules.place(l, B, "world", 16, 0, 2, 10));            // next chunk
        assertEquals(Verdict.OK, LoaderRules.place(l, B, "world_nether", 3, 3, 2, 10));      // other world
        assertEquals(Verdict.OK, LoaderRules.place(l, B, "world", -1, 0, 2, 10));            // chunk -1 (x >> 4)
    }

    @Test void perPlayerLimitThenServerCap() {
        List<Loader> l = new ArrayList<>(List.of(at(A, "world", 0, 0), at(A, "world", 100, 0)));
        assertEquals(Verdict.OWN_LIMIT, LoaderRules.place(l, A, "world", 500, 0, 2, 10));
        assertEquals(Verdict.OK, LoaderRules.place(l, B, "world", 500, 0, 2, 10));
        assertEquals(Verdict.SERVER_CAP, LoaderRules.place(l, B, "world", 500, 0, 2, 2));
        assertEquals(2, LoaderRules.owned(l, A));
        assertEquals(0, LoaderRules.owned(l, B));
    }

    @Test void noServerCapWhenZero() {
        List<Loader> l = new ArrayList<>();
        for (int i = 0; i < 50; i++) l.add(at(UUID.randomUUID(), "world", i * 16, 0));
        assertEquals(Verdict.OK, LoaderRules.place(l, A, "world", -500, 0, 2, 0));
    }

    @Test void dormantWhileTheOwnerIsAway() {
        long day = 86_400_000L, now = 10 * day;
        assertTrue(LoaderRules.active(true, null, now, 3 * day));                 // online: always
        assertTrue(LoaderRules.active(false, now - 3 * day, now, 3 * day));       // exactly 3 days: still on
        assertFalse(LoaderRules.active(false, now - 3 * day - 1, now, 3 * day));
        assertFalse(LoaderRules.active(false, null, now, 3 * day));               // never seen: off
        assertTrue(LoaderRules.active(false, null, now, 0));                      // 0 = never dormant
    }

    @Test void loaderKnowsItsChunkAndKey() {
        Loader x = at(A, "world", -17, 33);
        assertEquals(-2, x.chunkX());
        assertEquals(2, x.chunkZ());
        assertEquals("world:-17:64:33", x.key());
    }

    @Test void loadersInAWorldThatIsNotLoadedHoldNoSlot() {             // review REG-3: a wiped/unloaded world's records
        List<Loader> l = List.of(at(A, "old", 0, 0), at(A, "old", 32, 0), at(B, "old", 64, 0));
        assertEquals(Verdict.OWN_LIMIT, LoaderRules.place(l, A, "world", 100, 100, 2, 0));
        assertEquals(Verdict.OK, LoaderRules.place(l, "world"::equals, A, "world", 100, 100, 2, 0));
        assertEquals(Verdict.SERVER_CAP, LoaderRules.place(l, B, "world", 100, 100, 5, 3));
        assertEquals(Verdict.OK, LoaderRules.place(l, "world"::equals, B, "world", 100, 100, 5, 3));
        assertEquals(Verdict.OK, LoaderRules.place(l, "world"::equals, B, "old", 0, 0, 5, 3));  // its chunk isn't taken either
    }
}
