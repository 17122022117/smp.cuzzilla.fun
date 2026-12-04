package fun.cuzzilla.smp.ret;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ReturnStateTest {
    @Test void needsConsecutiveGoodPings() {
        ReturnState s = new ReturnState(2);
        assertFalse(s.ping(true));
        assertTrue(s.ping(true));
        assertTrue(s.ping(true));
        assertFalse(s.ping(false), "one failed ping resets the streak");
        assertFalse(s.ping(true));
        assertTrue(s.ping(true));
    }

    @Test void retryBackoff() {
        assertTrue(ReturnState.mayRetry(0, 1_000, 15_000), "never failed");
        assertFalse(ReturnState.mayRetry(10_000, 20_000, 15_000));
        assertTrue(ReturnState.mayRetry(10_000, 25_000, 15_000));
    }

    @Test void dotsCycle() {
        assertEquals("", ReturnState.dots(0));
        assertEquals("...", ReturnState.dots(3));
        assertEquals("", ReturnState.dots(4));
    }

    @Test void playersLoseVelocityCommandsOnly() {
        assertTrue(ReturnState.deniedToPlayers("velocity.command.server"));
        assertTrue(ReturnState.deniedToPlayers("velocity.command.info"));
        assertFalse(ReturnState.deniedToPlayers("some.other.permission"));
    }
}
