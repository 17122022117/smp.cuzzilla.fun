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

    /** The sidebar: a title and up to 15 lines, top first. */
    static void sidebar(Player p, Component title, List<Component> lines) {
        Scoreboard sb = p.getScoreboard();
        if (sb == Bukkit.getScoreboardManager().getMainScoreboard()) {
            sb = Bukkit.getScoreboardManager().getNewScoreboard();
            p.setScoreboard(sb);
        }
        Objective o = sb.getObjective(OBJECTIVE);
        if (o == null) {
            o = sb.registerNewObjective(OBJECTIVE, org.bukkit.scoreboard.Criteria.DUMMY, title);
            o.setDisplaySlot(DisplaySlot.SIDEBAR);
            o.numberFormat(NumberFormat.blank());
        } else {
            o.displayName(title);
        }
        int n = Math.min(15, lines.size());
        for (int i = 0; i < 15; i++) {
            String entry = "#" + i;
            if (i < n) {
                var s = o.getScore(entry);
                s.setScore(n - i);
                s.customName(lines.get(i));
            } else {
                sb.resetScores(entry);
            }
        }
    }

    static void clearSidebar(Player p) {
        Scoreboard sb = p.getScoreboard();
        Objective o = sb.getObjective(OBJECTIVE);
        if (o != null) o.unregister();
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
