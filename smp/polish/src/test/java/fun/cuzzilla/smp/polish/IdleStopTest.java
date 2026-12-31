package fun.cuzzilla.smp.polish;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** How long an empty server that sleeps (the plots, Brawl) stays up: SMP_PLOTS_IDLE_MINUTES, SMP_BRAWL_IDLE_MINUTES. */
class IdleStopTest {
    @Test void minutesFromTheEnvironment() {
        assertEquals(10, IdleStop.minutes(null));
        assertEquals(10, IdleStop.minutes(" "));
        assertEquals(3, IdleStop.minutes(" 3 "));
        assertEquals(0, IdleStop.minutes("0"), "never");
        assertEquals(0, IdleStop.minutes("-5"));
        assertEquals(10, IdleStop.minutes("ten"), "a typo doesn't switch it off");
    }
}
