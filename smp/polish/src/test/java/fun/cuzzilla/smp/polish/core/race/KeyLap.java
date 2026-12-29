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
import java.util.stream.IntStream;

/**
 * How fast a lap can be with keys only: no line and no driver, but every way of pressing the keys tried side by side. Each
 * {@link #hold} ticks a car goes on in nine ways (left, right or neither; throttle, brake or neither). They are compared at the
 * same place on the track, every {@link #GATE} blocks, not at the same moment: of all that get there in about the same position,
 * direction, speed and turn only the soonest is kept, and every speed keeps its share of the places. So a car that brakes early
 * stays in beside one that is still flat out, and which was right shows in the corner. {@link FastLap}'s keys are a pursuit
 * driver tapping toward a line, and somebody who doesn't play racing games was quicker than it (2026-12-27).
 * Same settings, same lap.
 */
final class KeyLap {
    /** One car in the running: its state, its time (ticks), how far along (blocks from the line; negative before it), when it crossed the line, and how it got here. */
    private record Car(CarState s, int ticks, double along, int seg, double start, Way way, double[] off) {
        /** When it was at that place, as good as (its place is up to a gate past it). */
        double at(double place) { return ticks * TICK - (along - place) / Math.max(2, s.speed()); }
    }

    private record Way(Way before, byte keys, int ticks, double along) {}

    /**
     * How much of the road's edge a car may use: {@code wheels} on road or kerb at all times, except between {@code from} and {@code to} (blocks from the
     * line), where {@code open} are enough. 0 = right off the road, as long as the game's own rule ({@link Limits}) lets it: {@code cut} seconds saved at
     * most by the time it is back, measured against {@code ref} (seconds from the line at every block of a lap).
     */
    record Rule(int wheels, double from, double to, int open, double[] ref, double cut) {
        static final Rule ONE_WHEEL = new Rule(1, 0, 0, 1, null, 0);
        static final Rule FOUR_WHEELS = new Rule(4, 0, 0, 4, null, 0);

        int at(double s) { return s >= from && s < to ? open : wheels; }

        double seconds(double from, double blocks) {
            double lap = ref[ref.length - 1];
            return place(from + blocks, lap) - place(from, lap);
        }

        private double place(double s, double lap) {
            double n = ref.length - 1, w = ((s % n) + n) % n;
            int i = (int) w;
            return Math.floor(s / n) * lap + ref[i] + (w - i) * (ref[Math.min(i + 1, ref.length - 1)] - ref[i]);
        }
    }

    /** The lap found: seconds from line to line, from the lights to the line, and the keys, one per tick. */
    record Lap(double lap, double toLine, byte[] keys, double slowest, List<double[]> trace) {}

    static final double TICK = 0.05, GATE = 2;

    final BuiltTrack t;
    final CarSpec spec;
    final RaceRig.TrackWorld world;
    final int hold, most;
    final int laps;
    private final Sample[] smp;
    private double goal;
    Rule rule = Rule.ONE_WHEEL;
    private CarState begin;
    private double beginAt;
    /** A lap to search around ({@link #around}): per {@link #GATE}, blocks to the left and speed; null: the whole road. */
    private double[][] guide;
    /** That lap itself, once per gate: it always stays in, so the search never ends behind it or without anybody. */
    private final java.util.TreeMap<Integer, Car> sure = new java.util.TreeMap<>();
    /** Up to here (blocks) only that lap drives: the lap before the timed one matters for its last stretch alone. */
    private double searchFrom = -1e9;
    static final double RUN_UP = 500;
    private double wide, spread, fine = 1, late = LATE;

    /** @param hold ticks between two changes of the keys (3: 0.15 s), @param most cars kept at most, @param laps 1: the standing lap, 2: the flying one after it */
    KeyLap(BuiltTrack t, String car, int hold, int most, int laps) { this(t, car, hold, most, laps, 0); }

    /** @param beyond how many blocks past the line the lap is still timed (what a fast last corner is worth on the straight) */
    KeyLap(BuiltTrack t, String car, int hold, int most, int laps, double beyond) {
        this.t = t;
        this.hold = hold;
        this.most = most;
        this.laps = t.spec.closed() ? laps : 1;
        spec = RaceRig.spec(car);
        world = new RaceRig.TrackWorld(t);
        smp = t.samples.toArray(new Sample[0]);
        goal = t.spec.closed() ? t.length * this.laps + beyond : t.finishS;
    }

