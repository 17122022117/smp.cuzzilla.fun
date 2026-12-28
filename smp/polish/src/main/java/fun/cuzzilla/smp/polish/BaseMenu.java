package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.Alarm;
import fun.cuzzilla.smp.polish.core.BaseBook.Base;
import fun.cuzzilla.smp.polish.core.BaseShield;
import fun.cuzzilla.smp.polish.core.Turrets;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;

/**
 * The menus behind a right-click on a base block: dialogs, so they work the same by mouse, touch and controller. The
 * owner gets the size, the border, growing it, strangers' things to send back and taking it down; a friend the size and
 * the border; anyone else one line. Every answer is checked again where it acts ({@link Bases}): a dialog can stay open
 * for minutes.
 */
final class BaseMenu implements Listener {
    private static final int PAGE = 6;
    private static final ClickCallback.Options ONCE = ClickCallback.Options.builder().uses(1).lifetime(Duration.ofMinutes(10)).build();

    private final SmpPolish plugin;
    private final Bases bases;
    /** Each player's newest dialog: only its answer counts. */
    /** Two buttons side by side: the whole main page stays on the screen without scrolling, on a phone and on a small window. */
    static final int HALF = 148;
    private final Map<UUID, Object> current = new HashMap<>();

    BaseMenu(SmpPolish plugin, Bases bases) {
        this.plugin = plugin;
        this.bases = bases;
    }

    @EventHandler void onQuit(PlayerQuitEvent e) { current.remove(e.getPlayer().getUniqueId()); }

    void open(Player p, Bases.Found f, ItemStack held) {
        UUID me = p.getUniqueId();
        if (!bases.ours(me, f.owner())) { bases.bar(p, "base-theirs"); return; }
        if (!me.equals(f.owner())) { friend(p, f); return; }
        Bases.Level n = bases.next(f.base());
        // with the price in hand it's about growing (an item that also has a name is still that item to the player)
        if (n != null && held != null && held.getType() == n.item()) grow(p, f.base());
        else main(p);
    }

    // ------------------------------------------------------------------ the pages
    private void main(Player p) {
        Base b = bases.baseOf(p.getUniqueId());
        if (b == null) { dismiss(p); return; }
        Object t = turn(p);
        Bases.Level n = bases.next(b);
        int strange = bases.strangers(p).size();
        List<ActionButton> l = new ArrayList<>();
        l.add(button("base-menu-border", HALF, act(p, t, x -> { dismiss(x); border(x, x.getUniqueId()); })));
        if (n != null) l.add(button("base-menu-grow", HALF, act(p, t, x -> {
            Base now = bases.baseOf(x.getUniqueId());
            if (now == null) dismiss(x); else grow(x, now);
        }), Bases.ph("cost", Bases.cost(n))));
        l.add(button("base-menu-strangers", HALF, act(p, t, x -> strangers(x, 0)), Bases.ph("count", strange)));
        if (bases.alarmsOn()) l.add(button("base-menu-alarm", HALF, act(p, t, this::alarm), Bases.ph("state", word(bases.book().get(p.getUniqueId()).alarm()))));
        if (bases.turretsOn()) l.add(button("base-menu-turrets", HALF, act(p, t, this::turrets), Bases.ph("state", word(bases.book().get(p.getUniqueId()).turrets()))));
        l.add(button("base-menu-how", HALF, act(p, t, x -> plugin.howTo().open(x, "base", this::main))));
        l.add(button("base-menu-down", HALF, act(p, t, this::down)));
        send(p, t, n == null ? "base-menu-title-max" : "base-menu-title", List.of(text("base-menu-what"), raids(p), next(p)), l, 2,
                "base-menu-close", BaseMenu::dismiss, "main", Bases.ph("side", bases.level(b.level()).side()));
    }

    /** Can they be raided right now? */
    private Component raids(Player p) {
        BaseShield s = bases.book().get(p.getUniqueId()).shield();
        long now = bases.now();
        if (bases.raids().running(p.getUniqueId())) return text("base-menu-raids-now");
        if (s.jamUntil() > now) return text("base-menu-raids-jammed", Bases.ph("time", Bases.time(s.jamUntil() - now)));
        if (s.restUntil() > now) return text("base-menu-raids-rest", Bases.ph("time", Bases.time(s.restUntil() - now)));
        return text("base-menu-raids");
    }

    /** What to do about it. */
    private Component next(Player p) {
        BaseShield s = bases.book().get(p.getUniqueId()).shield();
        long now = bases.now();
        if (bases.raids().running(p.getUniqueId())) return text("base-menu-next-now");
        return s.jam(now) == BaseShield.Jam.OK ? text("base-menu-next") : text("base-menu-next-break", Bases.ph("time", Bases.time(s.jamFrom() - now)));
    }

