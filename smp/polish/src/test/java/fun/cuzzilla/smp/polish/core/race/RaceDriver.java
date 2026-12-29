package fun.cuzzilla.smp.polish.core.race;

import fun.cuzzilla.smp.cars.net.CarBlocks;
import fun.cuzzilla.smp.cars.physics.CarInput;
import fun.cuzzilla.smp.cars.physics.CarPair;
import fun.cuzzilla.smp.cars.physics.CarSim;
import fun.cuzzilla.smp.cars.physics.CarSpec;
import fun.cuzzilla.smp.cars.physics.CarState;
import fun.cuzzilla.smp.cars.physics.Surfaces;
import fun.cuzzilla.smp.cars.physics.Vec3;
import fun.cuzzilla.smp.polish.core.race.BuiltTrack.Gate;
import fun.cuzzilla.smp.polish.core.race.BuiltTrack.Pose;
import fun.cuzzilla.smp.polish.core.race.BuiltTrack.Sample;
import java.util.ArrayList;
import java.util.List;

/**
 * A bot that laps a {@link BuiltTrack} in one car on the real physics core: a racing line (the shortest smooth path
 * inside the road and kerbs, less the car's half width), a speed plan from the line's curvature and the car's measured
 * grip and braking, pure pursuit on the line. Laps are timed on the gates exactly as the gamemode will (the move between
 * two server ticks crossing the gate plane, interpolated).
 */
final class RaceDriver {
    static final double LINE_STEP = 2;                 // racing line spacing, blocks
    static final double TICK = 0.05;
    /** Sideways tilt that fails a run: the quad's tip angle, the lowest of the off-road cars (racing supervisor). */
    static final double TIP_ROLL = 35;

    final BuiltTrack t;
    final String car;
    final CarSpec spec;
    final RaceRig.Grip grip;
    final RaceRig.TrackWorld world;
    final boolean closed;
    // the line
    final double[] lx, lz, ls, lv, lmax;               // position, distance along the track, planned speed, lateral room
    final double[] le;                                 // the line's sideways offset from the centerline (left +)
    final int n;
    /** Brakes this many blocks late for every corner (sizing the run-off: a missed braking point); 0 = on the plan. */
    double late;
    /**
     * Backs out when it stands nose-first at a wall, as a player would: off the gas, {@link #BACK} seconds of reverse with the
     * wheels turned the other way, then on. Once per corner, and it has to be away {@link #AWAY} seconds after it stopped.
     */
    boolean backsOut;
    static final double STANDS = 0.5, BACK = 1, AWAY = 5, AWAY_BLOCKS = 8, SAME_CORNER = 60;
    /**
     * A keyboard driver (car-game review 12-23): steering only -1 / 0 / +1 and the pedals only on or off, as A / D and
     * W / S give them (SmpCarInput), decided at the tick rate (20 Hz), each key press or release held at least
     * {@link #KEY_MIN} ticks (a quick human tap, 0.1 s). Steering taps the way a player holds a turn: the key is down
     * while the wheels turn less than wanted and up once they turn as much (the core swings the wheels at a limited
     * rate, so a key held down turns them on and a key let go brings them back); the pedals by sigma-delta.
     */
    boolean keys;
    /**
     * Someone who uses the handbrake as a cornering aid: pulls it for this many ticks at the start of every bend (0 =
     * never; Integer.MAX_VALUE = through the whole bend). HandbrakeLapTest: it may never be the faster way round.
     */
    int pull;
    /** Only in bends the plan takes slower than this share of the top speed (hairpins); 9 = in every bend. */
    double pullUnder = 9;
    static final int KEY_MIN = 2;

    /** {@code lane}: a fixed sideways offset (left +) instead of the racing line (grid lanes); NaN = racing line. */
    RaceDriver(BuiltTrack t, String car, double lane, double safety) { this(t, car, lane, safety, STEP_UP_SPEED); }

