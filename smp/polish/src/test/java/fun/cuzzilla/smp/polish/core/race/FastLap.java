package fun.cuzzilla.smp.polish.core.race;

import fun.cuzzilla.smp.cars.physics.CarInput;
import fun.cuzzilla.smp.cars.physics.CarSim;
import fun.cuzzilla.smp.cars.physics.CarSpec;
import fun.cuzzilla.smp.cars.physics.CarState;
import fun.cuzzilla.smp.cars.physics.Surfaces;
import fun.cuzzilla.smp.cars.physics.Vec3;
import fun.cuzzilla.smp.polish.core.race.BuiltTrack.Pose;
import fun.cuzzilla.smp.polish.core.race.BuiltTrack.Sample;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * How fast a car really can go round a track: a search over the racing line and the speed along it, every trial driven on
 * the real physics (2026-12-27: somebody who doesn't play racing games beat {@link RaceDriver}'s reference by 9-11 % on the
 * first lap; its shortest path and its plan from measured circles stay far from the limit). It starts from the smoothest
 * path inside the road and kerbs; each round tries bumps on the line and on the speed in many stretches at once and keeps,
 * stretch by stretch, what was quicker from its start to well past its end. A trial that leaves the track limits, touches a
 * barrier or tips over is worth nothing there. Same seed, same lap.
 */
final class FastLap {
    static final double STEP = 2, TICK = 0.05;
    private static final int RUN_IN = 110, RUN_OUT = 40;       // line points before and after a flying lap

    /** A driver's plan: per line point the sideways offset (left +), how much of the measured grip it asks, how late it brakes. */
    record Plan(double[] e, double[] grip, double[] brake) {
        Plan copy() { return new Plan(e.clone(), grip.clone(), brake.clone()); }
    }

    /** One drive: when it passed each line point (index 0 = the first of the run), where it went wrong (-1 = nowhere). */
    record Drive(double[] at, double[] speed, int bad, String why, double lap, List<double[]> trace) {}

    final BuiltTrack t;
    final String car;
    final CarSpec spec;
    final RaceRig.Grip grip;
    final RaceRig.TrackWorld world;
    final boolean closed, keys;
    final int n;
    final List<Sample> smp = new ArrayList<>();
    final double[] max;
    /** Wheels that must be on road or kerb at every moment (the rule itself asks for one). */
    final int wheelsOn;
    /** Drives on after a fault and counts them: wall hits (one a second at most) and ticks with no wheel on the track. */
    boolean loose;
    /** A circuit's lap is the one from a standing start on the pole, timed from the line (as a time trial's first lap), not a flying one. */
    boolean standing;
    int hits, ticksOff;

    FastLap(BuiltTrack t, String car, boolean keys, int wheelsOn) {
        this.t = t;
        this.car = car;
        this.keys = keys;
        this.wheelsOn = wheelsOn;
        spec = RaceRig.spec(car);
        grip = RaceRig.grip(car);
        world = new RaceRig.TrackWorld(t);
        closed = t.spec.closed();
        int every = (int) Math.round(STEP / TrackBuild.STEP);
        for (int i = 0; i < t.samples.size(); i += every) smp.add(t.samples.get(i));
        n = smp.size();
        max = new double[n];
        for (int i = 0; i < n; i++) max[i] = smp.get(i).width() / 2 + t.spec.kerbs - 0.2;
    }

    /** The line point of a sprint's finish (past its run-out is a wall). */
    private int goal() { return Math.min(n - 2, (int) Math.ceil(t.finishS / STEP)); }

    private int idx(int i) { return closed ? Math.floorMod(i, n) : Math.max(0, Math.min(n - 1, i)); }