    private void friend(Player p, Bases.Found f) {
        Object t = turn(p);
        send(p, t, "base-menu-title-friend", List.of(text("base-menu-friend", Bases.ph("side", bases.level(f.base().level()).side()))),
                friendButtons(p, t, f.owner()), "base-menu-close",
                BaseMenu::dismiss, "friend", Bases.ph("name", bases.book().get(f.owner()).name()));
    }

    private List<ActionButton> friendButtons(Player p, Object t, UUID owner) {
        List<ActionButton> l = new ArrayList<>();
        l.add(button("base-menu-border", 200, act(p, t, x -> { dismiss(x); border(x, owner); })));
        Alarm a = bases.book().get(owner).alarm();
        if (bases.alarmsOn() && a.up()) l.add(button("base-menu-alarm", 200, act(p, t, x -> alarmFriend(x, owner)), Bases.ph("state", word(a))));
        Turrets guns = bases.book().get(owner).turrets();
        if (bases.turretsOn()) for (Turrets.One g : guns.all())
            l.add(button("turret-menu-one", 200, act(p, t, x -> turret(x, g.key())), Bases.ph("where", bases.turrets().where(g)), Bases.ph("state", bases.turrets().word(g))));
        return l;
    }

    // ------------------------------------------------------------------ the alarm
    private static String word(Alarm a) { return !a.up() ? "none yet" : a.on() ? "on" : "off"; }

    /** The owner's page: from a click on the alarm, or from the base's menu. */
    void alarm(Player p) {
        UUID me = p.getUniqueId();
        if (bases.baseOf(me) == null) { dismiss(p); return; }
        Alarm a = bases.book().get(me).alarm();
        Object t = turn(p);
        ActionButton how = button("base-menu-how", HALF, act(p, t, x -> plugin.howTo().open(x, "alarm", this::alarm)));
        if (!a.up()) {
            send(p, t, "alarm-menu-title-none", List.of(text("alarm-menu-none"), text("alarm-menu-none-next")), List.of(how), "base-menu-back", this::main, "alarm-none");
            return;
        }
        List<ActionButton> l = new ArrayList<>();
        l.add(button(a.on() ? "alarm-menu-turn-off" : "alarm-menu-turn-on", HALF, act(p, t, x -> { bases.alarm().turn(x, !a.on()); alarm(x); })));
        l.add(button("alarm-menu-dm-" + a.dm().name().toLowerCase(java.util.Locale.ROOT), HALF, act(p, t, x -> { bases.alarm().messages(x, a.dm().next()); alarm(x); })));
        l.add(button("alarm-menu-test", HALF, act(p, t, x -> { dismiss(x); bases.alarm().test(x, x.getUniqueId()); })));
        l.add(how);
        l.add(button("base-menu-down", HALF, act(p, t, x -> { dismiss(x); bases.alarm().takeDown(x); })));
        send(p, t, a.on() ? "alarm-menu-title" : "alarm-menu-title-off", List.of(text(!a.on() ? "alarm-menu-what-off" : bases.alarm().open(a) ? "alarm-menu-what" : "alarm-menu-what-walled"),
                text("alarm-menu-says-" + a.dm().name().toLowerCase(java.util.Locale.ROOT))), l, 2, "base-menu-back", this::main, "alarm");
    }

    /** A friend's page: whether they want to be told too. */
    void alarmFriend(Player p, UUID owner) {
        UUID me = p.getUniqueId();
        Alarm a = bases.book().get(owner).alarm();
        if (!a.up() || !bases.ours(me, owner)) { dismiss(p); return; }
        boolean in = a.friends().contains(me);
        Object t = turn(p);
        List<ActionButton> l = new ArrayList<>();
        l.add(button(in ? "alarm-menu-me-off" : "alarm-menu-me-on", 200, act(p, t, x -> { bases.alarm().tellMe(x, owner, !in); alarmFriend(x, owner); })));
        if (in) l.add(button("alarm-menu-test", 200, act(p, t, x -> { dismiss(x); bases.alarm().test(x, owner); })));
        send(p, t, "alarm-menu-title-friend", List.of(text(in ? "alarm-menu-friend-in" : "alarm-menu-friend")), l, "base-menu-close", BaseMenu::dismiss, "alarm-friend",
                Bases.ph("name", bases.book().get(owner).name()));
    }

    // ------------------------------------------------------------------ the turrets
    private static String word(Turrets t) {
        return t.all().isEmpty() ? "none yet" : !t.on() ? "off" : t.all().size() + (t.empty() > 0 ? " · " + t.empty() + " empty" : "");
    }

