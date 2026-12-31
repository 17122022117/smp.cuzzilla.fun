package fun.cuzzilla.smp.cars.net;

import fun.cuzzilla.smp.cars.physics.CarModifiers;
import fun.cuzzilla.smp.cars.physics.CarSpec;
import fun.cuzzilla.smp.cars.physics.Cars;
import fun.cuzzilla.smp.polish.core.race.RaceSpec;
import fun.cuzzilla.smp.polish.core.race.Slipstream;
import fun.cuzzilla.smp.polish.core.race.BuiltTrack;
import fun.cuzzilla.smp.polish.core.race.TrackBuild;
import fun.cuzzilla.smp.polish.core.race.TrackSpec;
import fun.cuzzilla.smp.cars.physics.Shapes;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.function.Consumer;

/**
 * Two race cars close together over whole laps, on the simulated network, and what each driver's screen shows of the
 * other (docs/CARS-PLAN.md § Netcode, "A race at a high ping"). The drivers steer with keys (full lock or nothing, 12
 * decisions a second). The second one keeps a wanted distance to where the first one TRULY is, so a scene is the same
 * at every ping; what they see is only measured.
 */
final class RaceScene {
    /** A closed road: sections of {length, curvature (1/blocks, left +)}. */
    static final double[][] OVAL = {{230, 0}, {Math.PI * 70, 1 / 70.0}, {230, 0}, {Math.PI * 70, 1 / 70.0}};
    static final double[][] BRAKING = {{170, 0}, {Math.PI * 20, 1 / 20.0}, {170, 0}, {Math.PI * 20, 1 / 20.0}};

    String car = "thunderclap";
    double[][] road = OVAL;
    /** Round trips (ms), jitter and loss of the two lines. */
    double ping1 = 20, ping2 = 20, jitter = 0.15, loss = 0.003;
    /** The wanted distance the second car is behind (blocks, centre to centre, negative = ahead), over time. */
    java.util.function.DoubleUnaryOperator gap = t -> 0;
    double lane1 = 2.2, lane2 = -2.2;
    /** Further cars behind the first: {gap, lane} each, driven like the second one. */
    double[][] more = {};
    /** false: the car as it is on the SMP, not the race version. */
    boolean raced = true;
    /** true: never the private shapes, even where they are (for a recording that is committed). */
    boolean open;
    /** Something about every car's net spec, as the server adds it. */
    Consumer<fun.cuzzilla.smp.cars.net.CarSpec> net = c -> { };
    /** Once all cars and clients are there, before anybody connects. */
    Consumer<Rig> ready = r -> { };
    boolean tow;
    double seconds = 60;
    long seed = 1;
    Consumer<Rig> tune = r -> { };
    /** One line goes silent both ways: {client, from, until}. */
    double[][] stalls = {};

    /** A real track (race/tracks/<name>.yml) instead of {@link #road}: its middle line and its barriers, on flat road. */
    String track;

    private double[] px, pz, hx, hz, k;
    private Bench.World world = new Bench.World();

    private static Path file(String track) {
        for (Path d = Path.of(System.getProperty("cars.root", "")).toAbsolutePath(); d != null; d = d.getParent()) {
            if (Files.exists(d.resolve("race/tracks/" + track + ".yml"))) return d.resolve("race/tracks/" + track + ".yml");
        }
        throw new IllegalStateException("race/tracks/" + track + ".yml not found");
    }

    private void lay(BuiltTrack t) {
        int n = (int) Math.round(t.length);
        px = new double[n]; pz = new double[n]; hx = new double[n]; hz = new double[n]; k = new double[n];
        length = t.length;
        for (int i = 0; i < n; i++) {
            BuiltTrack.Sample s = t.samples.get((int) ((long) i * t.samples.size() / n));
            px[i] = s.x(); pz[i] = s.z(); hx[i] = s.hx(); hz[i] = s.hz(); k[i] = s.curvature();
        }
        int[] b = t.bounds();
        int floor = (int) Math.floor(t.surfaceY(px[0], pz[0]) + 0.01);
        for (int x = b[0]; x <= b[3]; x++) for (int z = b[2]; z <= b[5]; z++) for (int y = 0; y < 3; y++) {
            BuiltTrack.Sample s = t.blockAt(x, floor + y, z) == null ? null : t.nearestSample(x + 0.5, z + 0.5);
            if (s != null && Math.hypot(x + 0.5 - s.x(), z + 0.5 - s.z()) < 24) world.set(x, y, z, Shapes.FULL);
        }
    }
    private double length;

