package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.FontWidth;
import fun.cuzzilla.smp.polish.core.race.CarBars;
import fun.cuzzilla.smp.polish.core.race.DriftTogether;
import fun.cuzzilla.smp.polish.core.race.LapTime;
import fun.cuzzilla.smp.polish.core.race.Medals;
import fun.cuzzilla.smp.polish.core.race.RaceMenuPlan;
import fun.cuzzilla.smp.polish.core.race.RaceSession;
import fun.cuzzilla.smp.polish.core.race.Records;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * The race menu as one screen of cards (docs/DRIFT-PLAN.md § Race menu): the modes on top, the tracks as pictures, the cars under them,
 * one button. Our client draws it (SmpCards) from one message with everything in it, so nothing waits for the server until they press the
 * button; the answer names a card and a row item, and only what this server offered is done. A client that never said it has cards, or
 * race.menus.cards off: RaceMenus' dialogs, as before.
 */
final class RaceCards {
    /**
     * smp:qol, both ways. Server → client: byte 2 (open), int seq, UTF title, UTF "with others", UTF "solo", byte the tab to show, the row items (short n, n × UTF id, UTF
     * label, UTF line, 3 bytes: bars 0-5), the tabs (byte n, n × UTF id, UTF label, byte 1 = with others, UTF what it is, byte the card to show, short cards × (UTF id, UTF title,
     * UTF line, UTF second line, UTF badge, UTF picture, UTF button, byte flags: 1 live 2 locked, byte the row item to start on, short items ×
     * (short index, UTF note))). Client → server: byte 0, byte 2 = "I have cards" (once a connection; without the 2: a page from before the groups, it gets the dialogs), or byte 1, int seq, UTF "tab|card|item".
     */
    static final int MSG = 22;
    static final int F_CARDS = 1 << 19;
    /** Pixels a line of a card has on the narrowest cards (a desktop's). */
    private static final int NAMES = 124;
    private static final int LIVE = 1, LOCKED = 2, MAX_ANSWER = 160;

    private record Item(String id, String label, String line, CarBars.Bars bars) {
    }

    private record Card(String id, String title, String line, String second, String badge, String picture, String button, int flags,
                        List<String> items, List<String> notes, int first, BiConsumer<Player, String> action) {
    }

    private record Tab(String id, String label, boolean others, String note, List<Card> cards) {
    }

    private record Open(int seq, List<Tab> tabs) {
    }

    private final SmpPolish plugin;
    private final Racing racing;
    private final RaceGame game;
    private final RaceMenus menus;
    private final Set<UUID> can = new HashSet<>();
    private final Map<UUID, Open> open = new HashMap<>();
    /** The tab each player last drove from, and the drift map and car. */
    private final Map<UUID, String> lastTab = new HashMap<>();
    private final Map<UUID, String[]> lastDrift = new HashMap<>();
    private int seq;

    RaceCards(SmpPolish plugin, Racing racing, RaceGame game, RaceMenus menus) {
        this.plugin = plugin;
        this.racing = racing;
        this.game = game;
        this.menus = menus;
        plugin.qolNet().addFeatures(p -> on() ? F_CARDS : 0);
        plugin.qolNet().on(MSG, -1, MAX_ANSWER, (p, in) -> {
            if (in.readByte() == 0) {
                if (in.available() > 0 && in.readByte() >= 2) can.add(p.getUniqueId());
                return;
            }
            int s = in.readInt();
            String what = in.readUTF();
            Bukkit.getScheduler().runTask(plugin, () -> picked(p, s, what));
        });
    }

    private boolean on() {
        var c = game.cfg();
        return racing.active() && (c == null || c.getBoolean("menus.cards", true));
    }

    /** Whether this player gets the cards instead of the dialogs. */
    boolean on(Player p) {
        return on() && can.contains(p.getUniqueId());
    }

    void quit(Player p) {
        can.remove(p.getUniqueId());
        open.remove(p.getUniqueId());
        lastTab.remove(p.getUniqueId());
        lastDrift.remove(p.getUniqueId());
    }

    private String text(String key, TagResolver... v) {
        return PlainTextComponentSerializer.plainText().serialize(game.msg(key, v));
    }

    private static TagResolver ph(String k, String v) {
        return RaceGame.ph(k, v);
    }

    // ------------------------------------------------------------------ what is on it

