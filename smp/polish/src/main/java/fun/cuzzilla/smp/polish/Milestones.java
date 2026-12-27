package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.Daily;
import fun.cuzzilla.smp.polish.core.Fmt;
import fun.cuzzilla.smp.polish.core.Steps;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerAdvancementDoneEvent;
import org.bukkit.event.player.PlayerJoinEvent;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

/** Milestone broadcasts: death/playtime steps, season firsts, the daily title. Main thread only. */
final class Milestones implements Listener {
    private final SmpPolish plugin;

    Milestones(SmpPolish plugin) {
        this.plugin = plugin;
    }

    /** Before the season starts (e.g. the creative test phase) and after it ended, nothing is announced and no season
     *  first is claimed (it used to keep going after the last day: "DAY 31, 32…" to Discord every evening). */
    private boolean inSeason() {
        var s = plugin.settings().season();
        int day = s.day(Instant.now());
        return day > 0 && day <= s.lengthDays();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onJoin(PlayerJoinEvent e) {
        plugin.stats().refresh(e.getPlayer()); // baseline: nothing earned while offline gets announced
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onDeath(PlayerDeathEvent e) {
        Player p = e.getPlayer();
        Bukkit.getScheduler().runTask(plugin, () -> { if (p.isOnline()) update(p); }); // stat is bumped after the event
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onAdvancement(PlayerAdvancementDoneEvent e) {
        String key = e.getAdvancement().getKey().toString();
        plugin.settings().firsts().forEach((id, adv) -> {
            if (adv.equals(key)) first(id, e.getPlayer());
        });
    }

    /** Refresh one player's stats and announce whatever they just crossed. Called every few seconds + after deaths. */
    void update(Player p) {
        Stats.Snap before = plugin.stats().refresh(p);
        Stats.Snap now = plugin.stats().get(p.getUniqueId());
        if (before == null || !inSeason()) return; // the cache still refreshes (tab list, /stats)
        if (now.deaths() > before.deaths()) {
            first("death", p);
            for (long n : Steps.crossed(before.deaths(), now.deaths(), plugin.settings().deathSteps()))
                announce("deaths", n, p, Placeholder.unparsed("n", Long.toString(n)));
        }
        long hb = Fmt.hours(before.playTicks()), hn = Fmt.hours(now.playTicks());
        for (long h : Steps.crossed(hb, hn, plugin.settings().playtimeHourSteps()))
            announce("playtime", h, p, Placeholder.unparsed("n", Long.toString(h)));
    }

    /** Chest shops: the season's first shop / first sale (ids "shop", "sale"), same rules as every first. */
    void shopFirst(String id, Player p) {
        first(id, p);
    }

    private void first(String id, Player p) {
        if (!inSeason() || plugin.store().firsts.containsKey(id)) return;
        if (plugin.settings().testPlot(p.getWorld())) return;   // the plot's test nether is no season first (QoL4)
        plugin.store().firsts.put(id, p.getName());
        plugin.store().save();
        announce("first-" + id, null, p);
    }

    /** Daily title: runs every minute, fires once the configured time has passed since the last snapshot. */
    void dailyTick() {
        Store s = plugin.store();
        var season0 = plugin.settings().season();
        int today = season0.day(Instant.now());
        if (today > season0.lengthDays() + 1) return;  // the final recap (for the last day) went out the day after the end
        if (today <= 0) {
            // pre-season (test phase): keep no daily state, so the first in-season tick takes a fresh baseline
            if (s.dailyAt != 0 || !s.dailyDeaths.isEmpty() || !s.dailyPlaytime.isEmpty()) {
                s.dailyAt = 0;
                s.dailyDeaths.clear();
                s.dailyPlaytime.clear();
                s.save();
            }
            return;
        }
        Instant now = Instant.now();
        if (s.dailyAt != 0) {
            Instant due = Daily.nextAt(Instant.ofEpochMilli(s.dailyAt), plugin.settings().dailyAt(), plugin.settings().zone());
            if (now.isBefore(due)) return;
        }
        Map<UUID, Long> deaths = new HashMap<>(), play = new HashMap<>();
        Map<UUID, String> names = new HashMap<>();
        for (OfflinePlayer p : Bukkit.getOfflinePlayers()) {
            Stats.Snap snap = Stats.read(p);
            deaths.put(p.getUniqueId(), snap.deaths());
            play.put(p.getUniqueId(), snap.playTicks());
            names.put(p.getUniqueId(), p.getName() == null ? "?" : p.getName());
        }
        if (s.dailyAt != 0) {
            List<Component> recap = new java.util.ArrayList<>();
            Function<List<UUID>, String> who = ids -> Fmt.join(ids.stream().map(names::get).sorted().toList());
            Daily.top(s.dailyDeaths, deaths).flatMap(l -> announce("daily-deaths", null, null,
                    Placeholder.unparsed("players", who.apply(l.keys())), Placeholder.unparsed("n", Long.toString(l.delta()))))
                    .ifPresent(recap::add);
            Daily.top(s.dailyPlaytime, play).flatMap(l -> announce("daily-playtime", null, null,
                    Placeholder.unparsed("players", who.apply(l.keys())), Placeholder.unparsed("time", Fmt.playtime(l.delta()))))
                    .ifPresent(recap::add);
            var season = plugin.settings().season();
            // the day after the end: day = length + 1, which the bot labels "the last hours" (not a second DAY n / n)
            plugin.relay().daily(Math.min(season.day(now), season.lengthDays() + 1), season.lengthDays(), recap);
        }
        s.dailyDeaths.clear();
        s.dailyDeaths.putAll(deaths);
        s.dailyPlaytime.clear();
        s.dailyPlaytime.putAll(play);
        s.dailyAt = now.toEpochMilli();
        s.save();
    }

    /** Broadcast a line (MiniMessage; values are inserted unparsed so names can't inject formatting). */
    java.util.Optional<Component> announce(String key, Long step, Player p, TagResolver... extra) {
        return plugin.settings().lines().pick(key, step, p == null ? null : p.getName()).map(line -> {
            TagResolver r = TagResolver.resolver(Messenger.BRAND, TagResolver.resolver(extra),
                    p == null ? TagResolver.empty() : Placeholder.component("player", plugin.chat().name(p)));
            Component msg = MiniMessage.miniMessage().deserialize(line, r).colorIfAbsent(Brand.TEXT);
            Bukkit.broadcast(Brand.tag().append(Component.space()).append(msg));
            return msg;
        });
    }
}
