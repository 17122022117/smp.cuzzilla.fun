package fun.cuzzilla.smp.polish.core;

import org.junit.jupiter.api.Test;

import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class NetworkLineTest {
    static final List<String> ORDER = List.of("smp", "kitpvp", "fps", "museum", "racing", "limbo");
    static final Map<String, String> LABELS = Map.of("smp", "smp", "kitpvp", "kitpvp", "fps", "deathmatch",
            "museum", "season 0", "racing", "racing", "limbo", "reconnecting");

    static String plain(String s) {
        return s == null ? null : s.replaceAll("&#[0-9a-f]{6}", "");
    }

    static Map<String, Integer> m(Object... kv) {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) out.put((String) kv[i], (Integer) kv[i + 1]);
        return out;
    }

    @Test
    void decodesSmpReturnsBytes() {
        // the same bytes velocity-return's NetworkCountsTest pins for {smp: 2, kitpvp: 1}
        byte[] b = HexFormat.of().parseHex("0100020003736d70000200066b69747076700001");
        assertEquals(m("smp", 2, "kitpvp", 1), NetworkLine.decode(b));
    }

    @Test
    void refusesAnythingElse() {
        assertNull(NetworkLine.decode(null));
        assertNull(NetworkLine.decode(new byte[0]));
        assertNull(NetworkLine.decode(new byte[]{2, 0, 0}));                 // another version
        assertNull(NetworkLine.decode(new byte[]{1, 0, 1}));                 // truncated
        assertNull(NetworkLine.decode(new byte[]{1, (byte) 0xff, (byte) 0xff})); // negative length
        assertNull(NetworkLine.decode(new byte[]{1, 0x10, 0}));              // too many servers
        assertNull(NetworkLine.decode(HexFormat.of().parseHex("0100010003736d70000200")));   // trailing byte
        assertEquals(m("smp", 0), NetworkLine.decode(HexFormat.of().parseHex("0100010003736d70ffff")));  // count < 0
    }

    @Test
    void theOwnersExample() {
        String l = NetworkLine.render(m("smp", 3, "limbo", 0, "museum", 0, "kitpvp", 1, "fps", 1), ORDER, LABELS, Set.of(), "smp");
        assertEquals("5 online: 3 smp  ·  1 kitpvp  ·  1 deathmatch", plain(l));
    }

    @Test
    void ownServerGlowsOthersAreIron() {
        String l = NetworkLine.render(m("smp", 1, "fps", 2), ORDER, LABELS, Set.of(), "fps");
        assertEquals("&#e9ecef3 &#9aa3a8online: &#e9ecef1 &#9aa3a8smp  &#4f7a52·  &#e9ecef2 &#8fd19edeathmatch", l);
    }

    @Test
    void orderFromConfigThenUnknownServersAlphabetically() {
        String l = NetworkLine.render(m("zeta", 1, "museum", 1, "alpha", 2, "smp", 1), ORDER, LABELS, Set.of(), "smp");
        assertEquals("5 online: 1 smp  ·  1 season 0  ·  2 alpha  ·  1 zeta", plain(l));
    }

    @Test
    void theWaitingRoomReadsAsReconnectingAndHiddenServersAreLeftOut() {
        assertEquals("3 online: 1 kitpvp  ·  2 reconnecting",
                plain(NetworkLine.render(m("smp", 0, "limbo", 2, "kitpvp", 1), ORDER, LABELS, Set.of(), "kitpvp")));
        assertEquals("1 online: 1 kitpvp",
                plain(NetworkLine.render(m("limbo", 2, "kitpvp", 1), ORDER, LABELS, Set.of("limbo"), "kitpvp")));
    }

    @Test
    void nobodyAnywhereIsNoLine() {
        assertNull(NetworkLine.render(m("smp", 0), ORDER, LABELS, Set.of(), "smp"));
        assertNull(NetworkLine.render(m(), ORDER, LABELS, Set.of(), "smp"));
    }

    @Test
    void staleOrMissingCountsFallBackToThisServer() {
        Map<String, Integer> c = m("smp", 2, "kitpvp", 1);
        assertEquals("3 online: 2 smp  ·  1 kitpvp",
                plain(NetworkLine.line(c, 1000, 20_000, 20_000, ORDER, LABELS, Set.of(), "smp", 2)));
        assertEquals("2 online", plain(NetworkLine.line(c, 1000, 21_001, 20_000, ORDER, LABELS, Set.of(), "smp", 2)));
        assertEquals("4 online", plain(NetworkLine.line(null, 0, 0, 20_000, ORDER, LABELS, Set.of(), "smp", 4)));
        assertEquals("1 online", plain(NetworkLine.line(m("smp", 0), 0, 0, 20_000, ORDER, LABELS, Set.of(), "smp", 1)));
    }
}