    /** {@code stepUp}: the speed it crawls onto a whole-block step at (b/s). */
    RaceDriver(BuiltTrack t, String car, double lane, double safety, double stepUp) {
        this.t = t;
        this.car = car;
        this.spec = RaceRig.spec(car);
        this.grip = RaceRig.grip(car);
        this.world = new RaceRig.TrackWorld(t);
        this.closed = t.spec.closed();
        int every = (int) Math.round(LINE_STEP / TrackBuild.STEP);
        List<Sample> smp = new ArrayList<>();
        for (int i = 0; i < t.samples.size(); i += every) smp.add(t.samples.get(i));
        if (!closed && smp.get(smp.size() - 1) != t.samples.get(t.samples.size() - 1)) smp.add(t.samples.get(t.samples.size() - 1));
        n = smp.size();
        lx = new double[n]; lz = new double[n]; ls = new double[n]; lv = new double[n]; lmax = new double[n];
        double half = RaceRig.extent(spec)[0];
        double[] e = new double[n];
        for (int i = 0; i < n; i++) {
            Sample s = smp.get(i);
            lmax[i] = Math.max(0, s.width() / 2 + t.spec.kerbs - half - 0.4);
            e[i] = Double.isNaN(lane) ? 0 : Math.max(-lmax[i], Math.min(lmax[i], lane));
        }
        if (Double.isNaN(lane)) {
            // relax toward the shortest smooth path: each point moves to its neighbours' midpoint (along its normal), clamped
            for (int it = 0; it < 3000; it++) {
                for (int i = 0; i < n; i++) {
                    if (!closed && (i == 0 || i == n - 1)) continue;
                    int a = closed ? (i - 1 + n) % n : i - 1, b = closed ? (i + 1) % n : i + 1;
                    Sample sa = smp.get(a), sb = smp.get(b), si = smp.get(i);
                    double ax = sa.x() + sa.hz() * e[a], az = sa.z() - sa.hx() * e[a];
                    double bx = sb.x() + sb.hz() * e[b], bz = sb.z() - sb.hx() * e[b];
                    double px = si.x() + si.hz() * e[i], pz = si.z() - si.hx() * e[i];
                    double mx = (ax + bx) / 2 - px, mz = (az + bz) / 2 - pz;
                    e[i] += 0.6 * (mx * si.hz() - mz * si.hx());
                    e[i] = Math.max(-lmax[i], Math.min(lmax[i], e[i]));
                }
            }
        }
        le = e;
        for (int i = 0; i < n; i++) {
            Sample s = smp.get(i);
            lx[i] = s.x() + s.hz() * e[i];
            lz[i] = s.z() - s.hx() * e[i];
            ls[i] = s.s();
        }
        // speed plan: corner limit from the line's curvature (smoothed over ±6 blocks), then braking backward
        double[] k = new double[n];
        for (int i = 0; i < n; i++) {
            int a = idx(i - 3), b = idx(i + 3);
            k[i] = menger(lx[a], lz[a], lx[i], lz[i], lx[b], lz[b]);
        }
        Surfaces surf = Surfaces.standard();
        for (int i = 0; i < n; i++) {
            double g = gripAt(surf, lx[i], lz[i]);
            double kk = Math.max(k[i], Math.max(k[idx(i - 1)], k[idx(i + 1)]));
            // the measured steady speed for this curvature (tight corners are slower than the lateral grip says: the
            // lock shrinks with speed), scaled by the margin tried and the surface grip
            lv[i] = Math.min(spec.topSpeed + 2, grip.corner(kk) * Math.sqrt(safety * g));
        }
        // whole-block step up ahead: crawl onto it (only a track of whole-block steps has them; a steep slab slope is taken at speed)
        for (int i = 0; t.spec.elevation == TrackSpec.Elevation.BLOCKS && (i < n - 1 || closed && i < n); i++) {
            double h0 = t.surfaceY(lx[i], lz[i]), h1 = t.surfaceY(lx[idx(i + 1)], lz[idx(i + 1)]);
            if (h1 - h0 > 0.75) for (int j = 0; j <= 4; j++) lv[idx(i - j + 1)] = Math.min(lv[idx(i - j + 1)], stepUp);
        }
        for (int pass = 0; pass < (closed ? 2 : 1); pass++) {
            for (int i = (closed ? n - 1 : n - 2); i >= 0; i--) {
                int b = idx(i + 1);
                double g = gripAt(surf, lx[i], lz[i]);
                double dist = Math.hypot(lx[b] - lx[i], lz[b] - lz[i]);
                lv[i] = Math.min(lv[i], Math.sqrt(lv[b] * lv[b] + 2 * safety * 0.85 * grip.braking() * g * dist));
            }
        }
    }

