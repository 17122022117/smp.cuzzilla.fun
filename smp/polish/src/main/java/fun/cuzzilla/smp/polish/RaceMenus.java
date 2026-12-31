package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.race.CarBars;
import fun.cuzzilla.smp.polish.core.race.LapTime;
import fun.cuzzilla.smp.polish.core.race.Medals;
import fun.cuzzilla.smp.polish.core.race.RaceMenuPlan;
import fun.cuzzilla.smp.polish.core.race.RaceMenuPlan.Button;
import fun.cuzzilla.smp.polish.core.race.RaceSession;
import fun.cuzzilla.smp.polish.core.race.RaceVote;
import fun.cuzzilla.smp.polish.core.race.Records;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * Every racing screen as a vanilla server dialog (docs/RACING-PLAN.md § Menus; car-nerd review G4 item 1): real text
 * buttons, one tap on a phone, navigable with a controller, a short body above them. The lobby (the hotbar item) with
 * "Quick race" and "Time trial: <last track>" on top; a track's modes; the cars (class, 1-5 bars and best time in the
 * button's tooltip); the car menu (R, or the touch / gamepad car button) with restart and reset first and retiring
 * last; the results with the race-again vote under them. What each dialog offers, in order: core.race.RaceMenuPlan.
 *
 * Every dialog waits for the server's answer (like the mailbox's letter dialog): a button's action either shows the
 * next dialog, which replaces the waiting one, or the dialog is dismissed. A click on an older dialog's button (one
 * the player already left) does nothing.
 */
final class RaceMenus {
    /** Dialog geometry the e2e computes button positions from (body line count, columns, the buttons in order). */
    static final int BODY_WIDTH = 300, WIDE = 220, NARROW = 150;

    /** What a player has on screen now (from the server's side), for the test hooks. */
    record Shown(String kind, int seq, List<String> buttons, int bodyLines, int columns, boolean chest) {
    }

    /**
     * The chest form of a menu, for a player seated in a car when race.menus.seated-dialogs is false (a switch: dialogs
     * open at once for seated players too; G5's "held until they leave the car" was the e2e harness's late console
     * screen read, client/UPSTREAM.md). Text-labelled items in one row, the first slots first; the exit item below.
     * Clicks: Racing's InventoryClickEvent → {@link #clicked}.
     */
    static final class Chest implements org.bukkit.inventory.InventoryHolder {
        org.bukkit.inventory.Inventory inv;
        final UUID who;
        final int seq;
        final Map<Integer, String> slots = new HashMap<>();

        Chest(UUID who, int seq) {
            this.who = who;
            this.seq = seq;
        }

        @Override
        public org.bukkit.inventory.Inventory getInventory() {
            return inv;
        }
    }

    /** The chest form's layout: buttons 7 to a row from slot 10 (an empty frame around them), the exit item in the last row's middle. */
    static int chestSlot(int i) {
        return 9 * (1 + i / 7) + 1 + i % 7;
    }

    static int chestRows(int buttons) {
        return Math.min(6, 1 + Math.max(1, (buttons + 6) / 7) + 1);
    }

    private record Choice(String id, Component label, Component tip, List<Component> tipLines, Consumer<Player> action) {
    }

    private final SmpPolish plugin;
    private final Racing racing;
    private final RaceGame game;
    private Map<String, CarBars.Bars> bars;
    private final Map<UUID, Shown> shown = new HashMap<>();
    private final Map<UUID, Map<String, Consumer<Player>>> actions = new HashMap<>();
    private int seq;
    /** The same menu as pictures, for a client that can draw them. */
    final RaceCards cards;

    RaceMenus(SmpPolish plugin, Racing racing, RaceGame game) {
        this.plugin = plugin;
        this.racing = racing;
        this.game = game;
        this.cards = new RaceCards(plugin, racing, game, this);
    }

    private Component m(String key, TagResolver... v) {
        return game.msg(key, v);
    }

    private static TagResolver ph(String k, String v) {
        return RaceGame.ph(k, v);
    }

    private static Component lines(List<Component> l) {
        return Component.join(net.kyori.adventure.text.JoinConfiguration.newlines(), l);
    }

    private Choice choice(Button b, Component label, List<Component> tip, Consumer<Player> action) {
        return choice(b.name().toLowerCase(java.util.Locale.ROOT), label, tip, action);
    }

    private Choice choice(String id, Component label, List<Component> tip, Consumer<Player> action) {
        boolean none = tip == null || tip.isEmpty();
        return new Choice(id, label, none ? null : lines(tip), none ? List.of() : List.copyOf(tip), action);
    }

