package fun.cuzzilla.smp.polish;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Statistic;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

/**
 * The things nobody would come across by themselves (docs/EXPLAIN-AUDIT.md § 4.3): friends, the big map, zoom, pings,
 * flair, skins, TVs, the other servers. Nothing in the world leads to them, so they are looked at every few seconds: each has a
 * condition that stays true once it is, and whoever meets it is offered the hint until it was its turn ({@link Hints}).
 * That is why none is lost when a bad moment comes first. Minutes are playing time (config {@code nudges:}).
 */
final class Nudges implements Listener {
    private static final int EVERY = 10;                                  // seconds
    private record Nudge(String id, Predicate<Player> when) {}

    private final SmpPolish plugin;
    private final List<Nudge> nudges;
    /** How many seconds in a row somebody was near: a stranger to befriend, anyone to ping for. */
    private final Map<UUID, Integer> stranger = new HashMap<>(), company = new HashMap<>();

    Nudges(SmpPolish plugin) {
        this.plugin = plugin;
        nudges = List.of(
                new Nudge("friends-how", p -> played(p, "friends") && stranger.getOrDefault(p.getUniqueId(), 0) >= 10),
                new Nudge("map", p -> fromSpawn(p) >= cfg("map-distance")),
                new Nudge("ping", p -> played(p, "ping") && company.getOrDefault(p.getUniqueId(), 0) >= 30),
                new Nudge("vault", p -> plugin.settings().on("vault.enabled") && p.getStatistic(Statistic.DEATHS) > 0),
                new Nudge("zoom", p -> holds(p, Material.SPYGLASS) || played(p, "zoom")),
                new Nudge("flair", p -> played(p, "flair") && !plugin.store().flairs.containsKey(p.getUniqueId())),
                new Nudge("skins", p -> played(p, "skins")),
                new Nudge("tv", p -> plugin.tvs().items().craftable() && played(p, "tv")
                        && !plugin.hints().seen(p, "tv-raw") && !plugin.hints().seen(p, "tv-crafted")),
                new Nudge("arena", p -> p.getStatistic(Statistic.ENTITY_KILLED_BY, EntityType.PLAYER) > 0),
                new Nudge("deathmatch", p -> plugin.gunsmithOn() && plugin.hints().seen(p, "bench-opened")),
                new Nudge("racing", p -> plugin.raceLive() && plugin.hints().seen(p, "car-keys")),
                new Nudge("brawl", p -> brawl(plugin.brawlLive(), played(p, "brawl"), Bukkit.getOnlinePlayers().size())));
        if (plugin.sideServer()) return;                                   // (the smp itself: there the minutes are counted)
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        Bukkit.getScheduler().runTaskTimer(plugin, this::round, EVERY * 20, EVERY * 20);
        plugin.testHooks().state("nudges", a -> {                          // `state nudges [player minutes]`: that much playing time, and a round now
            String[] v = a.trim().split("\\s+");
            Player p = Bukkit.getPlayerExact(v[0]);
            if (p != null && v.length > 1) p.setStatistic(Statistic.PLAY_ONE_MINUTE, Integer.parseInt(v[1]) * 1200);
            round();
            return Map.of("ids", nudges.stream().map(Nudge::id).toList(), "met", p == null ? List.of()
                    : nudges.stream().filter(n -> n.when().test(p)).map(Nudge::id).toList());
        });
    }

    /** The hint about Brawl: only once it is open, and not for somebody alone (it is no game alone). */
    static boolean brawl(boolean live, boolean playedEnough, int online) { return live && playedEnough && online > 1; }

    private int cfg(String key) { return plugin.settings().merged().getInt("nudges." + key); }

    private boolean played(Player p, String key) {
        return p.getStatistic(Statistic.PLAY_ONE_MINUTE) / 1200 >= cfg(key + "-minutes");
    }

    private static boolean holds(Player p, Material m) { return p.getInventory().getItemInMainHand().getType() == m; }

    private static double fromSpawn(Player p) {
        if (p.getWorld().getEnvironment() != org.bukkit.World.Environment.NORMAL) return 0;
        Location s = p.getWorld().getSpawnLocation(), at = p.getLocation();
        return Math.hypot(at.getX() - s.getX(), at.getZ() - s.getZ());
    }

    private void round() {
        List<Player> all = List.copyOf(Bukkit.getOnlinePlayers());
        for (Player p : all) {
            if (!plugin.settings().play(p.getWorld())) continue;
            boolean near = false, unknown = false;
            for (Player o : all) {
                if (o == p || o.getWorld() != p.getWorld() || !p.canSee(o)) continue;
                double d = o.getLocation().distanceSquared(p.getLocation());
                near |= d <= 32 * 32;
                unknown |= d <= 5 * 5 && !plugin.friends().areFriends(p.getUniqueId(), o.getUniqueId());
            }
            count(company, p, near);
            count(stranger, p, unknown);
            for (Nudge n : nudges)
                if (!plugin.hints().seen(p, n.id()) && n.when().test(p) && plugin.hints().offer(p, n.id())) break;
        }
    }

    private static void count(Map<UUID, Integer> m, Player p, boolean yes) {
        if (yes) m.merge(p.getUniqueId(), EVERY, Integer::sum); else m.remove(p.getUniqueId());
    }

    @EventHandler void onQuit(PlayerQuitEvent e) {
        stranger.remove(e.getPlayer().getUniqueId());
        company.remove(e.getPlayer().getUniqueId());
    }
}