    /**
     * The racing line as sideways offsets from the centerline (left +, TrackBuild's pose convention), every {@code step}
     * blocks of s: from the start line on a circuit (s = i × step, up to the lap), from the first sample on a sprint
     * (s = samples[0].s + i × step); linear between the line's points.
     */
    double[] lineLateral(double step) {
        double s0 = closed ? 0 : ls[0], end = closed ? t.length : ls[n - 1];
        int m = (int) Math.floor((end - s0) / step + 1e-9) + (closed ? 0 : 1);
        double[] out = new double[m];
        int j = 0;
        for (int i = 0; i < m; i++) {
            double s = s0 + i * step;
            while (j < n - 1 && ls[j + 1] <= s) j++;
            int k = closed ? (j + 1) % n : Math.min(n - 1, j + 1);
            double a = ls[j], b = closed && k == 0 ? t.length : ls[k];
            double f = b > a ? Math.max(0, Math.min(1, (s - a) / (b - a))) : 0;
            out[i] = Math.round((le[j] + (le[k] - le[j]) * f) * 100) / 100.0;
        }
        return out;
    }

    /** The default speed the off-road cars take a whole-block step up at (b/s). */
    static final double STEP_UP_SPEED = 5;

    private double gripAt(Surfaces surf, double x, double z) {
        double y = t.surfaceY(x, z);
        if (Double.isNaN(y)) return 1;
        String id = t.blockAt((int) Math.floor(x), (int) Math.ceil(y) - 1, (int) Math.floor(z));
        return id == null ? 1 : surf.get(CarBlocks.surface(id)).grip;
    }

    private double wrap(double ds) { return closed ? ds - t.length * Math.rint(ds / t.length) : ds; }

    int idx(int i) { return closed ? ((i % n) + n) % n : Math.max(0, Math.min(n - 1, i)); }

    static double menger(double ax, double az, double bx, double bz, double cx, double cz) {
        double ab = Math.hypot(bx - ax, bz - az), bc = Math.hypot(cx - bx, cz - bz), ca = Math.hypot(ax - cx, az - cz);
        double cross = Math.abs((bx - ax) * (cz - az) - (bz - az) * (cx - ax));
        return ab * bc * ca < 1e-9 ? 0 : 2 * cross / (ab * bc * ca);
    }

    // ------------------------------------------------------------------ driving

    /** One car on the track. */
    final class Run {
        final CarSim sim = new CarSim(spec, Surfaces.standard());
        final CarState s;
        int at;                                         // nearest line point
        Vec3 prev;
        double time;
        boolean wentOff;                                // all wheels off the road + kerbs at some tick
        int outside, offTicks, blocked, stuckTicks;
        double minUp = 1, maxSpeed, maxRoll, maxPitch;
        String failure;
        double cap = Double.MAX_VALUE;                  // a speed cap from the car ahead (grid starts)
        double accPedal;                      // keyboard: what the keys still owe the analog wish
        int keySteer, keyPedal, heldSteer, heldPedal;
        int bend;                             // ticks into the bend (pull)
        int backedOut;                        // how often it had to
        private double stopped = Double.NaN, stoppedAt = Double.NaN;      // when, and where along the line, it last came to a stand at a wall
        private Vec3 stand;
        private double wheel;
        final List<double[]> trace = new ArrayList<>();

        Run(Pose p) {
            s = CarState.spawn(spec, new Vec3(p.x(), p.y(), p.z()), p.yaw(), spec.fuelCapacity);
            s.occupied = true;
            prev = RaceRig.origin(spec, s);
            at = nearestPoint(prev.x, prev.z, -1);
        }

        int nearestPoint(double x, double z, int from) {
            int best = 0;
            double bd = Double.MAX_VALUE;
            for (int k = from < 0 ? 0 : -6; k < (from < 0 ? n : 30); k++) {
                int i = from < 0 ? k : idx(from + k);
                double d = (lx[i] - x) * (lx[i] - x) + (lz[i] - z) * (lz[i] - z);
                if (d < bd) {
                    bd = d;
                    best = i;
                }
            }
            return best;
        }

