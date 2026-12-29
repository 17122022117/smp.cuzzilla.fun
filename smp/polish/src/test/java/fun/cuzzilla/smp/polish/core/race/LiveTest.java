package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class LiveTest {
    private static final Set<String> none = Set.of(), race = Set.of("race"), plots = Set.of("plots");

    @Test void offUnlessTheOperatorSaysSo() {
        assertFalse(Live.on(null), "off by default");
        for (String off : new String[] {"", "0", "false", "no", "off", "2"}) assertFalse(Live.on(off), off);
        for (String on : new String[] {"1", "true", "YES", " 1 "}) assertTrue(Live.on(on), on);
    }

    @Test void helpLinesLoseTheirRacingPartsUntilLive() {
        String l = "same menu: the kitpvp arena, the fps deathmatch[[race:, racing]]";
        assertEquals("same menu: the kitpvp arena, the fps deathmatch", Live.text(l, none));
        assertEquals("same menu: the kitpvp arena, the fps deathmatch, racing", Live.text(l, race));
        String tags = "([arena], [deathmatch], [[race:[race], ]][season 0]) $1";
        assertEquals("([arena], [deathmatch], [season 0]) $1", Live.text(tags, none));
        assertEquals("([arena], [deathmatch], [race], [season 0]) $1", Live.text(tags, race));
        assertEquals("nothing to do", Live.text("nothing to do", none));
    }

    @Test void theMedalsAreOnlyInTheHelpWhileTheyAreOn() {
        String l = "[[medals:medals per track and car: bronze, silver, gold]]";
        assertEquals("", Live.text(l, race));
        assertEquals("medals per track and car: bronze, silver, gold", Live.text(l, Set.of("race", "medals")));
    }

    @Test void theRacingLinkOnlyWhenLive() {
        List<Map<?, ?>> links = List.of(Map.of("label", "fps"), Map.of("label", "racing", "live", "race"));
        assertEquals(List.of(Map.of("label", "fps")), Live.links(links, none));
        assertEquals(links, Live.links(links, race));
    }

    @Test void everyServerOpensByItself() {
        String l = "the arena[[race:, racing]][[plots:, plots]]";
        assertEquals("the arena, plots", Live.text(l, plots));
        assertEquals("the arena, racing", Live.text(l, race));
        assertEquals("the arena, racing, plots", Live.text(l, Set.of("race", "plots")));
        List<Map<?, ?>> links = List.of(Map.of("label", "racing", "live", "race"), Map.of("label", "plots", "live", "plots"));
        assertEquals(List.of(links.get(1)), Live.links(links, plots));
    }
}
