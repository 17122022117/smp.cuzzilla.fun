package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.AfkTracker;
import fun.cuzzilla.smp.polish.core.SleepMath;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.GameRules;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import io.papermc.paper.event.player.PlayerArmSwingEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerToggleSneakEvent;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * AFK + sleep (DECISIONS.md § Season QoL).
 * <ul>
 *   <li>AFK: no real input for afk.minutes. Input = looking around, chat, commands, clicks, block break/place,
 *       sneaking, hotbar changes, swinging. Passive movement (water streams, pistons, minecarts) is NOT input, so an
 *       AFK pool can't keep someone "awake". Shown as a quiet "zzz" in the tab list (%smppolish_afk%).</li>
 *   <li>Sleep: sleep.percent % of the non-AFK players in a world skips the night. Vanilla counts AFK players too, so
 *       each QoL world's players_sleeping_percentage is set to the value that makes vanilla need exactly our number
 *       (core/SleepMath).</li>
 *   <li>Hint: the first night a player spends with someone else in the world, once ever.</li>
 * </ul>
 */
final class Afk implements Listener {
    private final SmpPolish plugin;
    private final AfkTracker<UUID> tracker;
    private final Set<UUID> afkNow = ConcurrentHashMap.newKeySet();
    private final List<java.util.function.Consumer<Player>> listeners = new java.util.ArrayList<>();
    private final Map<String, Map<String, Object>> sleepState = new ConcurrentHashMap<>();

    Afk(SmpPolish plugin) {
        this.plugin = plugin;
        long minutes = Math.max(1, plugin.settings().merged().getLong("afk.minutes"));
        this.tracker = new AfkTracker<>(minutes * 60_000L);
        long now = plugin.clock().millis();
        for (Player p : Bukkit.getOnlinePlayers()) tracker.active(p.getUniqueId(), now);
        plugin.testHooks().state("afk", a -> {
            Map<String, Object> m = new LinkedHashMap<>();
            for (Player p : Bukkit.getOnlinePlayers()) m.put(p.getName(), isAfk(p));
            return m;
        });
        plugin.testHooks().state("sleep", a -> Map.copyOf(sleepState));
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 20, 20);
    }

    /** Hears of every player who goes away or comes back, in that moment (main thread). */
    void onChange(java.util.function.Consumer<Player> c) {
        listeners.add(c);
    }

    private void changed(Player p, boolean afk) {
        plugin.testHooks().log("SMPAFK", Map.of("player", p.getName(), "afk", afk));
        for (var c : listeners) c.accept(p);
    }

    boolean isAfk(Player p) {
        return plugin.settings().on("afk.enabled") && afkNow.contains(p.getUniqueId());
    }

    private void input(Player p) {
        tracker.active(p.getUniqueId(), plugin.clock().millis());
        if (afkNow.remove(p.getUniqueId())) changed(p, false);
    }

    // ------------------------------------------------------------------ what counts as input
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onMove(PlayerMoveEvent e) {
        // only turning the head is unmistakably the player; position changes can be water, pistons, vehicles
        if (e.getFrom().getYaw() != e.getTo().getYaw() || e.getFrom().getPitch() != e.getTo().getPitch()) input(e.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR) void onChat(AsyncChatEvent e) {
        Player p = e.getPlayer();
        Bukkit.getScheduler().runTask(plugin, () -> input(p)); // chat is async; tracker state is touched on main
    }

    // Not input (audit DUPE-13): right-click/swing/sneak, the things an autoclicker or a sneak macro does while AFK
    // (a fish farm or twerk macro used to count as awake and raise the number of sleepers needed).
    @EventHandler(priority = EventPriority.MONITOR) void onCommand(PlayerCommandPreprocessEvent e) { input(e.getPlayer()); }
    @EventHandler(priority = EventPriority.MONITOR) void onClick(InventoryClickEvent e) {
        if (e.getWhoClicked() instanceof Player p) input(p);
    }
    @EventHandler(priority = EventPriority.MONITOR) void onBreak(BlockBreakEvent e) { input(e.getPlayer()); }
    @EventHandler(priority = EventPriority.MONITOR) void onPlace(BlockPlaceEvent e) { input(e.getPlayer()); }
    @EventHandler(priority = EventPriority.MONITOR) void onHotbar(PlayerItemHeldEvent e) { input(e.getPlayer()); }
    @EventHandler(priority = EventPriority.MONITOR) void onJoin(PlayerJoinEvent e) { input(e.getPlayer()); }

    @EventHandler void onQuit(PlayerQuitEvent e) {
        tracker.forget(e.getPlayer().getUniqueId());
        afkNow.remove(e.getPlayer().getUniqueId());
    }

    // ------------------------------------------------------------------ once a second
    private void tick() {
        long now = plugin.clock().millis();
        for (Player p : Bukkit.getOnlinePlayers()) {
            boolean afk = tracker.afk(p.getUniqueId(), now);
            if (afk && afkNow.add(p.getUniqueId())) changed(p, true);
            else if (!afk && afkNow.remove(p.getUniqueId())) changed(p, false);
        }
        if (!plugin.settings().on("sleep.enabled")) return;
        int percent = plugin.settings().merged().getInt("sleep.percent");
        for (World w : Bukkit.getWorlds()) {
            if (!plugin.settings().play(w)) continue;
            List<Player> active = w.getPlayers().stream().filter(p -> p.getGameMode() != GameMode.SPECTATOR).toList();
            int nonAfk = (int) active.stream().filter(p -> !isAfk(p)).count();
            int rule = SleepMath.rule(active.size(), nonAfk, percent);
            Integer cur = w.getGameRuleValue(GameRules.PLAYERS_SLEEPING_PERCENTAGE);
            if (cur == null || cur != rule) w.setGameRule(GameRules.PLAYERS_SLEEPING_PERCENTAGE, rule);
            Map<String, Object> st = new LinkedHashMap<>();
            st.put("active", active.size());
            st.put("nonAfk", nonAfk);
            st.put("needed", SleepMath.needed(nonAfk, percent));
            st.put("rule", rule);
            sleepState.put(w.getName(), st);
            // discovery: the first night spent with company
            if (active.size() >= 2 && isNight(w))
                for (Player p : active) plugin.hints().offer(p, "sleep", Placeholder.unparsed("pct", Integer.toString(percent)));
        }
    }

    /** Beds work from 12542 to 23459 (vanilla). */
    static boolean isNight(World w) {
        long t = w.getTime() % 24000;
        return t >= 12542 && t < 23460;
    }
}
