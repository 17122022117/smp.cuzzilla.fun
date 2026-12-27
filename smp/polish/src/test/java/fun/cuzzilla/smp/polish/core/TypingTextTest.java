package fun.cuzzilla.smp.polish.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** The server's half of "a command never shows above your head", against a client that doesn't play by the rules. */
class TypingTextTest {
    @Test void aCommandIsRefusedHoweverItIsDressedUp() {
        for (String s : new String[] {"/", "/msg bob secret", " /msg", "   \t/msg", "\u00a0/msg", "\u3000/msg", "\u200b/msg", "\u202e/msg",
                "\ufeff/msg", "\n/msg", "\u0000/msg", "§a/msg", "§a§l /msg", "§/msg", "\ue130/msg", "\u0301/msg", "\u3164/msg", "\u2800/msg",
                "\uff0fmsg", "//wand", "§x/msg", "\ud83d/msg", "\u200d\u200d §r\u2066/login pass"}) {
            assertTrue(TypingText.isCommand(s), s);
            assertNull(TypingText.shown(s), s);
        }
    }

    @Test void ordinaryLinesShow() {
        assertEquals("hello", TypingText.shown("hello"));
        assertEquals("a/b or 1/2", TypingText.shown("a/b or 1/2"));
        assertEquals("è già 🎉 日本", TypingText.shown("è già 🎉 日本"));
        assertEquals("", TypingText.shown(""));
        assertEquals("", TypingText.shown("  \u200b "));
    }

    @Test void formattingControlsAndIconsAreTakenOut() {
        assertEquals("red bold", TypingText.shown("§cred §lbold§"));
        assertEquals("ab", TypingText.shown("a\u202eb\u0007\ue120"));
        assertEquals("a b", TypingText.shown("  a \n\t  b  ").strip());
        String tower = TypingText.shown("e" + "\u0301".repeat(40) + "x");
        assertEquals("e\u0301\u0301x", tower);
        assertEquals("ab", TypingText.shown("a\ud83db"), "half an emoji");
    }

    @Test void longLinesShowTheirEndAndNeverStartWithASlash() {
        String s = TypingText.shown("x".repeat(200) + " the end");
        assertEquals(TypingText.MAX_SHOWN, s.codePointCount(0, s.length()));
        assertTrue(s.startsWith("…") && s.endsWith(" the end"), s);
        assertNull(TypingText.shown("y".repeat(TypingText.MAX_LINE + 1)), "no chat box makes this");
        String emoji = TypingText.shown("🎉".repeat(128));
        assertEquals(TypingText.MAX_SHOWN, emoji.codePointCount(0, emoji.length()));
        assertFalse(Character.isLowSurrogate(emoji.charAt(1)));
        for (int n = 0; n <= 256; n++) {                                       // wherever the cut falls
            String t = TypingText.shown("a".repeat(256 - n) + "/".repeat(n));
            assertTrue(t == null || !t.startsWith("/"), t);
        }
    }
}