    /** Opens it; {@code at}: the track to start on (null: where they were). */
    void show(Player p, RaceWorld.Track at) {
        Map<String, Item> items = new LinkedHashMap<>();
        List<Tab> tabs = new ArrayList<>();
        boolean alone = Bukkit.getOnlinePlayers().size() <= 1;
        List<Card> solo = drifts(p, items), together = togethers(p, items);
        tabs.add(new Tab("race", text("race-cards-race"), true, text(alone ? "race-cards-race-alone" : "race-cards-race-note"), races(p, items)));
        if (!together.isEmpty()) tabs.add(new Tab("together", text("race-cards-drift"), true, text(alone ? "race-cards-together-alone" : "race-cards-together-note"), together));
        tabs.add(new Tab("trial", text("race-cards-trial"), false, text("race-cards-trial-note"), trials(p, items)));
        if (!solo.isEmpty()) tabs.add(new Tab("drift", text("race-cards-drift"), false,
                text(plugin.hints().seen(p, "drift-step-1") ? "race-cards-drift-note" : "race-cards-drift-new"), solo));
        List<Card> practice = practice(p, items);
        if (!practice.isEmpty()) tabs.add(new Tab("practice", text("race-cards-practice"), false, text("race-cards-practice-note"), practice));
        String tab = at != null ? practice(at) ? "practice" : at.drift() ? "drift" : lastTab.getOrDefault(p.getUniqueId(), "race")
                : game.forming() != null ? "race"
                : sorted(RaceWorld.Track::drift).stream().anyMatch(t -> !there(t).isEmpty()) ? "together"
                : lastTab.getOrDefault(p.getUniqueId(), RaceMenuPlan.trialFirst(Bukkit.getOnlinePlayers().size(), false) ? "trial" : "race");
        int shown = 0;
        for (int i = 0; i < tabs.size(); i++) if (tabs.get(i).id.equals(tab)) shown = i;
        int mine = ++seq, start = shown;
        RaceWorld.Track usual = menus.quickTrack(p);
        open.put(p.getUniqueId(), new Open(mine, tabs));
        List<String> order = List.copyOf(items.keySet());
        plugin.qolNet().send(p, o -> {
            o.writeByte(MSG);
            o.writeByte(2);
            o.writeInt(mine);
            o.writeUTF(text("race-menu-title"));
            o.writeUTF(text("race-cards-others"));
            o.writeUTF(text("race-cards-solo"));
            o.writeByte(start);
            o.writeShort(items.size());
            for (Item i : items.values()) {
                o.writeUTF(i.id);
                o.writeUTF(i.label);
                o.writeUTF(i.line);
                o.writeByte(i.bars == null ? 0 : i.bars.speed());
                o.writeByte(i.bars == null ? 0 : i.bars.grip());
                o.writeByte(i.bars == null ? 0 : i.bars.accel());
            }
            o.writeByte(tabs.size());
            for (Tab t : tabs) {
                o.writeUTF(t.id);
                o.writeUTF(t.label);
                o.writeByte(t.others ? 1 : 0);
                o.writeUTF(t.note);
                int first = 0;
                // no map asked for and none driven yet ("again", "quick" would be the first card): the usual one, not the first of the row
                RaceWorld.Track on = at != null ? at : t.id.equals("trial") && !t.cards.isEmpty() && !t.cards.get(0).id.equals("again") ? usual : null;
                if (on != null) for (int i = 0; i < t.cards.size(); i++) if (t.cards.get(i).id.equals(on.id)) first = i;
                o.writeByte(first);
                o.writeShort(t.cards.size());
                for (Card c : t.cards) write(o, c, order);
            }
        });
        Map<String, Object> log = new LinkedHashMap<>();
        for (Tab t : tabs) log.put(t.id, t.cards.stream().map(Card::id).toList());
        plugin.testHooks().log("SMPRACE", Map.of("event", "cards", "player", p.getName(), "seq", mine, "tab", tabs.get(shown).id, "tabs", log,
                "notes", tabs.stream().flatMap(t -> t.cards.stream()).flatMap(c -> c.notes.stream()).filter(n -> !n.isEmpty()).toList(),
                "items", items.values().stream().collect(java.util.stream.Collectors.toMap(Item::id, Item::line))));
    }

    private static void write(DataOutputStream o, Card c, List<String> order) throws IOException {
        o.writeUTF(c.id);
        o.writeUTF(c.title);
        o.writeUTF(c.line);
        o.writeUTF(c.second);
        o.writeUTF(c.badge);
        o.writeUTF(c.picture);
        o.writeUTF(c.button);
        o.writeByte(c.flags);
        o.writeByte(c.first);
        o.writeShort(c.items.size());
        for (int i = 0; i < c.items.size(); i++) {
            o.writeShort(order.indexOf(c.items.get(i)));
            o.writeUTF(c.notes.get(i));
        }
    }