    /** Only a stretch: from this car, {@code from} blocks past the line, to {@code to}. The lap found is then the time for it. */
    KeyLap stretch(CarState s, double from, double to) {
        begin = s;
        beginAt = from;
        goal = to;
        return this;
    }

    /**
     * Only near a lap found before: within {@code wide} blocks beside it and {@code spread} blocks a second of its speed, and
     * there cars count as different {@code fine} times sooner. The first search has the whole road to cover, so it lumps
     * together cars half a block apart; which of those was better only shows a corner later.
     */
    KeyLap around(Lap lap, double wide, double spread, double fine) {
        this.wide = wide;
        this.spread = spread;
        this.fine = fine;
        late = LATE / 2;
        guide = new double[(int) (goal / GATE) + 2][];
        for (double[] q : lap.trace) {
            int g = (int) Math.floor(q[0] / GATE);
            if (g >= 0 && g < guide.length && guide[g] == null) guide[g] = new double[]{q[1], q[2]};
        }
        for (int i = 1; i < guide.length; i++) if (guide[i] == null) guide[i] = guide[i - 1];
        sure.clear();
        follow(lap.keys, c -> sure.putIfAbsent((int) Math.floor(c.along / GATE), c));
        return this;
    }

    private boolean near(double place, double left, double v) {
        int g = (int) (place / GATE);
        if (guide == null || place < 0 || g >= guide.length || guide[g] == null) return true;
        return Math.abs(left - guide[g][0]) <= wide && Math.abs(v - guide[g][1]) <= spread;
    }

    private CarState first(Pose p) {
        if (begin != null) return begin.copy();
        CarState s = CarState.spawn(spec, new Vec3(p.x(), p.y(), p.z()), p.yaw(), spec.fuelCapacity);
        s.occupied = s.running = true;
        return s;
    }

    private double step() { return smp[1].s() - smp[0].s(); }

    private int idx(int i) { return t.spec.closed() ? Math.floorMod(i, smp.length) : Math.max(0, Math.min(smp.length - 1, i)); }

    /** The nearest centerline sample from the last one on: {sample number (not wrapped), blocks along it, blocks to the left}. */
    private double[] locate(Vec3 o, int seg) {
        int best = seg;
        double bd = Double.MAX_VALUE;
        for (int k = -4; k <= (int) (hold * 2.4 / step()) + 6; k++) {
            Sample m = smp[idx(seg + k)];
            double d = (m.x() - o.x) * (m.x() - o.x) + (m.z() - o.z) * (m.z() - o.z);
            if (d < bd) { bd = d; best = seg + k; }
        }
        if (!t.spec.closed()) best = Math.max(0, Math.min(smp.length - 1, best));
        Sample m = smp[idx(best)];
        double on = (o.x - m.x()) * m.hx() + (o.z - m.z()) * m.hz(), left = (o.x - m.x()) * m.hz() - (o.z - m.z()) * m.hx();
        return new double[]{best, on, left};
    }

    /** Wheels on road or kerb; -1: it touched something, left the run-off or lies on its roof. */
    private int wheelsOn(CarState s, double was) {
        int on = 0;
        for (CarSpec.Wheel w : spec.wheels) {
            Vec3 p = s.position().add(s.rotation().rotate(w.mount().sub(spec.comOffset())));
            if (!t.allowed(p.x, p.z)) return -1;
            if (t.onTrack(p.x, p.z)) on++;
        }
        return !(s.impact > 1.5 && s.speed() < 0.9 * was) && !s.overturned() ? on : -1;
    }

    /** How much slower than the reference the car went in its last seconds on the road (Limits' own scale). */
    private double scale(Way w, int ticks, double along) {
        Way back = w;
        while (back != null && back.before != null && ticks - back.ticks < Limits.PACE_WINDOW / TICK) back = back.before;
        if (back == null || ticks - back.ticks < 0.5 / TICK) return 1;
        double own = (ticks - back.ticks) * TICK, blocks = along - back.along, ref = rule.seconds(back.along, blocks);
        return blocks / own < Limits.MIN_PACE || ref <= 0 ? 1 : Math.max(1, Math.min(Limits.MAX_SCALE, own / ref));
    }

    /** The longest time in one go (s) at {@code share} of top speed or more. */
    static double held(Lap l, double top, double share) {
        int run = 0, most = 0;
        for (double[] q : l.trace) most = Math.max(most, run = q[2] >= share * top ? run + 1 : 0);
        return most * TICK;
    }

