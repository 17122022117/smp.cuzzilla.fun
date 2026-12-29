package fun.cuzzilla.smp.polish.core;

import static org.junit.jupiter.api.Assertions.*;

import fun.cuzzilla.smp.polish.core.HintTurns.Kind;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

/** The hints take turns, and what that makes of a new player's first hours (the timeline is printed). */
class HintTurnsTest {
    private static final long MIN = 60_000, QUIET = 5 * MIN, GAP = 7 * MIN, TIP = 10 * MIN;
    private final UUID me = new UUID(1, 2);

    private boolean turn(HintTurns t, Kind k, long now) { return t.turn(me, k, now, QUIET, GAP, TIP); }

    @Test void whatMattersNeverWaits() {
        HintTurns t = new HintTurns();
        t.joined(me, 0);
        t.shown(me, 0);
        assertTrue(turn(t, Kind.NOW, 0));
    }

    @Test void theOthersWaitAfterJoiningAndAfterEachOther() {
        HintTurns t = new HintTurns();
        t.joined(me, 0);
        assertFalse(turn(t, Kind.LATER, QUIET - 1));
        assertTrue(turn(t, Kind.LATER, QUIET));
        t.shown(me, QUIET);                                                   // (whatever kind it was)
        assertFalse(turn(t, Kind.LATER, QUIET + GAP - 1));
        assertTrue(turn(t, Kind.LATER, QUIET + GAP));
        assertFalse(turn(t, Kind.TIP, QUIET + GAP), "a tip lets the ones with a moment go first");
        assertTrue(turn(t, Kind.TIP, QUIET + TIP));
    }

    @Test void someoneNobodySawJoinHasJustJoined() {
        assertFalse(turn(new HintTurns(), Kind.LATER, 1_000_000_000));
    }

    @Test void leavingForgetsThem() {
        HintTurns t = new HintTurns();
        t.joined(me, 0);
        t.shown(me, QUIET);
        t.left(me);
        t.joined(me, 2 * QUIET);
        assertFalse(turn(t, Kind.LATER, 3 * QUIET - 1));
        assertTrue(turn(t, Kind.LATER, 3 * QUIET));
    }

    // ------------------------------------------------------------------ the first hour
    /** Something that happens to the player again and again: from {@code from}, every {@code every} minutes (0: once). */
    private record Moment(String id, double from, double every) {}

    /**
     * A new player with friends online, on a keyboard: chops, mines, builds a hut, opens chests, sleeps, dies in minute 24.
     * What calls for a hint is what the code asks for; how often it happens is this test's guess, on the busy side.
     */
    private static final List<Moment> DAY = List.of(
            new Moment("welcome", 0.03, 0), new Moment("veinminer", 2, 1), new Moment("combat", 4, 2),
            new Moment("activity", 1, 0.2), new Moment("typing", 1.5, 1.5), new Moment("trade", 15.6, 0.5), new Moment("friends-how", 15, 0.5),
            new Moment("doors", 7, 1), new Moment("inv-buttons", 6, 2), new Moment("mouse-tweaks", 6.1, 2),
            new Moment("light-overlay", 8, 1.5), new Moment("refill", 9, 1), new Moment("sleep", 11, 0),
            new Moment("map", 12, 0.05), new Moment("warps", 35, 0.05), new Moment("crops", 14, 4), new Moment("twerk", 14.5, 4),
            new Moment("ping", 21, 9), new Moment("sit", 26, 6), new Moment("slabs", 28, 7), new Moment("ladders", 31, 11),
            new Moment("frames", 47, 25), new Moment("poser", 90, 30), new Moment("image", 46, 25), new Moment("item-chat", 55, 20),
            new Moment("gunsmith", 33, 8), new Moment("cars", 38, 6),
            new Moment("graves", 24, 0), new Moment("vault", 24.05, 0.2), new Moment("arena", 70, 0.2),
            new Moment("base", 30, 1), new Moment("mailbox", 45, 1), new Moment("shops", 60, 1), new Moment("flair", 60, 0.2),
            new Moment("zoom", 50, 0.2), new Moment("skins", 70, 0.2), new Moment("gallery", 75, 1), new Moment("schematics", 150, 1),
            new Moment("gun-bench", 95, 0), new Moment("gun", 100, 5), new Moment("deathmatch", 101, 0.2),
            new Moment("car-keys", 120, 10), new Moment("racing", 125, 0.2));

