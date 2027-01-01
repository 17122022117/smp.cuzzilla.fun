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
        assertEquals("season 0 opened in another tab", ReturnState.replacedLines("season 0", true)[0]);
        assertTrue(ReturnState.replacedLines("season 0", true)[1].contains("smp spot is saved"));
        assertEquals("the smp opened in another tab", ReturnState.replacedLines(null, true)[0]);
        assertEquals("this one's done", ReturnState.replacedLines("season 0", false)[1], "museum to museum: nothing to save");
    }

    @Test void museumHostMatching() {
        assertTrue(ReturnState.isHost("season0.museum", "season0.museum"));
        assertTrue(ReturnState.isHost("Season0.Museum.", "season0.museum"));
        assertTrue(ReturnState.isHost("season0.museum:25565", "season0.museum"));
        assertFalse(ReturnState.isHost("play.smp.cuzzilla.fun", "season0.museum"));
        assertFalse(ReturnState.isHost("season0.museum.evil", "season0.museum"));
        assertFalse(ReturnState.isHost(null, "season0.museum"));
    }

    @Test void destinationNamesTheSideServer() {
        assertEquals("season 0", ReturnState.destination("season0.museum", "season0.museum", "kitpvp.arena"));
        assertEquals("kitpvp", ReturnState.destination("KitPvP.Arena:25565", "season0.museum", "kitpvp.arena"));
        assertNull(ReturnState.destination("play.smp.cuzzilla.fun", "season0.museum", "kitpvp.arena"));
        assertEquals("kitpvp opened in another tab", ReturnState.replacedLines("kitpvp", true)[0]);
        assertEquals("deathmatch", ReturnState.destination("fps.arena", "season0.museum", "kitpvp.arena", "fps.arena"));
        assertNull(ReturnState.destination("fps.arena", "season0.museum", "kitpvp.arena"), "no fps host configured");
        assertEquals("fps", ReturnState.serverFor("deathmatch"));
        assertEquals("racing", ReturnState.destination("Race.Track:25565", "season0.museum", "kitpvp.arena", "fps.arena", "race.track"));
        assertNull(ReturnState.destination("race.track", "season0.museum", "kitpvp.arena", "fps.arena"), "no race host configured");
        assertEquals("race", ReturnState.serverFor("racing"));
        assertEquals("plots", ReturnState.destination("plots.build", "season0.museum", "kitpvp.arena", "fps.arena", null, "plots.build"));
        assertNull(ReturnState.destination("plots.build", "season0.museum", "kitpvp.arena", "fps.arena", null, null), "not live");
        assertEquals("plots", ReturnState.serverFor("plots"));
        assertEquals("brawl", ReturnState.destination("Brawl.Arena:25565", "season0.museum", "kitpvp.arena", "fps.arena", null, null, "brawl.arena"));
        assertEquals("kitpvp", ReturnState.destination("kitpvp.arena", "season0.museum", "kitpvp.arena", "fps.arena", null, null, "brawl.arena"));
        assertNull(ReturnState.destination("brawl.arena", "season0.museum", "kitpvp.arena", "fps.arena", null, null, null), "not live");
        assertEquals("brawl", ReturnState.serverFor("brawl"));
        // RACE_LIVE off (the default): no race host, so nothing is ever "racing" before it opens
        assertNull(ReturnState.liveHost(null, "race.track"));
        assertNull(ReturnState.liveHost("0", "race.track"));
        assertNull(ReturnState.destination("race.track", "season0.museum", "kitpvp.arena", "fps.arena",
                ReturnState.liveHost(null, "race.track")));
        assertEquals("race.track", ReturnState.liveHost("1", "race.track"));
        assertEquals("race.track", ReturnState.liveHost(" TRUE ", "race.track"));
        assertEquals("racing opened in another tab", ReturnState.replacedLines("racing", true)[0]);
    }

    @Test void onlyALiveFirstLoginReplacesTheOnlineSession() {
        assertTrue(ReturnState.mayReplace(true, true));
        assertFalse(ReturnState.mayReplace(false, true), "closed connection");
        assertFalse(ReturnState.mayReplace(true, false), "second login on the same connection");
    }

    @Test void seenConnectionsAnswersFirstOnlyOnce() {
        ReturnState.SeenConnections seen = new ReturnState.SeenConnections();
        Object a = new Object(), b = new Object();
        assertTrue(seen.first(a));
        assertFalse(seen.first(a));
        assertTrue(seen.first(b));
    }

    @Test void onlyShutdownsAndCrashesKeepTheWaitingRoom() {
        assertTrue(ReturnState.keepsLimboRedirect(null), "no reason: crash");
        assertTrue(ReturnState.keepsLimboRedirect("Server closed"));
        assertTrue(ReturnState.keepsLimboRedirect("Server is restarting"));
        assertTrue(ReturnState.keepsLimboRedirect("multiplayer.disconnect.server_shutdown"));
        assertFalse(ReturnState.keepsLimboRedirect("multiplayer.disconnect.kicked"));
        assertFalse(ReturnState.keepsLimboRedirect("You are banned from this server."));
        assertFalse(ReturnState.keepsLimboRedirect("multiplayer.disconnect.banned.reason"));
        assertFalse(ReturnState.keepsLimboRedirect("griefing, bye"));
    }

    /** kill -9 / OOM kill / power cut of the smp: the backend socket just closes, and Velocity itself makes up the
     *  "kick reason" (ConnectionMessages.INTERNAL_SERVER_CONNECTION_ERROR). That is a crash, not a kick. */
    @Test void aBackendThatVanishesIsACrashNotAKick() {
        assertTrue(ReturnState.keepsLimboRedirect("velocity.error.internal-server-connection-error"));
        assertTrue(ReturnState.keepsLimboRedirect("An internal server connection error occurred."));
        assertTrue(ReturnState.keepsLimboRedirect("velocity.error.connected-server-error"));
        assertFalse(ReturnState.keepsLimboRedirect("velocity.error.moved-to-new-server"), "only Velocity's own connection errors");
        assertFalse(ReturnState.keepsLimboRedirect("multiplayer.disconnect.kicked"));
    }

    /** A frozen smp (long GC pause, disk stall, SIGSTOP): Velocity's read timeout would DISCONNECT everyone after 30 s
     *  with no event a plugin can catch. Three unanswered pings in a row move the players to the waiting room first. */
    @Test void threeUnansweredPingsInARowMeanTheSmpHangs() {
        ReturnState.Outage o = new ReturnState.Outage(3);
        assertFalse(o.ping(false));
        assertFalse(o.ping(false));
        assertFalse(o.ping(true), "one answer: it lives");
        assertFalse(o.ping(false));
        assertFalse(o.ping(false));
        assertTrue(o.ping(false), "three in a row");
        assertTrue(o.ping(false), "still down: anyone who joined meanwhile is moved too");
        assertFalse(o.ping(true));
        o.ping(false);
        o.ping(false);
        o.reset();
        assertFalse(o.ping(false), "nobody was on the smp in between: a fresh count");
    }

    @org.junit.jupiter.api.Test
    void aFreshSessionIsNotReplacedAndSideServersMapToTheirNames() {
        org.junit.jupiter.api.Assertions.assertTrue(ReturnState.tooSoon(1000L, 1000L + 9_999));
        org.junit.jupiter.api.Assertions.assertFalse(ReturnState.tooSoon(1000L, 1000L + 10_000));
        org.junit.jupiter.api.Assertions.assertFalse(ReturnState.tooSoon(null, 5));
        org.junit.jupiter.api.Assertions.assertEquals("museum", ReturnState.serverFor("season 0"));
        org.junit.jupiter.api.Assertions.assertEquals("kitpvp", ReturnState.serverFor("kitpvp"));
        org.junit.jupiter.api.Assertions.assertNull(ReturnState.serverFor(null));
    }

    @Test
    void aSideServerThatIsGoneIsNamedAndOnlyThen() {
        for (String why : new String[] {null, "", "velocity.error.internal-server-connection-error", "velocity.error.connected-server-error",
                "An internal server connection error occurred.", "Your connection to race encountered a problem."}) {
            String[] l = ReturnState.lostLines("race", why);
            assertEquals("racing isn't answering right now", l[0], String.valueOf(why));
            assertTrue(l[1].contains("the smp runs as always"));
        }
        for (String why : new String[] {"banned", "Server closed", "multiplayer.disconnect.server_shutdown", "Kicked by an operator"}) {
            assertNull(ReturnState.lostLines("race", why), why + ": the server said it itself");
        }
        assertNull(ReturnState.lostLines("smp", null), "the smp has its waiting room");
        assertNull(ReturnState.lostLines("limbo", null));
        assertEquals("deathmatch isn't answering right now", ReturnState.lostLines("fps", null)[0]);
        assertEquals("brawl isn't answering right now", ReturnState.lostLines("brawl", null)[0]);
    }
}