    /** A lap as the file keeps it: which keys for how many ticks ("7*12 8*3": 12 ticks full throttle, 3 with the wheel to one side). */
    record Kept(String keys) {
        static Kept of(byte[] keys) {
            StringBuilder b = new StringBuilder();
            for (int i = 0, n; i < keys.length; i += n) {
                for (n = 1; i + n < keys.length && keys[i + n] == keys[i]; ) n++;
                b.append(i > 0 ? " " : "").append(keys[i]).append('*').append(n);
            }
            return new Kept(b.toString());
        }

        byte[] ticks() {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            for (String run : keys.split(" ")) for (int n = Integer.parseInt(run.substring(2)); n > 0; n--) out.write(run.charAt(0) - '0');
            return out.toByteArray();
        }

        Lap drive(BuiltTrack t, String car, boolean flying) { return new KeyLap(t, car, 1, 1, flying ? 2 : 1).again(ticks()); }
    }

    /** The laps of a keys.json: car, then "lap" (flying) or "standing". */
    static java.util.Map<String, java.util.Map<String, Kept>> kept(String json) {
        java.util.Map<String, java.util.Map<String, Kept>> out = new java.util.TreeMap<>();
        var o = com.google.gson.JsonParser.parseString(json).getAsJsonObject().getAsJsonObject("drives");
        if (o != null) o.entrySet().forEach(c -> c.getValue().getAsJsonObject().entrySet().forEach(l ->
                out.computeIfAbsent(c.getKey(), x -> new java.util.TreeMap<>()).put(l.getKey(), new Kept(l.getValue().getAsString()))));
        return out;
    }

    /**
     * Keeps the lap as the car's in race/tracks/&lt;id&gt;.keys.json, if it is quicker than the one there: "lap" flying, "standing" from
     * the lights, "held" what {@link TrackRulesTest#HELD} asks about the flying one; and the keys, so a test can drive it again. Laps of
     * another layout, or that today's cars no longer drive in that time, are dropped.
     */
    static void keep(java.nio.file.Path file, BuiltTrack t, String car, Lap l, boolean flying) throws java.io.IOException {
        if (!RaceRig.real()) throw new IllegalStateException("generic cars: their laps are nobody's reference");
        java.util.Map<String, java.util.Map<String, Double>> cars = new java.util.TreeMap<>();
        java.util.Map<String, java.util.Map<String, Kept>> drives = new java.util.TreeMap<>();
        if (java.nio.file.Files.isRegularFile(file)) {
            String text = java.nio.file.Files.readString(file);
            RefLaps old = RefLaps.parse(text);
            if (old.matches(t)) kept(text).forEach((c, m) -> m.forEach((what, k) -> {
                double said = old.numbers.get(c).get(what);
                try {
                    if (Math.abs(k.drive(t, c, what.equals("lap")).lap - said) > 0.006) return;
                } catch (IllegalStateException e) { return; }
                drives.computeIfAbsent(c, x -> new java.util.TreeMap<>()).put(what, k);
                cars.computeIfAbsent(c, x -> new java.util.TreeMap<>()).put(what, said);
                if (what.equals("lap")) cars.get(c).put("held", old.numbers.get(c).get("held"));
            }));
        }
        java.util.Map<String, Double> mine = cars.computeIfAbsent(car, c -> new java.util.TreeMap<>());
        String what = flying ? "lap" : "standing";
        if (mine.containsKey(what) && mine.get(what) <= l.lap) return;
        mine.put(what, l.lap);
        if (flying) mine.put("held", held(l, RaceRig.spec(car).topSpeed, TrackRulesTest.HELD));
        drives.computeIfAbsent(car, x -> new java.util.TreeMap<>()).put(what, Kept.of(l.keys));
        List<String> rows = new ArrayList<>(), ways = new ArrayList<>();
        cars.forEach((c, n) -> rows.add("    \"" + c + "\": {" + String.join(", ", n.entrySet().stream()
                .map(e -> String.format(java.util.Locale.ROOT, "\"%s\": %.2f", e.getKey(), e.getValue())).toList()) + "}"));
        drives.forEach((c, m) -> ways.add("    \"" + c + "\": {" + String.join(",\n      ", m.entrySet().stream()
                .map(e -> "\"" + e.getKey() + "\": \"" + e.getValue().keys + "\"").toList()) + "}"));
        java.nio.file.Files.writeString(file, "{\n  \"id\": \"" + t.spec.id + "\",\n  \"hash\": \"" + t.hash() + "\",\n"
                + "  \"note\": \"the quickest laps the key search (KeyLap) drove, keys only; held: s in one go at top speed; drives: the keys, which for how many ticks\",\n"
                + "  \"cars\": {\n" + String.join(",\n", rows) + "\n  },\n  \"drives\": {\n" + String.join(",\n", ways) + "\n  }\n}\n");
    }

