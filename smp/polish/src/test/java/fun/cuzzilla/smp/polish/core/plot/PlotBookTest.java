package fun.cuzzilla.smp.polish.core.plot;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class PlotBookTest {
    private static final UUID A = new UUID(1, 1), B = new UUID(2, 2), C = new UUID(3, 3);

    @Test
    void twoEachAndNeverTheSameSquare() {
        PlotBook b = new PlotBook();
        PlotBook.Plot one = b.claim(A), other = b.claim(B), two = b.claimLikeFirst(A);
        assertEquals(3, java.util.Set.of(one.cell(), other.cell(), two.cell()).size());
        assertNull(b.claim(A));
        assertNull(b.claimLikeFirst(A));
        assertEquals(java.util.List.of(one, two), b.of(A));
        assertEquals(3, b.all().size());
        assertEquals(one, b.get(one.cell()));
    }

    @Test
    void onlyTheOwnerAndFriendsBuildAndNobodyOnARoad() {
        PlotBook b = new PlotBook();
        PlotBook.Plot p = b.claim(A);
        int x = p.cell().minX(), z = p.cell().minZ();
        assertTrue(b.mayBuild(A, x, z));
        assertFalse(b.mayBuild(B, x, z));
        assertFalse(b.mayBuild(A, x - 1, z));
        assertFalse(b.mayBuild(A, x + PlotGrid.PITCH, z), "an unclaimed plot is nobody's");
        assertEquals(PlotBook.Change.DONE, b.add(A, B, "Bea"));
        assertTrue(b.mayBuild(B, x, z));
        assertEquals(1, b.buildable(B).size());
        assertEquals(PlotBook.Change.DONE, b.remove(A, B));
        assertFalse(b.mayBuild(B, x, z));
        assertTrue(b.buildable(B).isEmpty());
    }

    @Test
    void friendsHoldForBothPlots() {
        PlotBook b = new PlotBook();
        b.claim(A);
        b.add(A, B, "Bea");
        PlotBook.Plot two = b.claimLikeFirst(A);
        assertTrue(two.mayBuild(B));
        b.add(A, C, "Cy");
        for (PlotBook.Plot p : b.of(A)) assertTrue(p.mayBuild(C));
        b.remove(A, B);
        for (PlotBook.Plot p : b.of(A)) assertFalse(p.mayBuild(B));
        b.claim(B);
        b.add(B, A, "Al");
        assertEquals(3, b.buildable(A).size());
        assertEquals(b.of(A).getFirst(), b.buildable(A).getFirst(), "their own come first");
    }

    @Test
    void addingSaysWhyNot() {
        PlotBook b = new PlotBook();
        assertEquals(PlotBook.Change.NO_PLOT, b.add(A, B, "Bea"));
        assertEquals(PlotBook.Change.NOT_ADDED, b.remove(A, B));
        b.claim(A);
        assertEquals(PlotBook.Change.YOURSELF, b.add(A, A, "Al"));
        assertEquals(PlotBook.Change.NOT_ADDED, b.remove(A, B));
        b.add(A, B, "Bea");
        assertEquals(PlotBook.Change.ALREADY, b.add(A, B, "Bea"));
        for (int i = 1; i < PlotBook.MAX_FRIENDS; i++) assertEquals(PlotBook.Change.DONE, b.add(A, new UUID(9, i), "f" + i));
        assertEquals(PlotBook.Change.FULL, b.add(A, C, "Cy"));
    }

    @Test
    void aNameBelongsToWhoeverHasItNow() {
        PlotBook b = new PlotBook();
        assertTrue(b.seen(A, "Alex"));
        assertFalse(b.seen(A, "Alex"));
        assertEquals(A, b.find("aLEX"));
        assertNull(b.find("nobody"));
        assertTrue(b.seen(B, "alex"));
        assertEquals(B, b.find("Alex"));
        assertEquals("?", b.name(A));
        assertEquals("alex", b.name(B));
    }

    @Test
    void theFileKeepsEverythingAndTheOrder() {
        PlotBook b = new PlotBook();
        b.seen(A, "Al");
        b.claim(A);
        b.claim(B);
        b.add(A, B, "Bea");
        b.claimLikeFirst(A);
        PlotBook r = PlotBook.read(b.write());
        assertEquals(java.util.List.copyOf(b.all()), java.util.List.copyOf(r.all()));
        assertEquals("Al", r.name(A));
        assertEquals(b.of(A), r.of(A));
        PlotBook.Plot next = r.claim(C);
        assertNull(b.get(next.cell()), "a taken square was handed out again after a restart");
    }

    @Test
    void aDamagedFileIsAnErrorNotAnEmptyList() {
        PlotBook b = new PlotBook();
        b.claim(A);
        String good = b.write();
        assertThrows(RuntimeException.class, () -> PlotBook.read(""));
        assertThrows(RuntimeException.class, () -> PlotBook.read(good.substring(0, good.length() - 5)));
        assertThrows(RuntimeException.class, () -> PlotBook.read(good.replace("\"size\":128", "\"size\":64")));
        assertThrows(RuntimeException.class, () -> PlotBook.read(good.replace("\"road\":16", "\"road\":8")));
        String plot = good.substring(good.indexOf("[{") + 1, good.lastIndexOf("}]") + 1);
        assertThrows(IllegalStateException.class, () -> PlotBook.read(good.replace(plot, plot + "," + plot)));
    }
}
