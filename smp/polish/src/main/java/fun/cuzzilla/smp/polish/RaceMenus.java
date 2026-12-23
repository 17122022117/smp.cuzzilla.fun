package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.race.CarBars;
import fun.cuzzilla.smp.polish.core.race.LapTime;
import fun.cuzzilla.smp.polish.core.race.Medals;
import fun.cuzzilla.smp.polish.core.race.RaceSession;
import fun.cuzzilla.smp.polish.core.race.RaceVote;
import fun.cuzzilla.smp.polish.core.race.Records;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/**
 * Every racing screen (docs/RACING-PLAN.md § Car selection, § Car-game review "Lazy flow", "Restart loop", "Phones"):
 * the lobby menu (the hotbar item) with "Quick race" and "Time trial (last track)" on top, one click from the lobby to
 * sitting in the car; a track's modes; the car list with class, 1-5 bars, best time and medals; the car menu (R, or
 * the touch / gamepad car button) with restart lap and reset first; the race-again vote. Nothing here needs chat or a
 * key a phone doesn't have.
 */
final class RaceMenus {
    /** A racing screen: nothing can be taken out; a click on a slot with an action runs it. */
    static final class Screen implements InventoryHolder {
        Inventory inv;
        final String kind;
        final Map<Integer, Consumer<Player>> act = new HashMap<>();

        Screen(String kind) {
            this.kind = kind;
        }

        @Override
        public Inventory getInventory() {
            return inv;
        }
    }

    private final SmpPolish plugin;
    private final Racing racing;
    private final RaceGame game;
    private Map<String, CarBars.Bars> bars;

    RaceMenus(SmpPolish plugin, Racing racing, RaceGame game) {
        this.plugin = plugin;
        this.racing = racing;
        this.game = game;
    }

    private Component m(String key, TagResolver... v) {
        return game.msg(key, v).decoration(TextDecoration.ITALIC, false);
    }

    private static TagResolver ph(String k, String v) {
        return RaceGame.ph(k, v);
    }

    private static ItemStack item(Material mat, Component name, List<Component> lore) {
        ItemStack it = new ItemStack(mat);
        ItemMeta meta = it.getItemMeta();
        meta.displayName(name.decoration(TextDecoration.ITALIC, false));
        List<Component> l = new ArrayList<>();
        for (Component c : lore) l.add(c.decoration(TextDecoration.ITALIC, false));
        meta.lore(l);
        meta.addItemFlags(ItemFlag.values());
        it.setItemMeta(meta);
        return it;
    }

    private Screen screen(String kind, int size, Component title) {
        Screen s = new Screen(kind);
        s.inv = Bukkit.createInventory(s, size, title);
        return s;
    }

    private void set(Screen s, int slot, ItemStack it, Consumer<Player> action) {
        s.inv.setItem(slot, it);
        if (action != null) s.act.put(slot, action);
    }

    private void open(Player p, Screen s) {
        p.openInventory(s.inv);
        plugin.testHooks().log("SMPRACE", Map.of("event", "screen", "player", p.getName(), "kind", s.kind,
                "slots", s.act.keySet().stream().sorted().toList()));
    }

    /** A click in a racing screen (Racing cancels every click there): run the slot's action, after closing it. */
    void click(Player p, Screen s, int slot) {
        Consumer<Player> a = s.act.get(slot);
        if (a == null) return;
        p.closeInventory();
        a.accept(p);
    }

    // ------------------------------------------------------------------ the lobby menu

    private RaceWorld.Track quickTrack(Player p) {
        RaceWorld.Track t = game.world.track(racing.pickedTrack(p));
        if (t != null && t.ready && !t.proving()) return t;
        for (RaceWorld.Track x : game.world.tracks().values()) if (x.ready && x.circuit()) return x;
        for (RaceWorld.Track x : game.world.tracks().values()) if (x.ready && !x.proving()) return x;
        return null;
    }