    /** The best lap {@link RaceDriver} drives on keys: a start for a car the search doesn't get round (whole-block steps on a rough road). Null: none. */
    static Lap simple(BuiltTrack t, String car, int laps) {
        Lap best = null;
        for (double up : t.spec.elevation == TrackSpec.Elevation.BLOCKS ? TrackLapTest.STEP_UP : new double[]{RaceDriver.STEP_UP_SPEED}) for (double safety : TrackLapTest.SAFETY) {
            RaceDriver d = new RaceDriver(t, car, Double.NaN, safety, up);
            d.keys = true;
            RaceDriver.Run r = d.new Run(t.grid.get(0));
            byte[] keys = new byte[(int) (laps * (t.length / 3 + 40) / TICK)];
            for (int i = 0; i < keys.length; i++) {
                CarInput in = r.input();
                keys[i] = (byte) ((int) (Math.signum(in.throttle01() - in.brake01()) + 1) * 3 + (int) Math.signum(in.steer11()) + 1);
                r.sim.tick(r.s, in, d.world);
                r.after();
            }
            try {
                Lap l = new KeyLap(t, car, 1, 1, laps).again(keys);
                if (best == null || l.lap < best.lap) best = new Lap(l.lap, l.toLine, Arrays.copyOf(keys, l.trace.size()), l.slowest, l.trace);
            } catch (IllegalStateException e) { /* not a lap: the next margin */ }
        }
        return best;
    }

    private static CarInput input(byte keys) {
        int pedal = keys / 3 - 1, steer = keys % 3 - 1;
        return CarInput.of(pedal > 0 ? 1 : 0, pedal < 0 ? 1 : 0, steer, false);
    }