    /** The smoothest path (least change of direction) that keeps the whole car on road and kerbs. */
    Plan start() {
        double half = RaceRig.extent(spec)[0];
        double[] e = new double[n], g = new double[n], b = new double[n];
        Arrays.fill(g, 1.3);
        Arrays.fill(b, 0.8);
        for (int span : new int[]{16, 8, 4, 2, 1}) {
            for (int it = 0; it < 1500; it++) {
                for (int i = 0; i < n; i++) {
                    if (!closed && (i < 2 * span || i >= n - 2 * span)) continue;
                    // the point on this normal that makes the second differences around it least: -1/6, 4/6, 4/6, -1/6
                    double[] a1 = at(e, i - 2 * span), a2 = at(e, i - span), a3 = at(e, i + span), a4 = at(e, i + 2 * span), p = at(e, i);
                    double x = (4 * (a2[0] + a3[0]) - a1[0] - a4[0]) / 6 - p[0], z = (4 * (a2[1] + a3[1]) - a1[1] - a4[1]) / 6 - p[1];
                    double room = Math.max(0, max[i] - half - (wheelsOn > 2 ? 0.6 : 0));
                    e[i] = Math.max(-room, Math.min(room, e[i] + 0.5 * (x * smp.get(i).hz() - z * smp.get(i).hx())));
                }
            }
        }
        return new Plan(e, g, b);
    }

    private double[] at(double[] e, int i) {
        Sample s = smp.get(idx(i));
        double o = e[idx(i)];
        return new double[]{s.x() + s.hz() * o, s.z() - s.hx() * o};
    }

    /** The plan as points and speeds. */
    private final class Line {
        final double[] x = new double[n], z = new double[n], v = new double[n];

        Line(Plan p) {
            for (int i = 0; i < n; i++) {
                double[] a = at(p.e, i);
                x[i] = a[0];
                z[i] = a[1];
            }
            double[] k = new double[n];
            for (int i = 0; i < n; i++) k[i] = RaceDriver.menger(x[idx(i - 4)], z[idx(i - 4)], x[i], z[i], x[idx(i + 4)], z[idx(i + 4)]);
            for (int i = 0; i < n; i++) v[i] = Math.min(spec.topSpeed + 2, grip.corner(k[i]) * Math.sqrt(p.grip[i]));
            if (t.spec.elevation == TrackSpec.Elevation.BLOCKS) {
                for (int i = 0; i < n - 1; i++)
                    if (t.surfaceY(x[i + 1], z[i + 1]) - t.surfaceY(x[i], z[i]) > 0.75)
                        for (int j = 0; j <= 4; j++) v[idx(i - j + 1)] = Math.min(v[idx(i - j + 1)], RaceDriver.STEP_UP_SPEED * p.grip[idx(i - j + 1)] / 1.3);
            }
            for (int pass = 0; pass < 2; pass++) {
                for (int i = closed ? n - 1 : n - 2; i >= 0; i--) {
                    int b = idx(i + 1);
                    v[i] = Math.min(v[i], Math.sqrt(v[b] * v[b] + 2 * p.brake[i] * grip.braking() * Math.hypot(x[b] - x[i], z[b] - z[i])));
                }
            }
        }
    }