        CarInput input() {
            Vec3 o = RaceRig.origin(spec, s), f = s.rotation().rotate(Vec3.FORWARD);
            at = nearestPoint(o.x, o.z, at);
            double v = Math.max(0, s.velocity().dot(f));
            double look = Math.max(6, Math.min(20, 4 + 0.4 * v));
            int target = idx(at + (int) Math.round(look / LINE_STEP));
            int preview = idx(at + (int) Math.round((2 + v * 0.3) / LINE_STEP));
            double vt = Math.min(cap, Math.min(lv[preview], lv[idx(at + 1)]));
            if (late > 0) vt = Math.max(vt, lv[idx(at - (int) Math.round(late / LINE_STEP))]);
            CarInput a = RaceRig.pursue(spec, s, o, f, lx[target], lz[target], vt);
            boolean turning = Math.abs(a.steer11()) > 0.4 && v > 7 && lv[idx(at + 2)] < pullUnder * spec.topSpeed;
            if (Math.abs(wrap(ls[at] - stoppedAt)) > SAME_CORNER) stoppedAt = Double.NaN;      // another corner, or this one a lap later
            if (backsOut && stuckTicks * TICK >= STANDS && Double.isNaN(stoppedAt)) {
                stopped = time;
                stoppedAt = ls[at];
                stand = o;
                wheel = a.steer11() > 0 ? -1 : 1;                 // (going back, that turns the nose to where it wants to go)
                backedOut++;
            }
            if (time < stopped + BACK) return CarInput.of(0, 1, wheel, false);
            if (keys) a = keyboard(a);
            if (pull > 0) {
                bend = turning ? bend + 1 : 0;
                if (bend > 0 && bend <= pull) a = new CarInput(a.throttle, a.brake, a.steer, true);
            }
            return a;
        }

        /** The analog input as keys: -1 / 0 / +1 steering, pedals on or off (sigma-delta, presses held KEY_MIN ticks). */
        CarInput keyboard(CarInput a) {
            double v = Math.abs(s.velocity().dot(s.rotation().rotate(Vec3.FORWARD)));
            double tmax = spec.maxSteerTan * spec.steerSpeedRef / (spec.steerSpeedRef + v);
            double want = a.steer11(), now = s.steer / tmax, db = 0.08;
            int ks;
            if (Math.abs(want) < db && Math.abs(now) < 2 * db) ks = 0;
            else if (want * now < 0 || Math.abs(want) > Math.abs(now) + db) ks = want > 0 ? 1 : -1;   // turn more (or the other way)
            else if (Math.abs(now) > Math.abs(want) + 2 * db) ks = 0;                                 // turning too much: let go
            else ks = keySteer;                                                                         // about right: as it is
            if (ks != keySteer && heldSteer < KEY_MIN) ks = keySteer;
            heldSteer = ks == keySteer ? heldSteer + 1 : 1;
            keySteer = ks;
            accPedal += a.throttle01() - a.brake01();
            int kp = accPedal > 0.5 ? 1 : accPedal < -0.5 ? -1 : 0;
            if (kp != keyPedal && heldPedal < KEY_MIN) kp = keyPedal;
            heldPedal = kp == keyPedal ? heldPedal + 1 : 1;
            keyPedal = kp;
            accPedal = Math.max(-2, Math.min(2, accPedal - kp));
            return CarInput.of(kp > 0 ? 1 : 0, kp < 0 ? 1 : 0, ks, false);
        }

