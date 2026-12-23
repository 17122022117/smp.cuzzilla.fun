package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import org.junit.jupiter.api.Test;

class InstancesTest {
    @Test void trialistsGetCopiesOfTheirOwnAndTheRaceCopyOnlyWhenFree() {
        Instances in = new Instances(3);
        assertEquals(3, in.copies());
        assertEquals(3, in.free("harbour", true));
        assertEquals(2, in.free("harbour", false));
        assertEquals(Optional.of(1), in.claim("harbour", "amy", true));
        assertEquals(Optional.of(1), in.claim("harbour", "amy", true), "asking again keeps the same copy");
        assertEquals(Optional.of(2), in.claim("harbour", "bob", false));
        assertEquals(Optional.empty(), in.claim("harbour", "cat", false), "the race copy isn't free");
        assertEquals(Optional.of(0), in.claim("harbour", "cat", true));
        assertEquals(Optional.of("cat"), in.raceCopyHolder("harbour"));
        assertEquals(Optional.empty(), in.claim("harbour", "dan", true), "all taken");
        assertEquals(Optional.of(1), in.claim("dunes", "dan", true), "another track has its own copies");
        in.release("amy");
        assertEquals(Optional.of(1), in.claim("harbour", "dan", true), "moving tracks frees the old copy");
        assertEquals(Optional.of(1), in.claim("dunes", "eve", true));
        assertEquals(Optional.of("harbour"), in.trackOf("dan"));
        assertEquals(Optional.of(1), in.copyOf("dan"));
        in.release("nobody");
        assertTrue(in.copyOf("amy").isEmpty());
        assertEquals(Optional.empty(), in.raceCopyHolder("nowhere"));
        assertThrows(IllegalArgumentException.class, () -> new Instances(0));
    }
}