    Lap run(java.util.function.Consumer<String> log) {
        Pose p = t.grid.get(0);
        CarState s0 = first(p);
        Vec3 o0 = RaceRig.origin(spec, s0);
        double[] at = locate(o0, nearest(o0));
        java.util.TreeMap<Integer, List<Car>> gates = new java.util.TreeMap<>();
        Car s1 = new Car(s0, 0, at[0] * step() + at[1], (int) at[0], t.spec.closed() && begin == null ? Double.NaN : 0, null, null);
        gates.put((int) Math.floor(s1.along / GATE), new ArrayList<>(List.of(s1)));
        sure.forEach((g, c) -> gates.computeIfAbsent(g, x -> new ArrayList<>()).add(c));
        ThreadLocal<CarSim> sims = ThreadLocal.withInitial(() -> new CarSim(spec, Surfaces.standard()));
        Car done = null;
        double end = Double.MAX_VALUE;
        while (!gates.isEmpty()) {
            var e = gates.pollFirstEntry();
            final int gate = e.getKey();
            if (gate * GATE > goal) break;                                 // everyone still to come has finished or never took the line
            Car alone = gate * GATE < searchFrom ? sure.get(gate) : null;
            final List<Car> from = alone != null ? List.of(alone) : thin(e.getValue(), gate * GATE);
            if (from.isEmpty()) continue;                                  // (none of these is near the lap searched around; others are further on)
            Car[] next = new Car[from.size() * 9];
            double[] finish = new double[next.length];
            Arrays.fill(finish, Double.NaN);
            IntStream.range(0, next.length).parallel().forEach(i -> {
                Car c = from.get(i / 9);
                byte keys = (byte) (i % 9);
                CarState s = c.s.copy();
                CarSim sim = sims.get();
                double along = c.along, start = c.start;
                int seg = c.seg;
                double[] off = c.off;
                CarInput in = input(keys);
                for (int k = 1; k <= hold; k++) {
                    double was = s.speed();
                    sim.tick(s, in, world);
                    int on = wheelsOn(s, was);
                    if (on < 0) return;
                    double[] q = locate(RaceRig.origin(spec, s), seg);
                    double a = q[0] * step() + q[1];
                    seg = (int) q[0];
                    if (on < rule.at(a)) return;
                    if (off == null && on == 0) off = new double[]{c.ticks + k, a, scale(c.way, c.ticks, c.along)};
                    if (off != null && on > 0) {
                        if (a > off[1] && rule.seconds(off[1], a - off[1]) * off[2] - (c.ticks + k - off[0]) * TICK > rule.cut) return;
                        off = null;
                    }
                    double line = t.spec.closed() ? (laps - 1) * t.length : -1e9;       // the timed lap starts here
                    if (begin == null && along < line && a >= line) start = (c.ticks + k - 1 + (line - along) / (a - along)) * TICK;
                    if (along < goal && a >= goal) {
                        finish[i] = (c.ticks + k - 1 + (goal - along) / (a - along)) * TICK - start;
                        next[i] = new Car(s, c.ticks + k, a, seg, start, new Way(c.way, keys, c.ticks + k, a), off);
                        return;
                    }
                    along = a;
                }
                next[i] = new Car(s, c.ticks + hold, along, seg, start, new Way(c.way, keys, c.ticks + hold, along), off);
            });
            for (int i = 0; i < next.length; i++) {
                if (next[i] == null) continue;
                if (finish[i] == finish[i]) {
                    if (finish[i] < end) { end = finish[i]; done = next[i]; }
                } else if (next[i].ticks < 20 / TICK || next[i].along > next[i].ticks * TICK * 3) {      // (else it stands somewhere)
                    gates.computeIfAbsent(Math.max(gate + 1, (int) Math.floor(next[i].along / GATE)), x -> new ArrayList<>()).add(next[i]);
                }
            }
            if (gate % 100 == 0) log.accept(String.format("%.0f of %.0f: %d cars, the first after %.2f s", gate * GATE, goal, from.size(), from.get(0).at(gate * GATE)));
        }
        if (done == null) throw new IllegalStateException(t.spec.id + " " + spec.id + ": nobody gets round");
        byte[] keys = new byte[done.ticks];
        for (Way w = done.way; w != null; w = w.before) Arrays.fill(keys, w.before == null ? 0 : w.before.ticks, w.ticks, w.keys);
        // driven once more from the lights with those keys alone: what counts
        Lap again = begin == null ? again(keys) : follow(keys, null);
        if (Math.abs(again.lap - end) > 1e-6) throw new IllegalStateException("driven again it takes " + again.lap + ", not " + end);
        return again;
    }

    /** These keys from the lights, nothing else: the lap they make. Throws when they don't get to the line, or leave the road on the way. */
    Lap again(byte[] keys) {
        Lap l = follow(keys, null);
        for (double[] q : l.trace) if (q[4] < rule.at(q[0])) throw new IllegalStateException(t.spec.id + " " + spec.id + ": " + (int) q[4] + " wheels on the road at " + q[0]);
        return l;
    }

    private Lap follow(byte[] keys, java.util.function.Consumer<Car> on) {
        CarSim sim = new CarSim(spec, Surfaces.standard());
        CarState s = first(t.grid.get(0));
        double[] at = locate(RaceRig.origin(spec, s), nearest(RaceRig.origin(spec, s)));
        List<double[]> trace = new ArrayList<>();
        int seg = (int) at[0];
        double slow = 1e9, along = at[0] * step() + at[1], line = t.spec.closed() ? (laps - 1) * t.length : -1e9;
        double start = t.spec.closed() && begin == null ? Double.NaN : 0, end = Double.NaN;
        Way way = null;
        for (int i = 0; i < keys.length && Double.isNaN(end); i++) {
            double was = s.speed();
            sim.tick(s, input(keys[i]), world);
            double[] q = locate(RaceRig.origin(spec, s), seg);
            seg = (int) q[0];
            double a = q[0] * step() + q[1];
            trace.add(new double[]{a, q[2], s.speed(), keys[i], wheelsOn(s, was)});
            if (a > (t.spec.closed() ? line : 100)) slow = Math.min(slow, s.speed());
            if (begin == null && along < line && a >= line) start = (i + (line - along) / (a - along)) * TICK;
            if (along < goal && a >= goal) end = (i + (goal - along) / (a - along)) * TICK - start;
            along = a;
            if (on != null && Double.isNaN(end)) {
                way = new Way(way, keys[i], i + 1, a);
                on.accept(new Car(s.copy(), i + 1, a, seg, start, way, null));
            }
        }
        if (Double.isNaN(end)) throw new IllegalStateException(t.spec.id + " " + spec.id + ": driven again it ends at " + along + " of " + goal);
        return new Lap(end, start, keys, slow, trace);
    }

