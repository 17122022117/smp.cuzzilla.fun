package fun.cuzzilla.smp.polish.core;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class FishingRollTest {
    @Test void vanillaWeights() {
        assertEquals(0.05, FishingRoll.treasureChance(0), 1e-9);
        assertEquals(7.0 / 99, FishingRoll.treasureChance(1), 1e-9);
        assertEquals(11.0 / 97, FishingRoll.treasureChance(3), 1e-9);
        assertEquals(1.0, FishingRoll.treasureChance(1000), 1e-9, "only treasure left when fish/junk weights hit 0");
        assertEquals(0.0, FishingRoll.treasureChance(-10), 1e-9, "bad luck can zero it");
    }

    @Test void rollMatchesTheChance() {
        Random r = new Random(5);
        int hits = 0, n = 200_000;
        for (int i = 0; i < n; i++) if (FishingRoll.treasure(r, 3)) hits++;
        assertEquals(11.0 / 97, hits / (double) n, 0.003);
    }
}
