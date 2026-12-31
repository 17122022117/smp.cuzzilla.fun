package fun.cuzzilla.smp.polish.core.brawl;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class BookTest {
    @Test void countsPerPlayerAndSaysWhenThereIsSomethingToSave() {
        Book b = new Book();
        UUID a = new UUID(0, 1);
        assertEquals(0, b.of(a).wins);
        assertTrue(b.all().isEmpty(), "looking somebody up writes nothing down");
        assertFalse(b.changed());
        b.count(a, "Ann", Effect.What.FIGHT);
        b.count(a, "Ann", Effect.What.WIN);
        b.count(a, null, Effect.What.KNOCKED_OFF);
        b.count(a, "", Effect.What.FALL);
        Book.Line l = b.of(a);
        assertEquals("Ann", l.name, "an unknown name never wipes a known one");
        assertArrayEquals(new int[]{1, 1, 1, 1}, new int[]{l.fights, l.wins, l.knockedOff, l.falls});
        assertTrue(b.changed());
        assertFalse(b.changed(), "once per change");
    }
}