        /** After a tick: checks and bookkeeping; returns the move (previous origin, new origin) for the gates. */
        Vec3[] after() {
            time += TICK;
            Vec3 o = RaceRig.origin(spec, s);
            Vec3[] move = {prev, o};
            prev = o;
            double sp = s.speed();
            maxSpeed = Math.max(maxSpeed, sp);
            minUp = Math.min(minUp, s.rotation().rotate(Vec3.UP).y);
            Vec3 fw = s.rotation().rotate(Vec3.FORWARD), up = s.rotation().rotate(Vec3.UP);
            maxPitch = Math.max(maxPitch, Math.toDegrees(Math.asin(Math.min(1, Math.abs(fw.y)))));
            // roll: the tilt of the car's sideways axis (forward × up) out of the horizontal
            double sy = fw.z * up.x - fw.x * up.z;
            maxRoll = Math.max(maxRoll, Math.toDegrees(Math.asin(Math.min(1, Math.abs(sy)))));
            trace.add(new double[]{o.x, o.z, sp});
            int on = 0, ok = 0;
            for (CarSpec.Wheel w : spec.wheels) {
                Vec3 p = s.position().add(s.rotation().rotate(w.mount().sub(spec.comOffset())));
                if (t.onTrack(p.x, p.z)) on++;
                if (t.allowed(p.x, p.z)) ok++;
            }
            if (on == 0) { offTicks++; wentOff = true; }
            if (ok < spec.wheels.length) outside++;
            if (s.climbBlocked) blocked++;
            if (time > 4 && sp < 0.5) stuckTicks++; else stuckTicks = 0;
            if (failure == null) {
                if (Double.isNaN(s.px + s.py + s.pz)) failure = "NaN";
                else if (s.overturned()) failure = "overturned";
                else if (maxRoll > TIP_ROLL) failure = String.format(java.util.Locale.ROOT, "tipped %.0f° sideways", maxRoll);
                else if (stuckTicks > 60) failure = "stuck";
                else if (time >= stopped + AWAY && stand != null) {
                    if (o.sub(stand).length() < AWAY_BLOCKS) failure = "backed out of a wall and didn't get away";
                    stand = null;
                }
                else if (o.y < t.samples.get(0).y() - 20 && o.y < minSurface() - 5) failure = "fell off";
            }
            return move;
        }
    }

    private double minSurface = Double.NaN;

    private double minSurface() {
        if (Double.isNaN(minSurface)) {
            minSurface = Double.MAX_VALUE;
            for (Sample s : t.samples) minSurface = Math.min(minSurface, s.y());
        }
        return minSurface;
    }

    /** A timed run: a circuit's flying lap (after a standing out-lap from the pole), a sprint from the green light. */
    record Lap(String car, boolean ok, double lap, double[] sectors, double top, double min, int offTicks, int outside,
               int blocked, double minUp, double maxRoll, double maxPitch, String why, List<double[]> trace) {
    }

