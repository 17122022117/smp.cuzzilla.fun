package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.HintTurns;
import org.bukkit.entity.Player;

import java.util.HashSet;

/**
 * One-time discovery hints (owner rule, DECISIONS.md § Season QoL): each player sees each hint once, ever, in the
 * action bar (in chat when it is too wide to be whole there). Shown ids live in data.yml, so a relog or restart never
 * repeats one. Message key = "hint-" + id, or its -touch / -pad version for a phone or a controller
 * ({@link Messenger#keyFor}); an empty text there means: not on this device.
 *
 * <p>So they don't pile up (docs/EXPLAIN-AUDIT.md § 5): config {@code hints.later} and {@code hints.tips} name the ones that
 * can wait, {@link HintTurns} says when it's their turn. Everything else is shown at once. None is shown behind an open
 * screen, where nobody can read it.
 */
final class Hints implements org.bukkit.event.Listener {
    private final SmpPolish plugin;
    private final HintTurns turns = new HintTurns();
    /** "uuid id" of the hints that wait for a screen to close. */
    private final java.util.Set<String> waiting = new HashSet<>();
    /** Test mode: hints of these players take no turns, so a test of one trigger doesn't wait for another one's. */
    private final java.util.Set<java.util.UUID> noTurns = new HashSet<>();

    Hints(SmpPolish plugin) {
        this.plugin = plugin;
    }

    @org.bukkit.event.EventHandler(priority = org.bukkit.event.EventPriority.LOWEST)
    void onJoin(org.bukkit.event.player.PlayerJoinEvent e) { turns.joined(e.getPlayer().getUniqueId(), plugin.clock().millis()); }

    @org.bukkit.event.EventHandler
    void onQuit(org.bukkit.event.player.PlayerQuitEvent e) {
        java.util.UUID id = e.getPlayer().getUniqueId();
        turns.left(id);
        shownAt.remove(id);
        noTurns.remove(id);
        waiting.removeIf(w -> w.startsWith(id.toString()));
    }

    /** Test mode: forget what this player was told; {@code spaced}: the hints take turns as for everyone, else each comes at once. */
    void reset(java.util.UUID who, boolean spaced) {
        plugin.store().hints.remove(who);
        plugin.store().save();
        if (spaced) {
            noTurns.remove(who);
            turns.joined(who, plugin.clock().millis());
        } else {
            noTurns.add(who);
            if (plugin.howTo() != null) plugin.howTo().known(who, true);   // (a card is a screen: only a test about cards wants one)
        }
    }

    HintTurns.Kind kind(String id) {
        var c = plugin.settings().merged();
        return c.getStringList("hints.later").contains(id) ? HintTurns.Kind.LATER
                : c.getStringList("hints.tips").contains(id) ? HintTurns.Kind.TIP : HintTurns.Kind.NOW;
    }

    private static long minutes(org.bukkit.configuration.Configuration c, String path) { return Math.round(c.getDouble(path) * 60_000); }

    /** Not seen, not switched off, meant for this device, and (for one that can wait) its turn. */
    private boolean due(Player p, String id, String key) {
        var s = plugin.settings();
        if (!s.hintsEnabled() || s.hintsOff().contains(id) || seen(p, id)) return false;
        String text = s.messages().get(key);
        if (text != null && text.isEmpty()) return false;
        HintTurns.Kind k = kind(id);
        if (k == HintTurns.Kind.NOW || noTurns.contains(p.getUniqueId())) return true;
        String busy = plugin.quiet().busy(p);                       // (an open screen is waited for below)
        if (busy != null && !busy.equals("menu") || plugin.afk() != null && plugin.afk().isAfk(p)) return false;
        var c = s.merged();
        return turns.turn(p.getUniqueId(), k, plugin.clock().millis(), minutes(c, "hints.first-minutes"),
                minutes(c, "hints.gap-minutes"), minutes(c, "hints.tip-gap-minutes"));
    }

    private void mark(Player p, String id) {
        plugin.store().hints.computeIfAbsent(p.getUniqueId(), u -> new HashSet<>()).add(id);
        plugin.store().save();
        turns.shown(p.getUniqueId(), plugin.clock().millis());
    }

