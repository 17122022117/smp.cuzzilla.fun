package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DriftLinesTest {
    private final List<String> warned = new ArrayList<>();

    @Test
    void theLineChangesAtItsScore() {
        DriftLines l = DriftLines.read(List.of(Map.of("0", "start", "1000", "a", "15000", "b")), warned::add);
        assertEquals("start", l.start());
        assertEquals("start", l.at(999.9));
        assertEquals("a", l.at(1000));
        assertEquals("a", l.at(14_999));
        assertEquals("b", l.at(15_000));
        assertEquals("b", l.at(5e6));
        assertTrue(warned.isEmpty());
        assertEquals("", DriftLines.NONE.at(5000));
    }

    @Test
    void aPrivateLineReplacesThePublicOneOfItsScore() {
        DriftLines l = DriftLines.read(List.of(Map.of("0", "start", "1000", "a", "4000", "public"), Map.of("4000", "private", "1000", " ")), warned::add);
        assertEquals("private", l.at(4000));
        assertEquals("start", l.at(3999), "an empty text takes the line away");
        assertEquals(2, l.all().size());
    }

    @Test
    void aMissingPrivateLineIsFound() {
        Map<String, String> pub = Map.of("1000", "a", "4000", "public");
        List<Long> want = List.of(4000L);
        assertEquals(want, DriftLines.missing(want, pub, List.of(Map.of(), Map.of())));
        assertEquals(want, DriftLines.missing(want, pub, List.of(Map.of("1000", "x"), Map.of("4000", "public"))), "the public text is no private line");
        assertEquals(List.of(), DriftLines.missing(want, pub, List.of(Map.of(), Map.of("4000", "private"))));
    }

    @Test
    void coloursComeFromTheirScoreOn() {
        var c = DriftLines.colours(Map.of("0", "#8fd19e", "100000", "#c8a24a"), Map.of("100000", "#FF0000", "x", "#ffffff", "5", "red"), warned::add);
        assertEquals(Map.of(0L, 0x8FD19E, 100_000L, 0xFF0000), c);
        assertEquals(2, warned.size());
    }

    @Test
    void whatIsNoScoreIsTold() {
        DriftLines l = DriftLines.read(List.of(Map.of("lots", "x", "-5", "y", "0", "start")), warned::add);
        assertEquals(Map.of(0L, "start"), l.all());
        assertEquals(2, warned.size());
    }
}