    /** What one driver's screen showed of the other car, in blocks and blocks a second. */
    static final class Seen {
        double along, alongP95, alongMax, side, sideP95;   // from where the other car truly is at that instant
        double signed;                                     // the mean along the road (negative: drawn behind where it is)
        double surge, slide;                               // furthest over / under any speed the true car had in the last 0.8 s
        double bursts;                                     // how often a minute it was more than 3 over or under
        double kick;                                       // the biggest change of the picture's speed in a frame over the true car's
        double own;                                        // the driver's own car: the biggest drawn speed change in a frame over the simulated one
        int corrections;
        /** What an ideal guess would have shown in the same run ({@link #floor}). */
        Seen floor, eased, line;
        double sway;                                       // sideways change of the drawn speed in a frame, 99th of 100 (m/s)
        double wide, wideTimes, wideLongest;               // drawn over 2.5 blocks to the side: share of the time, times a minute, longest (s)
        int touches;                                       // times the cars were drawn touching with the true ones never within 0.3 block for 0.4 s around
        double touchLongest, touchDeepest;                 // ... the longest (s), the deepest (blocks)
    }

    static final class Result {
        final Seen[] seen = {new Seen(), new Seen()};
        /** With {@link #more} cars: every driver's picture of every other car. */
        final List<Seen> all = new ArrayList<>();
        double switches;                                   // joint simulations begun and ended, a minute
        double joint;                                      // share of the time in one
        double disagree;                                   // share of the time the two screens show another order
        double ghosts;                                     // share of frames drawn over 0.2 block into the other with the true cars clear by over 0.5
        double truthGapMin = 1e9, truthGapMax = -1e9, speed;
        int crashes;
        Rig rig;

        String row(String name) {
            StringBuilder b = new StringBuilder(String.format(Locale.ROOT, "%-34s", name));
            for (Seen s : seen) {
                b.append(String.format(Locale.ROOT, " | %6.2f %5.2f %5.2f %5.2f | %5.1f %5.1f %5.1f | %4.1f %d", s.signed, s.alongP95, s.alongMax, s.sideP95, s.surge, s.slide, s.bursts, s.own, s.corrections));
            }
            return b.append(String.format(Locale.ROOT, " | sw %4.1f joint %3.0f%% order %4.1f%% ghost %4.1f%% hits %d v %.0f", switches, joint * 100, disagree * 100, ghosts * 100, crashes, speed)).toString();
        }
    }

    static final String HEAD = String.format(Locale.ROOT, "%-34s | %s | %s | (each screen: signed/p95/max along, p95 side | surge slide bursts/min | own jolt, corrections)", "", "screen of driver 1", "screen of driver 2");

    private void lay() {
        double total = 0;
        for (double[] s : road) total += s[0];
        int n = (int) Math.round(total);
        px = new double[n]; pz = new double[n]; hx = new double[n]; hz = new double[n]; k = new double[n];
        length = total;
        double step = total / n, x = 0, z = 0, yaw = 0, in = 0;
        int sec = 0;
        for (int i = 0; i < n; i++) {
            px[i] = x; pz[i] = z; hx[i] = Math.sin(yaw); hz[i] = Math.cos(yaw); k[i] = road[sec][1];
            double c = road[sec][1];
            yaw += c * step / 2;
            x += Math.sin(yaw) * step;
            z += Math.cos(yaw) * step;
            yaw += c * step / 2;
            in += step;
            if (in > road[sec][0] && sec < road.length - 1) { in -= road[sec][0]; sec++; }
        }
    }

    /** One driver: where it is on the road, and its keys. */
    private final class Driver {
        int at;                                            // nearest road point
        double laps, wantSteer, owed;
        int keys;
        double decideAt;
        final Random rng;

        Driver(long seed) { rng = new Random(seed); }