    /**
     * Drives the plan. {@code grid}: from the pole (a circuit: the lap after the standing one is timed), as a player would;
     * else a circuit's lap starts at speed some way before the line. Stops at the first fault.
     */
    Drive drive(Plan plan, boolean grid, boolean trace) {
        Line l = new Line(plan);
        CarSim sim = new CarSim(spec, Surfaces.standard());
        int first = !closed ? 0 : grid ? -n : standing ? 0 : -RUN_IN, last = closed ? n + (grid ? 0 : RUN_OUT) : goal();
        CarState s;
        if (grid || !closed || standing) {
            Pose p = t.grid.get(0);
            s = CarState.spawn(spec, new Vec3(p.x(), p.y(), p.z()), p.yaw(), spec.fuelCapacity);
        } else {
            int i = idx(first), j = idx(first + 2);
            double hx = l.x[j] - l.x[i], hz = l.z[j] - l.z[i], h = Math.hypot(hx, hz), v = Math.min(l.v[i], spec.topSpeed);
            s = CarState.spawn(spec, new Vec3(l.x[i], t.surfaceY(l.x[i], l.z[i]), l.z[i]), Math.toDegrees(Math.atan2(-hx, hz)), spec.fuelCapacity);
            s.vx = hx / h * v;
            s.vz = hz / h * v;
        }
        s.occupied = true;
        s.running = true;
        double[] at = new double[last - first + 1], speed = new double[last - first + 1];
        Arrays.fill(at, Double.NaN);
        List<double[]> path = trace ? new ArrayList<>() : null;
        Vec3 o = RaceRig.origin(spec, s);
        int near = nearest(l, o, 0, true);
        // (from the grid the car stands before the line: a sprint's first point is there too, a circuit's laps count from it)
        int pos = closed ? (grid ? (near > n / 2 ? near - 2 * n : near - n) : standing ? (near > n / 2 ? near - n : near) : first) : near;
        double before = progress(l, o, pos);
        int done = 0, slow = 0;
        double owed = 0;
        int lastHit = -100;
        hits = ticksOff = 0;
        int keySteer = 0, heldSteer = 9, keyPedal = 0, heldPedal = 9;
        int limit = (int) (((grid && closed ? 2 : 1) * t.length / 3 + 40) / TICK);
        for (int tick = 1; tick <= limit; tick++) {
            Vec3 f = s.rotation().rotate(Vec3.FORWARD);
            double v = Math.max(0, s.velocity().dot(f));
            int target = idx(pos + (int) Math.round(Math.max(6, Math.min(20, 4 + 0.4 * v)) / STEP));
            double want = l.v[idx(pos + (int) Math.round((1 + v * 0.15) / STEP))];
            CarInput in = RaceRig.pursue(spec, s, o, f, l.x[target], l.z[target], want);
            double was = s.speed(), throttle = in.throttle01(), brake = in.brake01(), steer = in.steer11();
            if (v < want - 0.3) throttle = 1;
            if (v > want + 1) brake = 1;
            if (keys) {
                // as our client sends them: each key down or up, the car turns the wheels at its own rate, and none changes
                // again within KEY_MIN ticks (a tap of 0.1 s, which at speed is already full lock). So a bend is held by
                // tapping: the key that brings the wheels' average nearest to the wanted angle, with what is still owed
                double tmax = spec.maxSteerTan * spec.steerSpeedRef / (spec.steerSpeedRef + v), hold = TICK * RaceDriver.KEY_MIN, rate = spec.steerRate * hold, off = 1e9;
                owed = Math.max(-tmax * 0.15, Math.min(tmax * 0.15, owed + (steer * tmax - s.steer) * TICK));
                int ks = 0;
                for (int k : new int[]{keySteer, 0, 1, -1}) {
                    double way = k * tmax - s.steer, takes = Math.min(1, Math.abs(way) / rate);          // (share of the tap until the wheels are there)
                    double mean = s.steer + way * (Math.abs(way) >= rate ? rate / Math.abs(way) / 2 : 1 - takes / 2);
                    double d = Math.abs(owed + (steer * tmax - mean) * hold);
                    if (d < off - 1e-9) { off = d; ks = k; }
                }
                if (ks != keySteer && heldSteer < RaceDriver.KEY_MIN) ks = keySteer;
                heldSteer = ks == keySteer ? heldSteer + 1 : 1;
                keySteer = ks;
                int kp = v < want - 0.2 ? 1 : v > want + 0.8 ? -1 : keyPedal > 0 ? 1 : 0;
                if (kp != keyPedal && heldPedal < RaceDriver.KEY_MIN) kp = keyPedal;
                heldPedal = kp == keyPedal ? heldPedal + 1 : 1;
                keyPedal = kp;
                steer = ks;
                throttle = kp > 0 ? 1 : 0;
                brake = kp < 0 ? 1 : 0;
            }
            sim.tick(s, CarInput.of(throttle, brake, steer, false), world);
            o = RaceRig.origin(spec, s);
            pos = pos + nearestStep(l, o, pos);
            double now = progress(l, o, pos), sp = s.speed();
            for (int i = (int) Math.ceil(Math.max(before, first)); i <= Math.min(now, last); i++) {
                if (i < first || !Double.isNaN(at[i - first]) || now <= before) continue;
                double u = Math.max(0, (i - before) / (now - before));
                at[i - first] = (tick - 1 + u) * TICK;
                speed[i - first] = sp;
                done = i - first;
            }
            before = Math.max(before, now);
            if (trace) path.add(new double[]{o.x, o.z, sp, pos, throttle, brake, steer});
            String why = fault(s, was);
            if (loose && why != null && !why.equals("overturned") && !why.equals("NaN")) {
                if (why.startsWith("off")) ticksOff++;
                else if (tick - lastHit > 20) { hits++; lastHit = tick; }
                why = null;
            }
            slow = sp < 0.5 && tick > 60 ? slow + 1 : 0;
            if (why == null && slow > 40) why = "stuck";
            // (a circuit from the pole: the standing lap may be anything but a crash)
            if (why != null && (!grid || !closed || pos >= 0 || !why.startsWith("off"))) return new Drive(at, speed, Math.max(done, 0) + first, why, Double.NaN, path);
            if (before >= last) {
                double lap = closed ? at[n - first] - at[-first] : at[last - first];
                return new Drive(at, speed, -1, null, lap, path);
            }
        }
        return new Drive(at, speed, done + first, "too slow", Double.NaN, path);
    }

