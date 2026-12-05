package fun.cuzzilla.smp.polish.core;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class LandmarksTest {
    private static Landmarks.Warp w(String n, double x, double z) {
        return new Landmarks.Warp(n, "world", x, 64, z, 0, 0, "u");
    }

    @Test void baseNames() {
        assertEquals("creeperfarmv2", Landmarks.base("creeperfarmv2_3"));
        assertEquals("creeperfarmv2", Landmarks.base("creeperfarmv2"));
        assertEquals("bamboocity", Landmarks.base("bamboocity002"));
        assertEquals("bamboocity", Landmarks.base("bamboocity2"));
        assertEquals("bastionh", Landmarks.base("bastionh001"));
        assertEquals("aa", Landmarks.base("aa11"));
        assertEquals("123", Landmarks.base("123"));
        assertEquals("amethyst", Landmarks.base("Amethyst"));
    }

    @Test void nearbySameBaseMergesFarApartStaysSeparate() {
        var ls = Landmarks.group(List.of(
                w("creeperfarmv2", 0, 0), w("creeperfarmv2_1", 5, 5), w("creeperfarmv2_7", 20, 0),
                w("bamboocity", 1000, 1000), w("bamboocity2", 1010, 1000), w("bamboocity3", 5000, 5000),
                w("amethyst", 0, 0)), 64);
        assertEquals(List.of("amethyst", "bamboocity", "bamboocity3", "creeperfarmv2"),
                ls.stream().map(Landmarks.Landmark::label).toList());
        var farm = Landmarks.find(ls, "CREEPERFARMV2_7");
        assertEquals(3, farm.names().size());
        assertEquals("creeperfarmv2", farm.at().name(), "the plain name is the destination");
        assertEquals(1000, Landmarks.find(ls, "bamboocity2").at().x());
        assertNull(Landmarks.find(ls, "nope"));
    }

    @Test void differentWorldsNeverMerge() {
        var ls = Landmarks.group(List.of(w("base", 0, 0),
                new Landmarks.Warp("base2", "nether", 0, 64, 0, 0, 0, "u")), 64);
        assertEquals(2, ls.size());
    }
}
