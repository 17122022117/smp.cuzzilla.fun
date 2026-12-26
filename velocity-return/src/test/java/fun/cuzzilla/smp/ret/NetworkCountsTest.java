package fun.cuzzilla.smp.ret;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The smp:network layout; smp-polish's core/NetworkLine.decode reads exactly this (its own test pins the same bytes). */
class NetworkCountsTest {
    @Test
    void layoutIsVersionCountThenNameCountPairsInOrder() throws IOException {
        Map<String, Integer> m = new LinkedHashMap<>();
        m.put("smp", 3);
        m.put("limbo", 0);
        m.put("fps", 1);
        byte[] b = NetworkCounts.encode(m);
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(b));
        assertEquals(1, in.readByte());
        assertEquals(3, in.readShort());
        assertEquals("smp", in.readUTF());
        assertEquals(3, in.readShort());
        assertEquals("limbo", in.readUTF());
        assertEquals(0, in.readShort());
        assertEquals("fps", in.readUTF());
        assertEquals(1, in.readShort());
        assertEquals(-1, in.read());
    }

    @Test
    void pinnedBytesMatchThePaperSideTest() {
        Map<String, Integer> m = new LinkedHashMap<>();
        m.put("smp", 2);
        m.put("kitpvp", 1);
        assertEquals("0100020003736d70000200066b69747076700001", hex(NetworkCounts.encode(m)));
    }

    /** The same bytes smp-polish's FriendPingsTest decodes. */
    @Test
    void whoIsWhereMatchesThePaperSideTest() {
        assertEquals("020001" + "0000000000000001" + "0000000000000002" + "0003667073",
                hex(NetworkCounts.encodeWhere(Map.of(new java.util.UUID(1, 2), "fps"))));
    }

    @Test
    void negativeOrHugeCountsAreClamped() throws IOException {
        Map<String, Integer> m = new LinkedHashMap<>();
        m.put("a", -4);
        m.put("b", 1_000_000);
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(NetworkCounts.encode(m)));
        in.readByte();
        in.readShort();
        in.readUTF();
        assertEquals(0, in.readShort());
        in.readUTF();
        assertEquals(Short.MAX_VALUE, in.readShort());
    }

    private static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format("%02x", x));
        return s.toString();
    }
}
