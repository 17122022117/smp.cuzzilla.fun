package fun.cuzzilla.smp.polish.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class FontWidthTest {
    // measured on screenshots of the real client (client/test/test_configs.py has the same two)
    @Test void matchesWhatTheClientDrew() {
        assertEquals(134, FontWidth.px("smptester joined the game"));
        assertEquals(264, FontWidth.px("· /help social: warps, vault, mailbox, trades, pictures,"));   // the last words that fit a 320 px chat line
    }

    // walkthrough 2026-12-22: this one-time hint showed as "is its own block now · craft one (recipe book) · fletching
    // tables go back to normal w" on a 1280x720 screen: cut at both ends, for 3 seconds, once ever.
    @Test void theHintThatWasCutOffIsTooWideForTheActionBar() {
        assertTrue(FontWidth.px("▚ the Gunsmith's Bench is its own block now · craft one (recipe book) · fletching tables "
                + "go back to normal when the season starts") > FontWidth.ACTION_BAR);
        assertTrue(FontWidth.px("▚ lucky block: place it, break it by hand · a gamble · one per 10 s") <= FontWidth.ACTION_BAR);
    }

    // walkthrough 2026-12-22: a first death offered "graves" and "vault" in the same tick; the first was never readable
    @Test void aSecondLineWaitsUntilTheFirstWasReadable() {
        assertEquals(0, FontWidth.turnIn(null, 10_000, 3000));
        assertEquals(3000, FontWidth.turnIn(10_000L, 10_000, 3000));          // same moment: after the first
        assertEquals(1000, FontWidth.turnIn(10_000L, 12_000, 3000));
        assertEquals(0, FontWidth.turnIn(10_000L, 13_000, 3000));
        assertEquals(6000, FontWidth.turnIn(13_000L, 10_000, 3000));          // a third one queues behind the second
    }

    // the race menu's card of a shared drift map: eight drivers don't fit on its line, and no line there may be cut
    @Test void aListOfNamesSaysHowManyMoreThereAre() {
        assertEquals("", FontWidth.names(java.util.List.of(), 124));
        assertEquals("mira, tobi", FontWidth.names(java.util.List.of("mira", "tobi"), 124));
        java.util.List<String> eight = java.util.Collections.nCopies(8, "WWWWWWWWWWWWWWWW");      // the longest name there is
        assertEquals("WWWWWWWWWWWWWWWW +7", FontWidth.names(eight, 124));
        assertTrue(FontWidth.px(FontWidth.names(eight, 124)) <= 124);
        String some = FontWidth.names(java.util.List.of("mira", "tobi", "jonas", "anna", "somebody"), 124);
        assertEquals("mira, tobi, jonas +2", some);
    }
}