    /** The sample to start from, behind the line negative. */
    private int nearest(Vec3 o) {
        if (begin != null) return (int) Math.round(beginAt / step());
        int near = 0;
        double bd = Double.MAX_VALUE;
        for (int i = 0; i < smp.length; i++) {
            double d = Math.hypot(smp[i].x() - o.x, smp[i].z() - o.z);
            if (d < bd) { bd = d; near = i; }
        }
        return t.spec.closed() && near > smp.length / 2 ? near - smp.length : near;
    }

    /** Of the cars that come to this place in the same way (sideways, direction, speed, turn, wheels) the soonest; the hopeless ones go. */
    private List<Car> thin(List<Car> all, double place) {
        java.util.HashMap<Long, Car> cells = new java.util.HashMap<>();
        double first = 1e9;
        for (Car c : all) first = Math.min(first, c.at(place));
        for (Car c : all) {
            if (c.at(place) > first + late) continue;
            Sample m = smp[idx(c.seg)];
            Vec3 o = RaceRig.origin(spec, c.s), f = c.s.rotation().rotate(Vec3.FORWARD);
            double left = (o.x - m.x()) * m.hz() - (o.z - m.z()) * m.hx();
            double yaw = Math.atan2(f.x * m.hz() - f.z * m.hx(), f.x * m.hx() + f.z * m.hz());
            double turn = c.s.angularVelocity().y, v = c.s.speed();
            if (sure.get((int) Math.floor(c.along / GATE)) != c && !near(c.along, left, v)) continue;                         // (where it really is: a slow car is filed further on than it has come)
            long key = Math.floorMod((long) Math.floor(left / 0.7 * fine + shift[0]), 64) | (long) Math.floorMod((int) Math.floor(yaw / 0.05 * fine + shift[1]), 128) << 6
                    | (long) Math.floorMod((int) Math.floor(v / 0.8 * fine + shift[2]), 64) << 13 | (long) Math.floorMod((int) Math.floor(turn / 0.3 * fine + shift[3]), 64) << 19
                    | (long) Math.round(c.s.steer * 2 / spec.maxSteerTan + 8) << 25 | (c.off != null ? 1L << 40 : 0);
            Car had = cells.get(key);
            if (had == null || sooner(c, had, place) < 0) cells.put(key, c);
        }
        List<Car> out = new ArrayList<>(cells.values());
        out.sort((a, b) -> sooner(a, b, place));
        if (out.size() <= most) return out;
        Car own = sure.get((int) Math.floor(place / GATE));
        // too many: the soonest of every speed, position and direction in turn, so nobody is crowded out by those still flat out
        java.util.TreeMap<Integer, List<Car>> by = new java.util.TreeMap<>();
        for (Car c : out) {
            Sample m = smp[idx(c.seg)];
            Vec3 o = RaceRig.origin(spec, c.s), f = c.s.rotation().rotate(Vec3.FORWARD);
            double left = (o.x - m.x()) * m.hz() - (o.z - m.z()) * m.hx(), yaw = Math.atan2(f.x * m.hz() - f.z * m.hx(), f.x * m.hx() + f.z * m.hz());
            by.computeIfAbsent((int) (c.s.speed() / 1.6 * fine) * 10000 + ((int) Math.floor(left / 2.5 * fine) + 50) * 100 + (int) Math.floor(yaw / 0.2) + 20, x -> new ArrayList<>()).add(c);
        }
        List<Car> kept = new ArrayList<>();
        for (int r = 0; kept.size() < most; r++) {
            List<Car> round = new ArrayList<>();
            for (List<Car> l : by.values()) if (r < l.size()) round.add(l.get(r));
            round.sort((x, y) -> sooner(x, y, place));
            for (Car c : round) if (kept.size() < most) kept.add(c);
        }
        if (own != null && !kept.contains(own)) kept.add(own);
        kept.sort((a, b) -> sooner(a, b, place));
        return kept;
    }

    /** Where the boundaries between "the same way" lie: another seed files the cars differently and so finds another lap. 0: as it always was. */
    private final double[] shift = new double[4];

    KeyLap seed(long seed) {
        java.util.Random by = new java.util.Random(seed * 7919);
        for (int i = 0; i < shift.length; i++) shift[i] = seed == 0 ? 0 : by.nextDouble();
        return this;
    }

