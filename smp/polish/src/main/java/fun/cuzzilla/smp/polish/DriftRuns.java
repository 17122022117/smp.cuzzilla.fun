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
import fun.cuzzilla.smp.polish.core.race.DriftTip;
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
     *  slide's, short combo × 100, byte the reason's number, byte its tone, UTF reason, UTF the hype line, int its colour (RGB). */
    static final int MSG = 21;
    static final int UP = 1, GOLD = 2, LOST = 3, GREY = 4, TEACH = 5;
    static final String FILE = "drift-records.json", PRACTICE = "the_lot";
    /** Seconds: a reason stays beside the number; the first slide must come within this or they are told again how. */
    private static final double SAID = 1.3, STUCK = 10;

    /** One player's run as it is counted. */
    static final class Run {
        final DriftScore score;
        /** Their body and the board's key when it began: a car from before a reload counts for no board. */
        final String key;
        double hit;
        String said = "";
        int tone, no;
        double saidAt = Double.NEGATIVE_INFINITY;
        boolean over;
        /** The last slide's points, which stay on the screen until then. */
        double last, lastUntil = Double.NEGATIVE_INFINITY;
        byte[] sent = {};
        double sentAt, heldFor, lastT = Double.NaN, quietSince, nextStep;
        /** The step they are learning now (0: none, or not while they don't slide). */
        int step;
        double doneUntil = Double.NEGATIVE_INFINITY;

        Run(DriftScore score, String key) {
            this.score = score;
            this.key = key;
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
            return t.built.hash() + ":" + java.util.HexFormat.of().formatHex(h, 0, 8) + ":" + DriftScore.VERSION + ":x" + most(t) + ":p" + scale();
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
        runs.put(r.id, new Run(new DriftScore(r.track.built, r.body.spec.drift.pace, practice(r.track), practice(r.track) ? oneSide() : DriftScore.OneSide.NEVER, most(r.track), scale()), key(r.track, r.body.spec)));
    }

    /** How high the combo goes on this map. */
    private double most(RaceWorld.Track t) {
        return plugin.settings().merged().getDouble("race.drift-points.combo-most." + (practice(t) ? "the-lot" : "roads"));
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
            case BANKED -> {
                if (e.value() < 1) return;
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
        if (now - d.saidAt < SAID && !d.said.isEmpty()) return new Word(d.said, d.tone);
        DriftScore.State s = d.score.state();
        if (s == DriftScore.State.ONE_SIDE) return new Word(plain("race-drift-why-side"), GREY);
        // (the one-time hint about drift cars says the first step too: after it)
        if (d.step > 1 || d.step == 1 && !plugin.hints().holdsActionBar(r.player)) return new Word(plain("race-drift-step-" + d.step), TEACH);
        if (now < d.doneUntil) return new Word(plain("race-drift-step-done"), TEACH);
        return switch (s) {
            case DEEP -> new Word(plain("race-drift-why-deep"), UP);
            case WALL -> new Word(plain("race-drift-why-wall"), UP);
            case SLOW -> new Word(plain("race-drift-why-slow"), GREY);
            case OLD_ROAD -> new Word(plain("race-drift-why-old"), GREY);
            case FULL -> new Word(plain("race-drift-why-full"), GOLD);
            case ONE_SIDE, NONE -> new Word("", d.tone);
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
        DriftRecords.Result res = counts ? records.submit(r.track.id, r.car, r.id.toString(), r.name, s.total(), plugin.clock().millis())
                : new DriftRecords.Result(false, false, false, records.personal(r.track.id, r.car, r.id.toString()));
        if (res.personal()) save();
        DriftTip tip = DriftTip.of(s, lastTip.get(r.id));
        lastTip.put(r.id, tip);
        List<Component> lines = new ArrayList<>();
        lines.add(game.msg(res.record() ? "race-drift-result-record" : res.personal() ? "race-drift-result-best" : "race-drift-result",
                RaceGame.ph("n", number(s.total())), RaceGame.ph("best", res.before() == null ? "-" : number(res.before().points()))));
        lines.add(game.msg("race-drift-result-slide", RaceGame.ph("n", number(s.bestSlide())), RaceGame.ph("links", Integer.toString(s.links())),
                RaceGame.ph("zones", Integer.toString(s.zones())), RaceGame.ph("of", Integer.toString(s.zonesOf()))));
        if (!counts) lines.add(game.msg("race-drift-result-old-car"));
        else if (tip != DriftTip.NONE) lines.add(game.msg("race-drift-tip-" + tip.name().toLowerCase(Locale.ROOT), RaceGame.ph("n", number(
                switch (tip) { case HIT -> s.lostHit(); case SPIN -> s.lostSpin(); default -> s.lostOff(); })),
                RaceGame.ph("zones", Integer.toString(s.zones())), RaceGame.ph("of", Integer.toString(s.zonesOf()))));
        results.put(r.id, lines);
        RaceHud.title(p, game.msg("race-drift-title", RaceGame.ph("n", number(s.total()))),
                res.personal() ? game.msg(res.record() ? "race-drift-title-record" : "race-drift-title-best") : Component.empty(), 50);
        RaceHud.sound(p, res.record() ? Sound.UI_TOAST_CHALLENGE_COMPLETE : res.personal() ? Sound.ENTITY_PLAYER_LEVELUP : Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1f);
        game.log("drift-run", p, Map.of("track", r.track.id, "car", r.car, "points", s.total(), "pb", res.personal(), "record", res.record(),
                "tip", tip.name(), "counts", counts));
        // a breath, then back at the start with the result open: "again" is one press
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (game.run(p) != r || r.ending || runs.get(r.id) != d) return;
            game.provingPlace(r, false);
            game.racing.menus().driftResult(p, r, lines);
        }, 60);
    }

    // ------------------------------------------------------------------ what they see

    /** Ten times a second, from the game's own HUD beat. */
    void hud(RaceRun r, double now) {
        Run d = runs.get(r.id);
        if (d == null) return;
        DriftScore s = d.score;
        Word word = word(r, d, now);
        boolean up = pointsUp(d, now);
        double points = s.sliding() ? s.stake() : d.last;
        var c = colours.floorEntry((long) points);
        int rgb = c == null ? DriftLines.GLOW : c.getValue();
        String hype = s.sliding() ? lines.at(points) : lines.start();
        boolean much = s.deep() || s.state() == DriftScore.State.WALL;
        try {
            var b = new java.io.ByteArrayOutputStream();
            var o = new java.io.DataOutputStream(b);
            o.writeByte(1 | (s.sliding() ? 2 : 0) | (much ? 4 : 0) | (up ? 8 : 0));
            o.writeInt((int) s.total());
            o.writeInt((int) points);
            o.writeShort((int) Math.round(s.combo() * 100));
            o.writeByte(d.no);
            o.writeByte(word.tone());
            o.writeUTF(word.text());
            o.writeUTF(up ? hype : "");
            o.writeInt(up ? rgb : 0);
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
        return d.score.sliding() || now < d.lastUntil;
    }

    /** The points are at the top of the screen, where the bar is: only our client draws them. */
    boolean hidesBar(RaceRun r, double now) {
        Run d = runs.get(r.id);
        return d != null && pointsUp(d, now) && plugin.qolNet().helloed(r.player);
    }

    /** The bar at the top: the map and the points so far, filled by how far along the road they are. */
    Component bar(RaceRun r) {
        Run d = runs.get(r.id);
        return game.msg("race-bar-drift-points", RaceGame.ph("track", r.track.name), RaceGame.ph("n", d == null ? "0" : number(d.score.total())));
    }

    float along(RaceRun r) {
        if (practice(r.track) || Double.isNaN(r.along)) return 1;
        BuiltTrack t = r.track.built;
        double len = t.gates(BuiltTrack.GateKind.FINISH).get(0).s() - t.gates(BuiltTrack.GateKind.START).get(0).s();
        return (float) Math.max(0, Math.min(1, r.along / len));
    }

    /** The sidebar on a map with a board: their best, the best three, all cars together. The Lot: how to drift. */
    List<Component> sidebar(RaceRun r) {
        if (practice(r.track)) return new ArrayList<>(List.of(game.msg("race-side-drift-1"), game.msg("race-side-drift-2"), game.msg("race-side-drift-3")));
        List<Component> out = new ArrayList<>();
        out.add(game.msg("race-side-car", RaceGame.ph("car", game.carName(r.car))));
        DriftRecords.Best mine = records.personal(r.track.id, r.car, r.id.toString());
        out.add(game.msg("race-side-drift-best", RaceGame.ph("n", mine == null ? "-" : number(mine.points()))));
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
        return Map.of("total", s.total(), "running", s.running(), "stake", s.stake(), "line", s.sliding() ? lines.at(s.stake()) : lines.start(), "combo", s.combo(), "sliding", s.sliding(), "done", s.done(),
                "said", d.said, "state", s.state().name(), "result", results.getOrDefault(r.id, List.of()).stream().map(PlainTextComponentSerializer.plainText()::serialize).toList());
    }
}
