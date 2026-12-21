package fun.cuzzilla.smp.polish.core;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RadioRulesTest {
    @Test void oddChannelsBecomeOne() {
        assertEquals(1, RadioRules.clamp(0));
        assertEquals(1, RadioRules.clamp(-5));
        assertEquals(1, RadioRules.clamp(100));
        assertEquals(42, RadioRules.clamp(42));
        assertEquals(99, RadioRules.clamp(99));
    }

    @Test void tuningWrapsRoundTheDial() {
        assertEquals(1, RadioRules.tune(99, 1));
        assertEquals(99, RadioRules.tune(1, -1));
        assertEquals(92, RadioRules.tune(3, -10));
        assertEquals(9, RadioRules.tune(98, 10));
        assertEquals(13, RadioRules.tune(12, 1));
        assertEquals(2, RadioRules.tune(0, 1));            // a broken stored value tunes from channel 1
    }

    @Test void theMainHandTalksBeforeTheOffHand() {
        assertEquals(7, RadioRules.transmit(true, 7, 12));
        assertEquals(12, RadioRules.transmit(true, 0, 12));
        assertEquals(0, RadioRules.transmit(true, 0, 0));
        assertEquals(0, RadioRules.transmit(false, 7, 12));  // spectators, outside the season worlds, dead
    }

    @Test void carriedRadiosAreHeardOncePerChannelCapped() {
        assertEquals(List.of(3, 12), RadioRules.listen(true, Arrays.asList(12, 3, 12, null, 0)));
        assertEquals(List.of(1, 2, 3, 4), RadioRules.listen(true, List.of(9, 1, 2, 3, 4, 5)));
        assertEquals(List.of(), RadioRules.listen(false, List.of(5)));
        assertEquals(List.of(1), RadioRules.listen(true, List.of(150)));
    }
}
