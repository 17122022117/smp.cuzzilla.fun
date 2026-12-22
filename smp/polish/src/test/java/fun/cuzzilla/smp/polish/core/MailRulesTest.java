package fun.cuzzilla.smp.polish.core;

import fun.cuzzilla.smp.polish.core.MailRules.Box;
import fun.cuzzilla.smp.polish.core.MailRules.Delivery;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MailRulesTest {
    static final UUID A = UUID.randomUUID(), B = UUID.randomUUID();

    static Box box(UUID o, int x) {
        return new Box(o, "n", "world", x, 64, 0, 0);
    }

    @Test void onePerPlayerAndFindingTheirs() {
        List<Box> l = List.of(box(A, 0));
        assertEquals(MailRules.Verdict.OWN_LIMIT, MailRules.place(l, A, 1));
        assertEquals(MailRules.Verdict.OK, MailRules.place(l, B, 1));
        assertEquals(MailRules.Verdict.OK, MailRules.place(l, A, 2));
        assertEquals(0, MailRules.of(l, A).x());
        assertNull(MailRules.of(l, B));
        assertEquals("world:0:64:0", box(A, 0).key());
    }

    @Test void theFrontLooksBackAtThePlacer() {
        assertEquals(2, MailRules.facing(0));        // placer looks south -> the front faces north, at them
        assertEquals(3, MailRules.facing(90));       // looks west -> front east
        assertEquals(0, MailRules.facing(180));      // looks north -> front south
        assertEquals(1, MailRules.facing(-90));      // looks east -> front west
        assertEquals(0, MailRules.facing(-170));     // nearest side
        assertEquals(2, MailRules.facing(44));
        assertEquals(3, MailRules.facing(46));
        assertEquals(2, MailRules.facing(720));
    }

    @Test void lettersAreCleanedAndCut() {
        assertNull(MailRules.letter(null, 100, 8));
        assertNull(MailRules.letter("   \n\t ", 100, 8));
        assertEquals("hi there", MailRules.letter("  hi\tthere  ", 100, 8));
        assertEquals("a\nb", MailRules.letter("a\r\nb", 100, 8));
        assertEquals("ab", MailRules.letter("a\u0007b\u00a7c", 2, 8));           // bell and § dropped, then cut at 2
        assertEquals("a\n\nb", MailRules.letter("a\n\n\n\n\nb", 100, 8));          // no runs of blank lines
        assertEquals("a\nb c d", MailRules.letter("a\nb\nc\nd", 100, 2));          // line cap: later breaks become spaces
        assertEquals("x", MailRules.letter("x   \n", 100, 8));
        String emoji = "\uD83D\uDE00\uD83D\uDE00\uD83D\uDE00";                      // 3 code points, 6 chars
        assertEquals("\uD83D\uDE00\uD83D\uDE00", MailRules.letter(emoji, 2, 8));
        assertEquals("a\u200Db", MailRules.letter("a\u200Db\u200E", 10, 8));        // keeps the joiner, drops LRM
    }

    // a modified client can answer the dialog with any text: whatever arrives is cut and cleaned on the server
    @Test void aForgedLetterIsCutAndCleaned() {
        String huge = MailRules.letter("A".repeat(10_000), 256, 8);
        assertEquals(256, huge.length());
        assertTrue(MailRules.pages("From someone_16_chars\nDec 21, 12:00", huge).size() <= 3);
        assertEquals(8, MailRules.letter("x\n".repeat(5_000), 256, 8).lines().count());       // no wall of blank lines
        assertEquals("abc", MailRules.letter("a\u202Eb\u2066c\u0000\u001B", 256, 8));         // bidi overrides, NUL, ESC
        assertEquals("<red>hi</red>", MailRules.letter("<red>hi</red>", 256, 8));             // tags stay text (never parsed)
    }

    @Test void pagesNeverRunOverAndBreakAtSpaces() {
        assertEquals(List.of("From A\n\nshort"), MailRules.pages("From A", "short"));
        assertEquals(List.of("From A"), MailRules.pages("From A", null));
        String words = "word ".repeat(120).strip();                                   // ~600 chars
        List<String> p = MailRules.pages("From A", words);
        assertTrue(p.size() >= 3, p.toString());
        for (String s : p) {
            assertTrue(s.length() <= MailRules.PAGE_CHARS, s.length() + "");
            assertEquals(s, s.strip());
            assertFalse(s.contains("wor\n") || s.startsWith("ord"));
        }
        assertEquals(words.replace(" ", ""), String.join("", p).replace("From A", "").replaceAll("\\s", ""));
        String solid = "x".repeat(450);                                               // no spaces: hard cuts
        assertEquals(solid, String.join("", MailRules.pages("H", solid)).substring(1).strip());
        String surrogates = "\uD83D\uDE00".repeat(150);
        List<String> sp = MailRules.pages("H", surrogates);
        for (String s : sp) assertFalse(Character.isHighSurrogate(s.charAt(s.length() - 1)), "page ends inside an emoji");
        assertEquals(surrogates, String.join("", sp).substring(1).strip());
    }

    @Test void summaryAddsUpPerSender() {
        assertEquals("", MailRules.summary(List.of()));
        List<Delivery> d = List.of(new Delivery("alt", 3, false, 1), new Delivery("bob", 0, true, 2),
                new Delivery("alt", 1, true, 3));
        assertEquals("alt (4 items + a letter), bob (a letter)", MailRules.summary(d));
        assertEquals("an item", MailRules.what(1, 0));
        assertEquals("2 letters", MailRules.what(0, 2));
        assertEquals("nothing", MailRules.what(0, 0));
    }

    @Test void sentFromCloseBy() {
        Box b = box(A, 10);
        assertTrue(MailRules.near(b, "world", 10.5, 64.5, 3, 4));
        assertFalse(MailRules.near(b, "world", 10.5, 64.5, 5, 4));
        assertFalse(MailRules.near(b, "world_nether", 10.5, 64.5, 0.5, 4));
    }
}
