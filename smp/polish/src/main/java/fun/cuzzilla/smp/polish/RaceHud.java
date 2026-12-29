package fun.cuzzilla.smp.polish;

import io.papermc.paper.scoreboard.numbers.NumberFormat;
import java.util.List;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.scoreboard.DisplaySlot;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.Scoreboard;

/**
 * The race HUD from vanilla parts (docs/RACING-PLAN.md § HUD and sounds): a boss bar (lap and position, red on the last
 * lap), the sidebar (standings with gaps, or the time trial's bests and medals), crisp titles (no fade: the lights must
 * read as lights) and sounds. Every text comes from the brand's message templates (RaceGame renders them); this class
 * only puts them on the player's screen.
 */
final class RaceHud {
    static final String OBJECTIVE = "race";

    private RaceHud() {
    }

    static void bar(RaceRun run, Component title, float progress, BossBar.Color colour) {
        Player p = run.player;
        float pr = Math.max(0, Math.min(1, progress));
        if (run.bar == null) {
            run.bar = BossBar.bossBar(title, pr, colour, BossBar.Overlay.PROGRESS);
            p.showBossBar(run.bar);
            return;
        }
        run.bar.name(title);
        run.bar.progress(pr);
        run.bar.color(colour);
    }

    static void hideBar(RaceRun run) {
        if (run.bar != null && run.player != null) run.player.hideBossBar(run.bar);
        run.bar = null;
    }

    /** What the client reads from a row's team display name (no player ever sees it): its rank, see {@link Row}. */
    static final String RANK = "row:";

    /** A sidebar row; {@code rank}: how soon a phone leaves it out when they don't all fit (highest first, 0 never). */
    record Row(Component text, int rank) {
    }

    /**
     * The sidebar the long-standing way (as KitPvp's shows on every client): each row is a unique invisible entry (a
     * colour code and a reset) on a team whose prefix is the row's text, ordered by score; no score display names
     * (the e2e of 2026-12-23: rows set with Score.customName never showed on our client, only the title).
     */
    static void sidebar(Player p, Component title, List<Row> lines) {
        Scoreboard sb = p.getScoreboard();
        if (sb == Bukkit.getScoreboardManager().getMainScoreboard()) {
            sb = Bukkit.getScoreboardManager().getNewScoreboard();
            p.setScoreboard(sb);
        }
        Objective o = sb.getObjective(OBJECTIVE);
        if (o == null) {
            o = sb.registerNewObjective(OBJECTIVE, org.bukkit.scoreboard.Criteria.DUMMY, title);
            o.numberFormat(NumberFormat.blank());
            o.setDisplaySlot(DisplaySlot.SIDEBAR);
        } else {
            o.displayName(title);
        }
        int n = Math.min(15, lines.size());
        for (int i = 0; i < 15; i++) {
            String entry = entry(i);
            org.bukkit.scoreboard.Team team = sb.getTeam(OBJECTIVE + i);
            if (i < n) {
                if (team == null) team = sb.registerNewTeam(OBJECTIVE + i);
                if (!team.hasEntry(entry)) team.addEntry(entry);
                team.prefix(lines.get(i).text());
                Component rank = Component.text(RANK + lines.get(i).rank());
                if (!team.displayName().equals(rank)) team.displayName(rank);
                o.getScore(entry).setScore(n - i);
            } else {
                sb.resetScores(entry);
                if (team != null) team.unregister();
            }
        }
    }

    /** Row {@code i}'s entry: invisible and unique (§ + a hex digit + §r). */
    static String entry(int i) {
        return "\u00a7" + Integer.toHexString(i) + "\u00a7r";
    }

    /** The rows as the server holds them (tests): each row's team prefix, top to bottom. */
    static List<Component> rows(Player p) {
        Scoreboard sb = p.getScoreboard();
        Objective o = sb.getObjective(OBJECTIVE);
        List<Component> out = new java.util.ArrayList<>();
        if (o == null || o.getDisplaySlot() != DisplaySlot.SIDEBAR) return out;
        for (int i = 0; i < 15; i++) {
            org.bukkit.scoreboard.Team t = sb.getTeam(OBJECTIVE + i);
            if (t != null && o.getScore(entry(i)).isScoreSet()) out.add(t.prefix());
        }
        return out;
    }

    static void clearSidebar(Player p) {
        Scoreboard sb = p.getScoreboard();
        Objective o = sb.getObjective(OBJECTIVE);
        if (o != null) o.unregister();
        for (int i = 0; i < 15; i++) {
            org.bukkit.scoreboard.Team t = sb.getTeam(OBJECTIVE + i);
            if (t != null) t.unregister();
        }
    }

    /** A title with no fade in or out ({@code stayTicks} on screen). */
    static void title(Player p, Component title, Component sub, int stayTicks) {
        p.showTitle(Title.title(title, sub == null ? Component.empty() : sub,
                Title.Times.times(java.time.Duration.ZERO, java.time.Duration.ofMillis(stayTicks * 50L), java.time.Duration.ZERO)));
    }

    static void sound(Player p, Sound s, float pitch) {
        p.playSound(p.getLocation(), s, org.bukkit.SoundCategory.MASTER, 1f, pitch);
    }
}
