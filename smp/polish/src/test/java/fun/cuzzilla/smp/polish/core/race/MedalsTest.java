package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class MedalsTest {
    @Test void goldIsTheBotsLapThenSilverAndBronze() {
        Medals m = new Medals(Medals.DEFAULT);
        assertEquals(Medals.Medal.GOLD, m.of(40.0, 40.0), "the bot's time is gold");
        assertEquals(Medals.Medal.GOLD, m.of(39.0, 40.0));
        assertEquals(Medals.Medal.SILVER, m.of(40.001, 40.0));
        assertEquals(Medals.Medal.SILVER, m.of(42.0, 40.0));
        assertEquals(Medals.Medal.BRONZE, m.of(44.8, 40.0));
        assertEquals(Medals.Medal.NONE, m.of(44.801, 40.0));
        assertEquals(Medals.Medal.NONE, m.of(Double.NaN, 40.0));
        assertEquals(Medals.Medal.NONE, m.of(30, Double.NaN), "no reference: no medals");
        assertEquals(42.0, m.target(Medals.Medal.SILVER, 40.0), 1e-9);
        assertEquals(Medals.Medal.SILVER, Medals.next(Medals.Medal.BRONZE));
        assertEquals(Medals.Medal.GOLD, Medals.next(Medals.Medal.GOLD));
    }

    @Test void badRatiosFallBackToTheDefaults() {
        assertEquals(new Medals(Medals.DEFAULT).target(Medals.Medal.BRONZE, 50), new Medals(List.of(1.2, 1.1, 1.0)).target(Medals.Medal.BRONZE, 50));
        assertEquals(55.0, new Medals(List.of(1.0, 1.05, 1.1)).target(Medals.Medal.BRONZE, 50), 1e-9);
    }
}
