package fun.cuzzilla.smp.polish;

import org.bukkit.entity.Player;

import java.util.HashSet;

/**
 * One-time discovery hints (owner rule, DECISIONS.md § Season QoL): each player sees each hint once, ever, in the
 * action bar (in chat when it is too wide to be whole there). Shown ids live in data.yml, so a relog or restart never repeats one. Message key = "hint-" + id.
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
        // the action bar never wraps: a long hint lost both ends on a 16:9 screen (and it shows once, for 3 s). Those go
        // to chat, which wraps and can be scrolled back to.
        if (!fitsActionBar("hint-" + id, values))
            return plugin.messenger().send(p, "hint-" + id, Messenger.Channel.CHAT, values);
        // one at a time: two hints in the same moment (a first death: graves + vault) and the second wrote over the first,
        // which was then never seen by anyone. The later one waits its turn.
        long now = plugin.clock().millis();
        long wait = fun.cuzzilla.smp.polish.core.FontWidth.turnIn(shownAt.get(p.getUniqueId()), now, HOLD_MS);
        shownAt.put(p.getUniqueId(), now + wait);
        if (wait == 0) return plugin.messenger().send(p, "hint-" + id, Messenger.Channel.ACTIONBAR, values);
        org.bukkit.Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (p.isOnline()) plugin.messenger().send(p, "hint-" + id, Messenger.Channel.ACTIONBAR, values);
        }, wait / 50 + 1);
        return true;
    }

    /** How long a line stays readable on the action bar (vanilla: 3 s, the last of it fading). */
    private static final long HOLD_MS = 3000;

    private boolean fitsActionBar(String key, net.kyori.adventure.text.minimessage.tag.resolver.TagResolver... values) {
        var c = plugin.messenger().render(key, Messenger.Channel.ACTIONBAR, values);
        return c == null || fits(net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(c));
    }

    static boolean fits(String plain) {
        return fun.cuzzilla.smp.polish.core.FontWidth.px(plain) <= fun.cuzzilla.smp.polish.core.FontWidth.ACTION_BAR;
    }

    /** When each player last got an action-bar hint: repeating action-bar readouts wait so it can be read (MODS-11). */
    private final java.util.Map<java.util.UUID, Long> shownAt = new java.util.HashMap<>();

    /** A one-time hint is on this player's action bar (shown in the last 3 s): don't write over it. */
    boolean holdsActionBar(Player p) {
        Long t = shownAt.get(p.getUniqueId());
        return t != null && plugin.clock().millis() - t < HOLD_MS;      // t is in the future while a hint waits its turn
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

    /**
     * A once-ever marker that is not a hint (a long welcome, then a short one): true the first time for this player,
     * false for good after (data.yml, like the hints). Not switched off with the hints: the welcome is not optional.
     */
    boolean firstTime(Player p, String id) {
        if (!plugin.store().hints.computeIfAbsent(p.getUniqueId(), u -> new HashSet<>()).add(id)) return false;
        plugin.store().save();
        return true;
    }

    /** It couldn't be read after all: it may come again. */
    void forget(Player p, String id) {
        var s = plugin.store().hints.get(p.getUniqueId());
        if (s != null && s.remove(id)) plugin.store().save();
    }

    boolean seen(Player p, String id) {
        var s = plugin.store().hints.get(p.getUniqueId());
        return s != null && s.contains(id);
    }
}
