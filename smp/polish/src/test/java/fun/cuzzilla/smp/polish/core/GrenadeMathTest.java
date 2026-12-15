package fun.cuzzilla.smp.polish.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class GrenadeMathTest {
    @Test
    void fragFallsOffToTheEdge() {
        assertEquals(18, GrenadeMath.frag(18, 0, 6), 1e-9);
        assertEquals(18, GrenadeMath.frag(18, 2, 6), 1e-9);
        assertEquals(9, GrenadeMath.frag(18, 4, 6), 1e-9);
        assertEquals(0, GrenadeMath.frag(18, 6, 6), 1e-9);
        assertEquals(0, GrenadeMath.frag(18, 9, 6), 1e-9);
        assertEquals(0, GrenadeMath.frag(18, 1, 0), 1e-9);
    }

    @Test
    void flashDependsOnFacingAndDistance() {
        double faceClose = GrenadeMath.flash(1, 2, 18), awayClose = GrenadeMath.flash(-1, 2, 18);
        double faceFar = GrenadeMath.flash(1, 16, 18);
        assertTrue(faceClose > 0.9, "staring at it up close: white");
        assertTrue(awayClose > 0.2 && awayClose < faceClose, "turned away close: dazzled, less");
        assertTrue(faceFar < 0.2, "at the edge: barely");
        assertEquals(0, GrenadeMath.flash(1, 18, 18), 1e-9);
        assertEquals(0, GrenadeMath.flash(1, 1, 0), 1e-9);
        assertTrue(GrenadeMath.flash(1, 0, 18) <= 1);
    }
}
