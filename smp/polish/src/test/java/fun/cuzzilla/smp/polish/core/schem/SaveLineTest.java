package fun.cuzzilla.smp.polish.core.schem;

import fun.cuzzilla.smp.polish.core.schem.SaveLine.No;
import fun.cuzzilla.smp.polish.core.schem.SaveLine.Stage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class SaveLineTest {
    private static final UUID ANN = new UUID(0, 1), BEN = new UUID(0, 2);
    /** Two plots side by side with a road between them. */
    private static final BlockBox LEFT = BlockBox.of(0, -64, 0, 99, 319, 99), RIGHT = BlockBox.of(107, -64, 0, 206, 319, 99);

    private final Map<BlockBox, UUID> plots = new HashMap<>(Map.of(LEFT, ANN, RIGHT, BEN));
    private final SaveLine line = new SaveLine();

    @BeforeEach void plots() {
        line.owners((who, world, box) -> world.equals("plots")
                && plots.entrySet().stream().anyMatch(e -> e.getValue().equals(who) && e.getKey().contains(box)));
    }

    private No no(UUID who, BlockBox box) { return line.ask(who, "plots", box, "x", 0).no(); }
    private static BlockBox box(int x1, int x2) { return BlockBox.of(x1, 64, 10, x2, 70, 20); }

    @Test void withoutPlotsThereIsNoSaving() {
        line.owners(null);
        assertFalse(line.open());
        assertEquals(No.NOT_YOURS, no(ANN, box(1, 5)));
    }

    @Test void onlyInsideYourOwnPlot() {
        assertTrue(line.open());
        assertEquals(No.NOT_YOURS, no(ANN, box(110, 120)), "someone else's plot");
        assertEquals(No.NOT_YOURS, no(ANN, box(99, 100)), "one block over the border");
        assertEquals(No.NOT_YOURS, no(ANN, box(-1, 5)));
        assertEquals(No.NOT_YOURS, no(ANN, box(50, 150)), "across the road into the neighbour's");
        assertEquals(No.NOT_YOURS, line.ask(ANN, "world", box(1, 5), "x", 0).no(), "the same coordinates in another world");
        assertEquals(No.NOT_YOURS, no(ANN, BlockBox.of(0, -64, 0, 99, 320, 99)), "above it");
        assertNull(no(ANN, box(0, 99)), "right up to the border");
        plots.put(RIGHT, ANN);
        assertEquals(No.NOT_YOURS, no(ANN, box(50, 150)), "both plots are theirs, the road between them isn't");
        assertEquals(1, line.size());
    }

    @Test void theGatewaysSizeLimits() {
        var wide = BlockBox.of(0, 0, 0, 999, 255, 999);
        plots.put(wide, ANN);
        assertEquals(No.TOO_WIDE, no(ANN, BlockBox.of(0, 0, 0, 256, 0, 0)));
        assertEquals(No.TOO_WIDE, no(ANN, BlockBox.of(0, 0, 0, 0, 0, 256)));
        assertEquals(No.TOO_BIG, no(ANN, BlockBox.of(0, 0, 0, 127, 127, 128)));
        assertNull(no(ANN, BlockBox.of(0, 0, 0, 255, 31, 255)), "256 x 32 x 256 is exactly the limit");
        assertEquals(SaveLine.MAX_VOLUME, 128 * 128 * 128);
        plots.put(BlockBox.of(0, -64, 0, 9, 400, 9), BEN);
        assertEquals(No.TOO_WIDE, no(BEN, BlockBox.of(0, -64, 0, 0, 200, 0)), "tall counts too");
    }

    @Test void cornersAtBothEndsOfTheWorldDontOverflow() {
        var all = BlockBox.of(Integer.MIN_VALUE, -64, Integer.MIN_VALUE, Integer.MAX_VALUE, 319, Integer.MAX_VALUE);
        assertEquals(1L << 32, all.sizeX());
        assertEquals(384, all.sizeY());
        plots.put(all, ANN);
        assertEquals(No.TOO_WIDE, no(ANN, all));
        assertThrows(IllegalArgumentException.class, () -> new BlockBox(1, 0, 0, 0, 0, 0));
    }

    @Test void oneAtATimePerPlayerAndOneReadAtATime() {
        var a = line.ask(ANN, "plots", box(1, 5), "a", 0).order();
        assertEquals(No.BUSY, line.ask(ANN, "plots", box(1, 5), "again", SaveLine.GAP_MS * 9).no());
        var b = line.ask(BEN, "plots", box(110, 120), "b", 0).order();
        assertEquals(Stage.WAITING, a.stage());
        assertSame(a, line.next());
        assertSame(a, line.next(), "the first one stays first until it leaves");
        assertEquals(Stage.WAITING, b.stage());
        assertNull(line.send(a));
        assertEquals(Stage.SENDING, a.stage());
        assertSame(b, line.next(), "while the first is on its way the next is read");
        assertEquals(No.BUSY, line.ask(ANN, "plots", box(1, 5), "x", SaveLine.GAP_MS * 9).no(), "still on its way");
        line.done(a);
        line.done(b);
        assertNull(line.next());
    }

    @Test void aGapBetweenSaves() {
        line.done(line.ask(ANN, "plots", box(1, 5), "a", 1000).order());
        assertEquals(No.SLOW_DOWN, line.ask(ANN, "plots", box(1, 5), "a", 1000 + SaveLine.GAP_MS - 1).no());
        assertNull(line.ask(BEN, "plots", box(110, 120), "b", 1001).no(), "each player their own");
        assertNull(line.ask(ANN, "plots", box(1, 5), "a", 1000 + SaveLine.GAP_MS).no(), "the same name again is fine");
    }

    @Test void aPlotThatChangesHandsMidSaveSavesNothing() {
        var a = line.ask(ANN, "plots", box(1, 5), "a", 0).order();
        line.next();
        assertNull(line.check(a));
        plots.put(LEFT, BEN);
        assertEquals(No.PLOT_CHANGED, line.check(a));
        assertFalse(line.alive(a));
        assertNull(line.next());

        plots.put(LEFT, ANN);
        var again = line.ask(ANN, "plots", box(1, 5), "a", SaveLine.GAP_MS).order();
        line.next();
        plots.remove(LEFT);
        assertEquals(No.PLOT_CHANGED, line.send(again), "read completely, lost before it left");
        assertNotEquals(Stage.SENDING, again.stage());

        plots.put(LEFT, ANN);
        var third = line.ask(ANN, "plots", box(1, 5), "a", 2 * SaveLine.GAP_MS).order();
        line.owners(null);
        assertEquals(No.PLOT_CHANGED, line.check(third), "the plots went away altogether");
    }

    @Test void leavingDropsASaveUntilItIsOnItsWay() {
        var a = line.ask(ANN, "plots", box(1, 5), "a", 0).order();
        var b = line.ask(BEN, "plots", box(110, 120), "b", 0).order();
        line.next();
        line.left(ANN);
        assertFalse(line.alive(a));
        assertSame(b, line.next(), "the next one isn't held up");
        assertNull(line.send(b));
        line.left(BEN);
        assertTrue(line.alive(b), "already sent: it finishes");
        line.done(b);
        assertEquals(0, line.size());
    }

    @Test void everyRefusalHasItsMessage() throws Exception {
        var c = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(new java.io.File("src/main/resources/config.yml"));
        for (No no : No.values()) assertNotNull(c.getString("messages." + no.key()), no.key());
    }
}
