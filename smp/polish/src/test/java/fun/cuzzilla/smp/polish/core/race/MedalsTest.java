package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class MedalsTest {
    @Test void goldSilverAndBronzeAreALittleOffTheQuickestKnownLap() {
        Medals.Times m = new Medals(List.of(1.03, 1.08, 1.16)).times(40.0);
        assertEquals(new Medals.Times(41.2, 43.2, 46.4), m);
        assertEquals(Medals.Medal.GOLD, m.of(39.0));
        assertEquals(Medals.Medal.GOLD, m.of(41.2), "3 % off is still gold");
        assertEquals(Medals.Medal.SILVER, m.of(41.201));
        assertEquals(Medals.Medal.SILVER, m.of(43.2));
        assertEquals(Medals.Medal.BRONZE, m.of(46.4));
        assertEquals(Medals.Medal.NONE, m.of(46.401));
        assertEquals(Medals.Medal.NONE, m.of(Double.NaN));
        assertNull(new Medals(Medals.DEFAULT).times(Double.NaN), "no such lap: no medals");
        assertEquals(Medals.Medal.SILVER, Medals.next(Medals.Medal.BRONZE));
        assertEquals(Medals.Medal.GOLD, Medals.next(Medals.Medal.GOLD));
    }

    @Test void badRatiosFallBackToTheDefaults() {
        assertEquals(new Medals(Medals.DEFAULT).times(50), new Medals(List.of(1.2, 1.1, 1.0)).times(50));
        assertEquals(55.0, new Medals(List.of(1.0, 1.05, 1.1)).times(50).bronze(), 1e-9);
    }
}
