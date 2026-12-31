package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.cars.net.CarView;
import fun.cuzzilla.smp.cars.physics.CarSpec;
import fun.cuzzilla.smp.cars.physics.Quat;
import fun.cuzzilla.smp.cars.physics.Vec3;
import fun.cuzzilla.smp.polish.core.race.BuiltTrack;
import fun.cuzzilla.smp.polish.core.race.DriftLines;
import fun.cuzzilla.smp.polish.core.race.DriftRecords;
import fun.cuzzilla.smp.polish.core.race.DriftScore;
import fun.cuzzilla.smp.polish.core.race.DriftSpec;
import fun.cuzzilla.smp.polish.core.race.DriftTime;
import fun.cuzzilla.smp.polish.core.race.DriftTip;
import fun.cuzzilla.smp.polish.core.race.RaceClock;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;

/**
 * The points on the drift maps (docs/DRIFT-PLAN.md § Points): RaceGame hands over the poses, this counts them ({@link DriftScore}), tells
 * the driver's client what to draw (smp:qol {@link #MSG}), keeps the boards ({@link DriftRecords}) and shows the result. The Lot is for
 * practice: it counts and explains, without an end and without a board.
 */
final class DriftRuns {
    /** Server → client: byte flags (1 shown, 2 sliding, 4 worth a lot now, 8 the points are up), int total, int the points at stake or the last
     *  slide's, short combo × 100, byte the reason's number, byte its tone, UTF reason, UTF the hype line, int its colour (RGB), short the seconds left (-1: nothing to show), short the blocks to the finish (-1: none). */
    static final int MSG = 21;
    static final int UP = 1, GOLD = 2, LOST = 3, GREY = 4, TEACH = 5;
    static final String FILE = "drift-records.json", PRACTICE = "the_lot";
    /** Seconds: a reason stays beside the number; the first slide must come within this or they are told again how. */
    private static final double SAID = 1.3, STUCK = 10;
    /** Seconds before the end of the time from which it is told apart. */
    private static final int LAST = 10;

    /** One player's run as it is counted. */
    static final class Run {
        final DriftScore score;
        /** Their body and the board's key when it began: a car from before a reload counts for no board. */
        final String key;
        final DriftTime time;
        /** The seconds left that were last heard. */
        int heard = Integer.MAX_VALUE;
        /** The way left that was last shown; -1: none yet. */
        long metres = -1;
        /** The time ran out: this run counts for nothing. */
        boolean late;
        double hit;
        String said = "";
        int tone, no;
        double saidAt = Double.NEGATIVE_INFINITY;
        boolean over;
        /** The last slide's points, which stay on the screen until then. */
        double last, lastUntil = Double.NEGATIVE_INFINITY, bankedAt = Double.NEGATIVE_INFINITY;
        byte[] sent = {};
        double sentAt, heldFor, lastT = Double.NaN, quietSince, nextStep;
        /** The step they are learning now (0: none, or not while they don't slide). */
        int step;
        double doneUntil = Double.NEGATIVE_INFINITY;

        Run(DriftScore score, String key, DriftTime time) {
            this.score = score;
            this.key = key;
            this.time = time;
        }
    }

    private final SmpPolish plugin;
    private final RaceGame game;
    private final RaceCars cars;
    private DriftRecords records = DriftRecords.memory();
    private final Map<UUID, Run> runs = new HashMap<>();
    private DriftLines lines = DriftLines.NONE;
    private java.util.TreeMap<Long, Integer> colours = new java.util.TreeMap<>();
    private final Map<UUID, DriftTip> lastTip = new HashMap<>();
    /** Their last result, for its screen and for tests. */
    private final Map<UUID, List<Component>> results = new HashMap<>();

    DriftRuns(SmpPolish plugin, RaceGame game, RaceCars cars) {
        this.plugin = plugin;
        this.game = game;
        this.cars = cars;
    }

    DriftRecords records() {
        return records;
    }

    Run run(RaceRun r) {
        return r == null ? null : runs.get(r.id);
    }

    static boolean practice(RaceWorld.Track t) {
        return t.id.equals(PRACTICE);
    }