    private String car(Map<String, Item> items, String car) {
        String id = "car:" + car;
        items.computeIfAbsent(id, k -> new Item(id, game.carName(car), carClass(car), menus.bars().get(car)));
        return id;
    }

    /** The car's class as the menus write it; a car that is in no class race (race.one-make-only) says so. */
    private String carClass(String car) {
        String cls = racing.classOf().get(car);
        return cls == null ? text("race-menu-car-no-class", ph("kind", "")) : cls;
    }

    private List<RaceWorld.Track> sorted(java.util.function.Predicate<RaceWorld.Track> which) {
        return game.world.tracks().values().stream().filter(t -> t.ready && which.test(t))
                .sorted(Comparator.comparingInt((RaceWorld.Track t) -> t.card.order()).thenComparing(t -> t.id)).toList();
    }

    /** "1.2 km · ●●○": blocks are metres. */
    private String line(RaceWorld.Track t) {
        String dots = t.card.dots(), km = text(t.circuit() ? "race-cards-circuit" : "race-cards-sprint",
                ph("km", String.format(Locale.ROOT, "%.1f", t.built.length / 1000)), ph("laps", Integer.toString(t.built.spec.laps)));
        return dots.isEmpty() ? km : km + " · " + dots;
    }

    private List<Card> races(Player p, Map<String, Item> items) {
        List<Card> out = new ArrayList<>();
        RaceGame.Race forming = game.forming();
        RaceWorld.Track quick = forming != null ? forming.track : menus.quickRaceTrack(p);
        if (quick != null) {
            String car = forming == null ? game.oneMake(quick) : forming.car;
            out.add(new Card("quick", text(forming != null ? "race-cards-join-title" : "race-cards-quick"), quick.name,
                    car == null ? text("race-cards-class", ph("class", forming.cls)) : RaceGame.carFull(car),
                    forming == null ? "" : waiting(forming), quick.id, forming != null ? joins(forming) : text("race-cards-start"), forming != null ? LIVE : 0,
                    List.of(), List.of(), 0, (pl, item) -> menus.quickRace(pl)));
        }
        for (RaceWorld.Track t : sorted(t -> !t.proving())) {
            RaceGame.Race here = null;
            for (RaceGame.Race r : game.races) if (r.track == t && r.s.phase() != RaceSession.Phase.CLOSED) here = r;
            Records.Best pb = racing.records().personalOnTrack(t.id, p.getUniqueId().toString());
            String best = best(pb);
            if (here != null && here.s.phase() != RaceSession.Phase.FORMING) {
                out.add(new Card(t.id, t.name, line(t), best, text("race-cards-racing", ph("n", Integer.toString(here.s.drivers().size()))), t.id, "", LOCKED,
                        List.of(), List.of(), 0, (pl, item) -> { }));
                continue;
            }
            List<String> row = new ArrayList<>();
            if (here != null) {
                RaceGame.Race h = here;
                if (h.car == null) for (String c : game.classCars(h.cls)) if (game.carsFor(t).contains(c)) row.add(car(items, c));
                out.add(new Card(t.id, t.name, line(t), best, waiting(h), t.id, joins(h), LIVE, row, blanks(row), 0,
                        (pl, item) -> {
                            if (h.car != null) game.join(pl, h, h.car);
                            else if (item.startsWith("car:")) game.join(pl, h, item.substring(4));
                        }));
                continue;
            }
            String one = "one:" + game.oneMake(t);
            items.computeIfAbsent(one, k -> new Item(one, game.carName(game.oneMake(t)), text("race-cards-everyone"), menus.bars().get(game.oneMake(t))));
            row.add(one);
            for (String cls : game.classesFor(t)) {
                String id = "class:" + cls;
                items.computeIfAbsent(id, k -> new Item(id, text("race-cards-class", ph("class", cls)), text("race-cards-own-car"), null));
                row.add(id);
            }
            out.add(new Card(t.id, t.name, line(t), best, "", t.id, text("race-cards-start"), 0, row, blanks(row), 0, (pl, item) -> {
                if (item.startsWith("class:")) {
                    menus.cars(pl, t, item.substring(6));
                    return;
                }
                RaceGame.Race r = game.open(pl, t, game.oneMake(t), null);
                if (r != null) game.join(pl, r, game.oneMake(t));
            }));
        }
        return out;
    }

    private String joins(RaceGame.Race r) {
        return text("race-cards-join", ph("n", waiting(r)));
    }

    private String waiting(RaceGame.Race r) {
        return text("race-cards-waiting", ph("n", Integer.toString(r.s.drivers().size())));
    }

    private String best(Records.Best b) {
        return b == null ? "" : text("race-cards-best", ph("t", LapTime.format(b.lap())));
    }