        double progress(CarView v) {
            int n = px.length, best = at;
            double bd = 1e18;
            for (int d = -8; d <= 25; d++) {
                int i = Math.floorMod(at + d, n);
                double e = Math.hypot(v.px - px[i], v.pz - pz[i]);
                if (e < bd) { bd = e; best = i; }
            }
            if (best < at - n / 2) laps++;
            if (best > at + n / 2) laps--;
            at = best;
            double f = (v.px - px[at]) * hx[at] + (v.pz - pz[at]) * hz[at];
            return laps * length + at * length / n + f;
        }

        /** The keys at t: hold {@code lane} blocks to the left of the road's middle, at most {@code most} fast. */
        int drive(double t, CarView v, double lane, double most, double corner, CarSpec spec) {
            if (t < decideAt) return keys;
            decideAt = t + 1 / 12.0 * (0.8 + 0.4 * rng.nextDouble());
            int n = px.length;
            double sp = Math.hypot(v.vx, v.vz), look = 5 + 0.38 * sp;
            int to = Math.floorMod(at + (int) Math.round(look), n);
            double tx = px[to] + hz[to] * lane, tz = pz[to] - hx[to] * lane;
            double[] f = new double[3];
            M.rotate(v.qx, v.qy, v.qz, v.qw, 0, 0, 1, f);
            double fl = Math.hypot(f[0], f[2]), fx = f[0] / fl, fz = f[2] / fl;
            double dx = tx - v.px, dz = tz - v.pz, left = dx * fz - dz * fx, d2 = dx * dx + dz * dz;
            double want = 2 * left / Math.max(1, d2), now = sp > 2 ? v.wy / sp : want;
            double tan = M.neg(want + 0.6 * (want - now)) * 2.7, tmax = spec.maxSteerTan * spec.steerSpeedRef / (spec.steerSpeedRef + sp);
            wantSteer = M.clamp(tan / tmax, -1, 1);
            // a key is down or up: as often as it takes for the mean to be what is wanted
            owed += wantSteer;
            double steer = owed > 0.5 ? 1 : owed < -0.5 ? -1 : 0;
            owed = M.clamp(owed - steer, -1, 1);
            double cap = most;
            for (int d = 0; d < 90; d += 3) {
                double c = Math.abs(k[Math.floorMod(at + d, n)]);
                if (c > 0) cap = Math.min(cap, Math.sqrt(corner / c + 2 * 8 * d));
            }
            boolean go = sp < cap, stop = sp > cap + 1.5;
            keys = CarInput.pack(go ? 1 : 0, stop ? 1 : 0, steer, 0);
            return keys;
        }
    }

    /** Sideways grip the first driver uses, m/s² (the second a third more, or it could never close up). */
    double corner = 14;