    /**
     * The hype lines as the config has them now: the public ones, this server's private file, then the smp's own private file
     * ($SMP_RACE_SHARED: the racing server's private file is a public one). What race.drift-points.private-lines names and no private
     * file has is told in the log, once.
     */
    private void readLines() {
        var c = plugin.settings().merged();
        Map<String, String> pub = section(c.getDefaults(), "lines"), own = section(c, "lines"), more = section(Racing.shared(), "lines");
        colours = DriftLines.colours(section(c.getDefaults(), "colours"), section(c, "colours"), plugin.getLogger()::warning);
        lines = DriftLines.read(List.of(pub, own, more), plugin.getLogger()::warning);
        for (long from : DriftLines.missing(c.getLongList("race.drift-points.private-lines"), pub, List.of(own, more))) {
            plugin.getLogger().warning("drift: the private hype line for " + number(from) + " points is missing (race.drift-points.lines in " + Racing.sharedFile() + "): the public one is shown");
        }
    }

    private static Map<String, String> section(ConfigurationSection c, String name) {
        ConfigurationSection s = c == null ? null : c.getConfigurationSection("race.drift-points." + name);
        Map<String, String> out = new LinkedHashMap<>();
        if (s != null) for (String k : s.getKeys(false)) out.put(k, s.getString(k));
        return out;
    }

    /** Once the maps are known: the file, and every board under the car handling and rules as they are now. */
    void load() {
        records = DriftRecords.load(new File(plugin.getDataFolder(), FILE).toPath(), plugin.clock().millis());
        if (records.broken() != null) plugin.getLogger().warning("drift: " + records.broken() + "; starting empty");
        boolean any = false;
        for (RaceWorld.Track t : game.world.tracks().values())
            if (t.drift() && !practice(t))
                for (String car : game.carsFor(t)) any |= records.key(t.id, car, key(t, car), plugin.clock().millis());
        if (game.world.tracks().values().stream().anyMatch(RaceWorld.Track::drift)) readLines();
        if (any) plugin.getLogger().info("drift: boards of another handling, map or rules are set aside in " + FILE);
        save();
    }

    private String key(RaceWorld.Track t, String car) {
        var m = cars.model(car);
        return m == null ? "" : key(t, DriftSpec.of(m.spec(), cars.driftTuning()));
    }