    /**
     * Shows the hint if this player hasn't had it yet and it's the moment for it; true when it is shown (behind an open
     * screen: as soon as that is closed). False leaves it unseen when it only wasn't its turn: the next time asks again.
     */
    boolean offer(Player p, String id, net.kyori.adventure.text.minimessage.tag.resolver.TagResolver... values) {
        String key = plugin.messenger().keyFor(p, "hint-" + id);
        if (!due(p, id, key)) return false;
        if ("menu".equals(plugin.quiet().busy(p))) {
            // a tip doesn't wait for the menu to close: that moment belongs to what the player did in there (the first gun
            // made: how to aim). It is asked again (Nudges)
            if (kind(id) == HintTurns.Kind.TIP) return false;
            offerAfterScreen(p, id, values);
            return true;
        }
        mark(p, id);
        // the action bar never wraps: a long hint lost both ends on a 16:9 screen (and it shows once, for 3 s). Those go
        // to chat, which wraps and can be scrolled back to.
        if (!fitsActionBar(key, values))
            return plugin.messenger().send(p, key, Messenger.Channel.CHAT, values);
        // one at a time: two hints in the same moment (a first death: graves + vault) and the second wrote over the first,
        // which was then never seen by anyone. The later one waits its turn.
        repeating.remove(p.getUniqueId());
        long now = plugin.clock().millis();
        long wait = fun.cuzzilla.smp.polish.core.FontWidth.turnIn(shownAt.get(p.getUniqueId()), now, HOLD_MS);
        shownAt.put(p.getUniqueId(), now + wait);
        if (wait == 0) return plugin.messenger().send(p, key, Messenger.Channel.ACTIONBAR, values);
        org.bukkit.Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (p.isOnline()) plugin.messenger().send(p, key, Messenger.Channel.ACTIONBAR, values);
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

    /** Whose repeating hint is on the action bar, by player. */
    private final java.util.Map<java.util.UUID, String> repeating = new java.util.HashMap<>();

    /** A hint for the moment, not once ever (its caller knows when they need no more of it): {@code id} for the config's
     *  off list, {@code key} the message. Ask {@link #holdsActionBar} first. */
    void now(Player p, String id, String key) {
        if (!plugin.settings().hintsEnabled() || plugin.settings().hintsOff().contains(id)) return;
        shownAt.put(p.getUniqueId(), plugin.clock().millis());
        repeating.put(p.getUniqueId(), id);
        plugin.messenger().send(p, key, Messenger.Channel.ACTIONBAR);
    }

    /** What {@link #now} said is done with: off the action bar, unless another line has taken its place. */
    void over(Player p, String id) {
        if (!repeating.remove(p.getUniqueId(), id) || !holdsActionBar(p)) return;
        shownAt.remove(p.getUniqueId());
        p.sendActionBar(net.kyori.adventure.text.Component.empty());
    }

    /**
     * For hints raised from inside a screen (crafting, a chest): the action bar is hidden or dimmed under an open GUI, so
     * the hint waits until the player is back in the world (checked every half second, given up after 2 minutes, unseen then).
     */
    void offerAfterScreen(Player p, String id, net.kyori.adventure.text.minimessage.tag.resolver.TagResolver... values) {
        String w = p.getUniqueId() + " " + id;
        if (!due(p, id, plugin.messenger().keyFor(p, "hint-" + id)) || !waiting.add(w)) return;
        int[] left = {240};
        org.bukkit.Bukkit.getScheduler().runTaskTimer(plugin, task -> {
            if (!p.isOnline() || --left[0] < 0) { task.cancel(); waiting.remove(w); return; }
            if ("menu".equals(plugin.quiet().busy(p))) return;
            task.cancel();
            waiting.remove(w);
            offer(p, id, values);
        }, 10, 10);
    }

    /** Same once-ever rule and the same turns, but always a chat line, with its own message key. */
    boolean offerChat(Player p, String id, String key, net.kyori.adventure.text.minimessage.tag.resolver.TagResolver... values) {
        String k = plugin.messenger().keyFor(p, key);
        if (!due(p, id, k)) return false;
        mark(p, id);
        return plugin.messenger().send(p, k, Messenger.Channel.CHAT, values);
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