    /** Seconds behind the first after which a car is given up: more than braking early or taking a wide line costs. */
    static final double LATE = 1.5;

    private static int sooner(Car a, Car b, double place) {
        int c = Double.compare(a.at(place), b.at(place));
        return c != 0 ? c : Double.compare(b.along, a.along) != 0 ? Double.compare(b.along, a.along) : Double.compare(a.s.px * 31 + a.s.pz, b.s.px * 31 + b.s.pz);
    }

    /**
     * {@code KeyLap <hold ticks> <cars kept> <laps> <track.yml:car>...}; {@code -Drefine=n}: n searches more around the best
     * lap so far, the keys changing as often as every second tick; {@code -Dkeep}: the lap goes into the track's keys.json if it is
     * quicker; {@code -Dmore}: from the lap kept there, no search of the whole road first;
     * {@code -Dseed=n}: a search of its own, so that several show how far the laps spread.
     */
    public static void main(String[] a) throws Exception {
        for (int j = 3; j < a.length; j++) {
            String[] w = a[j].split(":");
            BuiltTrack t = TrackLapTest.load(java.nio.file.Path.of(w[0]));
            long t0 = System.nanoTime();
            long seed = Long.getLong("seed", 0);
            boolean talk = System.getProperty("talk") != null;
            int most = Integer.parseInt(a[1]), laps = t.spec.closed() ? Integer.parseInt(a[2]) : 1;
            java.nio.file.Path file = java.nio.file.Path.of(w[0]).resolveSibling(t.spec.id + ".keys.json");
            Lap l = null;
            Kept k = System.getProperty("more") == null || !java.nio.file.Files.isRegularFile(file) ? null
                    : kept(java.nio.file.Files.readString(file)).getOrDefault(w[1], java.util.Map.of()).get(laps == 1 && t.spec.closed() ? "standing" : "lap");
            if (k != null) try {
                l = k.drive(t, w[1], laps == 2);
                System.out.printf("    from the one kept: %.2f%n", l.lap);
            } catch (IllegalStateException e) { System.out.println("    the one kept: " + e.getMessage()); }
            boolean whole = l == null;
            if (whole) try {
                l = new KeyLap(t, w[1], Integer.parseInt(a[0]), most, laps).seed(seed).run(x -> { if (talk) System.out.println("    " + x); });
            } catch (IllegalStateException e) {
                System.out.println("    " + e.getMessage() + "; from the simple driver's lap");
                l = simple(t, w[1], laps);
                if (l == null) {
                    System.out.println("NO LAP " + t.spec.id + " " + w[1]);
                    continue;
                }
            }
            for (int r = 1; r <= Integer.getInteger("refine", 0); r++) {
                boolean wide = whole && r <= 2;
                int h = r % 2 == 1 ? 2 : 3;
                KeyLap around = new KeyLap(t, w[1], h, most, laps).around(l, wide ? 1.8 : 1.0, wide ? 3 : 1.6, wide ? 2.5 : 4).seed(seed == 0 ? 0 : seed * 100 + r);
                if (laps == 2 && !wide) around.searchFrom = t.length - RUN_UP;
                Lap m = around.run(x -> { });
                System.out.printf("    %.2f; around it, keys every %d ticks: %.2f (%.0f s)%n", l.lap, h, m.lap, (System.nanoTime() - t0) / 1e9);
                if (m.lap < l.lap) l = m;
            }
            int changes = 0;
            for (int i = 1; i < l.keys.length; i++) if (l.keys[i] % 3 != l.keys[i - 1] % 3) changes++;
            System.out.printf("KEYS %s %s, %s cars: %s lap %.2f (%.2f to the line), slowest %.1f, %.1f changes of the steering keys a second, %.0f s%n", t.spec.id, w[1], a[1],
                    laps == 1 ? "standing" : "flying", l.lap, l.toLine, l.slowest, changes / (l.keys.length * TICK), (System.nanoTime() - t0) / 1e9);
            System.out.printf("HELD %s %s seed %d: %.2f s in one go, lap %.2f%n", t.spec.id, w[1], seed, held(l, RaceRig.spec(w[1]).topSpeed, TrackRulesTest.HELD), l.lap);
            if (System.getProperty("keep") != null) keep(file, t, w[1], l, laps == 2 || !t.spec.closed());
        }
    }
}
