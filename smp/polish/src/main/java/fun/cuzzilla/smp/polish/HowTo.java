package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.QuietRules;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;

/**
 * The how-it-works card (docs/EXPLAIN-AUDIT.md § 6): one small page for a thing that needs more than a sentence. A
 * picture, three short lines, at most one button that does the next step, and "got it". It is a server dialog: mouse,
 * touch and controller all work, no client build.
 *
 * <pre>
 * // once, when the feature starts:
 * plugin.howTo().add(HowTo.card("chunk-loader", p -> item()).values(p -> new TagResolver[]{...}).next(this::showChunk));
 * // after the player's own click or placing it; opens once per player, ever:
 * plugin.howTo().offer(p, "chunk-loader");
 * // the same, but something of yours comes after it (the menu): true = the card is up, then runs when it closes
 * if (plugin.howTo().first(p, "base", x -> menu(x))) return;
 * // "how it works" in a menu, as often as they like:
 * plugin.howTo().open(p, "base", x -> menu(x));
 * </pre>
 *
 * Texts are messages: {@code card-<id>-title}, {@code card-<id>-1} to {@code -3} (at most 60 characters, ConfigTest
 * checks) and {@code card-<id>-next} for the button; a line that names a key can have {@code ...-touch} and
 * {@code ...-pad} (Messenger.keyFor). Players reopen every card with /help cards.
 *
 * It never opens by itself in a fight, in a vehicle, behind a menu or in an arena, and a hit closes it.
 */
final class HowTo implements Listener {
    static final class Card {
        final String id;
        private final Function<Player, ItemStack> icon;
        private Function<Player, TagResolver[]> values = p -> new TagResolver[0];
        private Consumer<Player> next;
        private String was;
        private List<String> covers = List.of();

        private Card(String id, Function<Player, ItemStack> icon) {
            this.id = id;
            this.icon = icon;
        }

        /** The numbers and names in the lines. */
        Card values(Function<Player, TagResolver[]> v) { values = v; return this; }

        /** The button that does the next step (its label: {@code card-<id>-next}). Check again there: a card can stay open for minutes. */
        Card next(Consumer<Player> n) { next = n; return this; }

        /** The one-time hint that said this before the card: whoever had it isn't told again. */
        Card insteadOf(String hint) { was = hint; return this; }

        /** One-time hints that say what the card says: they count as seen with it. */
        Card covers(String... hints) { covers = List.of(hints); return this; }
    }

    static Card card(String id, Function<Player, ItemStack> icon) { return new Card(id, icon); }

    private record Up(Card card, Object turn, long since, boolean byItself) {}

    private static final ClickCallback.Options ONCE = ClickCallback.Options.builder().uses(1).lifetime(Duration.ofMinutes(10)).build();
    static final int WIDTH = 300;                                      // fits a phone's 320 px screen

    private final SmpPolish plugin;
    private final Map<String, Card> cards = new LinkedHashMap<>();
    private final Map<UUID, Up> up = new HashMap<>();

    HowTo(SmpPolish plugin, Quiet quiet) {
        this.plugin = plugin;
        quiet.onFight(this::hit);
        Bukkit.getScheduler().runTask(plugin, this::warm);
        plugin.testHooks().state("card", a -> {
            String[] v = a.trim().split("\\s+");              // `state card <player> [known|new]`
            Player p = Bukkit.getPlayerExact(v[0]);
            Up u = p == null ? null : up.get(p.getUniqueId());
            if (p != null && v.length > 1) known(p.getUniqueId(), v[1].equals("known"));
            return Map.of("open", u == null ? "" : u.card().id, "cards", List.copyOf(cards.keySet()));
        });
    }

    void add(Card c) { cards.put(c.id, c); }

    Card get(String id) { return cards.get(id); }

    Collection<Card> all() { return cards.values(); }

    /** Opens the card if this player never had it, as soon as nothing is in the way (given up after 2 minutes, unseen then). */
    void offer(Player p, String id) {
        if (!wanted(p, id)) return;
        int[] left = {240};
        Bukkit.getScheduler().runTaskTimer(plugin, task -> {
            if (!p.isOnline() || --left[0] < 0 || !wanted(p, id)) { task.cancel(); return; }
            if (plugin.quiet().busy(p) != null || up.containsKey(p.getUniqueId())) return;
            task.cancel();
            show(p, cards.get(id), true, HowTo::dismiss);
        }, 10, 10);
    }

    /**
     * The card before something else (a menu): true when it opened now, and {@code then} runs when it is closed. False
     * when they had it or this isn't the moment: go on with the menu yourself (the card asks again next time).
     */
    boolean first(Player p, String id, Consumer<Player> then) {
        if (!wanted(p, id) || plugin.quiet().busy(p) != null) return false;
        show(p, cards.get(id), true, then);
        return true;
    }

    /** The card because the player asked for it. {@code back}: where "back" leads (a menu), or null to just close. */
    boolean open(Player p, String id, Consumer<Player> back) {
        Card c = cards.get(id);
        if (c == null) return false;
        mark(p, c);
        show(p, c, false, back == null ? HowTo::dismiss : back);
        return true;
    }

    /** Test mode: this player had every card already, or none. */
    void known(UUID who, boolean yes) {
        for (Card c : cards.values()) {
            var s = plugin.store().hints.computeIfAbsent(who, u -> new java.util.HashSet<>());
            if (yes) s.add(key(c)); else s.remove(key(c));
        }
        plugin.store().save();
    }