    private String fault(CarState s, double was) {
        int on = 0;
        for (CarSpec.Wheel w : spec.wheels) {
            Vec3 p = s.position().add(s.rotation().rotate(w.mount().sub(spec.comOffset())));
            if (t.onTrack(p.x, p.z)) on++;
            if (!t.allowed(p.x, p.z)) return "at the barrier";
        }
        if (on < wheelsOn) return "off the track (" + on + " wheels on it)";
        // (a sprint has jumps and dips: a hard landing costs a few b/s and isn't a hit, a wall takes a third or more)
        if (s.impact > 1.5 && t.spec.elevation != TrackSpec.Elevation.BLOCKS && (closed || s.speed() < 0.7 * was)) return "hit something";
        if (s.overturned()) return "overturned";
        return Double.isNaN(s.px + s.py + s.pz) ? "NaN" : null;
    }

    private int nearest(Line l, Vec3 o, int from, boolean all) {
        int best = from;
        double bd = Double.MAX_VALUE;
        for (int i = 0; i < n; i++) {
            double d = (l.x[i] - o.x) * (l.x[i] - o.x) + (l.z[i] - o.z) * (l.z[i] - o.z);
            if (d < bd) {
                bd = d;
                best = i;
            }
        }
        return best;
    }

    private int nearestStep(Line l, Vec3 o, int pos) {
        int best = 0;
        double bd = Double.MAX_VALUE;
        for (int k = -3; k < 8; k++) {
            int i = idx(pos + k);
            double d = (l.x[i] - o.x) * (l.x[i] - o.x) + (l.z[i] - o.z) * (l.z[i] - o.z);
            if (d < bd) {
                bd = d;
                best = closed ? k : i - pos;
            }
        }
        return best;
    }

    /** The way along in line points, between them too: by the track's own normals (they don't move with the line). */
    private double progress(Line l, Vec3 o, int pos) {
        Sample s = smp.get(idx(pos));
        return pos + Math.max(-1, Math.min(1, ((o.x - s.x()) * s.hx() + (o.z - s.z()) * s.hz()) / STEP));
    }

    // ------------------------------------------------------------------ the search

    record Best(Plan plan, double lap, int rounds) {}