    /**
     * Shows a dialog: {@code body} lines (each short: no wrapping at BODY_WIDTH, so the e2e knows the height), the
     * buttons in {@code columns}, and the exit button (Escape does the same).
     */
    private void show(Player p, String kind, Component title, List<Component> body, List<Choice> choices, Choice exit, int columns) {
        show(p, kind, title, title, body, choices, exit, columns);
    }

    /** As a dialog, or as a chest for a seated player with the switch off ({@link #asChest}): chestTitle names the chest's row. */
    private void show(Player p, String kind, Component title, Component chestTitle, List<Component> body, List<Choice> choices,
                      Choice exit, int columns) {
        if (asChest(p)) {
            showChest(p, kind, chestTitle, choices, exit);
            return;
        }
        UUID id = p.getUniqueId();
        int mine = ++seq;
        int width = columns == 1 ? WIDE : NARROW;
        ClickCallback.Options once = ClickCallback.Options.builder().uses(1).lifetime(Duration.ofMinutes(10)).build();
        Map<String, Consumer<Player>> acts = new LinkedHashMap<>();
        List<ActionButton> buttons = new ArrayList<>();
        for (Choice c : choices) {
            acts.put(c.id(), c.action());
            buttons.add(button(c, width, id, mine, once));
        }
        acts.put(exit.id(), exit.action());
        ActionButton ex = button(exit, 150, id, mine, once);
        List<DialogBody> b = body.isEmpty() ? List.of() : List.of(DialogBody.plainMessage(lines(body), BODY_WIDTH));
        p.showDialog(Dialog.create(f -> f.empty()
                .base(DialogBase.builder(title).canCloseWithEscape(true).pause(false)
                        .afterAction(DialogBase.DialogAfterAction.WAIT_FOR_RESPONSE).body(b).build())
                .type(DialogType.multiAction(buttons, ex, columns))));
        List<String> ids = choices.stream().map(Choice::id).toList();
        shown.put(id, new Shown(kind, mine, ids, body.size(), columns, false));
        actions.put(id, acts);
        plugin.testHooks().log("SMPRACE", Map.of("event", "screen", "player", p.getName(), "kind", kind, "buttons", ids,
                "exit", exit.id(), "bodyLines", body.size(), "columns", columns, "text", plain(body, choices)));
    }

    /** All a menu says, its buttons' tips too (for the tests). */
    private static String plain(List<Component> body, List<Choice> choices) {
        List<Component> all = new ArrayList<>(body);
        for (Choice c : choices) {
            all.add(c.label());
            all.addAll(c.tipLines());
        }
        return String.join(" | ", all.stream().map(net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()::serialize).toList());
    }

    /** The chest form of {@link #show} ({@link #asChest}): the buttons as named items in a row, the exit item below. */
    private void showChest(Player p, String kind, Component title, List<Choice> choices, Choice exit) {
        UUID id = p.getUniqueId();
        int mine = ++seq;
        Chest c = new Chest(id, mine);
        int rows = chestRows(choices.size());
        c.inv = Bukkit.createInventory(c, rows * 9, title);
        Map<String, Consumer<Player>> acts = new LinkedHashMap<>();
        List<Object> slots = new ArrayList<>();
        for (int i = 0; i < choices.size() && chestSlot(i) < (rows - 1) * 9; i++) {
            Choice ch = choices.get(i);
            int slot = chestSlot(i);
            c.inv.setItem(slot, item(ch));
            c.slots.put(slot, ch.id());
            acts.put(ch.id(), ch.action());
            slots.add(slot);
        }
        int exitSlot = (rows - 1) * 9 + 4;
        c.inv.setItem(exitSlot, item(exit));
        c.slots.put(exitSlot, exit.id());
        acts.put(exit.id(), exit.action());
        p.openInventory(c.inv);
        List<String> ids = choices.stream().map(Choice::id).toList();
        shown.put(id, new Shown(kind, mine, ids, 0, 1, true));
        actions.put(id, acts);
        plugin.testHooks().log("SMPRACE", Map.of("event", "screen", "player", p.getName(), "kind", kind, "buttons", ids,
                "exit", exit.id(), "chest", true, "rows", rows, "slots", slots, "exitSlot", exitSlot));
    }

