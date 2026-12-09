package fun.cuzzilla.smp.polish;

import com.google.gson.JsonParser;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** The voice mark in the name tag: glyphs from the client icon pack, the gateway's answer replaces the map. */
class VoiceTagsTest {
    @Test void glyphsAreTheClientIconPackCharacters() {
        assertEquals("", VoiceTags.glyph("talking"));
        assertEquals("", VoiceTags.glyph("muted"));
        assertNull(VoiceTags.glyph("idle"));
        assertNull(VoiceTags.glyph(null));
    }

    @Test void placeholderAndSuffixColourTheMark() {
        assertEquals(" &#8fd19e", VoiceTags.placeholder("talking"));      // brand glow
        assertEquals(" &#9aa3a8", VoiceTags.placeholder("muted"));        // brand iron
        assertEquals("", VoiceTags.placeholder(null));
        assertEquals(" ", PlainTextComponentSerializer.plainText().serialize(VoiceTags.suffix("talking")));
        assertEquals(Component.empty(), VoiceTags.suffix("off"));
    }

    @Test void updateReplacesAndSkipsOddValues() throws Exception {
        VoiceTags t = new VoiceTags();
        t.update(JsonParser.parseString("{\"alice\":\"talking\",\"bob\":\"muted\",\"eve\":\"idle\",\"odd\":[]}").getAsJsonObject());
        assertEquals(java.util.Map.of("alice", "talking", "bob", "muted"), field(t));
        t.update(JsonParser.parseString("{\"bob\":\"talking\"}").getAsJsonObject());   // alice stopped: mark gone
        assertEquals(java.util.Map.of("bob", "talking"), field(t));
    }

    @SuppressWarnings("unchecked")
    private static java.util.Map<String, String> field(VoiceTags t) throws Exception {
        var f = VoiceTags.class.getDeclaredField("byName");
        f.setAccessible(true);
        return new java.util.HashMap<>((java.util.Map<String, String>) f.get(t));
    }
}
