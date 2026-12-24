package fun.cuzzilla.smp.polish.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PosesTest {
    @Test void everyPresetIsSixPartsOfThreeAnglesInRange() {
        assertEquals(java.util.List.of("stand", "wave", "walk", "sit", "salute", "zombie", "point"), Poses.presets());
        for (String n : Poses.presets()) {
            double[][] p = Poses.preset(n);
            assertEquals(6, p.length, n);
            for (double[] part : p) {
                assertEquals(3, part.length);
                for (double a : part) assertTrue(a >= -180 && a <= 180, n);
            }
        }
        assertNull(Poses.preset("dab"));
        double[][] a = Poses.preset("wave");
        a[3][0] = 99;
        assertEquals(-160, Poses.preset("wave")[3][0], "a copy: the preset itself never changes");
    }

    @Test void slidersSnapAndClamp() {
        assertEquals(45, Poses.snap(43f, 0));
        assertEquals(-180, Poses.snap(-999f, 0));
        assertEquals(180, Poses.snap(181f, 0));
        assertEquals(7, Poses.snap(null, 7));
        assertEquals(7, Poses.snap(Float.NaN, 7));
        assertEquals(7, Poses.snap(Float.POSITIVE_INFINITY, 7));
        assertEquals(-90, Poses.wrap(270));
        assertEquals(90, Poses.wrap(-270));
        assertEquals(0, Poses.wrap(720));
        assertEquals(180, Poses.wrap(180));
    }
}
