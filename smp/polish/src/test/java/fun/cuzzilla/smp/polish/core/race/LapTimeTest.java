package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class LapTimeTest {
    @Test void minutesOnlyWhenThereAreAny() {
        assertEquals("1:02.346", LapTime.format(62.3456));
        assertEquals("58.120", LapTime.format(58.12));
        assertEquals("59.999", LapTime.format(59.9994));
        assertEquals("1:00.000", LapTime.format(59.9996));
        assertEquals("12:05.007", LapTime.format(725.007));
        assertEquals("-", LapTime.format(Double.NaN));
        assertEquals("-", LapTime.format(-1));
    }

    @Test void theBestOnATrackIsAcrossCars() {
        Records r = Records.memory();
        java.util.Map<String, String> cls = java.util.Map.of();
        r.submit("harbour", "vandal", cls, "u1", "amy", 64, new double[] {0}, 1);
        r.submit("harbour", "quad", cls, "u1", "amy", 61, new double[] {0}, 2);
        r.submit("harbour", "quad", cls, "u2", "bob", 60, new double[] {0}, 3);
        assertEquals(61.0, r.personalOnTrack("harbour", "u1").lap());
        assertNull(r.personalOnTrack("harbour", "u3"));
        assertNull(r.personalOnTrack("dunes", "u1"));
    }
}