    Result run() {
        if (track == null) {
            lay();
        } else {
            try {
                Path p = file(track);
                lay(TrackBuild.build(TrackSpec.parse(Files.readString(p), p.getFileName().toString())));
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }
        CarSpec model = open ? null : RealPack.spec(car);
        model = model == null ? Cars.spec(car) : model;
        Bench.exact = raced ? RaceSpec.of(model) : model;
        try {
            return run0(Bench.exact);
        } finally {
            Bench.exact = null;
        }
    }

    private static byte[] values(Rig rig, int car, int level) {
        CarModifiers m = CarModifiers.of(((PhysCar) rig.server.car(car).sim).state());
        m.topSpeedScale = Slipstream.Tow.SHIPPED.topSpeed(level);
        m.powerScale = Slipstream.Tow.SHIPPED.power(level);
        return PhysCar.modsBlob(m, false, 0);
    }

    private Result run0(CarSpec spec) {
        Rig rig = new Rig(seed, world);
        tune.accept(rig);
        Rig.Client a = rig.client(1, ping1, jitter, loss), b = rig.client(2, ping2, jitter, loss);
        Driver da = new Driver(seed * 31 + 1), db = new Driver(seed * 31 + 2);
        double top = spec.topSpeed;
        double[] prog = new double[2];
        a.script = t -> {
            CarView v = a.pred.state();
            prog[0] = da.progress(v);
            // (a driver who doesn't hold the same speed: off the pedal a little now and then)
            double most = top * (0.89 + 0.03 * Math.sin(t * 0.9) + 0.02 * Math.sin(t * 2.3));
            return t < 3 ? 0 : da.drive(t, v, lane1 + 0.4 * Math.sin(t * 0.7), most, corner, spec);
        };
        b.script = t -> {
            CarView v = b.pred.state(), o = a.pred == null ? v : a.pred.state();
            prog[1] = db.progress(v);
            double off = prog[0] - prog[1] - gap.applyAsDouble(t);
            double most = Math.hypot(o.vx, o.vz) + M.clamp(0.7 * off, -6, 6);
            return t < 3 ? 0 : db.drive(t, v, lane2 + 0.4 * Math.sin(t * 0.8 + 1), most, corner * 1.35, spec);
        };
        double g0 = Math.max(gap.applyAsDouble(0), Math.abs(lane1 - lane2) < 2.5 ? 7 : 0);
        int at1 = 30, at2 = Math.floorMod((int) Math.round(30 - g0), px.length);
        rig.car(1, px[at1] + hz[at1] * lane1, pz[at1] - hx[at1] * lane1, Math.atan2(hx[at1], hz[at1]));
        rig.car(2, px[at2] + hz[at2] * lane2, pz[at2] - hx[at2] * lane2, Math.atan2(hx[at2], hz[at2]));
        for (int i = 1; i <= 2; i++) net.accept(rig.server.car(i).spec);
        for (int i = 0; i < more.length; i++) {
            int id = 3 + i, at = Math.floorMod((int) Math.round(30 - more[i][0]), px.length);
            rig.car(id, px[at] + hz[at] * more[i][1], pz[at] - hx[at] * more[i][1], Math.atan2(hx[at], hz[at]));
            net.accept(rig.server.car(id).spec);
            Rig.Client c = rig.client(id, ping2, jitter, loss);
            Driver d = new Driver(seed * 31 + id);
            d.at = Math.max(0, at - 2);
            d.laps = 30 - more[i][0] < 0 ? -1 : 0;
            double back = more[i][0], lane = more[i][1], ph = i;
            c.script = t -> {
                CarView v = c.pred.state(), o = a.pred == null ? v : a.pred.state();
                double off = prog[0] - d.progress(v) - back;
                double most = Math.hypot(o.vx, o.vz) + M.clamp(0.7 * off, -6, 6);
                return t < 3 ? 0 : d.drive(t, v, lane + 0.4 * Math.sin(t * 0.8 + ph), most, corner * 1.35, spec);
            };
            c.start();
        }
        ready.accept(rig);
        int count = 2 + more.length;
        da.at = 28;
        db.at = Math.max(0, at2 - 2);
        db.laps = 30 - g0 < 0 ? -1 : 0;
        a.start();
        b.start();
        for (double[] s : stalls) {
            Rig.Client c = s[0] == 1 ? a : b;
            rig.net.at(s[1] - 0.001, () -> { c.deadFrom = s[1]; c.deadUntil = s[2]; c.deadHeld = 0; c.deadSpread = 0.002; });
        }
        rig.net.at(0.6, () -> {
            for (int i = 1; i <= count; i++) {
                for (int j = 1; j <= count; j++) rig.server.watch(j, i);
                rig.server.setDriver(i, i, rig.ms());
            }
        });
        if (tow) {
            Slipstream s = new Slipstream(Slipstream.Tow.SHIPPED);
            int[] told = new int[3];
            for (double at = 3; at < seconds; at += 0.05) rig.net.at(at, () -> {
                List<Slipstream.Car> cars = new ArrayList<>();
                for (int i = 1; i <= 2; i++) {
                    CarView v = rig.server.car(i).now;
                    cars.add(new Slipstream.Car("" + i, v.px, v.py, v.pz, v.vx, v.vz, 2.2));
                }
                s.tick(cars, 0.05, (x, y) -> true);
                for (int i = 1; i <= 2; i++) if (s.level("" + i) != told[i]) rig.server.setMods(i, values(rig, i, told[i] = s.level("" + i)), rig.ms());
            });
        }
        ages.clear();
        for (int i = 1; i <= count; i++) for (int j = 1; j <= count; j++) if (i != j) {
            List<double[]> to = new ArrayList<>();
            ages.put(i * 100L + j, to);
            long me = i;
            int car = j;
            for (double at = from - 1; at < seconds; at += 1 / 60.0) rig.net.at(at, () -> {
                RemoteCar c = rig.clients.get(me).remotes.get(car);
                to.add(new double[] {rig.net.now, c == null ? 0 : c.guessedFor()});
            });
        }
        double[] inJoint = new double[2];
        for (double at = from; at < seconds; at += 0.05) rig.net.at(at, () -> {
            inJoint[1]++;
            if (rig.server.jointSize(1) > 1) inJoint[0]++;
        });
        rig.net.run(seconds);
        Result r = new Result();
        r.rig = rig;
        r.joint = inJoint[0] / Math.max(1, inJoint[1]);
        double minutes = (seconds - from) / 60;
        int sw = 0;
        for (double t : a.jointAt) if (t > from) sw++;
        for (double t : a.jointEndAt) if (t > from) sw++;
        r.switches = sw / minutes;
        r.crashes = rig.crashes.size();
        look(r.seen[0], a, 2, b);
        look(r.seen[1], b, 1, a);
        both(r, a, b);
        for (int i = 1; count > 2 && i <= count; i++) for (int j = 1; j <= count; j++) if (i != j) {
            Seen s = new Seen();
            look(s, rig.clients.get((long) i), j, rig.clients.get((long) j));
            r.all.add(s);
        }
        return r;
    }

    /** The race is on from here (the start is another matter). */
    double from = 12;

    /** How old the newest word of each other car was, on each screen (screen * 100 + car): {t, s}. */
    private final java.util.Map<Long, List<double[]>> ages = new java.util.HashMap<>();

    private void look(Seen s, Rig.Client me, int car, Rig.Client other) {
        List<Rig.Frame> d = me.drawn.get(car);
        measure(s, d, other);
        s.floor = new Seen();
        measure(s.floor, floor(d, other, (me.id == 1 ? ping1 : ping2) + (other.id == 1 ? ping1 : ping2), 0, null), other);
        s.eased = new Seen();
        measure(s.eased, floor(d, other, (me.id == 1 ? ping1 : ping2) + (other.id == 1 ? ping1 : ping2), 0.15, null), other);
        s.line = new Seen();
        measure(s.line, floor(d, other, (me.id == 1 ? ping1 : ping2) + (other.id == 1 ? ping1 : ping2), 0.15, ages.get(me.id * 100 + car)), other);
        s.corrections = me.corrections;
        Rig.Report own = Rig.compare(me.drawn.get((int) me.id), me.body, from, seconds - 1, 1 / 60.0);
        s.own = own.dvExcess;
        touches(s, me, d, other);
    }

    /**
     * The best any picture could do on these lines without knowing the future: at every frame it has the true state of
     * a one-way trip each (half of {@code pings}) plus half a report's interval ago, every line perfect (no jitter, nothing
     * lost), and carries on from it with the turn and the pull of the 0.15 s before. {@code ease} 0: drawn as it is, with
     * every change of mind a jerk; else the changes are eased in with that time constant (s), as a picture has to.
     * {@code ages}: how old the news really was in this run; null: as young as it can be.
     */
    private List<Rig.Frame> floor(List<Rig.Frame> like, Rig.Client other, double pings, double ease, List<double[]> ages) {
        double best = pings / 2000 + Net.SEND_EVERY * Net.STEP / 2;
        int ai = 0;
        int n = like.size();
        double[] x = new double[n], z = new double[n], vx = new double[n], vz = new double[n];
        double ox = 0, oz = 0;
        for (int i = 0; i < n; i++) {
            double old = best, at = like.get(i).t;
            if (ages != null) {
                while (ai + 1 < ages.size() && ages.get(ai + 1)[0] <= at + 1e-6) {
                    ai++;
                }
                old = ages.isEmpty() || ages.get(ai)[1] <= 0 ? best : ages.get(ai)[1];
            }
            double t = at - old;
            double[] p = Rig.at(other.body, t), q = Rig.at(other.body, t - 0.15);
            double v = Math.hypot(p[3], p[4]), w = Math.hypot(q[3], q[4]), h = Math.atan2(p[3], p[4]);
            double turn = v > 2 && w > 2 ? Math.IEEEremainder(h - Math.atan2(q[3], q[4]), 2 * Math.PI) / 0.15 : 0, pull = (v - w) / 0.15;
            x[i] = p[0];
            z[i] = p[1];
            for (double u = 0; u < old; u += 0.01) {
                double dt = Math.min(0.01, old - u);
                if (u < 0.3) {
                    h += turn * dt;
                    v = Math.max(0, v + pull * dt);
                }
                x[i] += Math.sin(h) * v * dt;
                z[i] += Math.cos(h) * v * dt;
            }
            vx[i] = Math.sin(h) * v;
            vz[i] = Math.cos(h) * v;
        }
        List<Rig.Frame> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            // what changes in the guess is eased in, from what was known by then
            double dt = i == 0 ? 0 : like.get(i).t - like.get(i - 1).t;
            if (i > 0) {
                double keep = ease > 0 ? Math.exp(-dt / ease) : 0, gx = x[i] - x[i - 1] - vx[i] * dt, gz = z[i] - z[i - 1] - vz[i] * dt;
                ox = (ox - gx) * keep;                   // (the guess moved by more than its own speed: that much is owed)
                oz = (oz - gz) * keep;
            }
            Rig.Frame f = new Rig.Frame();
            f.t = like.get(i).t;
            f.x = x[i] + ox;
            f.z = z[i] + oz;
            out.add(f);
        }
        return out;
    }

