package fun.cuzzilla.smp.polish.core;

import java.util.Locale;

/**
 * The per-server parts of the tab list (owner 2026-12-23: the same look on every server, each with its own numbers).
 * TAB's config is one shared file; these are the strings smp-polish hands it through %smppolish_tab_*% placeholders,
 * in TAB's legacy hex colours and the brand palette (docs/BRANDING.md). Pure logic, unit-tested.
 * <ul>
 *   <li>info: footer line before the ping ("day 3", "⚔ kitpvp · 12 kills · K/D 2.40 · best streak 7", ...)</li>
 *   <li>suffix: after each name in the list (smp: ☠ deaths ⏱ playtime; arenas: ⚔ kills ☠ deaths; racing: 🏆 wins)</li>
 *   <li>below: the number under name tags, fancy = how it's drawn (smp: ☠ deaths; arenas: ⚔ kills)</li>
 * </ul>
 */
public final class TabText {
    public static final String TEXT = "&#e9ecef", IRON = "&#9aa3a8", MOSS = "&#4f7a52", GLOW = "&#8fd19e",
            EMBER = "&#c8a24a", RUST = "&#c0504d";
    public static final String SEP = "  " + MOSS + "·  ";

    private TabText() {}

    /** Kills per death, two decimals; no deaths yet = the kills themselves. */
    public static String kd(long kills, long deaths) {
        return String.format(Locale.ROOT, "%.2f", kills / (double) Math.max(1, deaths));
    }

    /** m:ss, rounded up (a round with 0.4 s left still shows 0:01, never 0:00 before it ends). */
    public static String clock(long ms) {
        long s = (Math.max(0, ms) + 999) / 1000;
        return s / 60 + ":" + String.format(Locale.ROOT, "%02d", s % 60);
    }

    public static String deathsFancy(long deaths) {
        return RUST + "☠ " + deaths;
    }

    public static String killsFancy(long kills) {
        return EMBER + "⚔ " + kills;
    }

    // ------------------------------------------------------------------ the smp (season stats stay here only)

    public static String smpInfo(String day) {
        return EMBER + day;
    }

    public static String smpSuffix(long deaths, String playtime) {
        return "  " + RUST + "☠ " + deaths + "  " + GLOW + "⏱ " + playtime;
    }

    // ------------------------------------------------------------------ the arenas

    /** After a name on kitpvp and the deathmatch (brawl: livesSuffix). */
    public static String fightSuffix(long kills, long deaths) {
        return "  " + EMBER + "⚔ " + kills + "  " + RUST + "☠ " + deaths;
    }

    /** KitPvP: lifetime kills, K/D and best streak of the one reading the list. */
    public static String kitpvpInfo(long kills, long deaths, long best) {
        return EMBER + "⚔ kitpvp" + SEP + TEXT + kills + " " + IRON + plural(kills, "kill", "kills") + SEP + IRON + "K/D "
                + TEXT + kd(kills, deaths) + SEP + IRON + "best streak " + TEXT + best;
    }

    /**
     * The deathmatch: time left in the round, your score, the leader. Between rounds: the countdown to the next.
     * {@code leader} null = nobody has a kill yet.
     */
    public static String deathmatchInfo(boolean resting, long leftMs, int mine, String me, String leader, int leaderKills) {
        String head = EMBER + "deathmatch" + SEP;
        if (resting) return head + IRON + "round over, next in " + TEXT + clock(leftMs);
        String lead = leader == null ? IRON + "leader " + TEXT + "nobody yet"
                : leader.equals(me) ? GLOW + "you lead"
                : IRON + "leader " + TEXT + leader + " " + leaderKills;
        return head + TEXT + clock(leftMs) + " " + IRON + "left" + SEP + IRON + "you " + TEXT + mine + SEP + lead;
    }

    // ------------------------------------------------------------------ racing

    /** After a name on the racing server: the races they won. */
    public static String raceSuffix(long wins) {
        return "  " + EMBER + "🏆 " + wins;
    }

    /** After a name of somebody on a drift map: their best run there; before their first one, their wins as everywhere. */
    public static String driftSuffix(String points, long wins) {
        return points == null ? raceSuffix(wins) : "  " + GLOW + "drift " + points;
    }

    /** In the lobby: what the one reading the list has done here. */
    public static String raceLobbyInfo(long races, long wins, long podiums) {
        return EMBER + "racing" + SEP + TEXT + races + " " + IRON + plural(races, "race", "races") + SEP + TEXT + wins + " " + IRON
                + plural(wins, "win", "wins") + SEP + TEXT + podiums + " " + IRON + plural(podiums, "podium", "podiums");
    }

    /** On a track: its name and their own best there ({@code what}: "best lap", "best race lap", "best run"; null: this place keeps none). */
    public static String raceInfo(String track, String what, String best) {
        String at = EMBER + "racing" + SEP + TEXT + track;
        return what == null ? at : at + SEP + IRON + "your " + what + " " + TEXT + (best == null ? "none yet" : best);
    }

    // ------------------------------------------------------------------ brawl

    /** Brawl: what the one reading the list has done there. */
    public static String brawlInfo(long wins, long fights, long knockedOff) {
        return EMBER + "brawl" + SEP + TEXT + wins + " " + IRON + plural(wins, "win", "wins") + SEP + TEXT + fights + " " + IRON
                + plural(fights, "fight", "fights") + SEP + TEXT + knockedOff + " " + IRON + "knocked off";
    }

    /** After the name of somebody in a round: the lives they have left. */
    public static String livesSuffix(int lives) {
        return "  " + RUST + "♥ " + lives;
    }

    // ------------------------------------------------------------------ season 0

    public static String museumInfo(int visitors) {
        return EMBER + "season 0" + SEP + IRON + "last year's world" + SEP + TEXT + visitors + " " + IRON
                + plural(visitors, "visitor", "visitors") + " so far";
    }

    // ------------------------------------------------------------------ a server with no numbers of its own (yet)

    /** Just the place's name. */
    public static String placeInfo(String label) {
        return EMBER + label;
    }

    static String plural(long n, String one, String many) {
        return n == 1 ? one : many;
    }
}
