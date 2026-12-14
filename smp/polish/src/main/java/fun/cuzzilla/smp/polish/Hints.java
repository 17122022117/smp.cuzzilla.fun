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
        shownAt.put(p.getUniqueId(), plugin.clock().millis());
        return plugin.messenger().send(p, "hint-" + id, Messenger.Channel.ACTIONBAR, values);
    }

    /** When each player last got an action-bar hint: repeating action-bar readouts wait so it can be read (MODS-11). */
    private final java.util.Map<java.util.UUID, Long> shownAt = new java.util.HashMap<>();

    /** A one-time hint is on this player's action bar (shown in the last 3 s): don't write over it. */
    boolean holdsActionBar(Player p) {
        Long t = shownAt.get(p.getUniqueId());
        return t != null && plugin.clock().millis() - t < 3000;
    }

    /**
     * For hints raised from inside a screen (crafting): the action bar is hidden or dimmed under an open GUI, so the hint
     * waits until the player is back in the world (checked every half second, given up after 2 minutes, unseen then).
     */
    void offerAfterScreen(Player p, String id, net.kyori.adventure.text.minimessage.tag.resolver.TagResolver... values) {
        if (seen(p, id)) return;
        int[] left = {240};
        org.bukkit.Bukkit.getScheduler().runTaskTimer(plugin, task -> {
            if (!p.isOnline() || --left[0] < 0) { task.cancel(); return; }
            var open = p.getOpenInventory().getType();             // their own inventory view = no screen
            if (open == org.bukkit.event.inventory.InventoryType.CRAFTING || open == org.bukkit.event.inventory.InventoryType.CREATIVE) {
                task.cancel();
                offer(p, id, values);
            }
        }, 10, 10);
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
