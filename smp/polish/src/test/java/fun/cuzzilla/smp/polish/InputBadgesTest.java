package fun.cuzzilla.smp.polish;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Input badges: the gateway's answer replaces the map, only known modes count, relay carries the mode. */
class InputBadgesTest {
    @Test void glyphsAreTheClientIconPackCharacters() {
        assertEquals("", InputBadges.glyph("kbm"));
        assertEquals("", InputBadges.glyph("pad"));
        assertEquals("", InputBadges.glyph("touch"));
        assertNull(InputBadges.glyph("wiimote"));
        assertNull(InputBadges.glyph(null));
    }

    @Test void updateReplacesAndSkipsOddValues() throws Exception {
        InputBadges b = new InputBadges();
        b.update(JsonParser.parseString("{\"alice\":\"pad\",\"bob\":\"touch\",\"eve\":\"<b>\",\"odd\":{}}").getAsJsonObject());
        var map = field(b);
        assertEquals(java.util.Map.of("alice", "pad", "bob", "touch"), map);
        b.update(JsonParser.parseString("{\"alice\":\"kbm\"}").getAsJsonObject());   // bob left: badge gone
        assertEquals(java.util.Map.of("alice", "kbm"), field(b));
    }

    @Test void relayCarriesTheModeOnlyWhenKnown() {
        var o = JsonParser.parseString(DiscordRelay.chatPayload("bob", null, "pad", "gg")).getAsJsonObject();
        assertEquals("pad", o.get("input").getAsString());
        assertFalse(JsonParser.parseString(DiscordRelay.chatPayload("bob", null, "x", "gg")).getAsJsonObject().has("input"));
        assertFalse(JsonParser.parseString(DiscordRelay.chatPayload("bob", null, "gg")).getAsJsonObject().has("input"));
    }

    @SuppressWarnings("unchecked")
    private static java.util.Map<String, String> field(InputBadges b) throws Exception {
        var f = InputBadges.class.getDeclaredField("byName");
        f.setAccessible(true);
        return new java.util.HashMap<>((java.util.Map<String, String>) f.get(b));
    }
}
