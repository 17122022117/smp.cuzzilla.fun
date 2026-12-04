package fun.cuzzilla.smp.polish;

import org.bukkit.entity.Player;

import java.util.HashSet;

/**
 * One-time discovery hints (owner rule, DECISIONS.md § Season QoL): each player sees each hint once, ever, in the
 * action bar. Shown ids live in data.yml, so a relog or restart never repeats one. Message key = "hint-" + id.
 */
final class Hints {
    private final SmpPolish plugin;

    Hints(SmpPolish plugin) {
        this.plugin = plugin;
    }

    /** Shows the hint if this player hasn't had it yet; true when it was shown now. */
    boolean offer(Player p, String id, net.kyori.adventure.text.minimessage.tag.resolver.TagResolver... values) {
        if (!plugin.settings().hintsEnabled() || plugin.settings().hintsOff().contains(id)) return false;
        if (!plugin.store().hints.computeIfAbsent(p.getUniqueId(), u -> new HashSet<>()).add(id)) return false;
        plugin.store().save();
        return plugin.messenger().send(p, "hint-" + id, Messenger.Channel.ACTIONBAR, values);
    }

    /** Same once-ever rule, but a chat line with its own message key (the season welcome). */
    boolean offerChat(Player p, String id, String key, net.kyori.adventure.text.minimessage.tag.resolver.TagResolver... values) {
        if (!plugin.settings().hintsEnabled() || plugin.settings().hintsOff().contains(id)) return false;
        if (!plugin.store().hints.computeIfAbsent(p.getUniqueId(), u -> new HashSet<>()).add(id)) return false;
        plugin.store().save();
        return plugin.messenger().send(p, key, Messenger.Channel.CHAT, values);
    }

    boolean seen(Player p, String id) {
        var s = plugin.store().hints.get(p.getUniqueId());
        return s != null && s.contains(id);
    }
}