    private static org.bukkit.inventory.ItemStack item(Choice c) {
        org.bukkit.inventory.ItemStack it = new org.bukkit.inventory.ItemStack(icon(c.id()));
        org.bukkit.inventory.meta.ItemMeta meta = it.getItemMeta();
        meta.displayName(c.label().decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false));
        if (!c.tipLines().isEmpty()) {
            List<Component> lore = new ArrayList<>();
            for (Component l : c.tipLines()) lore.add(l.decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false));
            meta.lore(lore);
        }
        meta.addItemFlags(org.bukkit.inventory.ItemFlag.values());
        it.setItemMeta(meta);
        return it;
    }

    /** Obvious icons (car-nerd review G4: a clock = restart, an arrow = reset). */
    private static org.bukkit.Material icon(String id) {
        if (id.startsWith("track:")) return org.bukkit.Material.FILLED_MAP;
        if (id.startsWith("drift:")) return org.bukkit.Material.FIRE_CHARGE;
        if (id.startsWith("car:")) return org.bukkit.Material.MINECART;
        if (id.startsWith("class:")) return org.bukkit.Material.NAME_TAG;
        return switch (id) {
            case "quick" -> org.bukkit.Material.FIREWORK_ROCKET;
            case "trial_last", "trial" -> org.bukkit.Material.CLOCK;
            case "proving" -> org.bukkit.Material.IRON_INGOT;
            case "join", "race_one_make" -> org.bukkit.Material.WHITE_BANNER;
            case "restart_flying", "restart_standing" -> org.bukkit.Material.SPECTRAL_ARROW;
            case "reset" -> org.bukkit.Material.ARROW;
            case "retire", "leave_race", "lobby" -> org.bukkit.Material.OAK_DOOR;
            case "ready" -> org.bukkit.Material.LIME_DYE;
            case "unready" -> org.bukkit.Material.GRAY_DYE;
            case "drag" -> org.bukkit.Material.REPEATER;
            case "braking" -> org.bukkit.Material.RED_CONCRETE;
            case "change_car" -> org.bukkit.Material.MINECART;
            case "other_track" -> org.bukkit.Material.FILLED_MAP;
            case "vote_same" -> org.bukkit.Material.FIREWORK_ROCKET;
            case "vote_next" -> org.bukkit.Material.COMPASS;
            default -> org.bukkit.Material.BARRIER;                  // the exit item: back to driving / close
        };
    }

    /** A click in a racing chest (Racing cancels every click there; a right click only points). */
    void clicked(Player p, Chest c, int slot) {
        Shown s = shown.get(p.getUniqueId());
        String id = c.slots.get(slot);
        if (s == null || !s.chest() || s.seq() != c.seq || id == null) return;
        choose(p, id);
    }

    /** The racing chest was closed (Escape, or replaced): nothing open from racing any more. */
    void closed(Player p, Chest c) {
        Shown s = shown.get(p.getUniqueId());
        if (s != null && s.chest() && s.seq() == c.seq) {
            shown.remove(p.getUniqueId());
            actions.remove(p.getUniqueId());
        }
    }

    private ActionButton button(Choice c, int width, UUID who, int mine, ClickCallback.Options once) {
        ActionButton.Builder ab = ActionButton.builder(c.label()).width(width)
                .action(DialogAction.customClick((view, audience) -> Bukkit.getScheduler().runTask(plugin, () -> pressed(who, mine, c.id())), once));
        if (c.tip() != null) ab.tooltip(c.tip());
        return ab.build();
    }

    /** A button of dialog {@code mine} was pressed (on the main thread). */
    private void pressed(UUID who, int mine, String button) {
        Player p = Bukkit.getPlayer(who);
        Shown s = shown.get(who);
        if (p == null || s == null || s.seq() != mine) return;                 // an older dialog: nothing
        choose(p, button);
    }

    /** Runs a button of the dialog the player has open (also the test hook "race-do choose"): false = no such button. */
    boolean choose(Player p, String button) {
        UUID who = p.getUniqueId();
        Shown s = shown.get(who);
        Map<String, Consumer<Player>> acts = actions.get(who);
        if (s == null || acts == null || !acts.containsKey(button)) return false;
        shown.remove(who);
        actions.remove(who);
        plugin.testHooks().log("SMPRACE", Map.of("event", "choose", "player", p.getName(), "kind", s.kind(), "button", button));
        if (s.chest()) p.closeInventory();                      // (the chest first, then what the button does)
        Consumer<Player> a = acts.get(button);
        if (a != null) a.accept(p);
        if (!s.chest() && (!shown.containsKey(who) || shown.get(who).seq() <= s.seq())) dismiss(p);
        return true;
    }

    /**
     * Ends the client's "waiting for response" when no dialog follows (Mailboxes.dismiss: a clear alone doesn't end
     * the waiting screen; a new, empty dialog replaces it and is cleared in the same tick).
     */
    private void dismiss(Player p) {
        if (!p.isOnline()) return;
        p.showDialog(Dialog.create(f -> f.empty()
                .base(DialogBase.builder(Component.empty()).canCloseWithEscape(true).build())
                .type(DialogType.notice())));
        p.closeDialog();
    }

    /** What the player has open from racing (kind, or ""), for the test hooks. */
    Shown shown(Player p) {
        return shown.get(p.getUniqueId());
    }

    /** Takes a racing dialog down (the run it was about ended, the player was moved). */
    void close(Player p) {
        Shown s = shown.remove(p.getUniqueId());
        if (s != null) {
            actions.remove(p.getUniqueId());
            if (s.chest()) p.closeInventory();
            else p.closeDialog();
        }
    }

    /** Takes down a menu about the run they're in (the car menu, the vote): it ended, or the race has started. */
    void closeRun(Player p) {
        Shown s = shown.get(p.getUniqueId());
        if (s != null && (s.kind().equals("vote") || s.kind().startsWith("car-"))) close(p);
    }

    void quit(Player p) {
        shown.remove(p.getUniqueId());
        actions.remove(p.getUniqueId());
        cards.quit(p);
    }

    private Choice closeButton() {
        return choice("close", m("race-menu-close"), null, pl -> { });
    }

    // ------------------------------------------------------------------ the lobby menu

    /** The track they picked last, else race.first-track. */
    RaceWorld.Track quickTrack(Player p) {
        RaceWorld.Track t = game.world.track(racing.pickedTrack(p));
        if (t != null && t.ready && !t.proving()) return t;
        t = game.world.track(game.cfg().getString("first-track"));                 // a newcomer's: not simply the first in the alphabet
        if (t != null && t.ready && !t.proving()) return t;
        for (RaceWorld.Track x : game.world.tracks().values()) if (x.ready && x.circuit()) return x;
        for (RaceWorld.Track x : game.world.tracks().values()) if (x.ready && !x.proving()) return x;
        return null;
    }

    /** Where a quick race opens: their track, or when a race is on there, the first one without (null: races everywhere). */
    RaceWorld.Track quickRaceTrack(Player p) {
        RaceWorld.Track t = quickTrack(p);
        if (t == null || game.raceCopyFree(t)) return t;
        for (RaceWorld.Track x : game.world.tracks().values()) if (x.ready && !x.proving() && game.raceCopyFree(x)) return x;
        return null;
    }

    void lobby(Player p) {
        lobby(p, null);
    }

    /** {@code at}: the track the cards start on. */
    void lobby(Player p, RaceWorld.Track at) {
        boolean any = game.world.tracks().values().stream().anyMatch(t -> t.ready);
        if (!any) {
            show(p, "lobby", m("race-menu-title"), List.of(m(game.world.tracks().isEmpty() ? "race-menu-no-tracks" : "race-menu-building")),
                    List.of(), closeButton(), 1);
            return;
        }
        if (cards.on(p)) {
            cards.show(p, at);
            racing.menuHints(p);
            return;
        }
        List<Choice> c = new ArrayList<>();
        List<Component> body = new ArrayList<>();
        // quick race: join the forming race, else open one on the last track in its one-make car
        RaceGame.Race forming = game.forming();
        RaceWorld.Track qt = forming != null ? forming.track : quickRaceTrack(p);
        boolean trialFirst = RaceMenuPlan.trialFirst(Bukkit.getOnlinePlayers().size(), forming != null);
        if (qt != null) {
            List<Component> tip = new ArrayList<>();
            if (forming != null) {
                Component line = m("race-menu-quick-join", ph("track", forming.track.name), ph("n", Integer.toString(forming.s.drivers().size())),
                        ph("max", Integer.toString(forming.s.rules().maxPlayers())), ph("s", Long.toString((long) Math.ceil(forming.s.formingLeft(game.now())))));   // (a warm-up: the full time, from when they join)
                body.add(line);
                tip.add(line);
                tip.add(m("race-menu-car", ph("car", RaceGame.carFull(forming.car != null ? forming.car : firstOf(game.classCars(forming.cls))))));
            } else {
                tip.add(m("race-menu-quick-open", ph("track", qt.name)));
                if (trialFirst) tip.add(m("race-menu-quick-alone"));
                tip.add(m("race-menu-car", ph("car", RaceGame.carFull(game.oneMake(qt)))));
            }
            tip.add(m("race-menu-one-click"));
            c.add(choice(Button.QUICK, m(forming != null ? "race-menu-quick-join-button" : "race-menu-quick"), tip, this::quickRace));
        }
        // time trial on the last track, in the last car
        String[] last = racing.lastTrial(p);
        RaceWorld.Track tt = last == null ? null : game.world.track(last[0]);
        if (tt == null || !tt.ready || tt.proving()) tt = quickTrack(p);
        if (tt != null) {
            String car = last != null && tt.id.equals(last[0]) && game.carsFor(tt).contains(last[1]) ? last[1] : game.oneMake(tt);
            RaceWorld.Track ft = tt;
            List<Component> tip = new ArrayList<>();
            tip.add(m("race-menu-car", ph("car", RaceGame.carFull(car))));
            tip.addAll(bestLines(p, tt, car));
            tip.add(m("race-menu-one-click"));
            c.add(trialFirst ? 0 : c.size(), choice(Button.TRIAL_LAST, m("race-menu-trial-last", ph("track", tt.name)), tip, pl -> game.trial(pl, ft, car)));
        }
        // every track: a race with others, or a time trial
        for (RaceWorld.Track t : game.world.tracks().values()) {
            if (t.proving() || !t.ready) continue;
            List<Component> tip = new ArrayList<>();
            tip.add(m(t.circuit() ? "race-menu-track-circuit" : "race-menu-track-sprint", ph("len", Long.toString(Math.round(t.built.length))),
                    ph("laps", Integer.toString(t.built.spec.laps))));
            Records.Best pb = racing.records().personalOnTrack(t.id, p.getUniqueId().toString());
            tip.add(m("race-menu-track-best", ph("t", pb == null ? "-" : LapTime.format(pb.lap()))));
            String state = "";
            for (RaceGame.Race r : game.races)
                if (r.track == t && r.s.phase() != RaceSession.Phase.CLOSED) {
                    Component st = m(r.s.phase() == RaceSession.Phase.FORMING ? "race-menu-track-forming" : "race-menu-track-racing",
                            ph("n", Integer.toString(r.s.drivers().size())));
                    tip.add(st);
                    state = r.s.phase() == RaceSession.Phase.FORMING ? "forming" : "racing";
                }
            String key = state.isEmpty() ? "race-menu-track-button" : "race-menu-track-button-" + state;
            c.add(choice("track:" + t.id, m(key, ph("track", t.name)), tip, pl -> track(pl, t)));
        }
        // the drift maps, solo; then what is only for practice
        List<RaceWorld.Track> rest = new ArrayList<>(game.world.tracks().values());
        rest.removeIf(t -> !t.ready || !t.proving());
        rest.sort(java.util.Comparator.comparing((RaceWorld.Track t) -> !RaceGame.scored(t)).thenComparing(t -> !t.drift()));
        for (RaceWorld.Track t : rest)
            if (RaceGame.scored(t)) c.add(choice("drift:" + t.id, m("race-menu-drift", ph("track", t.name)), driftTip(p, t), pl -> cars(pl, t, null)));
            else if (t.drift()) c.add(choice("drift:" + t.id, m("race-menu-practice", ph("track", t.name)), driftTip(p, t), pl -> cars(pl, t, null)));
            else c.add(choice(Button.PROVING, m("race-menu-practice", ph("track", t.name)), List.of(m("race-menu-proving-lore")), pl -> cars(pl, t, null)));
        if (body.isEmpty()) body.add(m("race-menu-lobby-body"));
        show(p, "lobby", m("race-menu-title"), body, c, closeButton(), 1);
        racing.menuHints(p);
    }

    private static String firstOf(List<String> l) {
        return l.isEmpty() ? null : l.get(0);
    }

    void quickRace(Player p) {
        RaceGame.Race forming = game.forming();
        if (forming != null) {
            String car = forming.car;
            if (car == null) {
                RaceRun r = game.run(p);
                List<String> cc = game.classCars(forming.cls);
                car = r != null && cc.contains(r.car) ? r.car : firstOf(cc);
            }
            game.join(p, forming, car);
            return;
        }
        RaceWorld.Track t = quickRaceTrack(p);
        if (t == null) return;
        String car = game.oneMake(t);
        RaceGame.Race r = game.open(p, t, car, null);
        if (r != null) game.join(p, r, car);
    }

    /** One track: time trial, a one-make race, class races (or join the race forming there). */
    void track(Player p, RaceWorld.Track t) {
        RaceGame.Race here = null;
        for (RaceGame.Race r : game.races) if (r.track == t && r.s.phase() != RaceSession.Phase.CLOSED) here = r;
        boolean forming = here != null && here.s.phase() == RaceSession.Phase.FORMING;
        List<String> classes = here == null ? game.classesFor(t) : List.of();
        List<Component> body = new ArrayList<>();
        body.add(m(t.circuit() ? "race-menu-track-circuit" : "race-menu-track-sprint", ph("len", Long.toString(Math.round(t.built.length))),
                ph("laps", Integer.toString(t.built.spec.laps))));
        Records.Best pb = racing.records().personalOnTrack(t.id, p.getUniqueId().toString());
        body.add(m("race-menu-track-best", ph("t", pb == null ? "-" : LapTime.format(pb.lap()))));
        if (here != null && !forming) body.add(m("race-menu-busy"));
        List<Choice> c = new ArrayList<>();
        RaceGame.Race h = here;
        int ci = 0;
        for (Button b : RaceMenuPlan.track(forming, here != null && !forming, Math.min(3, classes.size()))) {
            switch (b) {
                case TRIAL -> c.add(choice(b, m("race-menu-trial"), List.of(m("race-menu-trial-lore")), pl -> cars(pl, t, null)));
                case JOIN -> c.add(choice(b, m("race-menu-join", ph("n", Integer.toString(h.s.drivers().size())),
                                ph("max", Integer.toString(h.s.rules().maxPlayers()))),
                        List.of(m("race-menu-car", ph("car", h.car != null ? RaceGame.carFull(h.car) : h.cls))),
                        pl -> { if (h.car != null) game.join(pl, h, h.car); else cars(pl, t, h.cls); }));
                case RACE_ONE_MAKE -> {
                    String car = game.oneMake(t);
                    List<Component> tip = new ArrayList<>(List.of(m("race-menu-laps", ph("laps", Integer.toString(t.circuit() ? t.built.spec.laps : 1)))));
                    tip.addAll(raceLines(p, t, car));
                    c.add(choice(b, m("race-menu-race-one-make", ph("car", game.carName(car))), tip, pl -> {
                                RaceGame.Race r = game.open(pl, t, car, null);
                                if (r != null) game.join(pl, r, car);
                            }));
                }
                case RACE_CLASS -> {
                    String cls = classes.get(ci++);
                    c.add(choice("class:" + cls, m("race-menu-race-class", ph("class", cls)),
                            List.of(m("race-menu-class-cars", ph("cars", String.join(", ", game.classCars(cls).stream().map(game::carName).toList())))),
                            pl -> cars(pl, t, cls)));
                }
                default -> { }
            }
        }
        show(p, "track", m("race-menu-track-title", ph("track", t.name)), body, c, choice("back", m("race-menu-back"), null, this::lobby), 1);
    }

    Map<String, CarBars.Bars> bars() {
        if (bars == null) {
            bars = Map.of();
            for (RaceWorld.Track t : game.world.tracks().values()) if (t.proving() && !t.drift()) bars = CarBars.of(t.ref.numbers);
        }
        return bars;
    }

    /** The cars for a time trial ({@code cls} null) or a class race on this track. */
    void cars(Player p, RaceWorld.Track t, String cls) {
        List<String> list = new ArrayList<>(game.carsFor(t));
        if (cls != null) list.retainAll(game.classCars(cls));
        Map<String, String> classOf = racing.classOf();
        List<Choice> c = new ArrayList<>();
        for (String car : list) {
            List<Component> tip = new ArrayList<>();
            String kind = fun.cuzzilla.smp.cars.physics.CarNames.kind(car), in = classOf.get(car);
            tip.add(m(in == null ? "race-menu-car-no-class" : "race-menu-car-class", ph("kind", kind == null ? "" : kind + " · "), ph("class", in == null ? "" : in)));
            CarBars.Bars b = bars().get(car);
            if (b != null) {
                tip.add(m("race-menu-bar-speed", ph("bar", CarBars.text(b.speed()))));
                tip.add(m("race-menu-bar-grip", ph("bar", CarBars.text(b.grip()))));
                tip.add(m("race-menu-bar-accel", ph("bar", CarBars.text(b.accel()))));
            }
            if (!t.proving()) tip.addAll(cls == null ? bestLines(p, t, car) : raceLines(p, t, car));
            else if (t.drift()) tip.addAll(game.drift.bestLines(p, t, car));
            String label = b == null ? game.carName(car) : game.carName(car) + " " + CarBars.text(b.speed());
            c.add(choice("car:" + car, m("race-menu-car-name", ph("car", label)), tip, pl -> {
                if (cls == null) {
                    game.trial(pl, t, car);
                    return;
                }
                RaceGame.Race r = game.open(pl, t, null, cls);
                if (r != null) game.join(pl, r, car);
            }));
        }
        List<Component> body = List.of(m(cls == null ? "race-menu-cars-body" : "race-menu-cars-class-body", ph("class", cls == null ? "" : cls)));
        show(p, "cars", m(cls == null ? "race-menu-cars-title" : "race-menu-cars-class-title", ph("track", t.name), ph("class", cls == null ? "" : cls)),
                body, c, choice("back", m("race-menu-back"), null, pl -> { if (t.proving()) lobby(pl); else track(pl, t); }), c.size() > 5 ? 2 : 1);
    }

    private List<Component> driftTip(Player p, RaceWorld.Track t) {
        List<Component> tip = new ArrayList<>(List.of(m(DriftRuns.practice(t) ? "race-menu-drift-lore-practice" : "race-menu-drift-lore")));
        tip.addAll(game.drift.bestLines(p, t, null));
        return tip;
    }

    /** After a drift run, back at its start: what it brought and the next one. "again" closes it, the car stands ready. */
    void driftResult(Player p, RaceRun r, List<Component> lines) {
        List<Choice> c = new ArrayList<>();
        c.add(choice("again", m("race-drift-again"), null, pl -> { }));
        c.add(choice(Button.CHANGE_CAR, m("race-car-change"), null, pl -> cars(pl, r.track, null)));
        c.add(choice(Button.OTHER_TRACK, m("race-car-other-track"), null, pl -> lobby(pl, r.track)));
        show(p, "drift-result", m("race-drift-result-title", ph("track", r.track.name)), lines, c, closeButton(), 1);
    }

    /** Best, medal and the next medal's time for this player on this track in this car. */
    private List<Component> bestLines(Player p, RaceWorld.Track t, String car) {
        List<Component> lore = new ArrayList<>();
        Records.Best pb = racing.records().personal(t.id, car, p.getUniqueId().toString());
        lore.add(m("race-menu-best", ph("t", pb == null ? "-" : pb.time())));
        if (game.medalsOn()) {
            Medals.Times by = game.medalTimes(t, car);
            Medals.Medal have = game.medal(t, car, p.getUniqueId());
            if (have != Medals.Medal.NONE) lore.add(m("race-menu-medal-" + RaceGame.medalWord(have)));
            if (by == null) lore.add(m("race-menu-medals-none"));
            else if (have != Medals.Medal.GOLD) {
                Medals.Medal next = Medals.next(have);
                lore.add(m("race-menu-medal-next", ph("medal", RaceGame.medalWord(next)), ph("t", LapTime.format(by.target(next)))));
            }
        }
        Records.Best rec = racing.records().carRecord(t.id, car);
        if (rec != null) lore.add(m("race-menu-record", ph("t", rec.time()), ph("who", rec.name())));
        return lore;
    }

    /** The race boards of this track in this car (your best race lap, the race lap and race time records), as far as there are any. */
    private List<Component> raceLines(Player p, RaceWorld.Track t, String car) {
        List<Component> lore = new ArrayList<>();
        Records.Best mine = racing.records().personal(Records.Board.RACE, t.id, car, p.getUniqueId().toString());
        if (mine != null) lore.add(m("race-menu-race-best", ph("t", mine.time())));
        Records.Best lap = racing.records().carRecord(Records.Board.RACE, t.id, car);
        if (lap != null) lore.add(m("race-menu-race-lap-record", ph("t", lap.time()), ph("who", lap.name())));
        Records.Best time = racing.records().carRecord(Records.Board.DISTANCE, t.id, car);
        if (time != null) lore.add(m("race-menu-race-time-record", ph("t", time.time()), ph("who", time.name())));
        return lore;
    }

    // ------------------------------------------------------------------ in the car

    /**
     * The chest form only for a seated player with race.menus.seated-dialogs off (default on: dialogs open at once in
     * a car too, cars' build 10; the switch keeps the chest path for a client that ever holds them).
     */
    private boolean asChest(Player p) {
        var c = game.cfg();
        boolean dialogs = c == null || c.getBoolean("menus.seated-dialogs", true);
        return !dialogs && p.isInsideVehicle();
    }

    /** Where the driver is, for the car menu. */
    private RaceMenuPlan.Where where(RaceRun r) {
        return switch (r.mode) {
            case TRIAL -> RaceMenuPlan.Where.TRIAL;
            case PROVING -> r.track.drift() ? RaceMenuPlan.Where.DRIFT : RaceMenuPlan.Where.PROVING;
            case RACE -> {
                RaceGame.Race race = game.race(r);
                RaceSession.Phase ph = race == null ? RaceSession.Phase.CLOSED : race.s.phase();
                RaceSession.Driver d = race == null ? null : race.s.driver(r.id.toString());
                if (ph == RaceSession.Phase.FORMING && d != null) yield RaceMenuPlan.Where.FORMING;
                if (ph == RaceSession.Phase.RESULTS) yield RaceMenuPlan.Where.RESULTS;
                if (ph == RaceSession.Phase.GRID || ph == RaceSession.Phase.LIGHTS) yield RaceMenuPlan.Where.GRID;
                if (ph == RaceSession.Phase.RACING && d != null && !d.done()) yield RaceMenuPlan.Where.RACING;
                yield RaceMenuPlan.Where.DONE;
            }
        };
    }

    /** The car menu (R, or the touch / gamepad car button): restart and reset first, retiring last. */
    void carMenu(Player p, RaceRun r) {
        RaceMenuPlan.Where w = where(r);
        if (w == RaceMenuPlan.Where.RESULTS) {
            vote(p);
            return;
        }
        RaceGame.Race race = game.race(r);
        RaceSession.Driver d = race == null ? null : race.s.driver(r.id.toString());
        List<Choice> c = new ArrayList<>();
        for (Button b : RaceMenuPlan.carMenu(w, r.track.circuit(), d != null && d.ready, r.strip)) {
            c.add(switch (b) {
                case RESTART_FLYING -> choice(b, m("race-car-restart-flying"), List.of(m("race-car-restart-flying-lore")), pl -> game.restart(r, false));
                case RESTART_STANDING -> r.track.drift() ? choice(b, m("race-car-drift-start"), null, pl -> game.provingPlace(r, false))
                        : choice(b, m(r.track.circuit() ? "race-car-restart-standing" : "race-car-restart-sprint"),
                        List.of(m("race-car-restart-standing-lore")), pl -> game.restart(r, true));
                case RESET -> choice(b, m("race-car-reset"), List.of(m(r.mode == RaceRun.Mode.RACE ? "race-car-reset-lore-race" : "race-car-reset-lore-trial")),
                        pl -> game.requestReset(r, "menu"));
                case GEARBOX -> {
                    boolean manual = CarNet.byHand(r.body);
                    yield choice(b, m(manual ? "race-car-box-manual" : "race-car-box-auto"), List.of(m(manual ? "race-car-box-manual-lore" : "race-car-box-auto-lore")),
                            pl -> plugin.carNet().box(pl, !manual));
                }
                case DRAG -> choice(b, m("race-car-drag"), List.of(m("race-car-drag-lore")), pl -> game.provingPlace(r, false));
                case BRAKING -> choice(b, m("race-car-braking"), List.of(m("race-car-braking-lore")), pl -> game.provingPlace(r, true));
                case CHANGE_CAR -> choice(b, m("race-car-change"), null, pl -> cars(pl, r.track, null));
                case OTHER_TRACK -> choice(b, m("race-car-other-track"), null, pl -> lobby(pl, r.track));
                case LOBBY -> choice(b, m("race-car-lobby"), null, pl -> game.end(r, true, "the menu: to the lobby"));
                case READY -> choice(b, m("race-car-ready"), List.of(m("race-car-ready-lore")), game::ready);
                case UNREADY -> choice(b, m("race-car-unready"), List.of(m("race-car-ready-lore")), game::ready);
                case LEAVE_RACE -> choice(b, m("race-car-leave-race"), null, pl -> game.leaveRace(pl, race, "the menu: left the race"));
                case RETIRE -> choice(b, m("race-car-retire"), List.of(m(plugin.messenger().keyFor(p, "race-car-retire-lore"))), pl -> game.end(r, true, "the menu: retired"));
                default -> throw new IllegalStateException("not a car menu button: " + b);
            });
        }
        List<Component> body = List.of(m("race-car-menu-body-" + w.name().toLowerCase(java.util.Locale.ROOT), ph("car", game.carName(r.car))));
        String kind = "car-" + w.name().toLowerCase(java.util.Locale.ROOT);
        Choice drive = choice("drive", m("race-car-drive-on"), null, pl -> { });
        show(p, kind, m("race-car-menu-title", ph("track", r.track.name)), m("race-car-menu-chest-title"), body, c, drive, c.size() > 6 ? 2 : 1);      // (seven in a column are longer than a 1280x720 window)
    }

    /**
     * After a race: the results as the body, race again / next track / the lobby under them (car-nerd review G4
     * item 2: opened a few seconds after the results title and the chat table). {@code results}: the table's lines.
     */
    void vote(Player p, List<Component> results) {
        List<Component> body = new ArrayList<>(results);
        body.add(m("race-vote-note"));
        List<Choice> c = new ArrayList<>();
        for (Button b : RaceMenuPlan.vote()) {
            c.add(switch (b) {
                case VOTE_SAME -> choice(b, m("race-vote-same"), null, pl -> game.vote(pl, RaceVote.Choice.SAME));
                case VOTE_NEXT -> choice(b, m("race-vote-next"), null, pl -> game.vote(pl, RaceVote.Choice.NEXT));
                default -> choice(b, m("race-car-lobby"), null, pl -> {
                    RaceRun r = game.run(pl);
                    if (r != null) game.end(r, true, "the vote: to the lobby");
                });
            });
        }
        Choice later = choice("close", m(plugin.messenger().keyFor(p, "race-vote-later")), null, pl -> { });
        show(p, "vote", m("race-vote-title"), m("race-vote-chest-title"), body, c, later, 1);
    }

    /** The vote from the car menu (R) while the results are up. */
    void vote(Player p) {
        vote(p, game.resultsOf(p));
    }
}
