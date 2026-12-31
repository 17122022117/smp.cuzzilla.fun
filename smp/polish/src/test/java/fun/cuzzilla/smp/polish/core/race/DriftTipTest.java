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

    /** Long Mile and Bayline have no corners to score in: no "next bend", no "corners 0 of 0" there (skeptic P6). */
    @Test
    void aRoadWithoutCornersIsNotToldAboutThem() throws Exception {
        var road = new DriftScore.Sum(K, K, 0, 0, 0, 0, 0, 0, 30, 1, 400, K);
        var bends = sum(1, 0, 0, 0, 0, 0, 30, 1);
        var c = new org.bukkit.configuration.file.YamlConfiguration();
        c.load(new java.io.File("src/main/resources/config.yml"));
        assertEquals("race-drift-tip-links-straight", DriftTip.LINKS.line(road));
        for (DriftTip t : DriftTip.values()) if (t != DriftTip.NONE) {
            assertEquals("race-drift-tip-" + t.name().toLowerCase(java.util.Locale.ROOT), t.line(bends));
            String text = c.getString("messages." + t.line(road));
            org.junit.jupiter.api.Assertions.assertNotNull(text, t.line(road));
            if (t != DriftTip.ZONES) org.junit.jupiter.api.Assertions.assertFalse(text.matches(".*(bend|corner|tight).*"), text);
        }
        org.junit.jupiter.api.Assertions.assertFalse(c.getString("messages.race-drift-result-slide-straight").contains("corner"));
    }
}