    Lap lap() {
        List<Gate> lapGates = new ArrayList<>();
        for (Gate g : t.gates) if (g.order() >= 0) lapGates.add(g);
        Run r = new Run(t.grid.get(0));
        int next = 0, lapNo = 0;
        double lapStart = closed ? Double.NaN : 0;
        double lastGate = 0;
        List<Double> splits = new ArrayList<>();
        java.util.ArrayDeque<Double> before = new java.util.ArrayDeque<>();      // for every gate passed, when the one before it was
        List<double[]> trace = new ArrayList<>();
        String why = null;
        int offAtLapStart = 0, outsideAtStart = 0, blockedAtStart = 0;
        double minSpeed = Double.MAX_VALUE, top = 0;
        int limit = (int) ((closed ? 2 : 1) * (t.length / 3 + 40) / TICK);
        Timing server = new Timing(new TrackCourse(t), false);                  // what a player's lap goes by, alongside
        Timing.Event counted = null;
        for (int tick = 0; tick < limit; tick++) {
            CarInput in = r.input();
            r.sim.tick(r.s, in, world);
            Vec3[] m = r.after();
            for (Timing.Event e : server.move(r.time, m[1].x, m[1].y, m[1].z)) if (e.kind() == Timing.Kind.LAP) counted = e;
            boolean timing = closed ? lapNo == 1 : true;
            if (timing) {
                trace.add(new double[]{m[1].x, m[1].z, r.s.speed()});
                minSpeed = Math.min(minSpeed, r.s.speed());
                top = Math.max(top, r.s.speed());
            }
            if (r.failure != null) {
                why = r.failure + " at s=" + Math.round(t.distanceAlong(m[1].x, m[1].z));
                break;
            }
            for (int gi = 0; gi < lapGates.size(); gi++) {
                Gate g = lapGates.get(gi);
                double f = g.cross(m[0].x, m[0].y, m[0].z, m[1].x, m[1].y, m[1].z);
                if (f < 0) {
                    // backed over the last gate passed (out of a wall that stands on its line): undone, as Timing does it on the server; it
                    // counts when the car comes over it again
                    if (!before.isEmpty() && gi == Math.floorMod(next - 1, lapGates.size())
                            && g.cross(m[1].x, m[1].y, m[1].z, m[0].x, m[0].y, m[0].z) >= 0) {
                        lastGate = before.pop();
                        if (gi > 0) splits.removeLast();
                        else if (closed) lapNo--;
                        next = gi;
                    }
                    continue;
                }
                double at = r.time - TICK + f * TICK;
                if (gi != next) {
                    why = "gate " + g.order() + " crossed, expected " + next;
                    break;
                }
                if (gi == 0 && closed) {
                    if (lapNo == 1) {
                        splits.add(at - lastGate);
                        lapNo = 2;
                        break;
                    }
                    lapNo++;
                    lapStart = at;
                    offAtLapStart = r.offTicks;
                    outsideAtStart = r.outside;
                    blockedAtStart = r.blocked;
                } else if (gi > 0 && (!closed || lapNo == 1)) {
                    splits.add(at - lastGate);
                }
                if (!closed && gi == 0) at = 0;               // a sprint's clock starts at the green light, not the line
                before.push(lastGate);
                lastGate = gi == 0 && !closed ? lastGate : at;
                next = (gi + 1) % lapGates.size();
                if (!closed && gi == lapGates.size() - 1) {
                    lapNo = 2;
                }
            }
            if (why != null || lapNo == 2) break;
        }
        if (why == null && lapNo != 2) why = "no lap in " + limit * TICK + " s (at s=" + Math.round(t.distanceAlong(r.prev.x, r.prev.z)) + ")";
        double lapTime = Double.NaN;
        double[] sectors = new double[0];
        if (why == null) {
            double sum = 0;
            for (double x : splits) sum += x;
            lapTime = sum;
            // sector times: sum the gate-to-gate splits between sector boundaries
            List<Double> sec = new ArrayList<>();
            double acc = 0;
            int gi = 0;
            for (double x : splits) {
                gi++;
                acc += x;
                Gate end = lapGates.get(gi % lapGates.size());
                if (end.kind() == BuiltTrack.GateKind.SECTOR || end.kind() == BuiltTrack.GateKind.START || end.kind() == BuiltTrack.GateKind.FINISH) {
                    sec.add(acc);
                    acc = 0;
                }
            }
            sectors = sec.stream().mapToDouble(Double::doubleValue).toArray();
            if (closed && (counted == null || !counted.valid() || Math.abs(counted.value() - lapTime) > 0.002)) {
                why = "a lap of " + lapTime + " s here, on the server " + (counted == null ? "none" : counted.value() + (counted.valid() ? "" : ", invalid: " + counted.invalid()));
            }
        }
        boolean ok = why == null && r.outside - outsideAtStart == 0 && r.offTicks - offAtLapStart == 0
                && (t.spec.elevation != TrackSpec.Elevation.SLABS || r.blocked - blockedAtStart == 0);
        if (late > 0) ok = why == null && r.outside - outsideAtStart == 0;   // late braking may run wide, never into a barrier
        if (why == null && !ok) {
            why = "outside " + (r.outside - outsideAtStart) + " ticks, off track " + (r.offTicks - offAtLapStart) + ", climb-blocked " + (r.blocked - blockedAtStart);
        }
        return new Lap(car, ok, lapTime, sectors, top, minSpeed == Double.MAX_VALUE ? 0 : minSpeed, r.offTicks - offAtLapStart,
                r.outside - outsideAtStart, r.blocked - blockedAtStart, r.minUp, r.maxRoll, r.maxPitch, why, trace);
    }

    // ------------------------------------------------------------------ the full grid into the first corner

    /** Result of a full grid launching together into the first corner (each car in its own lane, contact on). */
    record Start(int cars, double through, int contacts, double hardest, int outside, String why, String spread) {
    }