    /** Times the two cars were drawn touching on this screen while the true ones were not even near. */
    private void touches(Seen s, Rig.Client me, List<Rig.Frame> d, Rig.Client other) {
        fun.cuzzilla.smp.cars.net.CarSpec ns = PhysCar.netSpec(Bench.exact), wide = ns.copy();
        wide.grow = 0.15;
        Collide.Contact c = new Collide.Contact();
        List<Rig.Frame> own = me.drawn.get((int) me.id);
        double began = Double.NaN, last = Double.NaN;
        for (Rig.Frame f : d) {
            if (f.t < from || f.t > seconds - 1) continue;
            boolean on = Collide.overlap(view(Rig.at(own, f.t)), ns, view(Rig.at(d, f.t)), ns, c);
            double deep = c.depth;
            for (double q = -0.4; on && q <= 0.4; q += 0.05) {
                on = !Collide.overlap(view(Rig.at(me.body, f.t + q)), wide, view(Rig.at(other.body, f.t + q)), wide, c);
            }
            if (!on) continue;
            if (!(f.t - last < 0.2)) {
                s.touches++;
                began = f.t;
            }
            last = f.t;
            s.touchLongest = Math.max(s.touchLongest, last - began);
            s.touchDeepest = Math.max(s.touchDeepest, deep);
        }
    }

