package fun.cuzzilla.smp.polish.core.plot;

import fun.cuzzilla.smp.polish.core.plot.EditShape.Step;
import fun.cuzzilla.smp.polish.core.schem.BlockBox;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class EditShapeTest {
    private static final BlockBox B = new BlockBox(10, 64, 10, 14, 66, 12);

    private static Step d(String w, float yaw, float pitch) { return EditShape.direction(w, yaw, pitch); }

    @Test
    void theWayTheyLook() {
        assertEquals(new Step(0, 0, 1), d(null, 0, 0));
        assertEquals(new Step(-1, 0, 0), d("me", 90, 0));
        assertEquals(new Step(0, 0, -1), d("forward", 180, 0));
        assertEquals(new Step(0, 0, -1), d("f", -180, 0));
        assertEquals(new Step(1, 0, 0), d("me", -90, 10));
        assertEquals(new Step(1, 0, 0), d("me", 270, 10));
        assertEquals(new Step(0, 1, 0), d("me", 0, -80));
        assertEquals(new Step(0, -1, 0), d("me", 0, 80));
        assertEquals(new Step(0, 0, -1), d("back", 0, 0));
        assertEquals(new Step(1, 0, 0), d("left", 0, 0), "facing south, left is east");
        assertEquals(new Step(-1, 0, 0), d("r", 0, 80), "left and right are level, however they look");
    }

    @Test
    void theWordsForIt() {
        for (String[] w : new String[][]{{"n", "north"}, {"s", "south"}, {"e", "east"}, {"w", "west"}, {"u", "up"}, {"d", "down"}, {"b", "back"},
                {"l", "left"}, {"ne", "northeast"}, {"nw", "northwest"}, {"se", "southeast"}, {"sw", "southwest"}})
            assertEquals(d(w[1], 0, 0), d(w[0], 0, 0));
        assertEquals(new Step(0, 0, -1), d("north", 0, 0));
        assertEquals(new Step(1, 0, 0), d("east", 0, 0));
        assertEquals(new Step(0, 0, 1), d("south", 0, 0));
        assertEquals(new Step(-1, 0, 0), d("west", 0, 0));
        assertEquals(new Step(1, 0, -1), d("ne", 0, 0));
        assertEquals(new Step(1, 0, 1), d("se", 0, 0));
        assertEquals(new Step(-1, 0, 1), d("sw", 0, 0));
        assertEquals(new Step(-1, 0, -1), d("nw", 0, 0));
        assertThrows(IllegalArgumentException.class, () -> d("sideways", 0, 0));
    }

    @Test
    void biggerSmallerMoved() {
        Step up = new Step(0, 1, 0), west = new Step(-1, 0, 0);
        assertEquals(new BlockBox(10, 64, 10, 14, 76, 12), EditShape.expand(B, up, 10, 0));
        assertEquals(new BlockBox(10, 62, 10, 14, 76, 12), EditShape.expand(B, up, 10, 2));
        assertEquals(new BlockBox(7, 64, 10, 14, 66, 12), EditShape.expand(B, west, 3, 0));
        assertEquals(new BlockBox(10, 65, 10, 14, 66, 12), EditShape.contract(B, up, 1, 0));
        assertEquals(new BlockBox(11, 64, 10, 12, 66, 12), EditShape.contract(B, west, 2, 1));
        assertNull(EditShape.contract(B, up, 3, 0));
        assertEquals(new BlockBox(8, 64, 10, 12, 66, 12), EditShape.shift(B, west.times(2)));
        assertEquals(new Step(-5, 0, 0), EditShape.stride(B, west));
        assertEquals(new Step(0, 3, 0), EditShape.stride(B, up));
    }

    @Test
    void aBoxBelongsToOnePlotOrNone() {
        assertEquals(new PlotGrid.Cell(0, 0), EditShape.plotOf(new BlockBox(0, -64, 0, 127, 319, 127)));
        assertNull(EditShape.plotOf(new BlockBox(0, 64, 0, 128, 64, 0)), "onto the road");
        assertNull(EditShape.plotOf(new BlockBox(0, 64, 0, 144, 64, 0)), "into the next plot");
        assertNull(EditShape.plotOf(new BlockBox(130, 64, 0, 131, 64, 0)));
        assertNull(EditShape.plotOf(new BlockBox(0, 319, 0, 1, 320, 0)), "above the world");
    }
}
