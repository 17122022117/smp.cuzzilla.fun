package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.cars.net.CarView;
import fun.cuzzilla.smp.cars.physics.CarInput;
import fun.cuzzilla.smp.cars.physics.CarSpec;
import fun.cuzzilla.smp.cars.physics.CarState;
import fun.cuzzilla.smp.cars.physics.Quat;
import fun.cuzzilla.smp.cars.physics.Vec3;
import fun.cuzzilla.smp.polish.core.race.BuiltTrack;
import fun.cuzzilla.smp.polish.core.race.Gaps;
import fun.cuzzilla.smp.polish.core.race.Instances;
import fun.cuzzilla.smp.polish.core.race.LapTime;
import fun.cuzzilla.smp.polish.core.race.Course;
import fun.cuzzilla.smp.polish.core.race.Limits;
import fun.cuzzilla.smp.polish.core.race.Medals;
import fun.cuzzilla.smp.polish.core.race.Proving;
import fun.cuzzilla.smp.polish.core.race.RaceClock;
import fun.cuzzilla.smp.polish.core.race.RaceSession;
import fun.cuzzilla.smp.polish.core.race.RaceSpec;
import fun.cuzzilla.smp.polish.core.race.RaceStart;
import fun.cuzzilla.smp.polish.core.race.RaceText;
import fun.cuzzilla.smp.polish.core.race.RaceVote;
import fun.cuzzilla.smp.polish.core.race.Records;
import fun.cuzzilla.smp.polish.core.race.ResetPoses;
import fun.cuzzilla.smp.polish.core.race.ResetRules;
import fun.cuzzilla.smp.polish.core.race.Slipstream;
import fun.cuzzilla.smp.polish.core.race.TimeTrial;
import fun.cuzzilla.smp.polish.core.race.Timing;
import fun.cuzzilla.smp.polish.core.race.TrackCourse;
import fun.cuzzilla.smp.polish.core.race.TrackSpec;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;

/**
 * The racing itself (docs/RACING-PLAN.md § Modes, § Timing and penalties, § HUD, § Car-game review): time trials on a
 * private copy of a track, races on copy 0, the proving ground; the server's pose of every race car (CarNet's feed)
 * drives the timing, the track limits, the lap traces, the resets and the HUD. Players only ever click: the race menu,
 * the car menu (R / the touch or pad car button) and sneak twice to retire (RaceMenus).
 */
final class RaceGame {
    final SmpPolish plugin;
    final Racing racing;
    final RaceWorld world;
    final RaceCars cars;
    final RaceMods mods;
    final CarNet net;
    final Instances instances;
    final Map<UUID, RaceRun> runs = new HashMap<>();
    private final Map<CarNet.Body, RaceRun> byCar = new HashMap<>();
    final List<Race> races = new ArrayList<>();
    final Map<UUID, List<Component>> provingLog = new HashMap<>();
    private final Random random = new Random();
    private int ticks;

    /** A race on copy 0 of a track: one-make ({@code car} set) or a class race ({@code cls} set). */
    final class Race {
        final RaceWorld.Track track;
        final String car, cls;
        final RaceSession s;
        final Gaps gaps = new Gaps();
        final Slipstream.Tow tow = cars.tuning().tow();
        final Slipstream wake = new Slipstream(tow);
        final Map<String, RaceRun> runs = new LinkedHashMap<>();
        /** Who drove what (kept when their run ends). */
        final Map<String, String> carOf = new HashMap<>();
        /** Who changed gear by hand in it, if only for a while: their race time carries an "M" like a lap's. */
        final java.util.Set<String> byHand = new java.util.HashSet<>();
        String fastestId;
        double fastest = Double.NaN;
        final List<String> group = new ArrayList<>();
        /** The results table (chat lines without the tag; the vote dialog's body). */
        List<Component> resultLines = List.of();
        /** The grid's release has been announced, stamped on lights out (RaceMods.releaseAt). */
        boolean announced;

        Race(RaceWorld.Track track, String car, String cls, RaceSession s) {
            this.track = track;
            this.car = car;
            this.cls = cls;
            this.s = s;
        }

        boolean running() {
            return s.phase() == RaceSession.Phase.GRID || s.phase() == RaceSession.Phase.LIGHTS || s.phase() == RaceSession.Phase.RACING;
        }
    }

    /** The points on the drift maps. */
    final DriftRuns drift;
    /** Who is on the shared copy (copy 0) of each drift map. */
    final fun.cuzzilla.smp.polish.core.race.DriftTogether together;