    private void measure(Seen s, List<Rig.Frame> d, Rig.Client other) {
        List<Double> al = new ArrayList<>(), si = new ArrayList<>(), sways = new ArrayList<>();
        double end = seconds - 1;
        boolean in = false;
        double quiet = 0, wideFrom = Double.NaN, wideLast = Double.NaN;
        int bursts = 0, w = 6;
        for (int i = w; i < d.size(); i++) {
            Rig.Frame f = d.get(i);
            if (f.t < from || f.t > end) continue;
            double[] p = Rig.at(other.body, f.t);
            double v = Math.hypot(p[3], p[4]);
            if (v < 3) continue;
            double ux = p[3] / v, uz = p[4] / v, ex = f.x - p[0], ez = f.z - p[1], along = ex * ux + ez * uz;
            al.add(Math.abs(along));
            double aside = Math.abs(ex * uz - ez * ux);
            si.add(aside);
            if (aside > 2.5) {
                s.wide++;
                if (!(f.t - wideLast < 0.2)) {
                    s.wideTimes++;
                    wideFrom = f.t;
                }
                wideLast = f.t;
                s.wideLongest = Math.max(s.wideLongest, wideLast - wideFrom);
            }
            s.signed += along;
            Rig.Frame f1 = d.get(i - 1), f2 = d.get(i - 2);
            double cx = (f.x - f1.x) / (f.t - f1.t) - (f1.x - f2.x) / (f1.t - f2.t), cz = (f.z - f1.z) / (f.t - f1.t) - (f1.z - f2.z) / (f1.t - f2.t);
            sways.add(Math.abs(cx * uz - cz * ux));
            Rig.Frame g = d.get(i - w);
            double dt = f.t - g.t, drawn = Math.hypot(f.x - g.x, f.z - g.z) / dt * ((f.x - g.x) * ux + (f.z - g.z) * uz < 0 ? -1 : 1);
            double lo = 1e9, hi = -1e9;
            for (double q = 0; q <= 0.8; q += 0.05) {
                double[] h = Rig.at(other.body, f.t - q);
                double hv = Math.hypot(h[3], h[4]);
                lo = Math.min(lo, hv);
                hi = Math.max(hi, hv);
            }
            double over = Math.max(0, drawn - hi), under = Math.max(0, lo - drawn);
            s.surge = Math.max(s.surge, over);
            s.slide = Math.max(s.slide, under);
            if (over > 3 || under > 3) {
                if (!in) bursts++;
                in = true;
                quiet = 0;
            } else if (in && (quiet += 1 / 60.0) > 0.2) {
                in = false;
            }
        }
        s.signed /= Math.max(1, al.size());
        s.bursts = bursts / ((end - from) / 60);
        al.sort(null);
        si.sort(null);
        sways.sort(null);
        s.sway = sways.get((int) (sways.size() * 0.99));
        s.along = al.stream().mapToDouble(x -> x).average().orElse(0);
        s.alongP95 = al.get((int) (al.size() * 0.95));
        s.alongMax = al.get(al.size() - 1);
        s.side = si.stream().mapToDouble(x -> x).average().orElse(0);
        s.sideP95 = si.get((int) (si.size() * 0.95));
        s.wide /= Math.max(1, al.size());
        s.wideTimes /= (end - from) / 60;
    }

