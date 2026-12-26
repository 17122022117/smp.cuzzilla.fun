package fun.cuzzilla.smp.polish.core;

/**
 * The live chat line for the bubble above a head (TypingNet). Pure rules, the server's half of the privacy promise: a
 * line that is a command, or could be one, is refused whole, whatever the client claims. The overlay's SmpTyping has the
 * same {@link #isCommand} rule and never sends such a line in the first place.
 */
public final class TypingText {
    private TypingText() {}

    /** Vanilla's chat line limit; anything longer didn't come from a chat box. */
    public static final int MAX_LINE = 256;
    /** What others see: the end of the line (that is where the typing happens). */
    public static final int MAX_SHOWN = 96;

    /** Things that don't show and that a "/" could hide behind: spaces of every kind, controls, zero-width and bidi marks. */
    private static boolean blank(int c) {
        int t = Character.getType(c);
        return Character.isWhitespace(c) || Character.isSpaceChar(c) || t == Character.CONTROL || t == Character.FORMAT
                || t == Character.PRIVATE_USE || t == Character.SURROGATE || t == Character.UNASSIGNED
                || t == Character.NON_SPACING_MARK || t == Character.ENCLOSING_MARK
                || c == 0x115F || c == 0x1160 || c == 0x3164 || c == 0xFFA0 || c == 0x2800;      // "letters" that draw nothing
    }

    /** True when the first thing you can see in the line is a slash (also the full-width one), colour codes skipped. */
    public static boolean isCommand(String line) {
        for (int i = 0; i < line.length(); ) {
            int c = line.codePointAt(i);
            i += Character.charCount(c);
            if (c == '§') {
                // "§/" is a slash too: only a real colour code swallows the next character
                if (i < line.length() && "0123456789abcdefklmnorxABCDEFKLMNORX".indexOf(line.charAt(i)) >= 0) i++;
                continue;
            }
            if (blank(c)) continue;
            return c == '/' || c == 0xFF0F || c == 0x2215 || c == 0x2044;
        }
        return false;
    }

    /**
     * What may be shown for a line: null = refused (a command, or no chat box makes such a line), "" = nothing to show,
     * else plain text without colour codes, controls, our icon glyphs or invisible characters, at most {@link #MAX_SHOWN}
     * characters from its end ("…" in front when something was left out).
     */
    public static String shown(String line) {
        if (line == null || line.length() > MAX_LINE || isCommand(line)) return null;
        StringBuilder b = new StringBuilder();
        boolean space = true;
        int marks = 0;
        for (int i = 0; i < line.length(); ) {
            int c = line.codePointAt(i);
            i += Character.charCount(c);
            if (c == '§') {
                if (i < line.length()) i += Character.charCount(line.codePointAt(i));
                continue;
            }
            if (Character.isWhitespace(c) || Character.isSpaceChar(c)) {
                if (!space) b.append(' ');
                space = true;
                continue;
            }
            int t = Character.getType(c);
            if (t == Character.NON_SPACING_MARK || t == Character.ENCLOSING_MARK || t == Character.COMBINING_SPACING_MARK) {
                if (space || ++marks > 2) continue;                     // no towers of accents over the whole screen
            } else if (blank(c)) {
                continue;
            } else marks = 0;
            b.appendCodePoint(c);
            space = false;
        }
        String s = b.toString();
        int n = s.codePointCount(0, s.length());
        if (n > MAX_SHOWN) s = "…" + s.substring(s.offsetByCodePoints(0, n - MAX_SHOWN + 1)).stripLeading();
        // cleaning can uncover a slash nothing above saw (or a cut can put one first): what is shown never starts with one
        return isCommand(s) ? null : s;
    }
}