    /** Searches for {@code seconds} (or {@code rounds}), {@code width} trials a round. */
    Best search(Plan from, long seed, int rounds, int width, java.util.function.Consumer<String> log) {
        Plan best = from;
        Drive base = drive(best, false, false);
        for (int i = 0; i < 1500 && base.why != null; i++) {     // a little calmer and nearer the middle where it went wrong, until it gets round
            for (int k = -24; k <= 6; k++) {
                int j = idx(base.bad + k);
                double u = Math.min(1, Math.min(k + 25, 7 - k) / 6.0);
                best.grip[j] = Math.max(0.3, Math.min(best.grip[j], 4) * (1 - 0.03 * u));
                best.brake[j] = Math.max(0.3, best.brake[j] * (1 - 0.02 * u));
                best.e[j] *= 1 - 0.02 * u;
            }
            base = drive(best, false, false);
        }
        if (base.why != null) throw new IllegalStateException(t.spec.id + " " + car + ": no clean lap to start from: " + base.why + " at " + base.bad * STEP);
        log.accept(String.format("start %.2f", base.lap));
        int first = closed && !standing ? -RUN_IN : 0;
        double told = base.lap;
        for (int r = 0; r < rounds; r++) {
            Random rnd = new Random(seed * 1_000_003 + r);
            int len = new int[]{12, 20, 32, 50}[rnd.nextInt(4)], gap = 45, every = len + gap, off = rnd.nextInt(every), m = Math.max(1, (n - 1) / every);
            double size = r < rounds / 3 ? 1 : r < rounds * 2 / 3 ? 0.5 : 0.25;
            Plan[] tried = new Plan[width];
            for (int c = 0; c < width; c++) {
                Plan p = best.copy();
                if (keys) {              // one or two changes a trial: each moves every tap after it, so many at once always fail somewhere
                    for (int k = rnd.nextInt(2); k >= 0; k--) bump(p, rnd.nextInt(n), len, rnd, size);
                } else for (int w = 0; w < m; w++) bump(p, off + w * every, len, rnd, size);
                tried[c] = p;
            }
            Drive[] d = new Drive[width];
            for (int c = 0; c < width; c++) d[c] = drive(tried[c], false, false);
            if (keys) {
                for (int c = 0; c < width; c++) {
                    if (d[c].why == null && d[c].lap < base.lap - 1e-4) {
                        best = tried[c];
                        base = d[c];
                    }
                }
                if ((r + 1) % 100 == 0) log.accept(String.format("round %d: %.2f", r + 1, base.lap));
                continue;
            }
            // stretch by stretch: the trial that gained most from the stretch's start to 40 points past its end
            int[] who = new int[m];
            double[] gain = new double[m];
            int wins = 0;
            for (int w = 0; w < m; w++) {
                int a = off + w * every - 6, b = a + len + 6 + 40;
                if (!closed) { a = Math.max(a, 0); b = Math.min(b, goal()); }
                else if (!standing && a >= n - RUN_IN) { a -= n; b -= n; }                      // (the run-in is that same stretch)
                b = Math.min(b, closed ? n + RUN_OUT - 1 : goal());
                a = Math.max(a, first);
                who[w] = -1;
                if (a >= b) continue;                                              // (past a sprint's finish)
                for (int c = 0; c < width; c++) {
                    double g = (base.at[b - first] - base.at[a - first]) - (d[c].at[b - first] - d[c].at[a - first]);
                    if (g > gain[w] + 1e-4) { gain[w] = g; who[w] = c; }                 // (a NaN is never more)
                }
                if (who[w] >= 0) wins++;
            }
            for (double keep = 0; wins > 0 && keep < 1; keep = keep == 0 ? 0.5 : 1) {   // all of them, else only the better half
                double[] sorted = gain.clone();
                Arrays.sort(sorted);
                double least = keep == 0 ? 0 : sorted[m - 1 - wins / 2];
                Plan p = best.copy();
                for (int w = 0; w < m; w++) {
                    if (who[w] < 0 || gain[w] < least) continue;
                    for (int k = 0; k < len; k++) {
                        int j = off + w * every + k;
                        if (!closed && j >= n) break;
                        j = idx(j);
                        p.e[j] = tried[who[w]].e[j];
                        p.grip[j] = tried[who[w]].grip[j];
                        p.brake[j] = tried[who[w]].brake[j];
                    }
                }
                Drive all = drive(p, false, false);
                if (all.why == null && all.lap < base.lap - 1e-4) {
                    best = p;
                    base = all;
                    break;
                }
            }
            if ((r + 1) % 100 == 0) {
                log.accept(String.format("round %d: %.2f", r + 1, base.lap));
                if (r + 1 > rounds * 2 / 3 && told - base.lap < 0.004) return new Best(best, base.lap, r + 1);
                told = base.lap;
            }
        }
        return new Best(best, base.lap, rounds);
    }