    /** All of the owner's: whom they shoot, and each of them to load or take down. */
    void turrets(Player p) {
        UUID me = p.getUniqueId();
        if (bases.baseOf(me) == null || !bases.turrets().write(me)) { dismiss(p); return; }
        Turrets g = bases.book().get(me).turrets();
        Object t = turn(p);
        ActionButton how = button("base-menu-how", HALF, act(p, t, x -> plugin.howTo().open(x, "turret", this::turrets)));
        if (g.all().isEmpty()) {
            send(p, t, "turret-menu-title-none", List.of(text("turret-menu-none"), text("turret-menu-none-next", Bases.ph("count", bases.turrets().most()))), List.of(how), "base-menu-back", this::main, "turrets-none");
            return;
        }
        List<ActionButton> l = new ArrayList<>();
        l.add(button(g.on() ? "turret-menu-turn-off" : "turret-menu-turn-on", HALF, act(p, t, x -> { bases.turrets().turnOn(x, !g.on()); turrets(x); })));
        l.add(button(g.strangers() ? "turret-menu-strangers-on" : "turret-menu-strangers-off", HALF, act(p, t, x -> { bases.turrets().strangers(x, !g.strangers()); turrets(x); })));
        for (Turrets.One o : g.all())
            l.add(button("turret-menu-one", HALF, act(p, t, x -> turret(x, o.key())), Bases.ph("where", bases.turrets().where(o)), Bases.ph("state", bases.turrets().word(o))));
        l.add(how);
        send(p, t, g.on() ? "turret-menu-title" : "turret-menu-title-off", List.of(text(!g.on() ? "turret-menu-what-off" : g.strangers() ? "turret-menu-what-all" : "turret-menu-what"),
                text(g.strangers() && g.on() ? "turret-menu-shops" : "turret-menu-raids")), l, 2, "base-menu-back", this::main, "turrets");
    }

    /** One turret: from a click on it, or from the list. A friend can load it, nothing else. */
    void turret(Player p, String key) {
        UUID me = p.getUniqueId();
        UUID owner = bases.turrets().ownerOf(key);
        Turrets.One o = owner == null ? null : bases.book().get(owner).turrets().at(key);
        if (o == null || !bases.ours(me, owner)) { dismiss(p); return; }
        boolean mine = me.equals(owner);
        Object t = turn(p);
        List<ActionButton> l = new ArrayList<>();
        l.add(button("turret-menu-load", mine ? HALF : 200, act(p, t, x -> { bases.turrets().load(x, key); turret(x, key); })));
        if (mine) {
            l.add(button("turret-menu-unload", HALF, act(p, t, x -> { bases.turrets().unload(x, key); turret(x, key); })));
            l.add(button("turret-menu-all", HALF, act(p, t, this::turrets)));
            l.add(button("base-menu-down", HALF, act(p, t, x -> { dismiss(x); bases.turrets().takeDown(x, key); })));
        }
        int n = bases.turrets().roundsAt(key);
        Turrets g = bases.book().get(owner).turrets();
        String how = bases.turrets().brokenAt(key) ? "turret-menu-broken" : !bases.turrets().open(o) ? "turret-menu-walled" : n == 0 ? "turret-menu-empty"
                : !g.on() ? "turret-menu-what-off" : g.strangers() ? "turret-menu-what-all" : "turret-menu-what";
        send(p, t, "turret-menu-title-one", List.of(text("turret-menu-rounds", Bases.ph("rounds", n), Bases.ph("max", bases.turrets().capacity())), text(how)), l, mine ? 2 : 1,
                "base-menu-close", BaseMenu::dismiss, mine ? "turret" : "turret-friend");
    }

    private void border(Player p, UUID owner) {
        Base b = bases.baseOf(owner);
        if (b != null && bases.ours(p.getUniqueId(), owner)) bases.border().show(p, bases.area(b), false, 30);
    }

    private void grow(Player p, Base b) {
        String no = bases.upgradeRefusal(p, b);
        Bases.Level n = bases.next(b);
        Object t = turn(p);
        if (no != null) {                                                // said before anything could be taken
            send(p, t, "base-grow-title", List.of(text(no, bases.values(p))), List.of(), "base-menu-back", this::main, "grow-refused");
            return;
        }
        int from = b.level();
        send(p, t, "base-grow-title", List.of(text("base-grow-body", Bases.ph("from", bases.level(from).side()), Bases.ph("side", n.side()),
                        Bases.ph("cost", Bases.cost(n)))),
                List.of(button("base-grow-yes", 200, act(p, t, x -> { dismiss(x); bases.grow(x, from); }), Bases.ph("cost", Bases.cost(n)))),
                "base-menu-back", this::main, "grow");
    }

    private void down(Player p) {
        Object t = turn(p);
        send(p, t, "base-down-title", List.of(text(!bases.book().get(p.getUniqueId()).turrets().all().isEmpty() ? "base-down-body-all" : bases.book().get(p.getUniqueId()).alarm().up() ? "base-down-body-alarm" : "base-down-body")),
                List.of(button("base-down-yes", 200, act(p, t, x -> { dismiss(x); bases.takeDown(x); }))), "base-menu-back", this::main, "down");
    }