    /**
     * Every grid slot gets this car, each driving its own lane (its slot's sideways offset) at its lane's speed plan
     * with contact on (CarPair). Runs until every car is {@code distance} blocks past the line.
     */
    static Start fullGrid(BuiltTrack t, String car, double distance) {
        int slots = t.grid.size();
        List<RaceDriver> drivers = new ArrayList<>();
        List<Run> runs = new ArrayList<>();
        for (int i = 0; i < slots; i++) {
            Pose p = t.grid.get(i);
            Sample sm = t.nearestSample(p.x(), p.z());
            double lane = (p.x() - sm.x()) * sm.hz() - (p.z() - sm.z()) * sm.hx();
            RaceDriver d = new RaceDriver(t, car, lane, 0.8);
            drivers.add(d);
            runs.add(d.new Run(p));
        }
        CarSpec spec = drivers.get(0).spec;
        CarPair pair = new CarPair(spec, spec);
        int contacts = 0, outside = 0;
        double hardest = 0;
        double[] progress = new double[slots], last = new double[slots];
        for (int i = 0; i < slots; i++) {
            last[i] = t.distanceAlong(runs.get(i).prev.x, runs.get(i).prev.z);
            progress[i] = t.spec.closed() && last[i] > t.length / 2 ? last[i] - t.length : last[i];
        }
        String why = null;
        double through = 0;
        for (int tick = 0; tick < 2000 && why == null; tick++) {
            // drivers keep their distance to the car ahead in their lane (no one rear-ends on purpose); the test is
            // whether the lanes side by side fit the start and the first corner
            double len = RaceRig.extent(spec)[1] + RaceRig.extent(spec)[2], wide = 2 * RaceRig.extent(spec)[0] + 1;
            for (int i = 0; i < slots; i++) {
                Run a = runs.get(i);
                a.cap = Double.MAX_VALUE;
                double sa = t.distanceAlong(a.prev.x, a.prev.z);
                Sample sm = t.nearestSample(a.prev.x, a.prev.z);
                for (int j = 0; j < slots; j++) {
                    if (j == i) continue;
                    Run b = runs.get(j);
                    double ds = t.distanceAlong(b.prev.x, b.prev.z) - sa;
                    if (t.spec.closed()) ds = ((ds % t.length) + t.length * 1.5) % t.length - t.length / 2;
                    double side = Math.abs((b.prev.x - a.prev.x) * sm.hz() - (b.prev.z - a.prev.z) * sm.hx());
                    if (ds > 0 && ds < 40 && side < wide) a.cap = Math.min(a.cap, Math.max(0, b.s.speed() + 0.8 * (ds - len - 4)));
                }
            }
            CarInput[] in = new CarInput[slots];
            for (int i = 0; i < slots; i++) in[i] = runs.get(i).input();
            boolean touched = false;
            for (int sub = 0; sub < CarSim.SUBSTEPS; sub++) {
                for (int i = 0; i < slots; i++) runs.get(i).sim.substep(runs.get(i).s, in[i], drivers.get(i).world);
                for (int i = 0; i < slots; i++) {
                    for (int j = i + 1; j < slots; j++) {
                        if (pair.near(runs.get(i).s, runs.get(j).s) && pair.solve(runs.get(i).s, runs.get(j).s)
                                && Math.abs(pair.impulseX) + Math.abs(pair.impulseY) + Math.abs(pair.impulseZ) > 1e-6) {
                            touched = true;
                            hardest = Math.max(hardest, pair.closing);
                        }
                    }
                }
            }
            if (touched) contacts++;
            double least = Double.MAX_VALUE;
            for (int i = 0; i < slots; i++) {
                Run r = runs.get(i);
                Vec3[] m = r.after();
                if (r.failure != null) why = "car " + (i + 1) + " " + r.failure;
                double d = t.distanceAlong(m[1].x, m[1].z), step = d - last[i];
                if (t.spec.closed()) step = ((step % t.length) + t.length * 1.5) % t.length - t.length / 2;
                progress[i] += step;
                last[i] = d;
                least = Math.min(least, progress[i]);
            }
            through = least;
            if (least >= distance) break;
        }
        StringBuilder spread = new StringBuilder();
        for (int i = 0; i < slots; i++) {
            outside += runs.get(i).outside;
            spread.append(Math.round(progress[i])).append(' ');
        }
        return new Start(slots, through, contacts, hardest, outside, why, spread.toString().trim());
    }
}
