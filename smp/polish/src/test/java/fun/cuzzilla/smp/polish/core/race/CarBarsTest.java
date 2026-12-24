package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CarBarsTest {
    @Test void theBestOfTheFieldGetsFiveTheWorstOne() {
        Map<String, CarBars.Bars> b = CarBars.of(Map.of(
                "fast", Map.of("trap", 30.0, "lateralG", 0.8, "t100", 6.0),
                "slow", Map.of("trap", 15.0, "lateralG", 1.2, "t100", 12.0),
                "mid", Map.of("trap", 22.5, "lateralG", 1.0, "t100", 8.0),
                "broken", Map.of("trap", 22.5)));
        assertEquals(new CarBars.Bars(5, 1, 5), b.get("fast"));
        assertEquals(new CarBars.Bars(1, 5, 1), b.get("slow"));
        assertEquals(3, b.get("mid").speed());
        assertFalse(b.containsKey("broken"));
        assertEquals("■■■□□", CarBars.text(3));
    }

    @Test void theShippedProvingNumbersGiveEveryCarBars() throws Exception {
        var f = TrackLapTest.DIR.resolve("proving.ref.json");
        if (!Files.isRegularFile(f)) return;
        RefLaps r = RefLaps.parse(Files.readString(f));
        Map<String, CarBars.Bars> b = CarBars.of(r.numbers);
        assertEquals(r.numbers.size(), b.size(), "every car has the three numbers");
        assertTrue(b.size() >= 2);
    }
}