    /** A smooth bump on the line, on the speed or on the braking over {@code len} points. */
    private void bump(Plan p, int from, int len, Random rnd, double size) {
        int kind = rnd.nextInt(4);
        double de = kind == 0 || kind == 3 ? rnd.nextGaussian() * 1.2 * size : 0, dg = kind == 1 || kind == 3 ? rnd.nextGaussian() * 0.35 * size : 0,
                db = kind == 2 ? rnd.nextGaussian() * 0.3 * size : 0;
        for (int k = 0; k < len; k++) {
            int j = from + k;
            if (!closed && j >= n) return;
            j = idx(j);
            double u = 0.5 - 0.5 * Math.cos(2 * Math.PI * (k + 0.5) / len);
            p.e[j] = Math.max(-max[j], Math.min(max[j], p.e[j] + de * u));
            p.grip[j] = Math.max(0.2, Math.min(12, p.grip[j] * Math.exp(dg * u)));
            p.brake[j] = Math.max(0.2, Math.min(3, p.brake[j] * Math.exp(db * u)));
        }
    }

    /** The lap from a standing start on the pole, timed from the line as a time trial is; and the flying one after it. NaN: not driven to the end. */
    double[] fromGrid(Drive g) {
        return new double[]{closed ? g.at[n] - g.at[0] : g.lap, g.lap};
    }

    /** Shares of a lap's time: throttle fully down, at 97 % of the top speed or more; and the slowest speed. */
    double[] flatOut(Drive g) {
        int all = 0, down = 0, fast = 0;
        double least = 1e9;
        for (double[] q : g.trace) {
            if (closed && (q[3] < 0 || q[3] >= n)) continue;
            all++;
            if (q[4] > 0.99) down++;
            if (q[2] >= 0.97 * spec.topSpeed) fast++;
            least = Math.min(least, q[2]);
        }
        return new double[]{100.0 * down / Math.max(1, all), 100.0 * fast / Math.max(1, all), least};
    }

    /** The same plan by a driver who keeps a margin: this share of its grip in the corners and on the brakes. */
    static Plan margin(Plan p, double share) {
        Plan o = p.copy();
        for (int i = 0; i < o.e.length; i++) {
            o.grip[i] *= share;
            o.brake[i] *= share;
        }
        return o;
    }

    /** The plan of an earlier search ({@code -Dplans}), else the smoothest path. */
    private static Plan from(FastLap f, String name, boolean own) throws java.io.IOException {
        java.nio.file.Path p = java.nio.file.Path.of(System.getProperty("plans", "."), name.replace(' ', '-') + ".txt");
        if (!f.keys && !own || !java.nio.file.Files.isRegularFile(p)) return f.start();
        Plan o = f.start();
        for (String l : java.nio.file.Files.readAllLines(p)) {
            String[] w = l.split(" ");
            int i = Integer.parseInt(w[0]);
            o.e[i] = Double.parseDouble(w[1]);
            o.grip[i] = Double.parseDouble(w[2]);
            o.brake[i] = Double.parseDouble(w[3]);
        }
        return o;
    }

