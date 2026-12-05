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

    @Test void replacedMessageNamesWhereTheNewTabWent() {
        assertEquals("season 0 opened in another tab", ReturnState.replacedLines(true, true)[0]);
        assertTrue(ReturnState.replacedLines(true, true)[1].contains("smp spot is saved"));
        assertEquals("the smp opened in another tab", ReturnState.replacedLines(false, true)[0]);
        assertEquals("this one's done", ReturnState.replacedLines(true, false)[1], "museum to museum: nothing to save");
    }

    @Test void museumHostMatching() {
        assertTrue(ReturnState.isMuseumHost("season0.museum", "season0.museum"));
        assertTrue(ReturnState.isMuseumHost("Season0.Museum.", "season0.museum"));
        assertTrue(ReturnState.isMuseumHost("season0.museum:25565", "season0.museum"));
        assertFalse(ReturnState.isMuseumHost("play.smp.cuzzilla.fun", "season0.museum"));
        assertFalse(ReturnState.isMuseumHost("season0.museum.evil", "season0.museum"));
        assertFalse(ReturnState.isMuseumHost(null, "season0.museum"));
    }
}