    void lobby(Player p) {
        Screen s = screen("lobby", 54, m("race-menu-title"));
        boolean any = game.world.tracks().values().stream().anyMatch(t -> t.ready);
        if (!any) {
            set(s, 22, item(Material.BARRIER, m(game.world.tracks().isEmpty() ? "race-menu-no-tracks" : "race-menu-building"), List.of()), null);
            open(p, s);
            return;
        }
        // quick race: join the forming race, else open one on the last track in its one-make car
        RaceGame.Race forming = game.forming();
        RaceWorld.Track qt = forming != null ? forming.track : quickTrack(p);
        if (qt != null) {
            List<Component> lore = new ArrayList<>();
            if (forming != null) {
                lore.add(m("race-menu-quick-join", ph("track", forming.track.name), ph("n", Integer.toString(forming.s.drivers().size())),
                        ph("max", Integer.toString(forming.s.rules().maxPlayers())), ph("s", Long.toString((long) Math.ceil(forming.s.formingLeft(game.now()))))));
                lore.add(m("race-menu-car", ph("car", game.carName(forming.car != null ? forming.car : firstOf(game.classCars(forming.cls))))));
            } else {
                lore.add(m("race-menu-quick-open", ph("track", qt.name)));
                lore.add(m("race-menu-car", ph("car", game.carName(game.oneMake(qt)))));
            }
            lore.add(m("race-menu-one-click"));
            set(s, 11, item(Material.FIREWORK_ROCKET, m("race-menu-quick"), lore), this::quickRace);
        }
        // time trial on the last track, in the last car
        String[] last = racing.lastTrial(p);
        RaceWorld.Track tt = last == null ? null : game.world.track(last[0]);
        if (tt == null || !tt.ready || tt.proving()) tt = quickTrack(p);
        if (tt != null) {
            String car = last != null && tt.id.equals(last[0]) && game.carsFor(tt).contains(last[1]) ? last[1] : game.oneMake(tt);
            RaceWorld.Track ft = tt;
            List<Component> lore = new ArrayList<>(bestLines(p, tt, car));
            lore.add(m("race-menu-one-click"));
            set(s, 13, item(Material.CLOCK, m("race-menu-trial-last", ph("track", tt.name), ph("car", game.carName(car))), lore),
                    pl -> game.trial(pl, ft, car));
        }
        // the proving ground
        for (RaceWorld.Track t : game.world.tracks().values()) {
            if (!t.proving() || !t.ready) continue;
            set(s, 15, item(Material.SPYGLASS, m("race-menu-proving"), List.of(m("race-menu-proving-lore"))), pl -> cars(pl, t, null));
        }
        // every track
        int slot = 28;
        for (RaceWorld.Track t : game.world.tracks().values()) {
            if (t.proving() || slot > 34) continue;
            List<Component> lore = new ArrayList<>();
            lore.add(m(t.circuit() ? "race-menu-track-circuit" : "race-menu-track-sprint", ph("len", Long.toString(Math.round(t.built.length))),
                    ph("laps", Integer.toString(t.built.spec.laps))));
            Records.Best pb = racing.records().personalOnTrack(t.id, p.getUniqueId().toString());
            lore.add(m("race-menu-track-best", ph("t", pb == null ? "-" : LapTime.format(pb.lap()))));
            for (RaceGame.Race r : game.races)
                if (r.track == t && r.s.phase() != RaceSession.Phase.CLOSED)
                    lore.add(m(r.s.phase() == RaceSession.Phase.FORMING ? "race-menu-track-forming" : "race-menu-track-racing",
                            ph("n", Integer.toString(r.s.drivers().size()))));
            if (!t.ready) lore.add(m("race-menu-building"));
            set(s, slot++, item(t.circuit() ? Material.FILLED_MAP : Material.MAP, m("race-menu-track", ph("track", t.name)), lore),
                    t.ready ? pl -> track(pl, t) : null);
        }
        set(s, 49, item(Material.OAK_DOOR, m("race-menu-close"), List.of()), pl -> { });
        open(p, s);
        plugin.hints().offerAfterScreen(p, "race-menu");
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
        RaceWorld.Track t = quickTrack(p);
        if (t == null) return;
        String car = game.oneMake(t);
        RaceGame.Race r = game.open(p, t, car, null);
        if (r != null) game.join(p, r, car);
    }

