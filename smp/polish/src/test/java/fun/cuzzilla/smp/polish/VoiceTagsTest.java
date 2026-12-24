package fun.cuzzilla.smp.polish;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Who talks / is muted: the gateway's answer replaces the map (the clients draw the mic beside the name tag). */
class VoiceTagsTest {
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
