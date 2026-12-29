package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class DriftTipTest {
    private static final double K = DriftScore.SCALE;

    private static DriftScore.Sum sum(double total, double hit, double spin, double off, int links, int zones, double angle, double pace) {
        return new DriftScore.Sum(K * total, K * total / 2, K * hit, K * spin, K * off, links, zones, 5, angle, pace, 400, K);
    }

    @Test
    void theBiggestLossSpeaks() {
        assertEquals(DriftTip.HIT, DriftTip.of(sum(1500, 2100, 300, 0, 3, 3, 30, 1), null));
        assertEquals(DriftTip.SPIN, DriftTip.of(sum(1500, 2100, 1300, 0, 5, 5, 34, 1), DriftTip.HIT), "never the same twice in a row");
        assertEquals(DriftTip.OFF, DriftTip.of(sum(0, 0, 0, 900, 5, 5, 34, 1), null));
        assertEquals(DriftTip.LINKS, DriftTip.of(sum(1500, 0, 0, 0, 0, 4, 34, 1), null));
        assertEquals(DriftTip.ANGLE, DriftTip.of(sum(1500, 0, 0, 0, 4, 4, 22, 1), null));
        assertEquals(DriftTip.PACE, DriftTip.of(sum(1500, 0, 0, 0, 5, 5, 40, 0.6), null));
        assertEquals(DriftTip.ZONES, DriftTip.of(sum(1500, 0, 0, 0, 5, 1, 40, 1.1), null));
        assertEquals(DriftTip.NONE, DriftTip.of(sum(6000, 0, 0, 0, 6, 5, 40, 1.1), null));
    }
}