    private void both(Result r, Rig.Client a, Rig.Client b) {
        int n = 0, wrong = 0, ghost = 0, frames = 0;
        double v = 0;
        CarSpec ps = Bench.exact;
        fun.cuzzilla.smp.cars.net.CarSpec ns = PhysCar.netSpec(ps);
        Collide.Contact c = new Collide.Contact();
        List<Rig.Frame> onA = a.drawn.get(2), onB = b.drawn.get(1);
        for (double t = from; t < seconds - 1; t += 1 / 30.0) {
            double[] ta = Rig.at(a.body, t), tb = Rig.at(b.body, t), da = Rig.at(onA, t), db = Rig.at(onB, t);
            double sp = Math.hypot(ta[3], ta[4]);
            if (sp < 3) continue;
            double ux = ta[3] / sp, uz = ta[4] / sp;
            v += sp;
            double truth = (ta[0] - tb[0]) * ux + (ta[1] - tb[1]) * uz;           // car 1 ahead of car 2 by
            r.truthGapMin = Math.min(r.truthGapMin, truth);
            r.truthGapMax = Math.max(r.truthGapMax, truth);
            double onOne = (ta[0] - da[0]) * ux + (ta[1] - da[1]) * uz, onTwo = (db[0] - tb[0]) * ux + (db[1] - tb[1]) * uz;
            n++;
            if (onOne * onTwo < 0 && Math.min(Math.abs(onOne), Math.abs(onTwo)) > 0.5) wrong++;
            ns.grow = 0.25;
            boolean near = Collide.overlap(view(ta), ns, view(tb), ns, c);
            ns.grow = 0;
            for (double[][] s : new double[][][] {{ta, da}, {tb, db}}) {
                frames++;
                if (!near && Collide.overlap(view(s[0]), ns, view(s[1]), ns, c) && c.depth > 0.2) ghost++;
            }
        }
        r.disagree = wrong / (double) Math.max(1, n);
        r.ghosts = ghost / (double) Math.max(1, frames);
        r.speed = v / Math.max(1, n);
    }

    private static CarView view(double[] p) {
        CarView v = new CarView();
        v.px = p[0];
        v.pz = p[1];
        v.qy = Math.sin(p[2] / 2);
        v.qw = Math.cos(p[2] / 2);
        return v;
    }
}
