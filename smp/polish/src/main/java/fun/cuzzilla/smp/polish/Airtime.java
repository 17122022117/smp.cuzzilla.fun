package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.AirQueue;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.IntFunction;
import java.util.function.Predicate;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * The one way for a feature to speak to more than one player (docs/AIRTIME.md): {@link #safety} at once, {@link #live}
 * something starts now, {@link #news} something happened. Main thread.
 */
final class Airtime {
    private final SmpPolish plugin;
    private final AirQueue<Component> queue;
    private final List<Predicate<Player>> quiet = new ArrayList<>();

    Airtime(SmpPolish plugin) {
        this.plugin = plugin;
        var c = plugin.settings().merged();
        queue = new AirQueue<>(new AirQueue.Rules(c.getLong("airtime.news-gap-seconds") * 1000, c.getInt("airtime.news-most"), c.getLong("airtime.news-window-minutes") * 60_000,
                c.getLong("airtime.wait-seconds") * 1000, c.getLong("airtime.title-gap-seconds") * 1000));
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 20, 20);
        plugin.testHooks().state("airtime-news", a -> {        // `state airtime-news <kind> <text>`
            String[] v = a.trim().split("\\s+", 2);
            news(v[0], Component.text(v[1]), n -> Component.text(n + " x " + v[0]));
            return Map.of("ok", true);
        });
    }

    /** Another moment in which a player is left alone (a duel, a rolling reel): asked only while something is to be said. */
    void quietWhile(Predicate<Player> p) { quiet.add(p); }

    private boolean busy(Player p) {
        String why = plugin.quiet().busy(p);
        if ("fight".equals(why) || "dead".equals(why) || plugin.afk() != null && plugin.afk().isAfk(p)) return true;
        for (Predicate<Player> q : quiet) if (q.test(p)) return true;
        return false;
    }

    private static Component tagged(Component line) {
        return Brand.tag().append(Component.space()).append(line.colorIfAbsent(Brand.TEXT));
    }

    /** Raid alarm, restart: to these at once, whatever they're doing. */
    void safety(Collection<? extends Player> to, Component line) {
        for (Player p : to) p.sendMessage(tagged(line));
    }

    /** An event starts, a boss lands: everybody gets the line; a title and its one sound only who isn't in a fight and had none in the last minute. */
    void live(Component title, Component subtitle, Sound sound, Component line) {
        long now = plugin.clock().millis();
        for (Player p : Bukkit.getOnlinePlayers()) {
            p.sendMessage(tagged(line));
            if (!queue.title(p.getUniqueId(), busy(p), now)) continue;
            p.showTitle(Title.title(title, subtitle));
            if (sound != null) p.playSound(sound);
        }
    }

    /** A record, a first, a jackpot: one silent chat line when its turn comes. {@code merged}: several waiting of this kind as one line, or null. */
    void news(String kind, Component line, IntFunction<Component> merged) {
        queue.news(kind, line, merged, plugin.clock().millis());
    }

    /** News that never got its turn, for the evening recap. */
    List<Component> takeLeft() { return queue.takeLeft(); }

    private void tick() {
        List<UUID> here = new ArrayList<>();
        for (Player p : Bukkit.getOnlinePlayers()) here.add(p.getUniqueId());
        for (var o : queue.tick(plugin.clock().millis(), here, id -> busy(Bukkit.getPlayer(id)))) {
            Player p = Bukkit.getPlayer(o.to());
            if (p != null) p.sendMessage(tagged(o.line()));
        }
    }
}
