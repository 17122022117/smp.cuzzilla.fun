package fun.cuzzilla.smp.polish.core;

import static org.junit.jupiter.api.Assertions.*;

import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class FriendPingsTest {
    private static final UUID A = new UUID(1, 1), B = new UUID(2, 2);
    private static final long T = 5_000_000;
    private final FriendPings pings = new FriendPings();

    @Test void aRelogWithinAMinuteIsQuiet() {
        assertTrue(pings.arrived(A, "smp", T), "first time today");
        pings.left(A, "smp", T);
        assertFalse(pings.arrived(A, "smp", T + FriendPings.RELOG_MS - 1));
        assertTrue(pings.arrived(A, "smp", T + FriendPings.RELOG_MS));
        assertTrue(pings.arrived(B, "smp", T + 1));
    }

    @Test void theFirstListPingsNobodyThenArrivalsDo() {
        assertEquals(List.of(), pings.update(Map.of(A, "fps"), T), "they were there before we looked");
        assertEquals(List.of(new FriendPings.Arrival(B, "kitpvp")), pings.update(Map.of(A, "fps", B, "kitpvp"), T + 5000));
        assertEquals(List.of(), pings.update(Map.of(A, "fps", B, "kitpvp"), T + 10_000), "still there");
        assertEquals("kitpvp", pings.whereIs(B, T + 10_000));
        assertNull(pings.whereIs(B, T + 10_001 + FriendPings.STALE_MS));
    }

    @Test void hoppingBackAndForthIsQuietButANewPlaceIsNot() {
        pings.update(Map.of(A, "fps"), T);
        pings.update(Map.of(), T + 1000);
        assertEquals(List.of(), pings.update(Map.of(A, "fps"), T + 5000));
        assertEquals(List.of(new FriendPings.Arrival(A, "kitpvp")), pings.update(Map.of(A, "kitpvp"), T + 6000));
        assertEquals(List.of(), pings.update(Map.of(A, "fps"), T + 7000), "back within the minute");
    }

    @Test void aGapInTheListsIsAFreshStart() {
        pings.update(Map.of(), T);
        assertEquals(List.of(), pings.update(Map.of(A, "fps"), T + FriendPings.STALE_MS + 1));
    }

    /** The same bytes velocity-return's NetworkCountsTest pins. */
    @Test void decodesWhatSmpReturnSends() {
        byte[] b = HexFormat.of().parseHex("020001" + "0000000000000001" + "0000000000000002" + "0003667073");
        assertEquals(Map.of(new UUID(1, 2), "fps"), FriendPings.decode(b));
        assertNull(FriendPings.decode(HexFormat.of().parseHex("0100020003736d70000200066b69747076700001")), "the counts");
        assertNull(FriendPings.decode(java.util.Arrays.copyOf(b, b.length - 1)));
        assertNull(FriendPings.decode(java.util.Arrays.copyOf(b, b.length + 1)));
        assertNull(FriendPings.decode(null));
        assertNull(NetworkLine.decode(b), "and an older counts reader ignores this one");
    }
}