    /** One track: time trial, a one-make race, class races (or join the race forming there). */
    void track(Player p, RaceWorld.Track t) {
        Screen s = screen("track", 27, m("race-menu-track-title", ph("track", t.name)));
        set(s, 10, item(Material.CLOCK, m("race-menu-trial"), List.of(m("race-menu-trial-lore"))), pl -> cars(pl, t, null));
        RaceGame.Race here = null;
        for (RaceGame.Race r : game.races) if (r.track == t && r.s.phase() != RaceSession.Phase.CLOSED) here = r;
        if (here != null && here.s.phase() == RaceSession.Phase.FORMING) {
            RaceGame.Race h = here;
            List<Component> lore = List.of(m("race-menu-join-lore", ph("n", Integer.toString(h.s.drivers().size())),
                    ph("max", Integer.toString(h.s.rules().maxPlayers()))),
                    m("race-menu-car", ph("car", h.car != null ? game.carName(h.car) : h.cls)));
            set(s, 12, item(Material.FIREWORK_ROCKET, m("race-menu-join"), lore),
                    pl -> { if (h.car != null) game.join(pl, h, h.car); else cars(pl, t, h.cls); });
        } else if (here != null) {
            set(s, 12, item(Material.BARRIER, m("race-menu-busy"), List.of()), null);
        } else {
            String car = game.oneMake(t);
            set(s, 12, item(Material.FIREWORK_ROCKET, m("race-menu-race-one-make"), List.of(m("race-menu-car", ph("car", game.carName(car))),
                    m("race-menu-laps", ph("laps", Integer.toString(t.circuit() ? t.built.spec.laps : 1))))), pl -> {
                RaceGame.Race r = game.open(pl, t, car, null);
                if (r != null) game.join(pl, r, car);
            });
            int slot = 14;
            for (String cls : game.classesFor(t)) {
                if (slot > 16) break;
                set(s, slot++, item(Material.MINECART, m("race-menu-race-class", ph("class", cls)),
                        List.of(m("race-menu-class-cars", ph("cars", String.join(", ", game.classCars(cls).stream().map(game::carName).toList()))))),
                        pl -> cars(pl, t, cls));
            }
        }
        set(s, 22, item(Material.ARROW, m("race-menu-back"), List.of()), this::lobby);
        open(p, s);
    }

    private Map<String, CarBars.Bars> bars() {
        if (bars == null) {
            bars = Map.of();
            for (RaceWorld.Track t : game.world.tracks().values()) if (t.proving()) bars = CarBars.of(t.ref.numbers);
        }
        return bars;
    }

    /** The cars for a time trial ({@code cls} null) or a class race on this track. */
    void cars(Player p, RaceWorld.Track t, String cls) {
        Screen s = screen("cars", 54, m(cls == null ? "race-menu-cars-title" : "race-menu-cars-class-title", ph("track", t.name),
                ph("class", cls == null ? "" : cls)));
        List<String> list = new ArrayList<>(game.carsFor(t));
        if (cls != null) list.retainAll(game.classCars(cls));
        Map<String, String> classOf = racing.classOf();
        int slot = 10;
        for (String car : list) {
            if (slot % 9 == 8) slot += 2;
            if (slot > 43) break;
            List<Component> lore = new ArrayList<>();
            lore.add(m("race-menu-car-class", ph("class", String.valueOf(classOf.get(car)))));
            CarBars.Bars b = bars().get(car);
            if (b != null) {
                lore.add(m("race-menu-bar-speed", ph("bar", CarBars.text(b.speed()))));
                lore.add(m("race-menu-bar-grip", ph("bar", CarBars.text(b.grip()))));
                lore.add(m("race-menu-bar-accel", ph("bar", CarBars.text(b.accel()))));
            }
            if (!t.proving()) lore.addAll(bestLines(p, t, car));
            String c = car;
            set(s, slot++, item(Material.MINECART, m("race-menu-car-name", ph("car", game.carName(car))), lore), pl -> {
                if (cls == null) {
                    game.trial(pl, t, c);
                    return;
                }
                RaceGame.Race r = game.open(pl, t, null, cls);
                if (r != null) game.join(pl, r, c);
            });
        }
        set(s, 49, item(Material.ARROW, m("race-menu-back"), List.of()), pl -> { if (t.proving()) lobby(pl); else track(pl, t); });
        open(p, s);
    }

    /** Best, medal and the next medal's time for this player on this track in this car. */
    private List<Component> bestLines(Player p, RaceWorld.Track t, String car) {
        List<Component> lore = new ArrayList<>();
        Records.Best pb = racing.records().personal(t.id, car, p.getUniqueId().toString());
        lore.add(m("race-menu-best", ph("t", pb == null ? "-" : LapTime.format(pb.lap()))));
        var ref = t.ref.car(t.built, car);
        if (game.medalsOn() && ref != null) {
            Medals.Medal have = game.medal(t, car, p.getUniqueId());
            if (have != Medals.Medal.NONE) lore.add(m("race-menu-medal-" + RaceGame.medalWord(have)));
            if (have != Medals.Medal.GOLD) {
                Medals.Medal next = Medals.next(have);
                lore.add(m("race-menu-medal-next", ph("medal", RaceGame.medalWord(next)), ph("t", LapTime.format(game.medals().target(next, ref.lap())))));
            }
        }
        Records.Best rec = racing.records().carRecord(t.id, car);
        if (rec != null) lore.add(m("race-menu-record", ph("t", LapTime.format(rec.lap())), ph("who", rec.name())));
        return lore;
    }

