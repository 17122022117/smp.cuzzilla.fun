package fun.cuzzilla.smp.polish.core;

/** When a player has their eyes and hands free for something to read (the how-it-works card, the hints that can wait). */
public final class QuietRules {
    private QuietRules() {}

    /** This long after the last blow, given or taken, a fight is over. */
    public static final long FIGHT_MS = 10_000;
    /** A card that was up for less than this and then closed by a hit was not read: it may come once more. */
    static final long READ_MS = 4_000;

    /** What is in the way now ("dead", "fight", "riding", "menu"), or null when nothing is. */
    public static String why(long now, Long lastFight, boolean riding, boolean menu, boolean dead) {
        if (dead) return "dead";
        if (lastFight != null && now - lastFight < FIGHT_MS) return "fight";
        if (riding) return "riding";
        return menu ? "menu" : null;
    }

    public static boolean read(long shownAt, long closedAt) {
        return closedAt - shownAt >= READ_MS;
    }
}
