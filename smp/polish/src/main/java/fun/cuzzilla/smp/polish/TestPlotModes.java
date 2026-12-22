package fun.cuzzilla.smp.polish;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.permissions.PermissionAttachment;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Vanilla /gamemode for everyone, on the test plot only (owner 2026-12-22: "add an accessible command to the test plot to
 * switch gamemode"). Some things can only be tried in survival (a gun wearing out and its repair, half the materials back
 * from an attachment, a frag's damage), and the plot is creative.
 * <ul>
 *   <li>While a player is in a test plot world (Settings.testPlot) they hold {@code minecraft.command.gamemode} through a
 *       permission attachment: the command shows in their tab-complete there and nowhere else, so the command tree stays
 *       vanilla (owner rule) and the season world is untouched (no permission plugin entry).</li>
 *   <li>Self only: a target that isn't themselves is refused before vanilla sees it (selectors need
 *       minecraft.command.selector, which players don't have, anyway).</li>
 *   <li>Leaving the test plot for another world puts a non-op back in the server's default mode.</li>
 * </ul>
 * Ops (their own vanilla permission) are never touched.
 */
final class TestPlotModes implements Listener {
    static final String NODE = "minecraft.command.gamemode";

    private final SmpPolish plugin;
    private final Map<UUID, PermissionAttachment> granted = new HashMap<>();

    TestPlotModes(SmpPolish plugin) {
        this.plugin = plugin;
        Bukkit.getScheduler().runTaskTimer(plugin, () -> {        // a reload can change which worlds are the plot
            for (Player p : Bukkit.getOnlinePlayers()) sync(p);
        }, 20, 20);
        plugin.testHooks().state("test-plot-modes", a -> {
            java.util.List<String> names = new java.util.ArrayList<>();
            for (UUID id : granted.keySet()) {
                Player p = Bukkit.getPlayer(id);
                if (p != null) names.add(p.getName());
            }
            return Map.of("granted", names);
        });
    }

    private boolean onPlot(Player p) {
        return !p.isOp() && plugin.settings().testPlot(p.getWorld());
    }

    /** Grant on the plot, take away anywhere else; the client's command list follows. */
    void sync(Player p) {
        boolean want = p.isOnline() && onPlot(p);
        PermissionAttachment have = granted.get(p.getUniqueId());
        if (want == (have != null)) return;
        if (want) {
            granted.put(p.getUniqueId(), p.addAttachment(plugin, NODE, true));
        } else {
            granted.remove(p.getUniqueId());
            try { p.removeAttachment(have); } catch (IllegalArgumentException gone) { /* already dropped with the player */ }
        }
        if (p.isOnline()) p.updateCommands();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        sync(p);
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (p.isOnline() && onPlot(p)) plugin.hints().offer(p, "test-plot");
        }, 60);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onWorld(PlayerChangedWorldEvent e) {
        Player p = e.getPlayer();
        boolean had = granted.containsKey(p.getUniqueId());
        sync(p);
        if (had && !granted.containsKey(p.getUniqueId()) && !p.isOp() && p.getGameMode() != Bukkit.getDefaultGameMode())
            p.setGameMode(Bukkit.getDefaultGameMode());
    }

    @EventHandler
    void onQuit(PlayerQuitEvent e) {
        granted.remove(e.getPlayer().getUniqueId());     // attachments die with the session
    }

    /** "/gamemode creative someone": only your own mode. Runs first, before vanilla parses it. */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    void onCommand(PlayerCommandPreprocessEvent e) {
        Player p = e.getPlayer();
        if (!granted.containsKey(p.getUniqueId())) return;
        if (!fun.cuzzilla.smp.polish.core.GamemodeSelf.aimsAtOthers(e.getMessage(), p.getName())) return;
        e.setCancelled(true);
        plugin.messenger().send(p, "test-plot-gamemode-self", Messenger.Channel.CHAT);
        plugin.testHooks().log("SMPTESTPLOT", Map.of("event", "gamemode-refused", "player", p.getName(), "command", e.getMessage()));
    }
}