    private void strangers(Player p, int page) {
        List<Bases.Strange> all = bases.strangers(p);
        Object t = turn(p);
        if (all.isEmpty()) {
            send(p, t, "base-strangers-title", List.of(text("base-strangers-none")), List.of(), "base-menu-back", this::main, "strangers");
            return;
        }
        int pages = (all.size() + PAGE - 1) / PAGE, at = Math.max(0, Math.min(page, pages - 1));
        List<ActionButton> l = new ArrayList<>();
        for (Bases.Strange s : all.subList(at * PAGE, Math.min(all.size(), (at + 1) * PAGE)))
            l.add(button(s.shop() ? "base-strangers-shop" : "base-strangers-mailbox", 300, act(p, t, x -> confirm(x, s, at)), values(s)));
        if (at > 0) l.add(button("base-strangers-prev", 300, act(p, t, x -> strangers(x, at - 1))));
        if (at + 1 < pages) l.add(button("base-strangers-next", 300, act(p, t, x -> strangers(x, at + 1))));
        send(p, t, "base-strangers-title", List.of(text("base-strangers-body")), l, "base-menu-back", this::main, "strangers");
    }

    private void confirm(Player p, Bases.Strange s, int page) {
        Object t = turn(p);
        send(p, t, "base-sendback-title", List.of(text(s.shop() ? "base-sendback-shop" : "base-sendback-mailbox", values(s))),
                List.of(button("base-sendback-yes", 200, act(p, t, x -> {
                    boolean ok = s.shop() ? bases.sendShopBack(x, s.id()) : bases.sendMailboxBack(x, s.id());
                    if (ok) bases.bar(x, "base-sentback", values(s));
                    strangers(x, page);                                  // (one that is gone or moved on just isn't listed any more)
                }))), "base-menu-back", x -> strangers(x, page), "confirm");
    }

    private static TagResolver[] values(Bases.Strange s) {
        return new TagResolver[]{Bases.ph("what", s.what()), Bases.ph("owner", s.owner()), Bases.ph("x", s.x()), Bases.ph("y", s.y()), Bases.ph("z", s.z())};
    }

    // ------------------------------------------------------------------ plumbing (as in ShopUx)
    private Object turn(Player p) {
        Object t = new Object();
        current.put(p.getUniqueId(), t);
        return t;
    }

    private Component text(String key, TagResolver... v) {
        Component c = plugin.messenger().render(key, Messenger.Channel.ACTIONBAR, v);
        return c == null ? Component.text(key) : c;
    }

    private ActionButton button(String key, int width, DialogAction a, TagResolver... v) {
        return ActionButton.builder(text(key, v)).width(width).action(a).build();
    }

    /** Counts once, only from the player it was made for, only while it is their newest dialog. */
    private DialogAction act(Player p, Object turn, Consumer<Player> then) {
        UUID id = p.getUniqueId();
        return DialogAction.customClick((view, who) -> {
            if (!(who instanceof Player x) || !x.getUniqueId().equals(id)) return;
            if (!current.remove(id, turn)) { dismiss(x); return; }
            then.accept(x);
        }, ONCE);
    }

    private void send(Player p, Object turn, String title, List<Component> body, List<ActionButton> buttons, String exit,
                      Consumer<Player> onExit, String page, TagResolver... v) {
        send(p, turn, title, body, buttons, 1, exit, onExit, page, v);
    }

    private void send(Player p, Object turn, String title, List<Component> body, List<ActionButton> buttons, int columns, String exit,
                      Consumer<Player> onExit, String page, TagResolver... v) {
        ActionButton out = button(exit, 200, act(p, turn, onExit));
        DialogBase base = DialogBase.builder(text(title, v)).canCloseWithEscape(true).pause(false)
                .afterAction(DialogBase.DialogAfterAction.WAIT_FOR_RESPONSE)
                .body(body.stream().map(c -> (DialogBody) DialogBody.plainMessage(c, 300)).toList()).build();
        p.showDialog(Dialog.create(f -> f.empty().base(base).type(buttons.isEmpty() ? DialogType.notice(out) : DialogType.multiAction(buttons, out, columns))));
        bases.log("menu", p, Map.of("page", page, "buttons", buttons.size()));
    }

    /** Ends the client's waiting without a new screen (Mailboxes.dismiss: a clear alone doesn't). */
    private static void dismiss(Player p) {
        p.showDialog(Dialog.create(f -> f.empty().base(DialogBase.builder(Component.empty()).canCloseWithEscape(true).build()).type(DialogType.notice())));
        p.closeDialog();
    }
}