    private static List<String> blanks(List<String> row) {
        return row.stream().map(x -> "").toList();
    }

    private List<Card> trials(Player p, Map<String, Item> items) {
        List<Card> out = new ArrayList<>();
        String[] last = racing.lastTrial(p);
        RaceWorld.Track lt = last == null ? null : game.world.track(last[0]);
        if (lt != null && lt.ready && !lt.proving() && game.carsFor(lt).contains(last[1])) out.add(again(lt, last[1]));
        String uuid = p.getUniqueId().toString();
        for (RaceWorld.Track t : sorted(t -> !t.drift() && !t.proving())) {
            List<String> row = new ArrayList<>(), notes = new ArrayList<>();
            int first = 0;
            String start = lt != null ? last[1] : game.oneMake(t);
            for (String c : game.carsFor(t)) {
                if (c.equals(start)) first = row.size();
                row.add(car(items, c));
                Records.Best pb = racing.records().personal(t.id, c, uuid);
                Medals.Medal medal = game.medal(t, c, p.getUniqueId());
                notes.add(pb == null ? medal == Medals.Medal.NONE ? "" : text("race-cards-medal-kept", ph("medal", RaceGame.medalWord(medal))) : medal == Medals.Medal.NONE ? LapTime.format(pb.lap())
                        : text("race-cards-medal", ph("t", LapTime.format(pb.lap())), ph("medal", RaceGame.medalWord(medal))));
            }
            out.add(new Card(t.id, t.name, line(t), best(racing.records().personalOnTrack(t.id, uuid)), "", t.id, text("race-cards-drive-solo"), 0,
                    row, notes, first, (pl, item) -> drive(pl, t, item)));
        }
        return out;
    }

    private List<Card> drifts(Player p, Map<String, Item> items) {
        List<Card> out = new ArrayList<>();
        String[] last = lastDrift.get(p.getUniqueId());
        RaceWorld.Track lt = last == null ? null : game.world.track(last[0]);
        if (lt != null && lt.ready && !practice(lt) && game.carsFor(lt).contains(last[1])) out.add(again(lt, last[1]));
        String uuid = p.getUniqueId().toString();
        for (RaceWorld.Track t : sorted(t -> t.drift() && !practice(t))) {
            List<String> row = new ArrayList<>(), notes = new ArrayList<>();
            int first = 0;
            String start = lt != null ? last[1] : game.oneMake(t);
            for (String c : game.carsFor(t)) {
                if (c.equals(start)) first = row.size();
                row.add(car(items, c));
                var mine = game.drift.records().personal(t.id, c, uuid);
                notes.add(mine == null ? "" : DriftRuns.number(mine.points()));
            }
            var mine = game.drift.records().board(t.id).stream().filter(b -> b.uuid().equals(uuid)).findFirst().orElse(null);
            String second = lt != null && game.leftOut(t, last[1]) ? text("race-cards-left-out", ph("car", game.carName(last[1])))
                    : mine == null ? t.card.blurb() : text("race-cards-best", ph("t", DriftRuns.number(mine.points())));
            out.add(new Card(t.id, t.name, driftLine(t), second, "", t.id, text("race-cards-drift-solo"), 0,
                    row, notes, first, (pl, item) -> drive(pl, t, item)));
        }
        return out;
    }

    /** Who is on the shared copy of a drift map now. */
    private List<String> there(RaceWorld.Track t) {
        return game.together.there(t.id).stream().map(DriftTogether.There::name).toList();
    }

    /** Nothing ends or counts there: a place to try things out. */
    private static boolean practice(RaceWorld.Track t) {
        return t.proving() && (!t.drift() || DriftRuns.practice(t));
    }

    /** "finish in 1:10 · ●○○"; "1:10-1:20" when it depends on the car. */
    private String driftLine(RaceWorld.Track t) {
        String dots = t.card.dots();
        var limits = game.carsFor(t).stream().mapToDouble(c -> game.drift.limit(t, c)).filter(s -> !Double.isNaN(s)).summaryStatistics();
        if (limits.getCount() == 0) return line(t);
        String from = DriftRuns.clock(limits.getMin()), to = DriftRuns.clock(limits.getMax());
        String in = text("race-cards-drift-line", ph("t", from.equals(to) ? from : from + "-" + to));
        return dots.isEmpty() ? in : in + " · " + dots;
    }

