package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class LiveTest {
    @Test void offUnlessTheOperatorSaysSo() {
        assertFalse(Live.on(null), "off by default");
        for (String off : new String[] {"", "0", "false", "no", "off", "2"}) assertFalse(Live.on(off), off);
        for (String on : new String[] {"1", "true", "YES", " 1 "}) assertTrue(Live.on(on), on);
    }

    @Test void helpLinesLoseTheirRacingPartsUntilLive() {
        String l = "same menu: the kitpvp arena, the fps deathmatch[[race:, racing]]";
        assertEquals("same menu: the kitpvp arena, the fps deathmatch", Live.text(l, false));
        assertEquals("same menu: the kitpvp arena, the fps deathmatch, racing", Live.text(l, true));
        String tags = "([arena], [deathmatch], [[race:[race], ]][season 0]) $1";
        assertEquals("([arena], [deathmatch], [season 0]) $1", Live.text(tags, false));
        assertEquals("([arena], [deathmatch], [race], [season 0]) $1", Live.text(tags, true));
        assertEquals("nothing to do", Live.text("nothing to do", false));
    }

    @Test void theRacingLinkOnlyWhenLive() {
        List<Map<?, ?>> links = List.of(Map.of("label", "fps"), Map.of("label", "racing", "live", "race"));
        assertEquals(List.of(Map.of("label", "fps")), Live.links(links, false));
        assertEquals(links, Live.links(links, true));
    }
}