    private static YamlConfiguration config() { return YamlConfiguration.loadConfiguration(Path.of("src/main/resources/config.yml").toFile()); }

    /** minute -> hint, played second by second. {@code turns} false: every hint at its first moment, as before. */
    private Map<String, Double> play(YamlConfiguration c, int minutes, boolean turns) {
        HintTurns t = new HintTurns();
        t.joined(me, 0);
        Map<String, Double> shown = new LinkedHashMap<>();
        for (long s = 0; s < minutes * 60L; s++) {
            for (Moment m : DAY) {
                long from = Math.round(m.from * 60), every = Math.round(m.every * 60);
                boolean now = s == from || every > 0 && s > from && (s - from) % every == 0;
                if (!now || shown.containsKey(m.id) || !c.isString("messages.hint-" + m.id) && !m.id.equals("welcome")) continue;
                Kind k = c.getStringList("hints.later").contains(m.id) ? Kind.LATER
                        : c.getStringList("hints.tips").contains(m.id) ? Kind.TIP : Kind.NOW;
                if (turns && !t.turn(me, k, s * 1000, minutes(c, "first-minutes"), minutes(c, "gap-minutes"), minutes(c, "tip-gap-minutes"))) continue;
                t.shown(me, s * 1000);
                shown.put(m.id, s / 60.0);
            }
        }
        return shown;
    }

    private static long minutes(YamlConfiguration c, String key) { return Math.round(c.getDouble("hints." + key) * MIN); }

    @Test void aFirstHourHasRoomBetweenTheHintsAndNoneIsLost() {
        YamlConfiguration c = config();
        Map<String, Double> hour = play(c, 60, true), old = play(c, 60, false);
        System.out.println("a first hour, before (" + old.size() + "): " + line(old));
        System.out.println("a first hour, now    (" + hour.size() + "): " + line(hour));
        assertTrue(hour.size() <= 12, "at most 12 in the first hour: " + line(hour));
        assertTrue(hour.keySet().containsAll(List.of("welcome", "veinminer", "combat", "sleep", "graves")), "what matters came: " + line(hour));
        assertEquals(24, Math.floor(hour.get("graves")), "the grave's line comes with the death");
        // two of the ones that can wait are never close to anything before them
        Set<String> wait = new HashSet<>(c.getStringList("hints.later"));
        wait.addAll(c.getStringList("hints.tips"));
        double before = -99;
        for (var e : hour.entrySet()) {
            if (wait.contains(e.getKey())) assertTrue(e.getValue() >= 5 && e.getValue() - before >= 7 - 1e-9, e + " came " + (e.getValue() - before) + " min after the one before");
            before = e.getValue();
        }
        // nothing is lost for good: everything this player ever had a reason for has come after a few evenings' play
        Map<String, Double> all = play(c, 6 * 60, true);
        System.out.println("all of them          (" + all.size() + "): " + line(all));
        List<String> missing = new ArrayList<>();
        for (Moment m : DAY) if (!all.containsKey(m.id) && (m.id.equals("welcome") || c.isString("messages.hint-" + m.id))) missing.add(m.id);
        assertEquals(List.of(), missing, "never shown in 6 hours");
    }

    /** Every id in the two lists is a hint that exists, and none is in both. */
    @Test void theListsNameRealHints() {
        YamlConfiguration c = config();
        List<String> all = new ArrayList<>(c.getStringList("hints.later"));
        all.addAll(c.getStringList("hints.tips"));
        assertEquals(all.size(), new HashSet<>(all).size(), "one of them is listed twice: " + all);
        for (String id : all) assertNotNull(c.getString("messages.hint-" + id), "hints.later / hints.tips: no such hint: " + id);
    }

    private static String line(Map<String, Double> m) {
        StringBuilder b = new StringBuilder();
        m.forEach((k, v) -> b.append(b.isEmpty() ? "" : " · ").append(String.format(java.util.Locale.ROOT, "%.0f' %s", Math.floor(v), k)));
        return b.toString();
    }
}