    /**
     * {@code FastLap <rounds> <width> <threads> <track.yml:car[:keys][:standing][:wheels=n]>...}: searches from the command line, one per
     * thread. The plan found goes to {@code -Dplans=<folder>} (line point, offset, grip, brake); a search with keys starts from the
     * one without. 0 rounds: only drives the plan found before.
     */
    public static void main(String[] a) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(Integer.parseInt(a[2]));
        for (int j = 3; j < a.length; j++) {
            String[] w = a[j].split(":");
            pool.submit(() -> {
                try {
                    BuiltTrack t = TrackLapTest.load(java.nio.file.Path.of(w[0]));
                    boolean keys = List.of(w).contains("keys");
                    int wheels = 1;
                    for (String x : w) if (x.startsWith("wheels=")) wheels = Integer.parseInt(x.substring(7));
                    boolean standing = List.of(w).contains("standing");
                    String name = t.spec.id + " " + w[1] + (keys ? " keys" : "") + (standing ? " standing" : "") + (wheels > 1 ? " " + wheels + " wheels on" : "");
                    long t0 = System.nanoTime();
                    FastLap f = new FastLap(t, w[1], keys, wheels);
                    f.standing = standing;
                    Best b = f.search(from(f, a[0].equals("0") ? name : name.replace(" keys", ""), a[0].equals("0")), 1, Integer.parseInt(a[0]), Integer.parseInt(a[1]), x -> System.out.printf("    %s %s%n", name, x));
                    Drive g = f.drive(b.plan, true, true);
                    System.out.printf("FAST %s: %.2f " + (standing ? "standing" : "flying") + "; the lap after a standing one %.2f %s; %d rounds, %.0f s%n", name, b.lap, g.lap,
                            g.why == null ? "" : g.why + " at " + g.bad * STEP, b.rounds, (System.nanoTime() - t0) / 1e9);
                    double[] h = f.flatOut(f.drive(b.plan, false, true));       // (the flying lap, whole)
                    System.out.printf("SHARE %s: throttle down %.0f %%, at top speed %.0f %% of the time, slowest %.1f; flat out all round %.2f%n", name, h[0], h[1], h[2], t.length / f.spec.topSpeed);
                    if (keys) {
                        StringBuilder o = new StringBuilder("MARGIN " + name + " (share of the grip: standing / flying lap, throttle down, slowest)");
                        FastLap rule = new FastLap(t, w[1], true, 1);                   // (as the game judges: one wheel on it)
                        for (double k : new double[]{1, 0.9, 0.8, 0.7, 0.6, 0.5, 0.4, 0.3, 0.25, 0.2}) {
                            Drive q = rule.drive(margin(b.plan, k), true, true);
                            double[] m = f.fromGrid(q), u = f.flatOut(q);
                            o.append(q.why == null ? String.format("; %.2f: %.2f / %.2f, %.0f %%, %.1f", k, m[0], m[1], u[0], u[2]) : String.format("; %.2f: %.2f / %s", k, m[0], q.why));
                        }
                        System.out.println(o);
                        Plan never = b.plan.copy();                                     // the same line by a driver who never lifts
                        Arrays.fill(never.grip, 1000);
                        rule.loose = true;
                        Drive q = rule.drive(never, true, true);
                        double[] m = rule.fromGrid(q);
                        System.out.printf("NEVER LIFTS %s: standing %.2f, next %.2f, %s; wall hits %d, %.1f s with no wheel on the track (two laps)%n", name, m[0], m[1],
                                q.why == null ? "gets round" : q.why + " at " + q.bad * STEP, rule.hits, rule.ticksOff * TICK);
                    }
                    if (System.getProperty("plans") != null) {
                        StringBuilder o = new StringBuilder();
                        for (int i = 0; i < f.n; i++) o.append(String.format(java.util.Locale.ROOT, "%d %.4f %.4f %.4f%n", i, b.plan.e[i], b.plan.grip[i], b.plan.brake[i]));
                        java.nio.file.Files.writeString(java.nio.file.Path.of(System.getProperty("plans"), name.replace(' ', '-') + ".txt"), o);
                    }
                } catch (Throwable e) {
                    e.printStackTrace(System.out);
                }
            });
        }
        pool.shutdown();
        pool.awaitTermination(3, TimeUnit.DAYS);
    }
}