    private String key(RaceWorld.Track t, CarSpec spec) {
        try {
            byte[] h = java.security.MessageDigest.getInstance("SHA-256").digest(spec.encode());
            return t.built.hash() + ":" + java.util.HexFormat.of().formatHex(h, 0, 8) + ":" + DriftScore.VERSION + rules(t).key() + ":p" + scale() + pay(plugin.settings().merged(), t.id).key();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private void save() {
        try {
            records.save();
        } catch (IOException e) {
            plugin.getLogger().warning("drift: could not save the records: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ a run

    /** The car stands somewhere new: at the start a new run begins, anywhere else what isn't banked is gone. */
    void placed(RaceRun r, boolean atStart) {
        Run d = runs.get(r.id);
        if (d != null && !atStart && !d.over) {
            for (DriftScore.Event e : d.score.reset()) say(r, d, e);
            return;
        }
        runs.put(r.id, new Run(new DriftScore(r.track.built, r.body.spec.drift.pace, practice(r.track), practice(r.track) ? oneSide() : DriftScore.OneSide.NEVER, rules(r.track), scale() * pay(plugin.settings().merged(), r.track.id).times()), key(r.track, r.body.spec),
                new DriftTime(limit(r.track, r.body.spec), r.track.built.gates(BuiltTrack.GateKind.FINISH).get(0).s())));
        double limit = runs.get(r.id).time.limit();
        if (!Double.isNaN(limit) && r.player != null) plugin.hints().offer(r.player, "drift-time", RaceGame.ph("t", clock(limit)));
    }

    /** What {@link #limit(RaceWorld.Track, String)} worked out: the menu asks for every car on every map each time it opens. */
    private final Map<String, Double> limits = new HashMap<>();

    /** `smppolish reload`: the time limits are worked out again. */
    void reloaded() {
        limits.clear();
    }

    /** Seconds a run on this map in this car may take, from the first movement to the finish; NaN: as long as they like (The Lot). */
    double limit(RaceWorld.Track t, String car) {
        return limits.computeIfAbsent(t.id + " " + car, k -> {
            var m = cars.model(car);
            return m == null ? Double.NaN : limit(t, DriftSpec.of(m.spec(), cars.driftTuning()));
        });
    }

    private double limit(RaceWorld.Track t, CarSpec spec) {
        if (spec == null || spec.drift == null || !t.drift() || practice(t)) return Double.NaN;
        var c = plugin.settings().merged();
        return DriftTime.limit(DriftTime.way(t.built), spec.drift.pace, c.getDouble("race.drift-points.time.factor"), c.getDouble("race.drift-points.time.extra"));
    }

    private DriftScore.Rules rules(RaceWorld.Track t) {
        return rules(plugin.settings().merged(), t.id, practice(t));
    }

    /** A map's own rules (race.drift-points.maps.&lt;id&gt;); what it doesn't set is as on every road. */
    static DriftScore.Rules rules(ConfigurationSection c, String id, boolean practice) {
        double most = c.getDouble("race.drift-points.combo-most." + (practice ? "the-lot" : "roads"));
        String own = "race.drift-points.maps." + id + ".";
        // (contains, not getDouble(path, other): that one passes over what stands in the bundled config)
        return new DriftScore.Rules(c.contains(own + "combo-most") ? c.getDouble(own + "combo-most") : most,
                c.contains(own + "combo-step") ? c.getDouble(own + "combo-step") : DriftScore.LINK,
                c.contains(own + "swing-from") ? c.getDouble(own + "swing-from") : DriftScore.SWUNG,
                !c.contains(own + "grass") ? null : new DriftScore.Grass(c.getDouble(own + "grass.once"), c.getDouble(own + "grass.second"), c.getDouble(own + "grass.combo")));
    }

    /** What a map's points are times on top of the scale of all (race.drift-points.maps.&lt;id&gt;.pay): exactly 1, and no word in the boards' key, where it says nothing. */
    record Pay(double times) {
        String key() { return times == 1 ? "" : "x" + times; }
    }

    static Pay pay(ConfigurationSection c, String id) {
        String path = "race.drift-points.maps." + id + ".pay";
        double times = c.contains(path) ? c.getDouble(path) : 1;
        return new Pay(times > 0 ? times : 1);
    }

    /** Cars a drift map doesn't offer (race.drift-points.maps.&lt;id&gt;.without). Their boards stay in the file as they are. */
    static List<String> without(ConfigurationSection c, String id) {
        return c.getStringList("race.drift-points.maps." + id + ".without");
    }

    /** What all points are times. */
    private double scale() {
        double s = plugin.settings().merged().getDouble("race.drift-points.scale");
        return s > 0 ? s : DriftScore.SCALE;
    }

    private DriftScore.OneSide oneSide() {
        var c = plugin.settings().merged();
        return new DriftScore.OneSide(c.getDouble("race.drift-points.one-side.full"), c.getDouble("race.drift-points.one-side.fade"));
    }

    /** The run's car is gone. */
    void ended(RaceRun r) {
        if (runs.remove(r.id) != null && r.player != null && r.player.isOnline()) plugin.qolNet().send(r.player, o -> {
            o.writeByte(MSG);
            o.writeByte(0);
        });
    }

    void hit(RaceRun r, double closing) {
        Run d = runs.get(r.id);
        if (d != null) d.hit = Math.max(d.hit, closing);
    }

    /** Every pose of the car as the server drives it; x, z in the track's own coordinates. */
    void pose(RaceRun r, double t, double x, double z, CarView at) {
        Run d = runs.get(r.id);
        if (d == null || d.over || !Double.isNaN(r.holdUntil)) return;
        double hit = d.hit;
        d.hit = 0;
        CarSpec spec = r.body.spec;
        Quat q = new Quat(at.qw, at.qx, at.qy, at.qz);
        Vec3 com = spec.comOffset();
        double[][] wheels = new double[spec.wheels.length][];
        for (int i = 0; i < wheels.length; i++) {
            Vec3 m = q.rotate(spec.wheels[i].mount().sub(com));
            wheels[i] = new double[] {x + m.x, z + m.z};
        }
        double wide = 0, back = 0;                               // (the body's boxes are round the centre of mass)
        for (int i = 0; i < spec.body.length; i += 6) {
            wide = Math.max(wide, Math.max(Math.abs(spec.body[i]), Math.abs(spec.body[i + 3])));
            back = Math.min(back, spec.body[i + 2]);
        }
        Vec3 a = q.rotate(new Vec3(-wide, 0, back)), b = q.rotate(new Vec3(wide, 0, back));
        double[][] tail = {{x + a.x, z + a.z}, {x + b.x, z + b.z}};
        // the car's own steps, not the server's clock: a pose that comes late has the time at which it was driven
        if (d.time.pose(at.seq / (double) RaceClock.STEP_HZ, x, z, r.track.built.nearestSample(x, z).s()) == DriftTime.Now.OUT) {
            late(r, d);
            return;
        }
        for (DriftScore.Event e : d.score.pose(t, x, z, r.vx, r.vz, r.yaw, wheels, tail, hit)) say(r, d, e);
        teach(r, d, t);
    }

    private void say(RaceRun r, Run d, DriftScore.Event e) {
        if (e.kind() == DriftScore.Kind.BANKED || e.lost()) {
            d.last = e.value();
            d.lastUntil = game.now() + plugin.settings().merged().getDouble("race.drift-points.stays");
        }
        String n = number(e.value()), up = String.format(Locale.ROOT, "%.1f", e.value());
        switch (e.kind()) {
            case ENTRY -> { }
            case LINK -> say(r, d, UP, "race-drift-why-link", up);
            case ZONE -> say(r, d, UP, "race-drift-why-zone", up);
            case GRASS -> {
                if (e.value() < 1) return;
                say(r, d, LOST, "race-drift-why-grass-cost", n);                   // (however little: the number falls, and they should know why)
                if (e.value() >= 50 * d.score.scale()) RaceHud.sound(r.player, Sound.BLOCK_NOTE_BLOCK_BASS, 0.8f);
            }
            case BANKED -> {
                if (e.value() < 1) return;
                d.bankedAt = game.now();
                say(r, d, GOLD, "race-drift-why-banked", n);
                RaceHud.sound(r.player, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, e.combo() >= 2 ? 1.4f : 1f);
            }
            case LOST_HIT, LOST_SPIN, LOST_OFF, LOST_RESET -> {
                if (e.value() < 50 * d.score.scale()) return;                      // not worth a word
                say(r, d, LOST, "race-drift-why-" + e.kind().name().toLowerCase(Locale.ROOT).replace('_', '-'), n);
                RaceHud.sound(r.player, Sound.BLOCK_NOTE_BLOCK_BASS, 0.6f);
                plugin.hints().offer(r.player, "drift-lost");
            }
            case DONE -> done(r, d);
        }
        game.log("drift-" + e.kind().name().toLowerCase(Locale.ROOT), r.player, Map.of("value", e.value(), "combo", e.combo(), "total", d.score.total()));
    }

    private void say(RaceRun r, Run d, int tone, String key, String n) {
        Component c = game.msg(key, RaceGame.ph("n", n));
        d.said = PlainTextComponentSerializer.plainText().serialize(c);
        d.tone = tone;
        d.no = d.no + 1 & 0x7F;
        d.saidAt = game.now();
        if (!plugin.qolNet().helloed(r.player)) game.flash(r, c, SAID);
    }

    static String number(double v) {
        return String.format(Locale.ROOT, "%,d", Math.round(v));
    }

    // ------------------------------------------------------------------ learning it by doing

    /**
     * One line at a time, each only until they have done it once: start a slide, hold it, swing it over. With our client it stands where the
     * word under the points is ({@link #word}: chat covers the line over the hotbar on a phone, and there is one word at a time); others
     * read it over the hotbar.
     */
    private void teach(RaceRun r, Run d, double t) {
        DriftScore s = d.score;
        double dt = Double.isNaN(d.lastT) ? 0 : t - d.lastT;
        d.lastT = t;
        d.heldFor = s.sliding() ? d.heldFor + dt : 0;
        d.quietSince = s.sliding() ? 0 : d.quietSince + dt;
        boolean ours = plugin.qolNet().helloed(r.player);
        d.step = 0;
        for (int step = 1; step <= 3; step++) {
            if (plugin.hints().seen(r.player, "drift-step-" + step)) continue;
            boolean did = switch (step) {
                case 1 -> s.sliding() && d.heldFor > 0.5;
                case 2 -> d.heldFor > 3;
                default -> s.sum().links() > 0;
            };
            if (did) {
                plugin.hints().firstTime(r.player, "drift-step-" + step);
                if (step == 3) {
                    if (ours) d.doneUntil = game.now() + 4;
                    else game.flash(r, game.msg("race-drift-step-done"), 2);
                }
                continue;
            }
            if (step > 1 && !s.sliding()) return;
            if (ours) {
                d.step = step;
                return;
            }
            // (standing at the start the seat's own line says step 1; stuck for a while: again)
            if (step == 1 && d.quietSince < STUCK) return;
            if (step == 1) d.quietSince = 0;
            if (game.now() >= d.nextStep) {
                d.nextStep = game.now() + 2;
                game.flash(r, game.msg("race-drift-step-" + step), 2);
            }
            return;
        }
    }

    /** Someone who hasn't slid yet has the first step under the points' place: the seat's line would say it twice. */
    boolean teaches(RaceRun r) {
        return r.track.drift() && plugin.qolNet().helloed(r.player) && !plugin.hints().seen(r.player, "drift-step-1");
    }

    /** The small word under the points: what just happened, else why little comes in, else the next thing to learn, else what the slide does. */
    private Word word(RaceRun r, Run d, double now) {
        if (d.late) return new Word("", LOST);           // (the title in the middle says it, once; then the result)
        // at the start, until they move: what this run asks of them
        if (d.time.waiting() && d.time.limited()) return new Word(PlainTextComponentSerializer.plainText().serialize(
                game.msg("race-drift-time-start", RaceGame.ph("t", clock(d.time.limit())))), TEACH);
        if (now - d.saidAt < SAID && !d.said.isEmpty()) return new Word(d.said, d.tone);
        DriftScore.State s = d.score.state();
        if (s == DriftScore.State.GRASS) return new Word(plain("race-drift-why-grass"), LOST);     // (before the lessons: the number is falling)
        if (s == DriftScore.State.ONE_SIDE) return new Word(plain("race-drift-why-side"), GREY);
        // (the one-time hint about drift cars says the first step too: after it)
        if (d.step > 1 || d.step == 1 && !plugin.hints().holdsActionBar(r.player)) return new Word(plain("race-drift-step-" + d.step), TEACH);
        if (now < d.doneUntil) return new Word(plain("race-drift-step-done"), TEACH);
        return switch (s) {
            case SHALLOW -> new Word(plain("race-drift-why-shallow"), GREY);
            case DEEP -> new Word(plain("race-drift-why-deep"), UP);
            case WALL -> new Word(plain("race-drift-why-wall"), UP);
            case SLOW -> new Word(plain("race-drift-why-slow"), GREY);
            case OLD_ROAD -> new Word(plain("race-drift-why-old"), GREY);
            case FULL -> new Word(plain("race-drift-why-full"), GOLD);
            case ONE_SIDE, GRASS, NONE -> new Word("", d.tone);
        };
    }

    private record Word(String text, int tone) { }

    private String plain(String key) {
        return PlainTextComponentSerializer.plainText().serialize(game.msg(key));
    }

    // ------------------------------------------------------------------ the end of a run

    private void done(RaceRun r, Run d) {
        d.over = true;
        Player p = r.player;
        DriftScore.Sum s = d.score.sum();
        boolean counts = d.key.equals(key(r.track, r.car));
        if (counts) records.key(r.track.id, r.car, d.key, plugin.clock().millis());   // rules changed by a reload: this run begins the new board
        DriftRecords.Result res = counts ? records.submit(r.track.id, r.car, r.id.toString(), r.name, s.total(), d.time.taken(), plugin.clock().millis())
                : new DriftRecords.Result(false, false, false, records.personal(r.track.id, r.car, r.id.toString()));
        if (res.personal()) save();
        if (counts && r.together) game.together.finished(r.track.id, r.id.toString(), s.total());
        DriftTip tip = DriftTip.of(s, lastTip.get(r.id));
        lastTip.put(r.id, tip);
        List<Component> lines = new ArrayList<>();
        lines.add(game.msg(res.record() ? "race-drift-result-record" : res.personal() ? "race-drift-result-best" : "race-drift-result",
                RaceGame.ph("n", number(s.total())), RaceGame.ph("best", res.before() == null ? "-" : number(res.before().points()))));
        lines.add(game.msg(s.zonesOf() > 0 ? "race-drift-result-slide" : "race-drift-result-slide-straight", RaceGame.ph("n", number(s.bestSlide())), RaceGame.ph("links", Integer.toString(s.links())),
                RaceGame.ph("zones", Integer.toString(s.zones())), RaceGame.ph("of", Integer.toString(s.zonesOf()))));
        if (d.time.limited()) lines.add(game.msg("race-drift-result-time", RaceGame.ph("t", clock(d.time.taken())), RaceGame.ph("limit", clock(d.time.limit()))));
        if (!counts) lines.add(game.msg("race-drift-result-old-car"));
        else if (tip != DriftTip.NONE) lines.add(game.msg(tip.line(s), RaceGame.ph("n", number(
                switch (tip) { case HIT -> s.lostHit(); case SPIN -> s.lostSpin(); default -> s.lostOff(); })),
                RaceGame.ph("zones", Integer.toString(s.zones())), RaceGame.ph("of", Integer.toString(s.zonesOf()))));
        results.put(r.id, lines);
        RaceHud.title(p, game.msg("race-drift-title", RaceGame.ph("n", number(s.total()))),
                res.personal() ? game.msg(res.record() ? "race-drift-title-record" : "race-drift-title-best") : Component.empty(), 50);
        RaceHud.sound(p, res.record() ? Sound.UI_TOAST_CHALLENGE_COMPLETE : res.personal() ? Sound.ENTITY_PLAYER_LEVELUP : Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1f);
        game.log("drift-run", p, Map.of("track", r.track.id, "car", r.car, "points", s.total(), "pb", res.personal(), "record", res.record(),
                "tip", tip.name(), "counts", counts, "seconds", d.time.taken()));
        backToTheStart(r, d, lines);
    }

    /** Not at the finish in time: nothing of this run counts, not even what was banked. */
    private void late(RaceRun r, Run d) {
        d.over = d.late = true;
        d.lastUntil = Double.NEGATIVE_INFINITY;
        Player p = r.player;
        double limit = d.time.limit();
        List<Component> lines = new ArrayList<>();
        lines.add(game.msg("race-drift-late"));
        lines.add(game.msg("race-drift-late-by", RaceGame.ph("m", Long.toString(metres(r))), RaceGame.ph("limit", clock(limit))));
        results.put(r.id, lines);
        RaceHud.title(p, game.msg("race-drift-late-title"), game.msg("race-drift-late-sub"), 50);
        RaceHud.sound(p, Sound.BLOCK_NOTE_BLOCK_BASS, 0.5f);
        game.log("drift-late", p, Map.of("track", r.track.id, "car", r.car, "points", d.score.total(), "limit", limit));
        backToTheStart(r, d, lines);
    }

    private void backToTheStart(RaceRun r, Run d, List<Component> lines) {
        Player p = r.player;
        // a breath, then back at the start with the result open: "again" is one press
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (game.run(p) != r || r.ending || runs.get(r.id) != d) return;
            game.provingPlace(r, false);
            game.racing.menus().driftResult(p, r, lines);
        }, 60);
    }

    // ------------------------------------------------------------------ what they see

    /** Server → client, on a shared map: what is over the others' cars (SmpDriftOthers): byte n, n × (int car, int points, int colour, byte 1 sliding 2 banked 0 nothing). */
    static final int OVER = 24;
    private static final double BANKED = 1;

    /** What the others see over this car now: points, colour, flags. A slide worth nothing yet, a lost one: nothing. */
    private int[] over(RaceRun r, double now) {
        Run d = runs.get(r.id);
        if (d == null || r.body == null) return new int[] {0, 0, 0};
        if (d.score.sliding() && d.score.stake() >= 1) {
            var c = colours.floorEntry((long) d.score.stake());
            return new int[] {(int) d.score.stake(), c == null ? DriftLines.GLOW : c.getValue(), 1};
        }
        return !d.score.sliding() && now - d.bankedAt < BANKED ? new int[] {(int) d.last, 0, 2} : new int[] {0, 0, 0};
    }

    /** Five times a second: everybody on a shared map hears what the others' slides are worth. Only what changed, and all of it to who just came. */
    void overs(java.util.Collection<RaceRun> all, double now) {
        Map<RaceRun, int[]> is = new HashMap<>();
        for (RaceRun r : all) if (r.together && r.body != null && !r.ending) is.put(r, over(r, now));
        for (RaceRun to : is.keySet()) {
            if (!plugin.qolNet().helloed(to.player)) continue;
            List<int[]> say = new ArrayList<>();
            is.forEach((r, v) -> {
                if (r == to || r.track != to.track) return;
                int[] was = to.toldOver.get(r.body.id);
                boolean still = was != null && java.util.Arrays.equals(was, v);
                if (still && (v[2] != 1 || now - to.toldOverAt < 1)) return;       // (a slide's number again once a second: the client forgets old ones)
                if (was == null && v[2] == 0) return;
                to.toldOver.put(r.body.id, v);
                say.add(new int[] {r.body.id, v[0], v[1], v[2]});
            });
            if (say.isEmpty()) continue;
            to.toldOverAt = now;
            plugin.qolNet().send(to.player, o -> {
                o.writeByte(OVER);
                o.writeByte(say.size());
                for (int[] v : say) {
                    o.writeInt(v[0]);
                    o.writeInt(v[1]);
                    o.writeInt(v[2]);
                    o.writeByte(v[3]);
                }
            });
        }
    }

    /** Ten times a second, from the game's own HUD beat. */
    void hud(RaceRun r, double now) {
        Run d = runs.get(r.id);
        if (d == null) return;
        DriftScore s = d.score;
        tick(r, d);
        if (!practice(r.track)) finish.near(r.player.getWorld(), r.track, r.copy, r.track.built.gates(BuiltTrack.GateKind.FINISH).get(0).s() - (Double.isNaN(r.along) ? 0 : r.along));
        Word word = word(r, d, now);
        boolean up = pointsUp(d, now);
        double points = s.sliding() && !d.late ? s.stake() : d.last;
        var c = colours.floorEntry((long) points);
        int rgb = c == null ? DriftLines.GLOW : c.getValue();
        boolean sliding = s.sliding() && !d.late;
        String hype = sliding ? lines.at(points) : lines.start();
        boolean much = s.deep() || s.state() == DriftScore.State.WALL;
        try {
            var b = new java.io.ByteArrayOutputStream();
            var o = new java.io.DataOutputStream(b);
            o.writeByte(1 | (sliding ? 2 : 0) | (much ? 4 : 0) | (up ? 8 : 0));
            o.writeInt(d.late ? 0 : (int) s.total());
            o.writeInt((int) points);
            o.writeShort((int) Math.round(s.combo() * 100));
            o.writeByte(d.no);
            o.writeByte(word.tone());
            o.writeUTF(word.text());
            o.writeUTF(up ? hype : "");
            o.writeInt(up ? rgb : 0);
            o.writeShort(left(d));
            o.writeShort(left(d) < 0 ? -1 : (int) Math.min(Short.MAX_VALUE, metres(r)));
            byte[] out = b.toByteArray();
            if (java.util.Arrays.equals(out, d.sent) && now - d.sentAt < 2) return;
            d.sent = out;
            d.sentAt = now;
            plugin.qolNet().send(r.player, w -> {
                w.writeByte(MSG);
                w.write(out);
            });
        } catch (IOException e) {
            throw new IllegalStateException(e);                  // (in memory)
        }
    }

    private static boolean pointsUp(Run d, double now) {
        return !d.late && (d.score.sliding() || now < d.lastUntil);
    }

    /** The points are at the top of the screen, where the bar is: only our client draws them. */
    boolean hidesBar(RaceRun r, double now) {
        Run d = runs.get(r.id);
        return d != null && pointsUp(d, now) && plugin.qolNet().helloed(r.player);
    }

    /** The bar at the top: the map and the points so far, filled by how far along the road they are. */
    Component bar(RaceRun r) {
        Run d = runs.get(r.id);
        String n = d == null || d.late ? "0" : number(d.score.total());
        if (practice(r.track)) return game.msg("race-bar-practice", RaceGame.ph("track", r.track.name), RaceGame.ph("n", n));
        if (d != null && d.late) return game.msg("race-bar-drift-late", RaceGame.ph("track", r.track.name));
        int left = d == null ? -1 : left(d);
        return game.msg("race-bar-drift-run", RaceGame.ph("track", r.track.name), RaceGame.ph("n", n), RaceGame.ph("m", Long.toString(metres(r))),
                RaceGame.pc("time", left < 0 ? Component.empty() : game.msg(left <= LAST ? "race-drift-time-last" : "race-drift-time", RaceGame.ph("t", clock(left)))));
    }

    /** Whole seconds left, counted up, so 0 is the end; -1: no limit, or the run is over. */
    private static int left(Run d) {
        return d.over || !d.time.limited() ? -1 : (int) Math.ceil(d.time.left() - 1e-9);
    }

    /** 1:05 */
    static String clock(double seconds) {
        long s = Math.round(seconds);
        return s / 60 + ":" + String.format(Locale.ROOT, "%02d", s % 60);
    }

    /** What is left of the road, in steps of ten. */
    private long metres(RaceRun r) {
        double way = r.track.built.gates(BuiltTrack.GateKind.FINISH).get(0).s() - (Double.isNaN(r.along) ? 0 : r.along);
        Run d = runs.get(r.id);
        if (d == null) return DriftTime.steps(-1, way);
        return d.metres = DriftTime.steps(d.metres, way);
    }

    /** The last ten seconds can be heard: once when they begin, then the last three. */
    private void tick(RaceRun r, Run d) {
        int left = left(d);
        if (left < 0 || left >= d.heard || d.time.waiting()) return;
        if (left == LAST || left <= 3 && left > 0) RaceHud.sound(r.player, Sound.BLOCK_NOTE_BLOCK_HAT, left == LAST ? 1f : 1.6f);
        d.heard = left;
    }

    /** The signs over the finish lines that have none of their own. */
    final FinishSign finish = new FinishSign();

    float along(RaceRun r) {
        if (practice(r.track) || Double.isNaN(r.along)) return 1;
        BuiltTrack t = r.track.built;
        double len = t.gates(BuiltTrack.GateKind.FINISH).get(0).s() - t.gates(BuiltTrack.GateKind.START).get(0).s();
        return (float) Math.max(0, Math.min(1, r.along / len));
    }

    /** The sidebar on a map with a board: their best, the best three, all cars together. The Lot: how to drift, or who else is there. */
    List<Component> sidebar(RaceRun r) {
        if (practice(r.track) && r.together && game.together.count(r.track.id) > 1)
            return new ArrayList<>(game.together.there(r.track.id).stream().map(t -> game.msg("race-side-together-practice", RaceGame.ph("who", t.name()))).toList());
        if (practice(r.track)) return new ArrayList<>(List.of(game.msg("race-side-drift-1"), game.msg("race-side-drift-2"), game.msg("race-side-drift-3")));
        List<Component> out = new ArrayList<>();
        if (r.together) {
            // who is here, the best finished run of this session first; the maps' own best is in the menu
            for (var t : game.together.there(r.track.id))
                out.add(game.msg(t.best() > 0 ? "race-side-together" : "race-side-together-none", RaceGame.ph("who", t.name()), RaceGame.ph("n", number(t.best()))));
            return out;
        }
        out.add(game.msg("race-side-car", RaceGame.ph("car", game.carName(r.car))));
        DriftRecords.Best mine = records.personal(r.track.id, r.car, r.id.toString());
        out.add(game.msg("race-side-drift-best", RaceGame.ph("n", mine == null ? "-" : number(mine.points()))));
        double limit = limit(r.track, r.body == null ? null : r.body.spec);
        if (!Double.isNaN(limit)) out.add(1, game.msg("race-side-drift-time", RaceGame.ph("t", clock(limit))));
        int place = 0;
        for (DriftRecords.Best b : records.board(r.track.id)) {
            if (++place > 3) break;
            out.add(game.msg("race-side-drift-top", RaceGame.ph("place", Integer.toString(place)), RaceGame.ph("n", number(b.points())), RaceGame.ph("who", b.name())));
        }
        return out;
    }

    /** The menu's lines for this player, on this map: in one car, or ({@code car} null) in any. */
    List<Component> bestLines(Player p, RaceWorld.Track t, String car) {
        List<Component> out = new ArrayList<>();
        if (practice(t)) return out;
        String id = p.getUniqueId().toString();
        List<DriftRecords.Best> board = car == null ? records.board(t.id) : records.board(t.id, car);
        DriftRecords.Best mine = board.stream().filter(b -> b.uuid().equals(id)).findFirst().orElse(null);
        out.add(game.msg("race-menu-drift-best", RaceGame.ph("n", mine == null ? "-" : number(mine.points()))));
        if (!board.isEmpty()) out.add(game.msg("race-menu-drift-record", RaceGame.ph("n", number(board.get(0).points())), RaceGame.ph("who", board.get(0).name())));
        return out;
    }

    Map<String, Object> testState(RaceRun r) {
        Run d = runs.get(r.id);
        if (d == null) return Map.of();
        DriftScore s = d.score;
        Map<String, Object> m = new HashMap<>(Map.of("total", s.total(), "running", s.running(), "stake", s.stake(), "line", s.sliding() ? lines.at(s.stake()) : lines.start(), "combo", s.combo(), "sliding", s.sliding(), "done", s.done(),
                "said", d.said, "state", s.state().name(), "result", results.getOrDefault(r.id, List.of()).stream().map(PlainTextComponentSerializer.plainText()::serialize).toList()));
        m.put("late", d.late);
        m.put("left", left(d));
        m.put("rules", s.rules().key());
        m.put("times", s.scale());
        m.put("sign", finish.state().getOrDefault(r.track.id + "#" + r.copy, 0));
        return m;
    }
}