    // ------------------------------------------------------------------ in the car

    /** The car menu (R, or the touch / gamepad car button): restart and reset first. */
    void carMenu(Player p, RaceRun r) {
        Screen s = screen("car", 27, m("race-car-menu-title", ph("track", r.track.name)));
        switch (r.mode) {
            case TRIAL -> {
                if (r.track.circuit())
                    set(s, 10, item(Material.FEATHER, m("race-car-restart-flying"), List.of(m("race-car-restart-flying-lore"))), pl -> game.restart(r, false));
                set(s, 11, item(Material.REPEATER, m("race-car-restart-standing"), List.of(m("race-car-restart-standing-lore"))), pl -> game.restart(r, true));
                set(s, 12, item(Material.ENDER_PEARL, m("race-car-reset"), List.of(m("race-car-reset-lore-trial"))), pl -> game.requestReset(r, "menu"));
                set(s, 14, item(Material.MINECART, m("race-car-change"), List.of()), pl -> cars(pl, r.track, null));
                set(s, 15, item(Material.COMPASS, m("race-car-other-track"), List.of()), this::lobby);
                set(s, 16, item(Material.OAK_DOOR, m("race-car-lobby"), List.of()), pl -> game.end(r, true));
            }
            case PROVING -> {
                set(s, 10, item(Material.REPEATER, m("race-car-drag"), List.of(m("race-car-drag-lore"))), pl -> game.provingPlace(r, false));
                set(s, 11, item(Material.RED_CONCRETE, m("race-car-braking"), List.of(m("race-car-braking-lore"))), pl -> game.provingPlace(r, true));
                set(s, 12, item(Material.ENDER_PEARL, m("race-car-reset"), List.of()), pl -> game.requestReset(r, "menu"));
                set(s, 14, item(Material.MINECART, m("race-car-change"), List.of()), pl -> cars(pl, r.track, null));
                set(s, 16, item(Material.OAK_DOOR, m("race-car-lobby"), List.of()), pl -> game.end(r, true));
            }
            case RACE -> {
                RaceGame.Race race = game.race(r);
                RaceSession.Phase ph = race == null ? RaceSession.Phase.CLOSED : race.s.phase();
                RaceSession.Driver d = race == null ? null : race.s.driver(r.id.toString());
                if (ph == RaceSession.Phase.FORMING && d != null) {
                    set(s, 11, item(d.ready ? Material.LIME_DYE : Material.GRAY_DYE, m(d.ready ? "race-car-unready" : "race-car-ready"),
                            List.of(m("race-car-ready-lore"))), game::ready);
                    set(s, 15, item(Material.OAK_DOOR, m("race-car-leave-race"), List.of()), pl -> game.leaveRace(pl, race));
                } else if (ph == RaceSession.Phase.RESULTS) {
                    voteItems(s);
                } else {
                    boolean canReset = ph == RaceSession.Phase.RACING && d != null && !d.finished && !d.dnf;
                    if (canReset) set(s, 11, item(Material.ENDER_PEARL, m("race-car-reset"), List.of(m("race-car-reset-lore-race"))),
                            pl -> game.requestReset(r, "menu"));
                    set(s, 15, item(Material.OAK_DOOR, m(d != null && (d.finished || d.dnf) ? "race-car-lobby" : "race-car-retire"),
                            List.of()), pl -> game.end(r, true));
                }
            }
        }
        open(p, s);
    }

    private void voteItems(Screen s) {
        set(s, 11, item(Material.FIREWORK_ROCKET, m("race-vote-same"), List.of()), pl -> game.vote(pl, RaceVote.Choice.SAME));
        set(s, 13, item(Material.COMPASS, m("race-vote-next"), List.of()), pl -> game.vote(pl, RaceVote.Choice.NEXT));
        set(s, 15, item(Material.OAK_DOOR, m("race-car-lobby"), List.of()), pl -> {
            RaceRun r = game.run(pl);
            if (r != null) game.end(r, true);
        });
    }

    /** After the results: race again on the same track or the next one (or back to the lobby). */
    void vote(Player p) {
        Screen s = screen("vote", 27, m("race-vote-title"));
        voteItems(s);
        open(p, s);
    }
}
