package fun.cuzzilla.smp.polish.core;

/**
 * How wide vanilla's default font draws a line, in GUI pixels (advances read off 26.3's ascii.png, checked against
 * screenshots: "smptester joined the game" is 134 px). The server can't see a client's screen, so anything that must fit
 * (the action bar never wraps: a line that is too wide loses both ends) is measured with this.
 */
public final class FontWidth {
    private FontWidth() {}

    /**
     * The widest line that is whole on the action bar of every usual screen. The GUI is 427 px wide at 1280x720 and at a
     * fullscreen 2560x1440 (GUI scale: the largest that keeps 320x240), 480 px at a fullscreen 1920x1080.
     */
    public static final int ACTION_BAR = 410;

    /**
     * The action bar holds one line. → ms until a new line may be shown without writing over the one shown at
     * {@code lastShownAt} (null: none yet; in the future: one is already waiting, so queue behind it).
     */
    public static long turnIn(Long lastShownAt, long now, long holdMs) {
        if (lastShownAt == null) return 0;
        return Math.max(0, lastShownAt + holdMs - now);
    }

    public static int px(String text) {
        int w = 0;
        for (int cp : text.codePoints().toArray()) w += advance(cp);
        return w;
    }

    /** As many names as fit, the first ones whole, then how many more: "mira, tobi +3". */
    public static String names(java.util.List<String> names, int px) {
        for (int n = names.size(); n > 1; n--) {
            String s = String.join(", ", names.subList(0, n)) + (n < names.size() ? " +" + (names.size() - n) : "");
            if (px(s) <= px) return s;
        }
        return names.isEmpty() ? "" : names.get(0) + (names.size() > 1 ? " +" + (names.size() - 1) : "");
    }

    private static int advance(int cp) {
        if ("!',.:;i|·".indexOf(cp) >= 0) return 2;
        if (cp == 'l' || cp == '`') return 3;
        if (" \"()*I[]t{}‹›".indexOf(cp) >= 0) return 4;
        if ("<>fk".indexOf(cp) >= 0) return 5;
        if (cp == '@' || cp == '~') return 7;
        if (cp < 0x2000) return 6;
        return 8;                                           // arrows, the envelope, our ▚: unifont-sized symbols
    }
}
