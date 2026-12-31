package fun.cuzzilla.smp.polish;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fun.cuzzilla.smp.polish.core.race.Live;
import org.junit.jupiter.api.Test;

/** The hint on the smp that Brawl exists: not a word before it is open (BRAWL_LIVE), nor to somebody alone. */
class BrawlHintTest {
    @Test void silentUntilBrawlIsOpen() {
        for (String env : new String[] {null, "", "0", "false"}) assertFalse(Nudges.brawl(Live.on(env), true, 4), "BRAWL_LIVE=" + env);
        assertTrue(Nudges.brawl(Live.on("1"), true, 2));
    }

    @Test void notAloneAndNotTooSoon() {
        assertFalse(Nudges.brawl(true, true, 1), "alone");
        assertFalse(Nudges.brawl(true, false, 4), "just joined");
    }
}