    private List<Card> practice(Player p, Map<String, Item> items) {
        List<Card> out = new ArrayList<>();
        String[] last = lastDrift.get(p.getUniqueId());
        List<RaceWorld.Track> maps = new ArrayList<>(sorted(RaceCards::practice));
        maps.sort(Comparator.comparing(t -> !t.drift()));
        for (RaceWorld.Track t : maps) {
            List<String> row = game.carsFor(t).stream().map(c -> car(items, c)).toList();
            int first = Math.max(0, row.indexOf("car:" + (last != null ? last[1] : game.oneMake(t))));
            out.add(new Card(t.id, t.name, t.card.blurb(), text("race-cards-practice-card"), "", t.id, text("race-cards-practice-solo"), 0, row, blanks(row), first,
                    (pl, item) -> drive(pl, t, item)));
        }
        return out;
    }

    /** The drift maps everybody drives together: those with somebody on them first, The Lot (practice, no records) after the others. */
    private List<Card> togethers(Player p, Map<String, Item> items) {
        List<Card> out = new ArrayList<>();
        String[] last = lastDrift.get(p.getUniqueId());
        List<RaceWorld.Track> maps = new ArrayList<>(sorted(RaceGame::shared));
        maps.sort(Comparator.comparingInt((RaceWorld.Track t) -> -there(t).size()).thenComparing(t -> practice(t)));
        for (RaceWorld.Track t : maps) {
            List<String> row = new ArrayList<>(), who = there(t);
            int first = 0;
            String start = last != null ? last[1] : game.oneMake(t);
            for (String c : game.carsFor(t)) {
                if (c.equals(start)) first = row.size();
                row.add(car(items, c));
            }
            String n = text("race-cards-there", ph("n", Integer.toString(who.size())));
            if (game.together.full(t.id) && !who.contains(p.getName())) {
                out.add(new Card(t.id, t.name, text("race-cards-full", ph("n", Integer.toString(who.size()))), FontWidth.names(who, NAMES), n, t.id, "", LOCKED, List.of(), List.of(), 0, (pl, item) -> { }));
                continue;
            }
            String nobody = last != null && game.leftOut(t, last[1]) ? text("race-cards-left-out", ph("car", game.carName(last[1]))) : text("race-cards-nobody");
            out.add(new Card(t.id, t.name, practice(t) ? text("race-cards-practice-together") : driftLine(t), who.isEmpty() ? nobody : FontWidth.names(who, NAMES),
                    who.isEmpty() ? "" : n, t.id, who.isEmpty() ? text("race-cards-together-open") : text("race-cards-join", ph("n", n)), who.isEmpty() ? 0 : LIVE,
                    row, blanks(row), first, (pl, item) -> {
                        if (!item.startsWith("car:")) return;
                        String car = item.substring(4), had = drove(pl, t, car);
                        if (game.together(pl, t, car)) game.tellLeftOut(pl, t, had, car);
                    }));
        }
        return out;
    }

    /** The first card of a mode they have been in: the same map and car again, one press. */
    private Card again(RaceWorld.Track t, String car) {
        return new Card("again", text("race-cards-again"), t.name, RaceGame.carFull(car), "", t.id, text("race-cards-drive-solo"), 0, List.of(), List.of(), 0,
                (pl, item) -> drive(pl, t, "car:" + car));
    }

    private void drive(Player p, RaceWorld.Track t, String item) {
        if (!item.startsWith("car:")) return;
        String car = item.substring(4);
        if (t.drift()) game.tellLeftOut(p, t, drove(p, t, car), car);
        game.trial(p, t, car);
    }

    /** Remembers the map and car they pick; the car they had before that, or null. */
    private String drove(Player p, RaceWorld.Track t, String car) {
        String[] had = lastDrift.put(p.getUniqueId(), new String[] {t.id, car});
        return had == null ? null : had[1];
    }

    // ------------------------------------------------------------------ the answer

    /** The button was pressed (also the test hook): false when that isn't on their screen. */
    boolean picked(Player p, int s, String what) {
        Open o = open.get(p.getUniqueId());
        if (o == null || o.seq != s || !p.isOnline() || !on()) return false;
        String[] v = what.split("\\|", -1);
        if (v.length != 3) return false;
        for (Tab t : o.tabs) {
            if (!t.id.equals(v[0])) continue;
            for (Card c : t.cards) {
                if (!c.id.equals(v[1]) || c.button.isEmpty() || !(c.items.isEmpty() ? v[2].isEmpty() : c.items.contains(v[2]))) continue;
                open.remove(p.getUniqueId());
                lastTab.put(p.getUniqueId(), t.id);
                plugin.testHooks().log("SMPRACE", Map.of("event", "choose", "player", p.getName(), "kind", "cards", "button", what));
                c.action.accept(p, v[2]);
                return true;
            }
        }
        return false;
    }
}