    private boolean wanted(Player p, String id) {
        Card c = cards.get(id);
        var s = plugin.settings();
        if (c == null || !s.hintsEnabled() || s.hintsOff().contains(key(c)) || arena()) return false;
        return !plugin.hints().seen(p, key(c)) && (c.was == null || !plugin.hints().seen(p, c.was));
    }

    /** Where people fight all the time, or only look: nothing opens by itself there. */
    private boolean arena() {
        return plugin.settings().on("fps.server") || plugin.settings().on("kitpvp.server") || plugin.settings().on("season0.server");
    }

    private static String key(Card c) { return "card-" + c.id; }

    private void mark(Player p, Card c) {
        plugin.hints().firstTime(p, key(c));
        for (String h : c.covers) plugin.hints().firstTime(p, h);
    }

    private void show(Player p, Card c, boolean byItself, Consumer<Player> then) {
        mark(p, c);
        Object turn = new Object();
        up.put(p.getUniqueId(), new Up(c, turn, plugin.clock().millis(), byItself));
        TagResolver[] v = c.values.apply(p);
        List<DialogBody> body = new ArrayList<>();
        body.add(DialogBody.item(c.icon.apply(p)).showTooltip(false).showDecorations(false).build());
        for (int i = 1; i <= 3; i++) body.add(DialogBody.plainMessage(text(p, "card-" + c.id + "-" + i, v), WIDTH));
        List<ActionButton> buttons = new ArrayList<>();
        if (c.next != null) buttons.add(button(p, "card-" + c.id + "-next", act(p, turn, x -> { dismiss(x); c.next.accept(x); }), v));
        ActionButton out = button(p, "card-close", act(p, turn, then), v);
        p.showDialog(page(text(p, "card-" + c.id + "-title", v), body, buttons, out));
        plugin.testHooks().log("SMPCARD", Map.of("player", p.getName(), "card", c.id, "event", "open", "self", byItself));
    }

    private static Dialog page(Component title, List<DialogBody> body, List<ActionButton> buttons, ActionButton out) {
        DialogBase base = DialogBase.builder(title).canCloseWithEscape(true).pause(false)
                .afterAction(DialogBase.DialogAfterAction.WAIT_FOR_RESPONSE).body(body).build();
        return Dialog.create(f -> f.empty().base(base)
                .type(buttons.isEmpty() ? DialogType.notice(out) : DialogType.multiAction(buttons, out, 1)));
    }

    /**
     * Once after the server started, for nobody: every card's texts and a page of each kind. The first card ever built
     * loads all of that, and on a slow server the player who got it (after putting up a base, a car) stood still for a
     * tick of 0.1 s (client/test/base_bench.py).
     */
    private void warm() {
        if (cards.isEmpty() || arena()) return;
        List<DialogBody> body = new ArrayList<>();
        body.add(DialogBody.item(new ItemStack(org.bukkit.Material.PAPER)).showTooltip(false).showDecorations(false).build());
        for (Card c : cards.values()) for (String part : List.of("title", "1", "2", "3")) {
            Component line = plugin.messenger().render("card-" + c.id + "-" + part, Messenger.Channel.ACTIONBAR);
            if (line != null) body.add(DialogBody.plainMessage(line, WIDTH));
        }
        ActionButton b = ActionButton.builder(Component.text("-")).width(200).action(DialogAction.customClick((view, who) -> { }, ONCE)).build();
        page(Component.text("-"), body, List.of(), b);
        page(Component.text("-"), body, List.of(b), b);
    }

    private Component text(Player p, String key, TagResolver... v) {
        Component c = plugin.messenger().render(plugin.messenger().keyFor(p, key), Messenger.Channel.ACTIONBAR, v);
        return c == null ? Component.text(key) : c;
    }

    private ActionButton button(Player p, String key, DialogAction a, TagResolver... v) {
        return ActionButton.builder(text(p, key, v)).width(200).action(a).build();
    }

    /** Counts once, only from the player it was made for, only while it is the card they have open. */
    private DialogAction act(Player p, Object turn, Consumer<Player> then) {
        UUID id = p.getUniqueId();
        return DialogAction.customClick((view, who) -> {
            if (!(who instanceof Player x) || !x.getUniqueId().equals(id)) return;
            Up u = up.get(id);
            if (u == null || u.turn() != turn) { dismiss(x); return; }
            up.remove(id);
            then.accept(x);
        }, ONCE);
    }

    /** Hit with the card open: it gets out of the way. One that came by itself and couldn't be read yet may come again. */
    private void hit(Player p) {
        Up u = up.remove(p.getUniqueId());
        if (u == null) return;
        dismiss(p);
        if (u.byItself() && !QuietRules.read(u.since(), plugin.clock().millis())) plugin.hints().forget(p, key(u.card()));
        plugin.testHooks().log("SMPCARD", Map.of("player", p.getName(), "card", u.card().id, "event", "hit"));
    }

    @EventHandler void onQuit(PlayerQuitEvent e) { up.remove(e.getPlayer().getUniqueId()); }

    /** Ends the client's waiting without a new screen (an empty dialog cleared in the same tick: a clear alone doesn't). */
    static void dismiss(Player p) {
        p.showDialog(Dialog.create(f -> f.empty().base(DialogBase.builder(Component.empty()).canCloseWithEscape(true).build()).type(DialogType.notice())));
        p.closeDialog();
    }
}