    RaceGame(SmpPolish plugin, Racing racing, RaceWorld world, RaceCars cars, RaceMods mods) {
        this.plugin = plugin;
        this.racing = racing;
        this.drift = new DriftRuns(plugin, this, cars);
        cars.onHit = this::hit;
        this.world = world;
        this.cars = cars;
        this.mods = mods;
        this.net = plugin.carNet();
        plugin.qolNet().addFeatures(p -> QolNet.F_HUD);      // clearForTheRoad: only here can a driver's minimap go away
        this.instances = new Instances(Math.max(1, cfg().getInt("instances")));
        this.together = new fun.cuzzilla.smp.polish.core.race.DriftTogether(Math.max(1, cfg().getInt("drift-together.most")),
                cfg().getDouble("drift-together.away"), cfg().getDouble("drift-together.quiet"));
        cars.onMoved = this::moved;
        cars.onContact = (a, b) -> {
            double now = now();
            RaceRun x = byCar.get(a), y = byCar.get(b);
            if (x != null) x.watch.contact(now);
            if (y != null) y.watch.contact(now);
        };
        cars.free = b -> {
            RaceRun r = byCar.get(b);
            if (r == null) return true;
            if (r.ending || !Double.isNaN(r.holdUntil) || !Double.isNaN(r.resetAsked)) return false;
            Race race = r.mode == RaceRun.Mode.RACE ? race(r) : null;
            return race == null || race.s.warmUp() || race.s.phase() == RaceSession.Phase.RACING;
        };
        cars.onReset = (b, why) -> {
            RaceRun r = byCar.get(b);
            // CarNet's own "stuck" (pedal down 1.5 s) is too eager for racing: the review's stuck rule (Watch) decides;
            // below the world is always a reset
            if (r != null && why == RaceCars.Reset.VOID) requestReset(r, "void");
        };
        cars.onSeated = (b, p) -> Bukkit.getScheduler().runTaskLater(plugin, () -> seatedLine(b, p, 0), 2L);
        cars.onLeft = (b, p) -> {
            RaceRun r = byCar.get(b);
            if (r == null || r.ending) return;
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (runs.get(r.id) != r || r.ending) return;
                if (r.mode == RaceRun.Mode.RACE && race(r) != null && race(r).running())
                    plugin.messenger().send(r.player, "race-retired", Messenger.Channel.CHAT);
                end(r, true, leftCar(r.player));
            });
        };
        cars.racing = p -> {
            RaceRun r = runs.get(p.getUniqueId());
            Race race = r == null ? null : race(r);
            if (race == null || !race.running()) return false;
            RaceSession.Driver d = race.s.driver(r.id.toString());
            return d != null && !d.done();
        };
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 1, 1);
        Bukkit.getScheduler().runTaskTimer(plugin, racing::keepDistance, 20 * 60 * 5, 20 * 60 * 5);
        plugin.testHooks().state("race-game", this::testState);
        plugin.testHooks().state("race-do", this::testDo);
        // "race-path <track> <copy> [every]": the centreline in world coordinates (x, y, z, s) for the e2e driver
        plugin.testHooks().state("race-path", a -> {
            String[] v = (a == null ? "" : a).trim().split("\\s+");
            RaceWorld.Track t = v.length >= 2 ? world.track(v[0]) : null;
            if (t == null) return Map.of("error", "race-path <track> <copy> [every]");
            int copy = Integer.parseInt(v[1]);
            double every = v.length >= 3 ? Double.parseDouble(v[2]) : 4;
            int[] o = t.offsets.get(copy);
            List<Object> pts = new ArrayList<>();
            double next = -1e9;
            for (BuiltTrack.Sample smp : t.built.samples) {
                if (smp.s() < next) continue;
                next = smp.s() + every;
                // the run-off on the corner's inside: from where the road ends (all four off) to the barrier, along the
                // normal toward the curvature's centre (left + when curvature > 0); 0, 0 where there's none
                double nx = smp.curvature() >= 0 ? smp.hz() : -smp.hz(), nz = smp.curvature() >= 0 ? -smp.hx() : smp.hx();
                double from = 0, to = 0;
                for (double d = 0.5; d < 40; d += 0.5) {
                    double cx = smp.x() + nx * d, cz = smp.z() + nz * d;
                    if (!t.built.allowed(cx, cz)) break;
                    if (!t.built.onTrack(cx, cz)) {
                        if (from == 0) from = d;
                        to = d;
                    }
                }
                pts.add(List.of(smp.x() + o[0], smp.y() + o[1], smp.z() + o[2], smp.s(), smp.curvature(), from, to));
            }
            return Map.of("points", pts, "length", t.built.length, "circuit", t.circuit());
        });
    }

    /** Test hook "race-do <player> <action> [args]": every menu action without clicking (the e2e drives the flow). */
    private Object testDo(String a) {
        String[] v = (a == null ? "" : a).trim().split("\\s+");
        Player p = v.length >= 2 ? Bukkit.getPlayerExact(v[0]) : null;
        if (p == null) return Map.of("error", "race-do <player> <action> [args]");
        RaceRun r = run(p);
        switch (v[1]) {
            case "trial" -> trial(p, world.track(v[2]), v.length > 3 ? v[3] : oneMake(world.track(v[2])));
            case "together" -> {
                if (!together(p, world.track(v[2]), v.length > 3 ? v[3] : oneMake(world.track(v[2])))) return Map.of("error", "not on it");
            }
            case "quick" -> racing.menus().quickRace(p);
            case "open" -> {
                RaceWorld.Track t = world.track(v[2]);
                String car = v.length > 3 ? v[3] : oneMake(t);
                Race race = open(p, t, car, null, v.length > 4 ? Integer.parseInt(v[4]) : 0);
                if (race != null) join(p, race, car);
            }
            case "ready" -> ready(p);
            case "reset" -> { if (r != null) requestReset(r, "menu"); }
            case "restart" -> { if (r != null) restart(r, v.length > 2 && v[2].equals("standing")); }
            case "menu" -> racing.menus().lobby(p);
            case "carmenu" -> { if (r != null) racing.menus().carMenu(p, r); }
            case "choose" -> {
                if (!racing.menus().choose(p, v[2])) return Map.of("error", "no button " + v[2] + " on " + racing.menus().shown(p));
            }
            case "lobby" -> { if (r != null) end(r, true, "the lobby (test)"); }
            case "flip" -> {                                  // on its roof, where it is
                if (r == null || r.body == null) return Map.of("error", "no car");
                CarView at = r.body.at, to = new CarView();
                double[] q = new double[4];
                fun.cuzzilla.smp.cars.net.M.mul(at.qx, at.qy, at.qz, at.qw, 0, 0, 1, 0, q);
                to.px = at.px;
                to.py = at.py + 1.5;
                to.pz = at.pz;
                to.qx = q[0];
                to.qy = q[1];
                to.qz = q[2];
                to.qw = q[3];
                net.nudge(r.body, to);
            }
            case "vote" -> vote(p, RaceVote.Choice.valueOf(v[2].toUpperCase(Locale.ROOT)));
            default -> {
                return Map.of("error", "unknown action " + v[1]);
            }
        }
        return Map.of("ok", true);
    }

    ConfigurationSection cfg() {
        return plugin.settings().merged().getConfigurationSection("race");
    }

    double now() {
        return plugin.clock().millis() / 1000.0;
    }

    Component msg(String key, TagResolver... v) {
        Component c = plugin.messenger().render(key, Messenger.Channel.ACTIONBAR, v);
        return c == null ? Component.text(key) : c;
    }

    /** As above, in the words for what this player plays with (Messenger.keyFor): for every line that names a key. */
    Component msg(Player p, String key, TagResolver... v) {
        return msg(plugin.messenger().keyFor(p, key), v);
    }

    private void say(Player p, String key, Messenger.Channel ch, TagResolver... v) {
        plugin.messenger().send(p, plugin.messenger().keyFor(p, key), ch, v);
    }

    static TagResolver ph(String k, String v) {
        return Placeholder.unparsed(k, v);
    }

    static TagResolver pc(String k, Component v) {
        return Placeholder.component(k, v);
    }

    RaceRun run(Player p) {
        return runs.get(p.getUniqueId());
    }

    Race race(RaceRun r) {
        for (Race x : races) if (x.runs.get(r.id.toString()) == r) return x;
        return null;
    }

    Race raceOf(Player p) {
        for (Race x : races) if (x.s.driver(p.getUniqueId().toString()) != null && x.s.phase() != RaceSession.Phase.CLOSED) return x;
        return null;
    }

    // ------------------------------------------------------------------ cars and tracks

    /** The cars a track allows, in the classes' order (config race.classes); the proving ground takes every car. */
    List<String> carsFor(RaceWorld.Track t) {
        List<String> out = new ArrayList<>();
        racing.classes().forEach((cls, list) -> {
            for (String c : t.built.spec.classes) if (norm(c).equals(norm(cls))) for (String car : list) if (!out.contains(car)) out.add(car);
        });
        ConfigurationSection only = racing.section("one-make-only");   // in by class, never in a class race
        if (only != null)
            for (String car : only.getKeys(false))
                for (String c : t.built.spec.classes) if (norm(c).equals(norm(String.valueOf(only.getString(car)))) && !out.contains(car)) out.add(car);
        out.removeIf(c -> cars.model(c) == null || leftOut(t, c));
        return out;
    }

    /** A car this drift map doesn't offer, though its class drives there (race.drift-points.maps.&lt;id&gt;.without). */
    boolean leftOut(RaceWorld.Track t, String car) {
        return car != null && t.drift() && DriftRuns.without(plugin.settings().merged(), t.id).contains(car);
    }

    /** Why they sit in another car than the one they had, and which ones this map takes: nothing when it takes that one too. */
    void tellLeftOut(Player p, RaceWorld.Track t, String had, String car) {
        if (!leftOut(t, had) || had.equals(car)) return;
        plugin.messenger().send(p, "race-car-left-out", Messenger.Channel.CHAT, ph("car", carName(had)), ph("other", carName(car)),
                ph("cars", String.join(", ", carsFor(t).stream().map(this::carName).toList())));
    }

    /** Class races a track offers (its classes without one-make and without race.class-races-off), in config order. */
    List<String> classesFor(RaceWorld.Track t) {
        List<String> out = new ArrayList<>();
        List<String> off = cfg().getStringList("class-races-off." + t.id).stream().map(RaceGame::norm).toList();
        for (String cls : racing.classes().keySet())
            for (String c : t.built.spec.classes)
                if (norm(c).equals(norm(cls)) && !out.contains(cls) && !off.contains(norm(cls)) && classCars(cls).size() >= 2) out.add(cls);
        return out;
    }

    static String norm(String c) {
        return c.replace("-", "").toLowerCase(Locale.ROOT);
    }

    /** The track's one-make car (config race.one-make.<track>, else its first car). */
    String oneMake(RaceWorld.Track t) {
        List<String> all = carsFor(t);
        String c = cfg().getString("one-make." + t.id);
        if (c != null && all.contains(c)) return c;
        return all.isEmpty() ? null : all.get(0);
    }

    /** With its kind, where there is room: "Diplomat (sedan)". */
    static String carFull(String car) {
        return fun.cuzzilla.smp.cars.physics.CarNames.full(car);
    }

    String carName(String car) {
        var m = cars.model(car);
        return m == null ? fun.cuzzilla.smp.cars.physics.CarNames.name(car) : m.name();
    }

    /** The layout key records are kept under (docs/RACING-PLAN.md § Car-game review, Records). */
    String layoutKey(RaceWorld.Track t, String car) {
        var m = cars.model(car);
        return RaceSpec.layoutKey(t.built.hash(), m == null ? null : m.spec(), cars.pull(), cars.tuning(), cfg().getInt("balance-version"));
    }

    /** Sets the layout of every track × car (archives boards whose layout changed). Once the tracks are known. */
    void layouts() {
        Records rec = racing.records();
        long now = plugin.clock().millis();
        boolean any = false;
        int old = rec.medalsFromBefore();
        if (old > 0) plugin.getLogger().info("race: " + old + " medals won before they were stored are kept");
        for (RaceWorld.Track t : world.tracks().values()) {
            if (t.proving()) continue;
            for (String car : carsFor(t)) {
                if (rec.layout(t.id, car, layoutKey(t, car), now)) {
                    plugin.getLogger().info("race: " + t.id + " × " + car + ": new layout, the old board is archived");
                    any = true;
                }
            }
        }
        drift.load();
        readMedals();
        racing.save();
        if (any) plugin.getLogger().info("race: archived boards are kept in " + Racing.RECORDS_FILE);
    }

    /** track → car → the medal times as the config has them now. */
    private Map<String, Map<String, Medals.Times>> medalTimes = Map.of();

    /**
     * The medal times (race.medal-times: $SMP_RACE_SHARED, this server's private file, then the shipped ones; a car in none of them:
     * race.medal-ratios), on the start and on `smppolish reload`. Then every best is looked at again: easier times, or medals switched on,
     * give what was driven already its medal; stricter ones take none ({@link Records#earn}).
     */
    void readMedals() {
        var c = plugin.settings().merged();
        var shared = Racing.shared();
        Medals ratios = new Medals(cfg().getDoubleList("medal-ratios"));
        Map<String, Map<String, Medals.Times>> now = new HashMap<>();
        int won = 0;
        for (RaceWorld.Track t : world.tracks().values()) {
            if (t.proving() || t.drift()) continue;
            for (String car : carsFor(t)) {
                String path = "race.medal-times." + t.id + "." + car;
                var key = t.keys.car(t.built, car);
                var ref = t.ref.car(t.built, car);
                double quickest = key == null ? Double.NaN : key.lap(), known = key != null ? quickest : ref != null ? ref.lap() : Double.NaN;
                Medals.Times times = ratios.times(quickest);
                for (ConfigurationSection from : new ConfigurationSection[] {shared, c, c.getDefaults()}) {
                    if (from == null || !from.isList(path)) continue;
                    List<Double> v = from.getDoubleList(path);
                    Medals.Times read = Medals.Times.read(v, known);
                    if (read == null && !v.isEmpty()) {
                        plugin.getLogger().warning("race: " + path + " " + from.getList(path) + " is not used: gold, silver, bronze in seconds, each at least"
                                + " the one before, near the car's lap there" + (known > 0 ? " (" + LapTime.format(known) + ")" : ""));
                        continue;
                    }
                    times = read;       // [] = no medals for this car here
                    break;
                }
                if (times == null) continue;
                now.computeIfAbsent(t.id, k -> new HashMap<>()).put(car, times);
                if (medalsOn()) won += racing.records().earn(t.id, car, times);
            }
        }
        int changed = 0;
        for (var t : now.entrySet())
            for (var e : t.getValue().entrySet()) if (!e.getValue().equals(medalTimes.getOrDefault(t.getKey(), Map.of()).get(e.getKey()))) changed++;
        medalTimes = now;
        plugin.getLogger().info("race: medal times for " + now.values().stream().mapToInt(Map::size).sum() + " cars on " + now.size() + " tracks, "
                + changed + " new or changed; " + won + " medals given for laps driven already");
        if (won > 0) racing.save();
        racing.writeMedalTimes(now);
    }

    boolean medalsOn() {
        return cfg().getBoolean("medals");
    }

    /** This car's medal times on this track; null: none, so no medals. */
    Medals.Times medalTimes(RaceWorld.Track t, String car) {
        return medalTimes.getOrDefault(t.id, Map.of()).get(car);
    }

    /** The medal this player has won on this track in this car. */
    Medals.Medal medal(RaceWorld.Track t, String car, UUID id) {
        if (!medalsOn()) return Medals.Medal.NONE;
        return racing.records().medal(t.id, car, id.toString());
    }

    // ------------------------------------------------------------------ starting a run

    boolean raceCopyFree(RaceWorld.Track t) {
        // (copy 0 of a drift map is everybody's; a server with one copy of each track lends it while nobody is there)
        if (shared(t) && (instances.copies() > 1 || together.count(t.id) > 0)) return false;
        for (Race r : races) if (r.track == t && r.s.phase() != RaceSession.Phase.CLOSED) return false;
        return true;
    }

    /** A drift map: people drive it together on copy 0, or alone on one of the others. The Lot too, where nothing counts either way. */
    static boolean shared(RaceWorld.Track t) {
        return t.drift();
    }

    /** A drift map with a finish, a time limit and a board. */
    static boolean scored(RaceWorld.Track t) {
        return t.drift() && !DriftRuns.practice(t);
    }

    /** What a run there has to keep to, for the first line, or that it is for practice; nothing where there is no time limit. */
    private TagResolver within(RaceWorld.Track t, String car) {
        double s = drift.limit(t, car);
        return pc("within", shared(t) && !scored(t) ? msg("race-enter-no-records") : Double.isNaN(s) ? Component.empty() : msg("race-enter-within", ph("t", DriftRuns.clock(s))));
    }

    /**
     * Drift together (docs/DRIFT-PLAN.md § Drift together): onto the map's shared copy, any time, everybody from the same start in cars
     * that don't touch, each with a run of their own. False: it is full, and told so; they stay where they are.
     */
    boolean together(Player p, RaceWorld.Track t, String chosen) {
        String car = leftOut(t, chosen) ? oneMake(t) : chosen;    // (as in trial())
        if (!t.ready || !shared(t) || car == null || cars.model(car) == null) return false;
        String id = p.getUniqueId().toString();
        RaceRun old = run(p);
        boolean here = old != null && old.together && old.track == t;
        if (!here && together.full(t.id)) {
            plugin.messenger().send(p, "race-together-full", Messenger.Channel.CHAT, ph("track", t.name), ph("n", Integer.toString(together.most())));
            return false;
        }
        Race in = raceOf(p);
        if (in != null) leaveRace(p, in, "went to drift together");
        if (old != null) end(old, false, "went to drift together");
        var joined = together.join(t.id, id, p.getName(), now());
        RaceRun r = spawn(p, t, 0, car, RaceRun.Mode.PROVING, t.world(0, startPose(t)), x -> provingPlace(x, false));
        if (r == null) {
            together.leave(id);
            racing.toLobby(p);
            return false;
        }
        r.together = true;
        tellLeftOut(p, t, chosen, car);
        r.proving = new Proving(t.built);
        int n = together.count(t.id);
        plugin.messenger().send(p, n > 1 ? "race-enter-together" : "race-enter-together-first", Messenger.Channel.CHAT, ph("track", t.name), ph("n", Integer.toString(n - 1)), within(t, car));
        plugin.hints().offer(p, "race-drift-together");
        for (RaceRun o : runs.values())
            if (o != r && o.together && o.track == t && !here)
                plugin.messenger().send(o.player, "race-together-came", Messenger.Channel.ACTIONBAR, ph("who", p.getName()), ph("n", Integer.toString(n)));
        if (joined.tell() && !here)
            for (Player o : Bukkit.getOnlinePlayers())
                if (o != p) plugin.messenger().send(o, "race-together-opened", Messenger.Channel.CHAT, ph("who", p.getName()), ph("track", t.name));
        log("together", p, Map.of("track", t.id, "car", car, "there", n, "told", joined.tell() && !here));
        return true;
    }

    /** Time trial (or the proving ground) on a free copy of the track, standing at the start, in the car. */
    void trial(Player p, RaceWorld.Track t, String chosen) {
        String car = leftOut(t, chosen) ? oneMake(t) : chosen;    // (no menu offers it: a page from before a reload)
        if (!t.ready || car == null || cars.model(car) == null) return;
        tellLeftOut(p, t, chosen, car);
        Race in = raceOf(p);
        if (in != null) leaveRace(p, in, "went to a solo run");
        RaceRun old = run(p);
        if (old != null) end(old, false, "went to a solo run");
        var copy = instances.claim(t.id, p.getUniqueId().toString(), raceCopyFree(t));
        if (copy.isEmpty()) {
            plugin.messenger().send(p, "race-copies-full", Messenger.Channel.CHAT, ph("track", t.name));
            racing.toLobby(p);
            return;
        }
        RaceRun.Mode mode = t.proving() ? RaceRun.Mode.PROVING : RaceRun.Mode.TRIAL;
        RaceRun r = spawn(p, t, copy.get(), car, mode, t.world(copy.get(), startPose(t)),
                mode == RaceRun.Mode.PROVING ? x -> provingPlace(x, false) : null);
        if (r == null) {
            instances.release(p.getUniqueId().toString());
            racing.toLobby(p);
            return;
        }
        if (mode == RaceRun.Mode.PROVING) {
            r.proving = new Proving(t.built);
            plugin.hints().offer(p, t.drift() ? "race-drift" : "race-proving");
            plugin.messenger().send(p, scored(t) ? "race-enter-drift" : "race-enter-practice", Messenger.Channel.CHAT, ph("track", t.name), within(t, car));
        } else {
            plugin.messenger().send(p, "race-enter-trial", Messenger.Channel.CHAT, ph("track", t.name));
            freshTrial(r, null);
            r.standing = true;
            if (!plugin.hints().offer(p, "race-trial")) plugin.hints().offer(p, "race-gearbox");   // (one at a time)
        }
        racing.picked(p, t.id);
        racing.lastTrial(p, t.id, car);
        log("trial", p, Map.of("track", t.id, "car", car, "copy", copy.get(), "mode", mode.name()));
    }

    /** A new TimeTrial for the run, seeded with the best it knows (this session's, else the saved PB). */
    private void freshTrial(RaceRun r, Timing before) {
        double best = Double.NaN;
        double[] splits = null;
        if (before != null && before.bestSplits() != null) {
            best = before.bestLap();
            splits = before.bestSplits();
        } else {
            Records.Best pb = racing.records().personal(r.track.id, r.car, r.id.toString());
            if (pb != null) {
                best = pb.lap();
                splits = pb.splits();
            }
        }
        TrackCourse course = r.track.courses.get(r.copy);
        r.trial = new TimeTrial(course, r.track.ref.reference(r.track.built, r.car), r.track.built.spec.limits.cutSecondsTrial(), splits, best);
    }

    static BuiltTrack.Pose startPose(RaceWorld.Track t) {
        return t.built.grid.isEmpty() ? t.built.resets.get(0) : t.built.grid.get(0);
    }

    /**
     * Puts the player in a new race car at a world pose, in this order: out of any vehicle, teleport, then (on a later
     * tick) once the destination chunk is loaded and the server has the player at the target, the car is spawned and
     * they get in; {@code ready} runs then. Never car-then-teleport: CarNet.enter's distance check would still see the
     * old position after a long teleport (e2e 2026-12-23). Null when the model can't be made.
     */
    private RaceRun spawn(Player p, RaceWorld.Track t, int copy, String car, RaceRun.Mode mode, BuiltTrack.Pose at,
                          java.util.function.Consumer<RaceRun> ready) {
        if (cars.model(car) == null) return null;
        if (p.isInsideVehicle()) net.eject(p);
        p.getInventory().clear();
        racing.giveMenuItem(p, true);
        if (mode == RaceRun.Mode.TRIAL) racing.giveRestartItem(p);
        Location loc = new Location(world.world(), at.x(), at.y() + 0.1, at.z(), (float) at.yaw(), 0);
        RaceRun r = new RaceRun(p, t, copy, car, mode);
        runs.put(p.getUniqueId(), r);
        withGround(at, () -> {
            if (runs.get(p.getUniqueId()) != r || r.ending || !p.isOnline()) return;
            if (t.built.spec.time >= 0) p.setPlayerTime(t.built.spec.time, false);   // a night track: this player's sky only
            else p.resetPlayerTime();
            p.teleportAsync(loc).thenAccept(ok -> arrive(r, loc, at, ready, 0));
        });
        return r;
    }

    /** Their place on the race's grid once it is drawn (world coordinates); null before that. */
    private BuiltTrack.Pose gridSlot(RaceRun r) {
        Race race = race(r);
        RaceSession.Driver d = race == null ? null : race.s.driver(r.id.toString());
        return d == null || d.slot < 0 ? null : race.track.world(0, race.track.built.grid.get(Math.min(d.slot, race.track.built.grid.size() - 1)));
    }

    /**
     * The car once the player is really there (checked each tick, up to 3 s), then the seat (retried behind, logged).
     * No settling wait: a re-track of the seated driver after the long teleport gets its S_DRIVE again (cars e0e06cfc,
     * redrive), so the car comes on the first tick the player stands at the target.
     */
    private void arrive(RaceRun r, Location loc, BuiltTrack.Pose at, java.util.function.Consumer<RaceRun> ready, int ticks) {
        Player p = r.player;
        if (runs.get(p.getUniqueId()) != r || r.ending || !p.isOnline()) return;
        BuiltTrack.Pose slot = r.mode == RaceRun.Mode.RACE ? gridSlot(r) : null;
        if (slot != null && !slot.equals(at)) {                   // the grid was drawn while they were on their way: straight to their place
            at = slot;
            loc = new Location(loc.getWorld(), at.x(), at.y() + 0.1, at.z(), (float) at.yaw(), 0);
        }
        BuiltTrack.Pose to = at;
        Location dest = loc;
        boolean there = p.getWorld() == loc.getWorld() && p.getLocation().distanceSquared(loc) < 1
                && groundLoaded(at);
        if (!there) {
            if (ticks == 0 || ticks == 20) p.teleport(loc);
            if (ticks >= 60) {
                plugin.getLogger().warning("race: " + p.getName() + " never arrived at the track (" + p.getLocation() + ")");
                plugin.messenger().send(p, "race-seat-failed", Messenger.Channel.CHAT);
                end(r, true, "never arrived at the track");
                return;
            }
            Bukkit.getScheduler().runTaskLater(plugin, () -> arrive(r, dest, to, ready, ticks + 1), 1L);
            return;
        }
        CarNet.Body b = cars.spawn(p, r.car, world.world(), at.x(), at.y(), at.z(), (float) at.yaw(),
                r.track.drift());
        if (b == null) {
            plugin.messenger().send(p, "race-seat-failed", Messenger.Channel.CHAT);
            end(r, true, "no car could be made");
            return;
        }
        r.body = b;
        r.clock = clockOf(b);
        byCar.put(b, r);
        log("arrived", p, Map.of("ticks", ticks));
        if (net.ridden(p) != b) seatLater(r, loc, 1);
        if (ready != null) ready.accept(r);
    }

    /**
     * CarNet.enter takes the seat only for a player within 6 blocks, in the car's world and in no vehicle, and says
     * nothing when it doesn't (e2e 2026-12-23: the first car after the lobby, ~1500 blocks away, had no driver). Never
     * leave a player beside a car they can't drive: try again on the next ticks (each miss logged with its reason),
     * then end the run with a line.
     */
    private void seatLater(RaceRun r, Location loc, int attempt) {
        Player p = r.player;
        String why = !p.isOnline() ? "offline" : p.isInsideVehicle() ? "in a vehicle" : p.getWorld() != loc.getWorld() ? "another world"
                : "at " + String.format(Locale.ROOT, "%.1f", p.getLocation().distance(new Location(loc.getWorld(), r.body.at.px, r.body.at.py, r.body.at.pz))) + " blocks";
        plugin.getLogger().warning("race: " + p.getName() + " not seated in their car (try " + attempt + ": " + why + ")");
        log("seat-miss", p, Map.of("try", attempt, "why", why));
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (runs.get(p.getUniqueId()) != r || r.ending || !p.isOnline()) return;
            if (net.ridden(p) == r.body) return;
            if (p.isInsideVehicle() && net.ridden(p) != r.body) net.eject(p);
            if (p.getLocation().distanceSquared(new Location(loc.getWorld(), r.body.at.px, r.body.at.py, r.body.at.pz)) > 9) p.teleport(loc);
            net.enter(p, r.body, 0);
            if (net.ridden(p) == r.body) {
                log("seated", p, Map.of("try", attempt + 1));
                return;
            }
            if (attempt < 5) seatLater(r, loc, attempt + 1);
            else {
                plugin.messenger().send(p, "race-seat-failed", Messenger.Channel.CHAT);
                end(r, true, "no seat: " + why);
            }
        }, 1L);
    }

    /** They got out of the car, or were put out of it: how it looked at that moment. */
    private static String leftCar(Player p) {
        return !p.isOnline() ? "out of the car: disconnected" : p.isDead() ? "out of the car: dead" : p.isSneaking() ? "left the car (sneak)"
                : "out of the car without a key: " + (p.isInsideVehicle() ? "in another vehicle" : "on foot") + ", " + p.getGameMode();
    }

    /** One line in the server's log when somebody drops out of a race that is running, and why. */
    private void droppedOut(Race race, String id, String why) {
        RaceSession.Driver d = race.s.driver(id);
        if (d == null || d.done() || !race.running()) return;
        RaceRun r = race.runs.get(id);
        String where = String.format(Locale.ROOT, "lap %d, gate %d, %.0f m, %.1f s in", d.laps + 1, d.passed, d.dist, now() - race.s.start());
        plugin.getLogger().info("race: " + d.name + " is out on " + race.track.id + ": " + why + " (" + where + (r == null ? "" : String.format(Locale.ROOT, ", %.1f m/s", r.speed)) + ")");
        log("out", Bukkit.getPlayer(UUID.fromString(id)), Map.of("who", d.name, "why", why, "where", where));
    }

    /** Takes the run down: the car goes, the copy is free, the HUD is cleared; {@code lobby}: the player goes back there; {@code why}: for the log. */
    void end(RaceRun r, boolean lobby, String why) {
        if (r.ending) return;
        r.ending = true;
        keepDistance(r);
        runs.remove(r.id, r);
        if (r.body != null) byCar.remove(r.body);
        drift.ended(r);
        instances.release(r.id.toString());
        if (r.together) together.leave(r.id.toString());
        Race race = race(r);
        if (race != null) {
            droppedOut(race, r.id.toString(), why);
            race.runs.remove(r.id.toString());
            handle(race, race.s.leave(r.id.toString(), now()));
        }
        Player p = r.player;
        if (p != null) {
            RaceHud.hideBar(r);
            RaceHud.clearSidebar(p);
            if (r.driveHud.clear()) minimapAway(p, false);
            if (p.isOnline()) racing.menus().closeRun(p);
            p.sendActionBar(Component.empty());                 // the client keeps the last lap clock up ~3 s otherwise
            if (p.isOnline() && p.isInsideVehicle()) net.eject(p);
        }
        if (r.body != null) {
            mods.forget(r.body);
            cars.remove(r.body);
        }
        if (lobby && p != null && p.isOnline()) racing.toLobby(p);
        log("end", p, Map.of("mode", r.mode.name(), "lobby", lobby));
    }

    /**
     * Off the track at the line (owner 12-24: a winner kept driving and rammed and blocked the cars still racing). Until
     * the cars have collision groups (RACING-PLAN § Collision groups) a finished car can't be made see-through, so it
     * leaves the track: the car is taken away and its driver waits in the lobby on foot, the run kept (the boss bar says
     * finished, the sidebar keeps the standings, the results and the race-again vote come as for everyone). Nobody who
     * isn't racing has a car on a running race's track: retired and DNF cars go at once (end), trialists are moved off
     * copy 0 when a race opens, players on foot only stand in the railed lobby.
     */
    void finishedOff(RaceRun r) {
        CarNet.Body b = r.body;
        if (r.ending || b == null || runs.get(r.id) != r) return;
        byCar.remove(b);                                   // first: the dismount below is no retirement (onLeft finds no run)
        r.body = null;
        mods.forget(b);
        Player p = r.player;
        if (p != null && p.isOnline() && p.isInsideVehicle()) net.eject(p);
        cars.remove(b);
        if (p != null && p.isOnline()) {
            racing.onFoot(p);
            Race race = race(r);
            if (race != null && race.running()) plugin.hints().offer(p, "race-finished-off");
        }
        log("finished-off", p, Map.of("car", b.id));
    }

    /** The player left the server: their run ends where it is (a race: DNF). */
    void quit(Player p) {
        RaceRun r = run(p);
        if (r != null) end(r, false, "disconnected");
        together.quit(p.getUniqueId().toString());
        Race race = raceOf(p);
        if (race != null) leaveRace(p, race, "disconnected");
    }

    /** A race car hit blocks or another car this hard (m/s). */
    void hit(CarNet.Body car, double closing) {
        RaceRun r = byCar.get(car);
        if (r != null && r.track.drift()) drift.hit(r, closing);
    }

    // ------------------------------------------------------------------ the pose feed

    private void moved(CarNet.Body body, CarView at) {
        RaceRun r = byCar.get(body);
        if (r == null || r.ending) return;
        if (at.seq <= r.lastSeq) return;
        double t = r.time(at.seq);
        if (Double.isNaN(t)) return;                   // the car's race clock isn't known yet (no report from its driver)
        r.lastSeq = at.seq;
        TrackCourse course = r.track.courses.get(r.copy);
        double along = course.distanceAlong(at.px, at.pz);
        if (r.havePose && t > r.t) {
            double d = along - r.along;
            if (course.circuit()) {
                double len = course.length();
                d = ((d % len) + len * 1.5) % len - len / 2;
            }
            r.alongSpeed = d / (t - r.t);
        } else {
            r.alongSpeed = 0;
        }
        double prevT = r.t;
        boolean had = r.havePose;
        r.havePose = true;
        r.t = t;
        r.x = at.px;
        r.y = at.py;
        r.z = at.pz;
        r.yaw = fun.cuzzilla.smp.cars.net.Seat.yawDegrees(at);
        r.speed = at.speed();
        r.vx = at.vx;
        r.vz = at.vz;
        if (r.track.drift() && ++r.poses % 2 == 0 && plugin.testHooks().active()) {
            // a drive by hand (drive_drift.py): enough to find the lost slides and the bends afterwards
            double yaw = Math.toRadians(r.yaw), fx = -Math.sin(yaw), fz = Math.cos(yaw);
            CarInput in = CarInput.unpack(r.input);
            log("drift", r.player, Map.of("track", r.track.id, "car", r.car, "t", Math.round(t * 100) / 100.0,
                    "x", Math.round((r.x) * 10) / 10.0, "z", Math.round((r.z) * 10) / 10.0, "v", Math.round(r.speed * 10) / 10.0,
                    "angle", Math.round(Math.toDegrees(Math.atan2(r.vx * fz - r.vz * fx, r.vx * fx + r.vz * fz))),
                    "yaw", Math.round(r.yaw), "keys", in.throttle + " " + in.steer + " " + in.handbrake + " " + in.brake));
        }
        r.along = along;
        r.input = at.input;
        CarInput keys = r.together ? CarInput.unpack(at.input) : null;
        if (keys != null && (keys.throttle > 0 || keys.brake > 0 || keys.steer != 0)) together.active(r.id.toString(), now());
        r.byHand |= CarNet.byHand(r.body);
        double lx = r.track.localX(r.copy, r.x), ly = r.track.localY(r.copy, r.y), lz = r.track.localZ(r.copy, r.z);
        r.trace.pose(t, lx, ly, lz, r.yaw);
        stepHints(r, lx, lz);
        switch (r.mode) {
            case TRIAL -> trialPose(r, t, had ? prevT : t, at);
            case RACE -> racePose(r, t, at);
            case PROVING -> {
                if (r.track.drift()) drift.pose(r, t, lx, lz, at);
                else for (Proving.Result res : r.proving.pose(t, lx, ly, lz, r.speed)) proving(r, res);
            }
        }
        if (r.havePose && !r.ending) r.driven.pose(t, r.x, r.z, r.speed, distanceCounts(r));
    }

    /** For "distance raced": at the wheel and free to go, not with all four wheels off the track; the proving ground is no track. */
    private boolean distanceCounts(RaceRun r) {
        if (r.track.proving() && !r.track.drift() || !driving(r, race(r))) return false;
        return r.limits() == null || !r.limits().off();
    }

    /** Every car's distance into the players' tallies (Racing saves them every few minutes and when the server stops). */
    void keepDistance() {
        for (RaceRun r : runs.values()) keepDistance(r);
    }

    private void keepDistance(RaceRun r) {
        racing.drove(r.id, r.name, r.driven.take());
    }

    /** The four wheels' ground points (x, z), world coordinates. */
    private static double[][] wheels(CarNet.Body b, CarView at) {
        CarSpec spec = b.spec;
        Quat q = new Quat(at.qw, at.qx, at.qy, at.qz);
        Vec3 com = spec.comOffset();
        double[][] out = new double[spec.wheels.length][];
        for (int i = 0; i < spec.wheels.length; i++) {
            Vec3 m = q.rotate(spec.wheels[i].mount().sub(com));
            out[i] = new double[] {at.px + m.x, at.pz + m.z};
        }
        return out;
    }

    private void trialPose(RaceRun r, double t, double prevT, CarView at) {
        Timing tm = r.timing();
        if (r.standing && Double.isNaN(tm.lapStart())) {
            if (r.speed < 0.05 || r.holdUntil > 0) return;         // still waiting at the start
            tm.startClock(prevT);                                  // a standing start: from the last pose it stood at
            r.trace.start(prevT);
            r.standing = false;
        }
        TimeTrial.Step step = r.trial.pose(t, r.x, r.y, r.z, wheels(r.body, at));
        for (Timing.Event e : step.events()) trialEvent(r, e);
        if (step.cut() != null) {
            flash(r, msg("race-cut-trial", ph("s", String.format(Locale.ROOT, "%.1f", step.cut().saved()))), 3);
            RaceHud.sound(r.player, Sound.BLOCK_NOTE_BLOCK_BASS, 0.6f);
            plugin.hints().offer(r.player, "race-limits-trial");
            log("cut", r.player, Map.of("saved", step.cut().saved()));
        }
    }

    private void trialEvent(RaceRun r, Timing.Event e) {
        Player p = r.player;
        switch (e.kind()) {
            case LAP_START -> r.trace.start(e.time());
            case CHECKPOINT -> {
                if (!Double.isNaN(e.delta())) {
                    RaceHud.sound(p, Sound.BLOCK_NOTE_BLOCK_HAT, e.delta() < 0 ? 1.6f : 1.0f);
                    flash(r, msg("race-checkpoint", pc("delta", delta(e.delta()))), 2);   // the event; the boss bar keeps it too
                }
            }
            case SECTOR -> { }
            case LAP -> trialLap(r, e);
            case MISSED -> flash(r, msg(r.player, "race-missed"), 3);
            case WRONG_WAY -> RaceHud.title(p, msg("race-wrong-way"), Component.empty(), 30);
        }
    }

    private void trialLap(RaceRun r, Timing.Event e) {
        Player p = r.player;
        String t = LapTime.format(e.value());
        if (!e.valid()) {
            flash(r, msg("race-lap-invalid", ph("t", t), ph("why", e.invalid() == null ? "" : e.invalid())), 4);
            log("lap", p, Map.of("time", e.value(), "valid", false, "why", String.valueOf(e.invalid())));
            if (!r.track.circuit()) sprintAgain(r);
            return;
        }
        Medals.Medal before = medal(r.track, r.car, r.id);
        String trace = r.trace.lap(e.value());
        double[] splits = r.timing().lastLapSplits();
        Records.Result res = racing.best(Records.Board.TRIAL, p, r.track.id, r.car, e.value(), splits, trace, refRatio(r, e.value()), r.byHand);
        r.byHand = false;
        if (medalsOn() && racing.records().earn(r.track.id, r.car, medalTimes(r.track, r.car)) > 0) racing.save();
        Component delta = delta(e.delta());
        if (res.carRecord()) {
            flash(r, msg("race-lap-record", ph("t", t), pc("delta", delta)), 5);
            RaceHud.sound(p, Sound.UI_TOAST_CHALLENGE_COMPLETE, 1f);
        } else if (res.personal()) {
            flash(r, msg("race-lap-pb", ph("t", t), pc("delta", delta)), 5);
            RaceHud.sound(p, Sound.ENTITY_PLAYER_LEVELUP, 1.2f);
        } else {
            flash(r, msg("race-lap", ph("t", t), pc("delta", delta)), 4);
            RaceHud.sound(p, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1f);
        }
        Medals.Medal after = medal(r.track, r.car, r.id);
        if (after.ordinal() > before.ordinal()) {
            plugin.messenger().send(p, "race-medal", Messenger.Channel.CHAT, ph("medal", medalWord(after)), ph("track", r.track.name),
                    ph("car", carName(r.car)), ph("t", t));
            plugin.hints().offer(p, "race-medal");
        }
        log("lap", p, Map.of("time", e.value(), "valid", true, "pb", res.personal(), "record", res.carRecord()));
        if (!r.track.circuit()) sprintAgain(r);
    }

    private double refRatio(RaceRun r, double lap) {
        var ref = r.track.ref.car(r.track.built, r.car);
        return ref == null ? Double.NaN : lap / ref.lap();
    }

    /** A sprint's time trial ends at the finish: after a breath, back to the start for the next run. */
    private void sprintAgain(RaceRun r) {
        flashLater(r, "race-sprint-again", 60);
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (runs.get(r.id) == r && !r.ending) restart(r, true);
        }, 80);
    }

    private void flashLater(RaceRun r, String key, int ticks) {
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (runs.get(r.id) == r && !r.ending) flash(r, msg(key), 3);
        }, ticks);
    }

    static String medalWord(Medals.Medal m) {
        return m.name().toLowerCase(Locale.ROOT);
    }

    Component delta(double d) {
        if (Double.isNaN(d)) return Component.empty();
        return msg("race-delta-" + RaceText.tag(RaceText.tone(d)), ph("d", RaceText.delta(d)));
    }

    // ------------------------------------------------------------------ the proving ground

    private void proving(RaceRun r, Proving.Result res) {
        double[] v = res.values();
        Component line = switch (res.kind()) {
            case DRAG -> msg("race-proving-drag", ph("a", f2(v[0])), ph("b", f2(v[1])), ph("q", f2(v[2])), ph("v", f1(v[3])));
            case BRAKING -> msg("race-proving-brake", ph("v", f1(v[0])), ph("d", f1(v[1])));
            case SLALOM -> msg("race-proving-slalom", ph("t", f2(v[0])));
        };
        r.player.sendMessage(Brand.tag().append(Component.space()).append(line));
        List<Component> logLines = provingLog.computeIfAbsent(r.id, k -> new ArrayList<>());
        logLines.add(0, line);
        while (logLines.size() > 6) logLines.remove(logLines.size() - 1);
        RaceHud.sound(r.player, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1f);
        log("proving", r.player, Map.of("kind", res.kind().name(), "values", java.util.Arrays.stream(v).boxed().toList()));
    }

    static String f1(double v) {
        return Double.isNaN(v) ? "-" : String.format(Locale.ROOT, "%.1f", v);
    }

    static String f2(double v) {
        return Double.isNaN(v) ? "-" : String.format(Locale.ROOT, "%.2f", v);
    }

    /** The proving ground's own places: the drag strip's start, or the run-up to the braking box. */
    void provingPlace(RaceRun r, boolean braking) {
        BuiltTrack.Pose p = startPose(r.track);
        if (braking) {
            for (TrackSpec.Pad pad : r.track.built.spec.pads)
                if ("braking line".equals(pad.name())) {
                    double z = (Math.min(pad.z0(), pad.z1()) + Math.max(pad.z0(), pad.z1()) + 1) / 2.0;
                    double x = Math.min(pad.x0(), pad.x1()) - 150 + 0.5;
                    p = new BuiltTrack.Pose(x, r.track.built.surfaceY(x, z), z, -90);
                }
        }
        if (Double.isNaN(p.y())) p = startPose(r.track);
        BuiltTrack.Pose to = r.track.world(r.copy, p);
        jump(r, to, far -> place(r, to, far));
    }

    /** Seconds the drag strip holds the car: time to bring the revs up before it lets go. */
    private static final int STRIP_HOLD = 3;

    /** Put at the drag strip's start: by hand from here, held while the count runs down. Anywhere else: as they chose. */
    private void strip(RaceRun r, boolean on) {
        r.strip = on;
        mods.byHand(r.body, on);
        r.count = on ? STRIP_HOLD + 1 : 0;
        if (!on) return;
        mods.hold(r.body);
        r.holdUntil = now() + STRIP_HOLD;
        say(r.player, "race-strip", Messenger.Channel.CHAT);
    }

    // ------------------------------------------------------------------ hints on the road

    /** Off-road tracks with whole-block steps: the one-time "steps ahead" / "going down" hints (plan § Car selection). */
    private void stepHints(RaceRun r, double lx, double lz) {
        if (r.track.built.spec.elevation != TrackSpec.Elevation.BLOCKS || r.speed < 1 || r.stepHint == 3) return;
        double rad = Math.toRadians(r.yaw), fx = -Math.sin(rad), fz = Math.cos(rad);
        double here = r.track.built.surfaceY(lx, lz), ahead = r.track.built.surfaceY(lx + fx * 6, lz + fz * 6);
        if (Double.isNaN(here) || Double.isNaN(ahead)) return;
        if (ahead - here >= 0.9 && (r.stepHint & 1) == 0) {
            r.stepHint |= 1;
            plugin.hints().offer(r.player, "race-step-up");
        } else if (here - ahead >= 0.9 && (r.stepHint & 2) == 0) {
            r.stepHint |= 2;
            plugin.hints().offer(r.player, "race-step-down");
        }
    }

    // ------------------------------------------------------------------ resets

    /** Reset to the last checkpoint (the car menu, a stuck or wrong-way car, below the world). */
    void requestReset(RaceRun r, String why) {
        if (r.ending || r.jumping || !Double.isNaN(r.resetAsked)) return;
        Race race = race(r);
        if (r.mode == RaceRun.Mode.RACE) {
            if (race == null || race.s.phase() != RaceSession.Phase.RACING && !race.s.warmUp()) return;   // held on the grid: nothing to reset
            RaceSession.Driver d = race.s.driver(r.id.toString());
            if (d == null || d.done()) return;
        }
        r.resetAsked = now();
        r.resetWhy = why;
        r.gapShown = false;
        r.resetBack = 0;
        if ("stuck".equals(why)) {
            r.resetBack = r.resetLoop.stuck(r.resetAsked, k -> {
                BuiltTrack.Pose p = resetPose(r, k);
                return p == null ? null : new double[] {p.x(), p.z()};
            });
            if (r.resetBack > 0) log("reset-loop", r.player, Map.of("back", r.resetBack));
        }
        log("reset-asked", r.player, Map.of("why", why));
        tryPlace(r);
    }

    /** Places a waiting reset once nobody arrives at its pose within 2 s (or after the 5 s cap). */
    private void tryPlace(RaceRun r) {
        double now = now();
        BuiltTrack.Pose pose = resetPose(r);
        if (r.mode == RaceRun.Mode.RACE) {
            Race race = race(r);
            List<ResetRules.Other> others = new ArrayList<>();
            if (race != null)
                for (RaceRun o : race.runs.values())
                    if (o != r && o.havePose && !o.ending) others.add(new ResetRules.Other(o.along, o.alongSpeed));
            TrackCourse course = r.track.courses.get(r.copy);
            double at = course.distanceAlong(pose.x(), pose.z());
            double arrival = ResetRules.arrival(at, course.circuit() ? course.length() : 0, others);
            if (!ResetRules.mayPlace(arrival, now - r.resetAsked)) {
                if (!r.gapShown) {
                    r.gapShown = true;
                    log("reset-wait", r.player, Map.of("arrival", arrival));
                }
                return;
            }
        }
        String why = r.resetWhy;
        r.resetAsked = Double.NaN;
        r.resetWhy = null;
        jump(r, pose, far -> {
            place(r, pose, true);
            r.resetLoop.placed(pose.x(), pose.z(), now(), "stuck".equals(why));
            plugin.hints().offer(r.player, "race-reset");
            log("reset", r.player, Map.of("why", String.valueOf(why), "x", pose.x(), "z", pose.z(), "at", now()));
        });
    }

    /** Where this run's reset goes (world coordinates): after the last gate passed; races: at the edge off the line. */
    BuiltTrack.Pose resetPose(RaceRun r) {
        return resetPose(r, r.resetBack);
    }

    /** A drift map has no checkpoints: back in the middle of the road where the car is, or at the start when it hardly left it. */
    private BuiltTrack.Pose onRoad(RaceRun r) {
        BuiltTrack.Sample s = r.track.built.nearestSample(r.track.localX(r.copy, r.x), r.track.localZ(r.copy, r.z));
        BuiltTrack.Pose start = startPose(r.track);
        if (r.along < 10) return start;
        double y = r.track.built.surfaceY(s.x(), s.z());
        return Double.isNaN(y) ? start : new BuiltTrack.Pose(s.x(), y, s.z(), s.yaw());
    }

    /** {@code back}: that many reset poses farther back (ResetLoop); null when there is none that far back. */
    BuiltTrack.Pose resetPose(RaceRun r, int back) {
        BuiltTrack t = r.track.built;
        BuiltTrack.Pose local = null;
        if (r.mode != RaceRun.Mode.PROVING) {
            Timing tm = r.timing();
            int n = r.track.courses.get(r.copy).gates().size();
            if (tm.passed() > 0) {
                local = ResetPoses.back(t, (tm.passed() - 1) % n, back);
                if (local == null && back > 0) return null;
            } else if (back > 0) {
                return null;                                     // before the first gate: the start is already back
            }
        } else if (back > 0) {
            return null;
        }
        if (local == null) {
            if (r.mode == RaceRun.Mode.RACE) {
                Race race = race(r);
                RaceSession.Driver d = race == null ? null : race.s.driver(r.id.toString());
                int slot = d == null || d.slot < 0 ? 0 : Math.min(d.slot, t.grid.size() - 1);
                local = t.grid.isEmpty() ? startPose(r.track) : t.grid.get(slot);
            } else {
                local = r.track.drift() && !DriftRuns.practice(r.track) && r.havePose ? onRoad(r) : startPose(r.track);
            }
        } else if (r.mode == RaceRun.Mode.RACE) {
            double half = fun.cuzzilla.smp.cars.net.PhysCar.bodySpec(r.body.spec).hx;
            local = ResetPoses.edge(t, local, half, r.track.ref.line(t));
        }
        return r.track.world(r.copy, local);
    }

    /**
     * The car on a pose, stopped dead (CarNet.place, the existing correction). {@code hold}: held 1 s, then let go
     * (a reset); else held until the race lets every car go together (the grid) or not at all (a restart).
     */
    void place(RaceRun r, BuiltTrack.Pose pose, boolean hold) {
        if (r.body == null) return;
        CarState st = CarState.spawn(r.body.spec, new Vec3(pose.x(), pose.y(), pose.z()), pose.yaw(), r.body.spec.fuelCapacity);
        net.place(r.body, st);
        if (hold) {
            mods.hold(r.body);
            r.holdUntil = now() + ResetRules.HOLD;
        }
        switch (r.mode) {
            case TRIAL -> r.trial.reset();
            case RACE -> {
                r.timing.teleported();
                r.limits.teleported();
                r.dirtyLap = true;
            }
            case PROVING -> {
                r.proving.teleported();
                BuiltTrack.Pose s = r.track.world(r.copy, startPose(r.track));
                boolean start = Math.hypot(s.x() - pose.x(), s.z() - pose.z()) < 2;
                strip(r, !r.track.drift() && start);
                if (r.track.drift()) drift.placed(r, start);
            }
        }
        r.byHand = false;
        r.trace.teleported();
        r.driven.lifted();
        r.watch.clear();
        r.havePose = false;
    }

    /** Time trial: a fresh lap, flying (from before the line, circuits) or standing (at the start). */
    void restart(RaceRun r, boolean standing) {
        if (r.mode != RaceRun.Mode.TRIAL || r.body == null) return;
        BuiltTrack.Pose p = standing || !r.track.circuit() ? startPose(r.track)
                : ResetPoses.flying(r.track.built, cfg().getDouble("trial.flying-back"));
        if (p == null) p = startPose(r.track);
        BuiltTrack.Pose to = r.track.world(r.copy, p);
        jump(r, to, far -> {
            r.resetAsked = Double.NaN;
            place(r, to, far);
            if (!far) {
                mods.release(r.body);
                r.holdUntil = Double.NaN;
            }
            freshTrial(r, r.timing());
            r.standing = standing || !r.track.circuit();
            r.flashUntil = Double.NaN;
            log("restart", r.player, Map.of("standing", r.standing, "far", far));
        });
    }

    /** Ticks a jump's chunks stay loaded (the player's own view takes over), and the longest hold for the client's. */
    private static final int JUMP_TICKS = 100;

    /**
     * A car's jump to a place its driver may be far away from (a sprint's start from its finish). To the physics a chunk
     * that isn't loaded is a wall, on the server and on the client: a car put there at once is squeezed up out of it and
     * stays in the air (e2e 2026-12-27). So the ground comes first: {@code then} runs once the chunks around the place
     * are loaded, with {@code far} = the client doesn't have them yet; such a car is held until it does (tick()).
     * With everything there already it runs at once, as before. A later jump replaces a waiting one.
     */
    private void jump(RaceRun r, BuiltTrack.Pose to, java.util.function.Consumer<Boolean> then) {
        int id = ++r.jump;
        r.jumping = false;
        if (groundLoaded(to) && groundSent(r, to)) {
            r.ground = null;
            then.accept(false);
            return;
        }
        r.jumping = true;
        withGround(to, () -> {
            if (r.jump != id) return;
            r.jumping = false;
            if (runs.get(r.id) != r || r.ending || r.body == null || !r.player.isOnline()) return;
            then.accept(true);
            r.ground = to;
            r.groundBy = ticks + JUMP_TICKS;
        });
    }

    /** Loads the chunks a car at this place can touch (its own and the eight around it), keeps them a while, then runs. */
    private void withGround(BuiltTrack.Pose at, Runnable then) {
        World w = world.world();
        int cx = (int) Math.floor(at.x()) >> 4, cz = (int) Math.floor(at.z()) >> 4;
        w.getChunksAtAsync(cx - 1, cz - 1, cx + 1, cz + 1, true, () -> {
            for (int x = cx - 1; x <= cx + 1; x++) for (int z = cz - 1; z <= cz + 1; z++) {
                int tx = x, tz = z;
                if (w.addPluginChunkTicket(tx, tz, plugin))      // (false: another car's jump holds it already)
                    Bukkit.getScheduler().runTaskLater(plugin, () -> w.removePluginChunkTicket(tx, tz, plugin), JUMP_TICKS);
            }
            then.run();
        });
    }

    private boolean groundLoaded(BuiltTrack.Pose at) {
        int cx = (int) Math.floor(at.x()) >> 4, cz = (int) Math.floor(at.z()) >> 4;
        for (int x = cx - 1; x <= cx + 1; x++) for (int z = cz - 1; z <= cz + 1; z++) if (!world.world().isChunkLoaded(x, z)) return false;
        return true;
    }

    /** Whether the player's client was sent the chunks around a place. */
    private static boolean groundSent(RaceRun r, BuiltTrack.Pose at) {
        int cx = (int) Math.floor(at.x()) >> 4, cz = (int) Math.floor(at.z()) >> 4;
        for (int x = cx - 1; x <= cx + 1; x++) for (int z = cz - 1; z <= cz + 1; z++)
            if (!r.player.isChunkSent(org.bukkit.Chunk.getChunkKey(x, z))) return false;
        return true;
    }

    // ------------------------------------------------------------------ the clock

    private void tick() {
        ticks++;
        double now = now();
        for (RaceRun r : List.copyOf(runs.values())) {
            if (r.ending) continue;
            if (r.player == null || !r.player.isOnline()) {
                end(r, false, "disconnected");
                continue;
            }
            if (r.body == null) continue;                         // still on its way to the track (spawn → arrive)
            if (!Double.isNaN(r.resetAsked)) tryPlace(r);
            if (r.ground != null && (ticks >= r.groundBy || groundSent(r, r.ground))) r.ground = null;
            if (r.strip && r.ground != null) r.holdUntil = now + STRIP_HOLD;      // (the count waits for the ground)
            if (r.count > 0 && !Double.isNaN(r.holdUntil)) {
                int left = (int) Math.ceil(r.holdUntil - now);
                if (left < r.count) {
                    r.count = Math.max(0, left);
                    if (left > 0) RaceHud.title(r.player, msg("race-count", ph("n", Integer.toString(left))), Component.empty(), 22);
                    else RaceHud.title(r.player, msg("race-go"), Component.empty(), 20);
                    RaceHud.sound(r.player, Sound.BLOCK_NOTE_BLOCK_PLING, left > 0 ? 0.7f : 1.4f);
                }
            }
            if (!Double.isNaN(r.holdUntil) && now >= r.holdUntil && r.ground == null) {
                r.holdUntil = Double.NaN;
                Race race = race(r);
                if (race == null || !race.s.held()) {
                    mods.release(r.body);
                    log("release", r.player, Map.of("at", now));
                }
            }
            watch(r, now);
        }
        if (ticks % 20 == 0)
            for (String id : together.away(now)) {
                RaceRun r = runs.get(UUID.fromString(id));
                if (r == null || r.ending) {
                    together.leave(id);
                    continue;
                }
                plugin.messenger().send(r.player, "race-together-away", Messenger.Channel.CHAT, ph("track", r.track.name));
                end(r, true, "nothing done for a while");
            }
        for (Race race : List.copyOf(races)) {
            announce(race, now);
            handle(race, race.s.tick(now));
            tow(race, now);
        }
        races.removeIf(x -> x.s.phase() == RaceSession.Phase.CLOSED && x.runs.isEmpty());
        if (ticks % 2 == 0) for (RaceRun r : List.copyOf(runs.values())) if (!r.ending) hud(r, now);
        if (ticks % 4 == 0) drift.overs(runs.values(), now);
    }

    /**
     * The grid's release, a lead before lights out (core.race.RaceStart, RACING-PLAN § The start): stamped on every
     * held car's race clock at the session's lights-out instant, so every car lets go on the same server instant, on
     * its driver's screen and in server view, whatever its ping. The lead is the slowest link's (the game's ping: it
     * only moves the announcement, never anyone's release).
     */
    private void announce(Race race, double now) {
        if (race.announced) return;
        double goAt = race.s.goAt();
        if (Double.isNaN(goAt)) return;
        List<CarNet.Body> grid = cars(race);
        double[] rtts = new double[race.runs.size()];
        int i = 0;
        for (RaceRun r : race.runs.values()) rtts[i++] = r.player != null && r.player.isOnline() ? r.player.getPing() : 0;
        double lead = RaceStart.lead(rtts);
        if (!RaceStart.announce(now, goAt, lead)) return;
        race.announced = true;
        double serverMs = CarNet.clock() + (goAt - now()) * 1000.0;
        double least = mods.releaseAt(grid, serverMs);
        log("release-at", null, Map.of("lead_ms", Math.round(lead), "least_ms", Double.isInfinite(least) ? -1 : Math.round(least),
                "go_in_ms", Math.round((goAt - now()) * 1000.0)));
        if (least < 0) plugin.getLogger().warning("race: the grid's release reached a driver " + Math.round(-least) + " ms late (announced " + Math.round(lead) + " ms ahead)");
    }

    /**
     * The slipstream (core.race.Slipstream): only here, so only between cars racing each other. Every car is taken to
     * now from its last pose: their reports are of different moments (0.25 s of ping is 9 blocks at speed).
     */
    private void tow(Race race, double now) {
        List<Slipstream.Car> cars = new ArrayList<>();
        if (race.s.phase() == RaceSession.Phase.RACING) for (RaceRun r : race.runs.values()) {
            if (r.body == null || r.ending || !r.havePose || mods.held(r.body)) continue;
            double late = Math.max(0, Math.min(0.4, now - r.t));
            cars.add(new Slipstream.Car(r.id.toString(), r.x + r.vx * late, r.y, r.z + r.vz * late, r.vx, r.vz, halfLength(r.body.spec)));
        }
        race.wake.tick(cars, 0.05, (a, b) -> {
            Vector to = new Vector(b.x() - a.x(), b.y() - a.y(), b.z() - a.z());
            double far = to.length();
            return far < 0.1 || world.world().rayTraceBlocks(new Location(world.world(), a.x(), a.y() + 0.6, a.z()),
                    to.multiply(1 / far), far, FluidCollisionMode.NEVER, true) == null;
        });
        for (RaceRun r : race.runs.values()) {
            if (r.body == null) continue;
            int level = race.wake.level(r.id.toString());
            mods.tow(r.body, level, race.tow);
            if (level == Slipstream.LEVELS) plugin.hints().offer(r.player, "race-slipstream");
        }
    }

    private static double halfLength(CarSpec s) {
        double back = Double.MAX_VALUE, front = -Double.MAX_VALUE;
        for (int i = 0; i < s.body.length; i += 6) {
            back = Math.min(back, s.body[i + 2]);
            front = Math.max(front, s.body[i + 5]);
        }
        return (front - back) / 2;
    }

    /** The race's cars (each run's body, where there is one). */
    private static List<CarNet.Body> cars(Race race) {
        List<CarNet.Body> out = new ArrayList<>();
        for (RaceRun r : race.runs.values()) if (r.body != null) out.add(r.body);
        return out;
    }

    /** The race clock of a car: CarNet.serverMs, read in this game's seconds (core.race.RaceClock). */
    private RaceClock clockOf(CarNet.Body b) {
        return RaceClock.served(seq -> net.serverMs(b, seq), () -> plugin.clock().millis() - CarNet.clock());
    }

    /** Stuck (trying to move, < 1 b/s for 3 s, no contact for 1 s) and, in a race, wrong way for 3 s: a reset. */
    private void watch(RaceRun r, double now) {
        if (!r.havePose || !Double.isNaN(r.resetAsked) || !Double.isNaN(r.holdUntil) || r.mode == RaceRun.Mode.PROVING) return;
        if (r.mode == RaceRun.Mode.TRIAL && (r.standing || Double.isNaN(r.timing().lapStart()))) return;
        Race race = null;
        if (r.mode == RaceRun.Mode.RACE) {
            race = race(r);
            if (race == null || race.s.phase() != RaceSession.Phase.RACING && !race.s.warmUp()) return;
            RaceSession.Driver d = race.s.driver(r.id.toString());
            if (d == null || d.done()) return;
        }
        CarInput in = CarInput.unpack(r.input);
        boolean trying = in.throttle > 0 || in.brake > 0;
        if (r.watch.stuck(trying ? r.speed : Double.MAX_VALUE, now)) {
            requestReset(r, "stuck");
            return;
        }
        if (race != null && r.watch.wrongWay(r.alongSpeed < -1 && r.speed > 1, now)) {
            RaceHud.title(r.player, msg("race-wrong-way"), Component.empty(), 30);
            requestReset(r, "wrong way");
        }
    }

    // ------------------------------------------------------------------ the HUD

    void flash(RaceRun r, Component c, double seconds) {
        r.flash = c;
        r.flashUntil = now() + seconds;
        if (!plugin.hints().holdsActionBar(r.player)) r.player.sendActionBar(c);
    }

    /**
     * The race HUD (car-nerd review G4 items 3-4): the per-frame numbers (lap, place, lap clock, gaps) live in the boss
     * bar's title, 10 updates a second; the action bar only carries events (a checkpoint's delta, track limits, an
     * invalid lap: flash(), sent when they happen) and "waiting for a gap" while that lasts. The sidebar: twice a second.
     */
    private void hud(RaceRun r, double now) {
        Player p = r.player;
        Race race = race(r);
        if (!Double.isNaN(r.resetAsked) && r.gapShown && ticks % 20 == 0 && !plugin.hints().holdsActionBar(p))
            p.sendActionBar(msg("race-gap-wait"));
        switch (r.mode) {
            case TRIAL -> RaceHud.bar(r, trialTitle(r), (float) frac(r), BossBar.Color.WHITE);
            case RACE -> { if (race != null) raceHudBars(r, race, now); }
            case PROVING -> {
                if (r.track.drift()) {
                    if (drift.hidesBar(r, now)) RaceHud.hideBar(r);
                    else RaceHud.bar(r, drift.bar(r), drift.along(r), BossBar.Color.WHITE);
                    drift.hud(r, now);
                } else RaceHud.bar(r, msg(r.player, "race-bar-proving", ph("track", r.track.name), ph("car", carName(r.car))), 1f, BossBar.Color.WHITE);
            }
        }
        boolean was = r.driveHud.clear(), clear = r.driveHud.update(driving(r, race), r.speed, now);
        if (clear != was) clearForTheRoad(r, clear);
        if (clear || ticks < r.sidebarFrom || (ticks % 10 != 0 && !was)) return;
        switch (r.mode) {
            case TRIAL -> trialSidebar(r);
            case RACE -> { if (race != null) raceSidebar(r, race); }
            case PROVING -> {
                List<RaceHud.Row> lines = new ArrayList<>();       // the newest on top: the oldest go first
                if (r.track.drift()) for (Component c : drift.sidebar(r)) lines.add(new RaceHud.Row(c, lines.size()));
                else for (Component c : provingLog.getOrDefault(r.id, List.of())) lines.add(new RaceHud.Row(c, lines.size()));
                if (lines.isEmpty()) lines.add(new RaceHud.Row(msg("race-side-proving-empty"), 0));
                RaceHud.sidebar(p, msg("race-side-title", ph("track", r.track.name)), lines);
            }
        }
    }

    /** At the wheel and free to go: not on the grid or under the lights, not finished or out (core DriveHud). */
    private boolean driving(RaceRun r, Race race) {
        if (r.player == null || r.body == null || net.ridden(r.player) != r.body) return false;
        if (r.mode != RaceRun.Mode.RACE) return true;
        RaceSession.Driver d = race == null ? null : race.s.driver(r.id.toString());
        return d != null && !d.finished && !d.dnf && !d.timedOut && (race.s.phase() == RaceSession.Phase.RACING || race.s.warmUp());
    }

    /**
     * The view through the windscreen (owner 2026-12-27): the sidebar goes here, the minimap in our client
     * (QolNet HUD); nothing else on the screen changes. Both are back when the car has stood for a moment.
     */
    private void clearForTheRoad(RaceRun r, boolean clear) {
        if (clear) RaceHud.clearSidebar(r.player);
        else plugin.hints().offer(r.player, "race-drive-hud");
        minimapAway(r.player, clear);
        log("drive-hud", r.player, Map.of("clear", clear));
    }

    private void minimapAway(Player p, boolean away) {
        plugin.qolNet().send(p, o -> {
            o.writeByte(QolNet.HUD);
            o.writeByte(away ? 1 : 0);
        });
    }

    /**
     * Right after seating, over vanilla's "Press Left Shift to dismount" (car-nerd review G4 item 5): what Shift does
     * here. In a running race it takes two presses (RaceCars.mayLeave); forming and the time trial let go on one.
     */
    private void seatedLine(CarNet.Body b, Player p, int waited) {
        RaceRun r = byCar.get(b);
        if (r == null || r.ending || r.player != p || !p.isOnline() || net.ridden(p) != b) return;
        if (plugin.hints().holdsActionBar(p)) {
            // a one-time hint came with the seat (e2e G5 run 2: hint-race-forming): the line follows it, never under it
            if (waited < 160) Bukkit.getScheduler().runTaskLater(plugin, () -> seatedLine(b, p, waited + 10), 10L);
            return;
        }
        Race race = race(r);
        String key = switch (r.mode) {
            case TRIAL -> "race-seated-trial";
            case PROVING -> r.track.drift() ? "race-seated-drift" : "race-seated-proving";
            case RACE -> race != null && race.s.phase() == RaceSession.Phase.FORMING ? race.s.warmUp() ? "race-seated-warm-up"
                    : race.s.driver(r.id.toString()).ready ? "race-seated-ready" : "race-seated-forming" : "race-seated-race";
        };
        key = plugin.messenger().keyFor(p, key);
        p.sendActionBar(drift.teaches(r) ? Component.empty() : msg(key));
        log("seated-line", p, Map.of("key", key));
    }

    /** The time trial's boss bar: track, lap, the lap clock, the last checkpoint's delta to the best, the best. */
    private Component trialTitle(RaceRun r) {
        Timing tm = r.timing();
        double best = tm.bestLap();
        Component lap;
        if (r.standing && Double.isNaN(tm.lapStart())) lap = msg("race-hud-ready");
        else if (Double.isNaN(tm.lapStart())) lap = msg("race-hud-flying");
        else {
            Component clock = msg(tm.invalid() == null ? "race-hud-clock" : "race-hud-clock-invalid", ph("t", RaceText.clock(r.t - tm.lapStart())));
            Component d = tm.passed() > 1 ? delta(tm.lastDelta()) : Component.empty();
            lap = d.equals(Component.empty()) ? clock : msg("race-hud", pc("clock", clock), pc("delta", d));   // (no gap for a delta there isn't)
        }
        return msg("race-bar-trial", ph("track", r.track.name), ph("n", Integer.toString(tm.laps() + 1)), pc("lap", lap),
                ph("best", LapTime.format(best)));
    }

    /** "▲ +1.2  ▼ +3.0" for the boss bar: the gap to the car ahead and behind, only the ones there are (core RaceText). */
    private Component gaps(RaceRun r, Race race, RaceSession.Driver d) {
        List<String> pos = race.s.positions();
        int i = pos.indexOf(d.id);
        String ahead = i > 0 ? RaceText.gap(race.gaps.gap(pos.get(i - 1), d.id)) : "";
        String behind = i >= 0 && i + 1 < pos.size() ? RaceText.gap(race.gaps.gap(d.id, pos.get(i + 1))) : "";
        Component gaps = Component.empty();
        if (!ahead.isEmpty() || !behind.isEmpty()) gaps = gaps.append(msg("race-hud-sep"));
        if (!ahead.isEmpty()) gaps = gaps.append(msg("race-hud-ahead", ph("g", ahead)));
        if (!ahead.isEmpty() && !behind.isEmpty()) gaps = gaps.append(Component.text("  "));
        if (!behind.isEmpty()) gaps = gaps.append(msg("race-hud-behind", ph("g", behind)));
        return gaps;
    }

    /** How far round the lap the car is (0..1), for the boss bar. */
    private static double frac(RaceRun r) {
        if (!r.havePose || Double.isNaN(r.along)) return 0;
        double len = r.track.built.length;
        return len <= 0 ? 0 : Math.max(0, Math.min(1, (r.along < 0 ? 0 : r.along) / len));
    }

    private void raceHudBars(RaceRun r, Race race, double now) {
        RaceSession.Driver d = race.s.driver(r.id.toString());
        if (d == null) return;
        int laps = race.s.rules().laps();
        switch (race.s.phase()) {
            case FORMING -> {
                if (race.s.warmUp()) {
                    RaceHud.bar(r, msg("race-bar-warm-up", ph("track", race.track.name)), 1f, BossBar.Color.WHITE);
                    return;
                }
                long ready = race.s.drivers().stream().filter(x -> x.ready).count();
                RaceHud.bar(r, msg("race-bar-forming", ph("n", Integer.toString(race.s.drivers().size())),
                                ph("max", Integer.toString(race.s.rules().maxPlayers())), ph("ready", Long.toString(ready)),
                                ph("s", Long.toString((long) Math.ceil(race.s.formingLeft(now))))),
                        (float) (race.s.formingLeft(now) / race.s.rules().forming()), BossBar.Color.WHITE);
            }
            case GRID, LIGHTS -> RaceHud.bar(r, msg("race-bar-grid", ph("track", race.track.name),
                    ph("place", RaceText.place(d.slot + 1))), 1f, BossBar.Color.WHITE);
            case RACING -> {
                int place = race.s.positions().indexOf(d.id) + 1;
                if (d.finished) {
                    int certain = race.s.finalPlace(d.id);
                    RaceHud.bar(r, msg(certain > 0 ? "race-bar-finished" : "race-bar-finished-open", ph("place", RaceText.place(certain)),
                            ph("t", LapTime.format(d.total(race.s.start())))), 1f, BossBar.Color.GREEN);
                    return;
                }
                if (d.timedOut) {
                    RaceHud.bar(r, msg("race-bar-time-up"), 1f, BossBar.Color.WHITE);
                    return;
                }
                if (d.dnf) {
                    RaceHud.bar(r, msg("race-bar-out"), 1f, BossBar.Color.WHITE);
                    return;
                }
                int lap = Math.min(laps, r.timing.laps() + 1);
                boolean last = lap == laps && race.track.circuit();
                double lt = r.t - r.timing.lapStart();
                Component clock = msg("race-hud-clock", ph("t", RaceText.clock(Double.isNaN(lt) || lt < 0 ? 0 : lt)));
                Component t = last ? msg("race-bar-final", ph("place", RaceText.place(place)), pc("clock", clock), pc("gaps", gaps(r, race, d)))
                        : msg("race-bar-race", ph("n", Integer.toString(lap)), ph("laps", Integer.toString(laps)), ph("place", RaceText.place(place)),
                                pc("clock", clock), pc("gaps", gaps(r, race, d)));
                RaceHud.bar(r, t, (float) ((lap - 1 + frac(r)) / laps), last ? BossBar.Color.RED : BossBar.Color.WHITE);
            }
            case RESULTS, CLOSED -> RaceHud.bar(r, msg("race-bar-results", ph("track", race.track.name)), 1f, BossBar.Color.WHITE);
        }
    }

    private void raceSidebar(RaceRun r, Race race) {
        List<RaceHud.Row> lines = new ArrayList<>();
        List<String> pos = race.s.phase() == RaceSession.Phase.FORMING ? race.s.drivers().stream().map(d -> d.id).toList() : race.s.positions();
        String lead = pos.isEmpty() ? null : pos.get(0);
        Records.Best best = racing.records().personal(Records.Board.RACE, race.track.id, r.car, r.id.toString());
        Records.Best rec = racing.records().carRecord(Records.Board.RACE, race.track.id, r.car);
        int room = 15 - (best == null ? 0 : 1) - (rec == null ? 0 : 1);
        for (int i = 0; i < pos.size() && lines.size() < room; i++) {
            RaceSession.Driver d = race.s.driver(pos.get(i));
            String gap;
            if (race.s.phase() == RaceSession.Phase.FORMING) gap = d.ready ? "ready" : "";
            else if (d.dnf) gap = "out";
            else if (i == 0) gap = "";
            else {
                int down = race.gaps.lapsDown(lead, d.id);
                gap = down > 0 ? "+" + down + " lap" + (down > 1 ? "s" : "") : RaceText.gap(race.gaps.gap(lead, d.id));
            }
            Component pen = d.penalty > 0 ? msg("race-side-pen", ph("p", Integer.toString((int) Math.round(d.penalty))))
                    : d.warnings > 0 ? msg("race-side-warn", ph("n", Integer.toString(d.warnings))) : Component.empty();
            boolean you = d.id.equals(r.id.toString());
            lines.add(new RaceHud.Row(msg(you ? "race-side-row-you" : "race-side-row", ph("p", Integer.toString(i + 1)),
                    ph("name", d.name), ph("gap", gap), pc("pen", pen)), RaceText.rowRank(you, i + 1)));
        }
        if (best != null) lines.add(new RaceHud.Row(msg("race-side-race-pb", ph("t", best.time())), RaceText.ROW_BEST));
        if (rec != null) lines.add(new RaceHud.Row(msg("race-side-race-record", ph("t", rec.time()), ph("who", rec.name())), RaceText.ROW_BEST + 1));
        RaceHud.sidebar(r.player, msg("race-side-title", ph("track", race.track.name)), lines);
    }

    private void trialSidebar(RaceRun r) {
        List<RaceHud.Row> lines = new ArrayList<>();
        Records.Best pb = racing.records().personal(r.track.id, r.car, r.id.toString());
        Records.Best rec = racing.records().carRecord(r.track.id, r.car);
        // left out first where they don't fit: the car, a record nobody has, bronze, silver; your own time stays
        lines.add(new RaceHud.Row(msg("race-side-car", ph("car", carName(r.car))), 7));
        lines.add(new RaceHud.Row(msg("race-side-pb", ph("t", pb == null ? "-" : pb.time())), 0));
        lines.add(new RaceHud.Row(msg("race-side-record", ph("t", rec == null ? "-" : rec.time()), ph("who", rec == null ? "" : rec.name())),
                rec == null ? 6 : 1));
        Medals.Times by = medalTimes(r.track, r.car);
        if (medalsOn() && by == null) lines.add(new RaceHud.Row(msg("race-side-medals-none"), 5));
        else if (medalsOn()) {
            Medals.Medal have = medal(r.track, r.car, r.id);
            for (Medals.Medal md : new Medals.Medal[] {Medals.Medal.GOLD, Medals.Medal.SILVER, Medals.Medal.BRONZE}) {
                lines.add(new RaceHud.Row(msg("race-side-" + medalWord(md), ph("t", LapTime.format(by.target(md))), ph("got", have.ordinal() >= md.ordinal() ? " ✔" : "")),
                        md == Medals.Medal.GOLD ? 2 : md == Medals.Medal.SILVER ? 4 : 5));
            }
        }
        Timing tm = r.timing();
        if (tm.laps() > 0) lines.add(new RaceHud.Row(msg("race-side-session", ph("n", Integer.toString(tm.laps())), ph("t", LapTime.format(tm.bestLap()))), 3));
        RaceHud.sidebar(r.player, msg("race-side-title", ph("track", r.track.name)), lines);
    }

    // ------------------------------------------------------------------ races

    RaceSession.Rules rules(RaceWorld.Track t) {
        ConfigurationSection c = racing.section("races");
        RaceSession.Rules d = RaceSession.Rules.defaults(Math.max(1, t.circuit() ? t.built.spec.laps : 1));
        if (c == null) return d;
        RaceSession.Grid grid;
        try {
            grid = RaceSession.Grid.valueOf(c.getString("grid", "reverse").toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            grid = RaceSession.Grid.REVERSE;
        }
        int max = Math.min(c.getInt("max-players", d.maxPlayers()), Math.max(1, t.built.grid.size()));
        int min = Math.min(max, c.getInt("min-players", d.minPlayers()));
        return new RaceSession.Rules(d.laps(), min, max, c.getDouble("forming-seconds", d.forming()), d.gridSeconds(),
                d.lightInterval(), d.holdMin(), d.holdMax(), c.getInt("warnings", d.warnings()), c.getDouble("penalty-seconds", d.cutPenalty()),
                c.getDouble("finish-timeout", d.finishTimeout()), c.getDouble("results-seconds", d.resultsSeconds()), grid);
    }

    /** A forming race anyone can still join (the quick race joins it). */
    Race forming() {
        for (Race r : races) if (r.s.phase() == RaceSession.Phase.FORMING && r.s.drivers().size() < r.s.rules().maxPlayers()) return r;
        return null;
    }

    /** Opens a race on copy 0 of a track (one-make with {@code car}, or a class race) and puts the opener on the grid. */
    Race open(Player p, RaceWorld.Track t, String car, String cls) {
        return open(p, t, car, cls, 0);
    }

    /** {@code laps} > 0: that many laps instead of the track's (the e2e's short race; players never choose it). */
    Race open(Player p, RaceWorld.Track t, String car, String cls, int laps) {
        return open(p, t, car, cls, laps, 0);
    }

    /** {@code hold} &gt; 0: a rematch, which waits that long for whoever is late. */
    private Race open(Player p, RaceWorld.Track t, String car, String cls, int laps, double hold) {
        if (!t.ready || t.proving()) return null;
        for (Race r : races) if (r.track == t && r.s.phase() != RaceSession.Phase.CLOSED) return r;
        RaceSession.Rules rules = rules(t);
        if (laps > 0) rules = new RaceSession.Rules(laps, rules.minPlayers(), rules.maxPlayers(), rules.forming(), rules.gridSeconds(),
                rules.lightInterval(), rules.holdMin(), rules.holdMax(), rules.warnings(), rules.cutPenalty(), rules.finishTimeout(),
                rules.resultsSeconds(), rules.grid());
        Race race = new Race(t, car, cls, new RaceSession(rules, now(), random::nextDouble, hold));
        races.add(race);
        instances.raceCopyHolder(t.id).ifPresent(holder -> {           // a trialist on copy 0 moves to another copy
            Player h = Bukkit.getPlayer(UUID.fromString(holder));
            RaceRun hr = h == null ? null : run(h);
            if (hr != null && h == p) {
                end(hr, false, "opened a race");                  // the opener's own time trial: they join the race next
            } else if (hr != null) {
                end(hr, false, "the copy is needed for a race");
                plugin.messenger().send(h, "race-copy-moved", Messenger.Channel.CHAT, ph("track", t.name));
                trial(h, t, hr.car);
            } else {
                instances.release(holder);
            }
        });
        for (Player o : Bukkit.getOnlinePlayers())
            if (o != p) plugin.messenger().send(o, "race-opened", Messenger.Channel.CHAT, ph("who", p.getName()), ph("track", t.name));
        log("open", p, Map.of("track", t.id, "car", String.valueOf(car), "class", String.valueOf(cls)));
        return race;
    }

    /**
     * Joins a forming race in {@code car} (a one-make race: its car, a class race: one of its class, whatever was asked).
     * False: not in it (full, already started), and told so.
     */
    boolean join(Player p, Race race, String car) {
        if (race.car != null) car = race.car;
        else if (!classCars(race.cls).contains(car)) car = classCars(race.cls).stream().findFirst().orElse(null);
        if (race.s.phase() == RaceSession.Phase.FORMING && race.s.driver(p.getUniqueId().toString()) != null) {
            say(p, "race-already-in", Messenger.Channel.CHAT);
            return true;
        }
        if (car == null || !race.s.canJoin(p.getUniqueId().toString())) {
            plugin.messenger().send(p, "race-full", Messenger.Channel.CHAT);
            return false;
        }
        RaceRun old = run(p);
        if (old != null) end(old, false, "joined another race");
        Race in = raceOf(p);
        if (in != null && in != race) leaveRace(p, in, "joined another race");
        String id = p.getUniqueId().toString();
        Records.Best pb = racing.records().personal(race.track.id, car, id);
        var ref = race.track.ref.car(race.track.built, car);
        handle(race, race.s.join(id, p.getName(), pb == null ? Double.NaN : pb.lap(), ref == null ? Double.NaN : ref.lap(), now()));
        int slot = race.s.driver(id).box;
        BuiltTrack.Pose pose = race.track.world(0, race.track.built.grid.get(Math.min(slot, race.track.built.grid.size() - 1)));
        RaceRun r = spawn(p, race.track, 0, car, RaceRun.Mode.RACE, pose, x -> {
            if (race.s.held() || race.s.phase() == RaceSession.Phase.FORMING && !race.s.warmUp()) mods.hold(x.body);
        });
        if (r == null) {
            handle(race, race.s.leave(id, now()));
            racing.toLobby(p);
            return false;
        }
        r.timing = new Timing(race.track.courses.get(0), false);
        r.limits = new Limits(race.track.courses.get(0), race.track.ref.reference(race.track.built, car), race.track.built.spec.limits.cutSecondsRace());
        race.runs.put(id, r);
        race.carOf.put(id, car);
        if (!race.group.contains(id)) race.group.add(id);
        racing.picked(p, race.track.id);
        // (racers see who is in and who is ready in the sidebar; the action bar, not chat, so the grid and the lights
        // later have a clean screen: supervisor 12-23)
        for (RaceRun o : race.runs.values())
            plugin.messenger().send(o.player, "race-joined", Messenger.Channel.ACTIONBAR, ph("who", p.getName()),
                    ph("n", Integer.toString(race.s.drivers().size())), ph("max", Integer.toString(race.s.rules().maxPlayers())));
        plugin.hints().offer(p, race.s.warmUp() ? "race-warm-up" : "race-forming");
        log("join", p, Map.of("track", race.track.id, "car", car, "slot", slot));
        return true;
    }

    void ready(Player p) {
        Race race = raceOf(p);
        if (race == null) return;
        RaceSession.Driver d = race.s.driver(p.getUniqueId().toString());
        if (d == null) return;
        handle(race, race.s.ready(d.id, !d.ready, now()));
    }

    /** Out of a race (the menu): forming = gone from it; running = DNF. */
    void leaveRace(Player p, Race race, String why) {
        RaceRun r = run(p);
        if (r != null && race.runs.get(p.getUniqueId().toString()) == r) end(r, true, why);
        else {
            droppedOut(race, p.getUniqueId().toString(), why);
            handle(race, race.s.leave(p.getUniqueId().toString(), now()));
        }
        race.group.remove(p.getUniqueId().toString());
    }

    private void all(Race race, java.util.function.Consumer<RaceRun> f) {
        for (RaceRun r : List.copyOf(race.runs.values())) if (!r.ending && r.player != null && r.player.isOnline()) f.accept(r);
    }

    private RaceRun runOf(Race race, String id) {
        return id == null ? null : race.runs.get(id);
    }

    /** What the session said, on screen and in the world. */
    void handle(Race race, List<RaceSession.Out> outs) {
        double now = now();
        for (RaceSession.Out o : outs) {
            RaceRun who = runOf(race, o.who());
            switch (o.kind()) {
                case JOINED, LEFT, FORMING_LEFT, POSITIONS -> { }
                case READY -> {
                    if (who != null && o.value() > 0)
                        all(race, r -> plugin.messenger().send(r.player, "race-ready", Messenger.Channel.ACTIONBAR, ph("who", who.name)));
                }
                case GATHER -> all(race, r -> {                    // the next driver is here: from the warm-up to the boxes
                    r.resetAsked = Double.NaN;
                    r.holdUntil = Double.NaN;
                    BuiltTrack.Pose box = race.track.world(0, race.track.built.grid.get(Math.min(race.s.driver(r.id.toString()).box, race.track.built.grid.size() - 1)));
                    place(r, box, false);                         // (no car yet: arrive puts it there, held)
                    if (r.body != null) mods.hold(r.body);
                    r.timing = new Timing(race.track.courses.get(0), false);
                    r.flashUntil = Double.NaN;
                    say(r.player, race.s.driver(r.id.toString()).ready ? "race-gather-ready" : "race-gather", Messenger.Channel.CHAT);
                });
                case WARM_UP -> all(race, r -> {
                    if (r.body != null) mods.release(r.body);
                    plugin.messenger().send(r.player, "race-warm-up", Messenger.Channel.CHAT);
                });
                case CANCELLED -> all(race, r -> {
                    plugin.messenger().send(r.player, "race-cancelled", Messenger.Channel.CHAT);
                    end(r, true, "the race was called off");
                });
                case GRID -> {
                    for (int i = 0; i < o.order().size(); i++) {
                        RaceRun r = runOf(race, o.order().get(i));
                        if (r == null) continue;
                        if (r.player != null && r.player.isOnline()) racing.menus().closeRun(r.player);
                        place(r, gridSlot(r), false);             // (no car yet: arrive puts it there)
                        if (r.body != null) mods.hold(r.body);
                        r.holdUntil = Double.NaN;
                        // the grid and the lights keep the screen clean (supervisor 12-23): no chat from racing from here
                        // to GO; the slot (and that the car is held) on the action bar, nothing else
                        say(r.player, "race-grid-slot", Messenger.Channel.ACTIONBAR, ph("place", RaceText.place(i + 1)));
                    }
                    log("grid", null, Map.of("order", o.order()));
                }
                case GET_READY -> all(race, r -> {
                    RaceHud.title(r.player, msg("race-count", ph("n", Integer.toString((int) o.value()))), msg("race-get-ready"), 22);
                    RaceHud.sound(r.player, Sound.BLOCK_NOTE_BLOCK_HAT, 1.0f);
                });
                case LIGHT -> {
                    int on = (int) o.value();
                    world.lights(race.track, on);
                    Component lights = msg("race-lights", ph("on", "● ".repeat(on).trim()), ph("off", on < 5 ? " " + "● ".repeat(5 - on).trim() : ""));
                    all(race, r -> {
                        RaceHud.title(r.player, lights, Component.empty(), 60);
                        RaceHud.sound(r.player, Sound.BLOCK_NOTE_BLOCK_PLING, 0.7f);
                    });
                    log("light", null, Map.of("on", on));
                }
                case GO -> {
                    if (!race.announced) plugin.getLogger().warning("race: lights out before the grid's release was announced (lights too short for the lead?)");
                    race.announced = true;
                    mods.releaseNow(cars(race));                  // only a car placed after the announcement is still held
                    world.lights(race.track, 0);
                    double go = o.value();
                    all(race, r -> {
                        r.timing.startClock(go);
                        r.trace.start(go);
                        r.dirtyLap = true;                         // lap 1 is a standing start: never a record
                        RaceHud.title(r.player, msg("race-go"), Component.empty(), 20);
                        RaceHud.sound(r.player, Sound.BLOCK_NOTE_BLOCK_PLING, 1.4f);
                    });
                    log("go", null, Map.of("at", go));
                }
                case WARNING -> {
                    if (who != null) {
                        flash(who, msg("race-warning", ph("n", Integer.toString((int) o.value())), ph("max", Integer.toString(race.s.rules().warnings())),
                                ph("p", Integer.toString((int) race.s.rules().cutPenalty()))), 3);
                        RaceHud.sound(who.player, Sound.BLOCK_NOTE_BLOCK_BASS, 0.8f);
                        plugin.hints().offer(who.player, "race-limits", ph("n", Integer.toString(race.s.rules().warnings())),
                                ph("p", Integer.toString((int) race.s.rules().cutPenalty())));
                    }
                }
                case PENALTY -> {
                    if (who != null) {
                        flash(who, msg("race-penalty", ph("p", Integer.toString((int) o.value()))), 3);
                        RaceHud.sound(who.player, Sound.BLOCK_NOTE_BLOCK_BASS, 0.5f);
                    }
                }
                case LAP -> {
                    if (who != null) RaceHud.sound(who.player, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1f);
                }
                case FINISHED -> {
                    if (who != null) {
                        RaceSession.Driver d = race.s.driver(who.id.toString());
                        RaceHud.title(who.player, msg("race-finished-title-open"), msg("race-finished-sub", ph("t", LapTime.format(d.total(race.s.start())))), 60);
                        RaceHud.sound(who.player, Sound.ENTITY_PLAYER_LEVELUP, 1f);
                        log("finished", who.player, Map.of("time", d.total(race.s.start())));
                        // (from the pose feed, inside the cars' step: the car goes on the next tick, never mid-step)
                        RaceRun done = who;
                        Bukkit.getScheduler().runTask(plugin, () -> finishedOff(done));
                    }
                }
                case PLACE -> {                                    // a moment later, when it is certain (RaceSession.soonest)
                    if (who != null) {
                        int place = (int) o.value();
                        RaceSession.Driver d = race.s.driver(who.id.toString());
                        RaceHud.title(who.player, msg("race-finished-title", ph("place", RaceText.place(place))),
                                msg("race-finished-sub", ph("t", LapTime.format(d.total(race.s.start())))), 60);
                        if (place == 1) RaceHud.sound(who.player, Sound.UI_TOAST_CHALLENGE_COMPLETE, 1f);
                        log("place", who.player, Map.of("place", place, "time", d.total(race.s.start()), "after", now() - d.finishTime));
                    }
                }
                case TIMED_OUT -> {
                    if (who != null) {
                        RaceHud.title(who.player, msg("race-time-up-title"), msg("race-time-up-sub"), 60);
                        log("timed-out", who.player, Map.of("place", (int) o.value()));
                        Bukkit.getScheduler().runTask(plugin, () -> finishedOff(who));
                    }
                }
                case DNF -> {
                    RaceSession.Driver d = race.s.driver(o.who());
                    if (d != null && !o.order().isEmpty()) {
                        plugin.getLogger().info("race: " + d.name + " is out on " + race.track.id + ": " + o.order().get(0));
                        log("out", null, Map.of("who", d.name, "why", o.order().get(0)));
                    }
                    if (d != null) all(race, r -> plugin.messenger().send(r.player, "race-dnf", Messenger.Channel.CHAT, ph("who", d.name)));
                }
                case RESULTS -> results(race, o.order(), now);
                case AGAIN -> again(race, o.value() > 0 ? RaceVote.Choice.NEXT : RaceVote.Choice.SAME, o.order());
                case CLOSED -> all(race, r -> end(r, true, "the race is closed"));      // whoever isn't in the next race: the lobby
            }
        }
    }

    /** Alone in a forming race: free laps, timed on screen only (no record: the next driver can end one at any moment). */
    private void warmUpPose(RaceRun r, Race race, double t) {
        if (r.speed > 1) race.s.alive(now());
        for (Timing.Event e : r.timing.move(t, r.x, r.y, r.z)) {
            switch (e.kind()) {
                case LAP -> {
                    flash(r, msg("race-lap", ph("t", LapTime.format(e.value())), pc("delta", delta(e.delta()))), 4);
                    RaceHud.sound(r.player, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1f);
                    log("warm-up-lap", r.player, Map.of("time", e.value()));
                }
                case WRONG_WAY -> RaceHud.title(r.player, msg("race-wrong-way"), Component.empty(), 30);
                default -> { }
            }
        }
    }

    private void racePose(RaceRun r, double t, CarView at) {
        Race race = race(r);
        if (race != null && race.s.warmUp()) {
            warmUpPose(r, race, t);
            return;
        }
        if (race == null || race.s.phase() != RaceSession.Phase.RACING) return;
        RaceSession.Driver d = race.s.driver(r.id.toString());
        if (d == null || d.done()) return;
        if (CarNet.byHand(r.body)) race.byHand.add(d.id);
        double now = now();
        List<Timing.Event> ev = r.timing.move(t, r.x, r.y, r.z);
        double lastAt = Double.NaN;
        for (Timing.Event e : ev) {
            switch (e.kind()) {
                case CHECKPOINT -> {
                    lastAt = e.time();
                    double gap = raceDelta(r, e);
                    if (!Double.isNaN(gap)) flash(r, msg("race-checkpoint-race", pc("delta", delta(gap))), 2);
                }
                case LAP -> {
                    lastAt = e.time();
                    boolean clean = e.valid() && !r.dirtyLap;
                    String trace = r.trace.lap(e.value());
                    if (e.valid() && (Double.isNaN(race.fastest) || e.value() < race.fastest)) {
                        race.fastest = e.value();
                        race.fastestId = r.id.toString();
                    }
                    Records.Result res = !clean ? null : racing.best(Records.Board.RACE, r.player, race.track.id, r.car, e.value(),
                            r.timing.lastLapSplits(), trace, refRatio(r, e.value()), r.byHand);
                    r.dirtyLap = r.byHand = false;
                    flash(r, msg(res != null && res.carRecord() ? "race-lap-race-record" : res != null && res.personal() ? "race-lap-race-pb" : "race-lap",
                            ph("t", LapTime.format(e.value())), pc("delta", res == null || res.before() == null ? Component.empty() : delta(e.value() - res.before().lap()))), res != null && res.any() ? 5 : 3);
                    if (res != null && res.any()) plugin.hints().offer(r.player, "race-records");
                    log("race-lap", r.player, Map.of("time", e.value(), "clean", clean, "pb", res != null && res.personal(),
                            "record", res != null && res.carRecord()));
                    handle(race, race.s.lap(d.id, e.lap(), e.value(), e.valid(), e.time(), now));
                }
                case LAP_START -> r.trace.start(e.time());
                case MISSED -> flash(r, msg(r.player, "race-missed"), 3);
                case WRONG_WAY -> RaceHud.title(r.player, msg("race-wrong-way"), Component.empty(), 30);
                default -> { }
            }
        }
        if (!Double.isNaN(lastAt)) race.gaps.passed(d.id, r.timing.laps(), r.timing.passed(), lastAt);
        if (!d.finished) handle(race, race.s.progress(d.id, r.timing.laps(), r.timing.passed(), Double.isNaN(lastAt) ? d.progressAt : lastAt, r.along));
        if (!d.finished) handle(race, race.s.soonest(d.id, t + wayToLine(r) / FASTEST));
        Limits.Cut cut = r.limits.step(t, r.x, r.z, wheels(r.body, at));
        if (cut != null) {
            r.dirtyLap = true;
            log("cut", r.player, Map.of("saved", cut.saved()));
            handle(race, race.s.cut(d.id));
        }
    }

    /** No car is this fast (blocks/s): for how soon somebody could be at the line. */
    private static final double FASTEST = 120;

    /** Straight from the car to the line where the race ends, at least. */
    private static double wayToLine(RaceRun r) {
        var course = r.track.courses.get(r.copy);
        Course.Gate g = course.gates().get(course.circuit() ? 0 : course.gates().size() - 1);
        return Math.max(0, Math.hypot((g.ax() + g.bx()) / 2 - r.x, (g.az() + g.bz()) / 2 - r.z) - Math.hypot(g.bx() - g.ax(), g.bz() - g.az()) / 2);
    }

    /**
     * A checkpoint in a race against the driver's own best race lap (its board, never the time trial's), from lap 2 on:
     * lap 1 starts standing on the grid. NaN: nothing to compare with.
     */
    private double raceDelta(RaceRun r, Timing.Event e) {
        Records.Best best = racing.records().personal(Records.Board.RACE, r.track.id, r.car, r.id.toString());
        if (best == null || r.timing.laps() == 0 || e.gate() < 0 || e.gate() >= best.splits().length) return Double.NaN;
        return e.value() - best.splits()[e.gate()];
    }

    /** How long the big result stays on screen, ticks. */
    private static final int RESULT_TITLE = 120;

    private void results(Race race, List<String> order, double now) {
        double start = race.s.start();
        List<Component> lines = new ArrayList<>();
        lines.add(msg("race-results-head", ph("track", race.track.name)));
        Map<String, Records.Result> times = raceTimes(race, order);
        for (int i = 0; i < order.size(); i++) {
            RaceSession.Driver d = race.s.driver(order.get(i));
            if (d.timedOut) {
                lines.add(msg("race-results-time-up", ph("p", Integer.toString(i + 1)), ph("who", d.name),
                        ph("pct", Integer.toString((int) (100 * d.share(race.s.rules().laps(), race.track.built.length))))));
            } else if (d.dnf || !d.finished) {
                lines.add(msg("race-results-dnf", ph("p", Integer.toString(i + 1)), ph("who", d.name)));
            } else {
                Component pen = d.penalty > 0 ? msg("race-results-pen", ph("p", Integer.toString((int) Math.round(d.penalty)))) : Component.empty();
                lines.add(msg("race-results-row", ph("p", Integer.toString(i + 1)), ph("who", d.name), ph("t", LapTime.format(d.total(start))), pc("pen", pen)));
            }
            racing.records().raced(d.id, d.name, race.s.finalPlace(d.id));
        }
        if (race.fastestId != null) {
            RaceSession.Driver f = race.s.driver(race.fastestId);
            if (f != null) lines.add(msg("race-results-fastest", ph("who", f.name), ph("t", LapTime.format(race.fastest))));
        }
        recordLines(race, times, lines);
        racing.save();
        race.resultLines = List.copyOf(lines);
        // results first (car-nerd review G4 item 2): your place and time as a title, the table in chat, and only then,
        // a few seconds later, the race-again dialog with the table as its body
        all(race, r -> {
            for (Component c : lines) r.player.sendMessage(Brand.tag().append(Component.space()).append(c));
            String id = r.id.toString();
            Records.Result time = times.get(id);
            if (time != null && time.personal() && !time.carRecord())
                r.player.sendMessage(Brand.tag().append(Component.space()).append(msg("race-results-your-time", ph("t", LapTime.format(race.s.driver(id).total(start))))));
            int place = race.s.finalPlace(id);
            RaceSession.Driver d = race.s.driver(id);
            boolean out = d == null || d.dnf || !d.finished;
            Component title = d != null && d.timedOut ? msg("race-results-title-time-up", ph("place", RaceText.place(place))) : out ? msg("race-results-title-out") : msg("race-results-title", ph("place", RaceText.place(place)), ph("t", LapTime.format(d.total(start))));
            // the time in it is wide: the sidebar comes back when it has gone, and the last lap's line makes way for it
            RaceHud.title(r.player, title, null, RESULT_TITLE);
            r.player.sendActionBar(Component.empty());
            RaceHud.clearSidebar(r.player);
            r.sidebarFrom = ticks + RESULT_TITLE;
            Bukkit.getScheduler().runTask(plugin, () -> finishedOff(r));       // nobody stays on a finished track
        });
        double voteAfter = cfg().getDouble("races.vote-after-seconds", 7);       // (results-seconds, the vote's time, includes it)
        Map<String, String> names = new HashMap<>();
        for (var d : race.s.drivers()) names.put(d.id, d.name);
        log("results", null, Map.of("order", order.stream().map(id -> names.getOrDefault(id, id)).toList(),
                "fastest", Double.isNaN(race.fastest) ? -1 : race.fastest));
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (race.s.phase() != RaceSession.Phase.RESULTS) return;
            all(race, r -> { if (!race.s.voted(r.id.toString())) racing.menus().vote(r.player, race.resultLines); });
            log("vote-open", null, Map.of());
        }, Math.round(voteAfter * 20));
    }

    /** Every finisher's race time on its own board (the track's full distance only), by driver. */
    private Map<String, Records.Result> raceTimes(Race race, List<String> order) {
        Map<String, Records.Result> out = new HashMap<>();
        if (race.s.rules().laps() != rules(race.track).laps()) return out;
        for (String id : order) {
            RaceSession.Driver d = race.s.driver(id);
            Player p = Bukkit.getPlayer(UUID.fromString(id));
            String car = race.carOf.get(id);
            if (d.finished && !d.dnf && p != null && car != null)
                out.put(id, racing.best(Records.Board.DISTANCE, p, race.track.id, car, d.total(race.s.start()), new double[0], null, Double.NaN, race.byHand.contains(id)));
        }
        return out;
    }

    /** Under the results: which record fell in this race, by its name, or the ones that still stand (a one-make race). */
    private void recordLines(Race race, Map<String, Records.Result> times, List<Component> lines) {
        times.forEach((id, res) -> {
            Records.Best now = racing.records().carRecord(Records.Board.DISTANCE, race.track.id, race.carOf.get(id));
            if (res.carRecord() && now != null && now.uuid().equals(id))
                lines.add(msg("race-results-new-time-record", ph("who", now.name()), ph("t", now.time()), ph("car", carName(race.carOf.get(id)))));
        });
        if (race.car == null) return;
        for (Records.Board b : List.of(Records.Board.RACE, Records.Board.DISTANCE)) {
            Records.Best rec = racing.records().carRecord(b, race.track.id, race.car);
            if (rec != null) lines.add(msg(b == Records.Board.RACE ? "race-results-lap-record" : "race-results-time-record",
                    ph("who", rec.name()), ph("t", rec.time())));
        }
    }

    /** The results table of the player's race (empty: none). */
    List<Component> resultsOf(Player p) {
        RaceRun r = run(p);
        Race race = r == null ? null : race(r);
        return race == null ? List.of() : race.resultLines;
    }

    void vote(Player p, RaceVote.Choice c) {
        for (Race race : races) {
            if (race.s.vote(p.getUniqueId().toString(), c)) {
                all(race, r -> plugin.messenger().send(r.player, "race-voted", Messenger.Channel.CHAT, ph("who", p.getName()),
                        ph("choice", c == RaceVote.Choice.SAME ? "same track" : "next track")));
                return;
            }
        }
    }

    /**
     * The vote is over: {@code coming} race again (same or next track), everyone straight onto the new grid. First all of
     * them join, then all are ready: the grid is drawn as soon as everyone in the race is ready (12-27: joined and readied
     * one by one, the first two started it and the third was told it had started). Whoever isn't coming goes to the lobby
     * (CLOSED follows).
     */
    private void again(Race race, RaceVote.Choice choice, List<String> coming) {
        Map<Player, String> group = new LinkedHashMap<>();        // who, and the car they drove
        for (String id : coming) {
            RaceRun r = race.runs.get(id);
            if (r == null || r.ending || !r.player.isOnline()) continue;
            group.put(r.player, r.car);
            end(r, false, "the next race");
        }
        if (group.isEmpty()) return;
        List<RaceVote.Track> tracks = world.tracks().values().stream().filter(t -> !t.proving())
                .map(t -> new RaceVote.Track(t.id, rules(t).maxPlayers(), t.ready && oneMake(t) != null && raceCopyFree(t))).toList();
        RaceWorld.Track next = world.track(RaceVote.track(tracks, race.track.id, choice, group.size()));
        String cls = race.cls != null && classesFor(next).contains(race.cls) ? race.cls : null;
        String car = cls != null ? null : race.car != null && next == race.track ? race.car : oneMake(next);
        Race nr = open(group.keySet().iterator().next(), next, car, cls, 0, cfg().getDouble("races.rematch-hold"));
        group.forEach((p, drove) -> {
            plugin.messenger().send(p, "race-vote-result", Messenger.Channel.CHAT, ph("track", next.name));
            if (nr == null || !join(p, nr, drove)) racing.toLobby(p);
        });
    }

    List<String> classCars(String cls) {
        if (cls == null) return List.of();
        List<String> out = new ArrayList<>(racing.classes().getOrDefault(cls, List.of()));
        out.removeIf(c -> cars.model(c) == null);
        return out;
    }

    // ------------------------------------------------------------------ tests and logs

    void log(String event, Player p, Map<String, ?> more) {
        if (!plugin.testHooks().active()) return;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("event", event);
        if (p != null) m.put("player", p.getName());
        m.putAll(more);
        plugin.testHooks().log("SMPRACE", m);
    }

    /** Blocks of road ahead of the car whose chunks the player's client has been sent, up to 256 (the e2e: no void at speed). */
    private static double roadSent(RaceRun r) {
        if (r.player == null || Double.isNaN(r.along)) return -1;
        BuiltTrack t = r.track.built;
        int[] o = r.track.offsets.get(r.copy);
        int n = t.samples.size();
        double step = t.samples.get(1).s() - t.samples.get(0).s();
        int at = 0;
        while (at < n - 1 && t.samples.get(at + 1).s() <= r.along) at++;
        for (int i = 0; i * step <= 256; i++) {
            int k = at + i;
            if (k >= n && !r.track.circuit()) return i * step;
            BuiltTrack.Sample p = t.samples.get(k % n);
            if (!r.player.isChunkSent(org.bukkit.Chunk.getChunkKey((int) Math.floor(p.x() + o[0]) >> 4, (int) Math.floor(p.z() + o[2]) >> 4))) return i * step;
        }
        return 256;
    }

    private Object testState(String a) {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> tr = new LinkedHashMap<>();
        for (RaceWorld.Track t : world.tracks().values()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("ready", t.ready);
            m.put("kind", t.built.spec.kind.name());
            m.put("copies", t.copies());
            m.put("cars", carsFor(t));
            m.put("oneMake", String.valueOf(oneMake(t)));
            m.put("ref", t.ref.matches(t.built));
            Map<String, Object> mt = new java.util.TreeMap<>();
            if (medalsOn()) medalTimes.getOrDefault(t.id, Map.of()).forEach((car, x) -> mt.put(car, List.of(x.gold(), x.silver(), x.bronze())));
            m.put("medalTimes", mt);
            List<Object> offs = new ArrayList<>();
            for (int[] o : t.offsets) offs.add(List.of(o[0], o[1], o[2]));
            m.put("offsets", offs);
            tr.put(t.id, m);
        }
        out.put("tracks", tr);
        out.put("built", world.allReady());
        Map<String, Object> rs = new LinkedHashMap<>();
        for (RaceRun r : runs.values()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("mode", r.mode.name());
            m.put("track", r.track.id);
            m.put("copy", r.copy);
            m.put("together", r.together);
            m.put("car", r.car);
            m.put("carId", r.body == null ? -1 : r.body.id);
            m.put("x", r.x);
            m.put("y", r.y);
            m.put("z", r.z);
            m.put("yaw", r.yaw);
            m.put("speed", r.speed);
            m.put("along", Double.isNaN(r.along) ? -1 : r.along);
            Timing tm = r.mode == RaceRun.Mode.PROVING ? null : r.timing();
            if (tm != null) {
                m.put("laps", tm.laps());
                m.put("passed", tm.passed());
                m.put("lapStart", Double.isNaN(tm.lapStart()) ? -1 : tm.lapStart());
                m.put("invalid", String.valueOf(tm.invalid()));
                m.put("best", Double.isNaN(tm.bestLap()) ? -1 : tm.bestLap());
            }
            m.put("roadSent", roadSent(r));
            m.put("resetPending", !Double.isNaN(r.resetAsked));
            m.put("held", r.body != null && mods.held(r.body));
            m.put("drift", drift.testState(r));
            m.put("tow", r.body == null ? 0 : mods.tow(r.body));
            List<Object> side = new ArrayList<>();                 // what the server shows in the sidebar
            for (Component row : RaceHud.rows(r.player)) side.add(PlainTextComponentSerializer.plainText().serialize(row));
            m.put("sidebar", side);
            m.put("bar", r.bar == null ? "" : PlainTextComponentSerializer.plainText().serialize(r.bar.name()));
            rs.put(r.name, m);
        }
        out.put("runs", rs);
        Map<String, Object> ps = new LinkedHashMap<>();          // every online player: what our HUD still shows them
        for (Player p : Bukkit.getOnlinePlayers()) {
            Map<String, Object> m = new LinkedHashMap<>();
            int bars = 0;
            for (Object ignored : p.activeBossBars()) bars++;
            m.put("bossbars", bars);
            m.put("seated", p.getVehicle() != null);
            m.put("sidebar", RaceHud.rows(p).size());
            ps.put(p.getName(), m);
        }
        out.put("players", ps);
        List<Object> rc = new ArrayList<>();
        for (Race race : races) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("track", race.track.id);
            m.put("phase", race.s.phase().name());
            m.put("car", String.valueOf(race.car));
            m.put("drivers", race.s.drivers().stream().map(d -> d.name).toList());
            m.put("positions", race.s.positions());
            rc.add(m);
        }
        out.put("races", rc);
        return out;
    }
}
