package fun.cuzzilla.smp.cars.net;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.DoubleToIntFunction;

/**
 * The whole thing on the simulated network: real {@link CarServer}, real {@link Predictor}s and {@link RemoteCar}s,
 * the real physics core ({@link Bench}), clients that render at their own frame rate. Records what every client draws each frame.
 */
final class Rig implements CarServer.Host {
    /** One rendered frame of one car on one client. */
    static final class Frame {
        double t, x, y, z, yaw, blend;
        boolean guess;
        double vx, vz;
        /** For the server's published states: the car step the state is at, and in a joint simulation the instant (s) it stands for on the group's clock (else NaN). */
        int seq;
        double st;
    }

    final class Client {
        final long id;
        double fps = 60;
        double hitchAt = -1, hitchLen;
        final NetSim.Link up, down;
        Bench.World world;
        PhysCar sim;
        final Map<Integer, byte[]> specs = new HashMap<>();
        Predictor pred;
        DoubleToIntFunction script = t -> 0;
        final Map<Integer, RemoteCar> remotes = new HashMap<>();
        final List<RemoteCar> others = new ArrayList<>();
        final Map<Integer, List<Frame>> drawn = new HashMap<>();   // car → what this client drew
        final List<Frame> body = new ArrayList<>();                // the driven car's simulated body (the truth)
        int corrections, releases, tows;
        final Map<Integer, Double> shownAt = new HashMap<>();
        final Map<Integer, CarView> shown = new HashMap<>();       // each other car as we last drew it
        final List<Double> drivesAt = new ArrayList<>(), jointAt = new ArrayList<>(), jointEndAt = new ArrayList<>();
        double firstCorrectionAt = -1;
        byte[] lastCorrectExact;                                   // the exact state the last correction carried
        boolean modified;                                          // a hacked client: ignores corrections and mods
        private final CarView tmp = new CarView();
        private boolean hitched;
        private double lastFrame;
        double lastStepAt;
        private int bodySeq = Integer.MAX_VALUE, replayed;
        private final List<Integer> bodySeqs = new ArrayList<>();

        /** The first car step whose true state (body) passes the test (-1: none). */
        int firstStepWhere(java.util.function.Predicate<Frame> test) {
            for (int i = 0; i < body.size(); i++) {
                if (test.test(body.get(i))) {
                    return bodySeqs.get(i);
                }
            }
            return -1;
        }

        /** When (s) this client's car ran step seq, by its own clock as the simulation ran it (NaN: not one it ran). */
        double stepTime(int seq) {
            for (int i = bodySeqs.size() - 1; i >= 0; i--) {
                if (bodySeqs.get(i) == seq) {
                    return body.get(i).t;
                }
            }
            return Double.NaN;
        }

        Client(long id, NetSim.Link up, NetSim.Link down, Bench.World world) {
            this.id = id;
            this.up = up;
            this.down = down;
            this.world = world;
        }

        void start() {
            net.send(up, CarCodec.hello(), d -> serverRx(id, d));
            net.at(net.now, this::frame);
        }

        /** Cheats and bad links: say nothing from muteAt on; hold what we send and let it go together every burst seconds. */
        double muteAt = Double.MAX_VALUE, burst, burstFrom = Double.MAX_VALUE;
        private final List<byte[]> held = new ArrayList<>(), echo = new ArrayList<>();
        private double flushAt = -1;

        /** A forged message: past the mute. */
        void raw(byte[] m) {
            net.send(up, m, data -> serverRx(id, data));
        }

        /** The line is dead from deadFrom to deadUntil, both ways (TCP: nothing is lost, all of it comes when it is back, in order). */
        double deadFrom = Double.MAX_VALUE, deadUntil;
        /** What the dead line held for us comes this far apart when it is back (0: all at one instant), in order. */
        double deadSpread;
        int deadHeld;
        /** Only what we send is held (the server's word still reaches us). */
        boolean deadUpOnly;

        boolean dead() {
            return net.now >= deadFrom && net.now < deadUntil;
        }

        void send(byte[] m) {
            if (net.now >= muteAt) {
                return;
            }
            if (dead()) {
                net.at(deadUntil, () -> net.send(up, m, d -> serverRx(id, d)));
                return;
            }
            if (burst > 0 && net.now >= burstFrom) {
                held.add(m);
                if (flushAt < net.now) {
                    flushAt = net.now + burst;
                    net.at(flushAt, () -> {
                        for (byte[] h : held) {
                            net.send(up, h, d -> serverRx(id, d));
                        }
                        held.clear();
                    });
                }
                return;
            }
            net.send(up, m, d -> serverRx(id, d));
        }

        void frame() {
            double t = net.now;
            lastFrame = t;
            for (byte[] e : echo) {
                send(e);
            }
            echo.clear();
            if (pred != null) {
                pred.others(others);
                pred.advance(clockAt(t), script.applyAsInt(t));
                lastStepAt = t;
                byte[] m;
                while ((m = pred.poll()) != null) {
                    send(m);
                }
                pred.view(tmp);
                trails.note(tmp, pred.car);
                record(drawn.computeIfAbsent(pred.car, k -> new ArrayList<>()), t, tmp, pred.blend.size(), false);
                // the truth: every simulated step, at the time it stands for
                int newest = pred.state().seq;
                if (bodySeq > newest || newest - bodySeq > 600) {
                    bodySeq = newest - 1;
                }
                if (pred.replayedSteps != replayed) {    // a replay rewrote the last steps: the truth is what they are now
                    replayed = pred.replayedSteps;
                    for (int i = body.size() - 1; i >= 0 && bodySeqs.get(i) > newest - 600 && bodySeqs.get(i) <= newest; i--) {
                        if (pred.stateAt(bodySeqs.get(i), tmp)) {
                            Frame f = body.get(i);
                            f.x = tmp.px;
                            f.y = tmp.py;
                            f.z = tmp.pz;
                            f.yaw = M.yaw(tmp.qx, tmp.qy, tmp.qz, tmp.qw);
                            f.vx = tmp.vx;
                            f.vz = tmp.vz;
                        }
                    }
                }
                for (int q = bodySeq + 1; q <= newest; q++) {
                    if (pred.stateAt(q, tmp)) {
                        // (at the instant the step stands for, not at the frame that ran it: up to a step earlier)
                        record(body, pred.stepTime() / timeScale - (newest - q) * Net.STEP, tmp, 0, false);
                        bodySeqs.add(q);
                    }
                }
                bodySeq = newest;
            }
            for (int i = 0; pred != null && i < pred.pushed(); i++) {     // the cars we push: from our own simulation
                if (!pred.draws(pred.pushedCar(i))) {
                    continue;                            // (held on the snapshots for now: below)
                }
                pred.pushedView(i, tmp);
                record(drawn.computeIfAbsent(pred.pushedCar(i), k -> new ArrayList<>()), t, tmp, 0, false);
            }
            for (RemoteCar r : remotes.values()) {
                if (pred != null && (r.id == pred.car || pred.draws(r.id))) {
                    continue;
                }
                r.view(t, tmp);
                if (pred != null) {
                    pred.keepOff(r, tmp);
                    pred.shownHeld(r.id, tmp);
                }
                CarView was = shown.computeIfAbsent(r.id, k -> new CarView());
                Double wasAt = shownAt.put(r.id, t);
                double svx = tmp.vx, svy = tmp.vy, svz = tmp.vz;
                if (wasAt != null && t - wasAt > 1e-4 && t - wasAt < 0.1) {      // the speed the eye sees: frame to frame
                    svx = (tmp.px - was.px) / (t - wasAt);
                    svy = (tmp.py - was.py) / (t - wasAt);
                    svz = (tmp.pz - was.pz) / (t - wasAt);
                }
                was.set(tmp);
                was.vx = svx;
                was.vy = svy;
                was.vz = svz;
                record(drawn.computeIfAbsent(r.id, k -> new ArrayList<>()), t, tmp, r.blend.size(), r.guessedFor() > 0.05);
            }
            double next = t + 1 / fps;
            if (!hitched && hitchAt >= 0 && next >= hitchAt) {
                hitched = true;
                next += hitchLen;
            }
            net.at(next, this::frame);
        }

        private void record(List<Frame> to, double t, CarView s, double blend, boolean guess) {
            Frame f = new Frame();
            f.t = t;
            f.x = s.px;
            f.y = s.py;
            f.z = s.pz;
            f.yaw = M.yaw(s.qx, s.qy, s.qz, s.qw);
            f.blend = blend;
            f.guess = guess;
            f.vx = s.vx;
            f.vz = s.vz;
            to.add(f);
        }

        /** A listener for every message as it arrives (the recorder's: LibCheckTest). */
        java.util.function.Consumer<byte[]> heard = m -> { };

        void receive(byte[] data) {
            heard.accept(data);
            if (pred != null && !modified) {
                pred.heard(clockAt(net.now));
            }
            Wire.In in = new Wire.In(data);
            switch (in.u8()) {
                case Net.S_ADD -> {
                    CarCodec.Add a = new CarCodec.Add();
                    CarCodec.readAdd(in, a);
                    RemoteCar r = new RemoteCar(a.car, a.spec, a.state, a.track, net.now);
                    r.trails(trails);
                    specs.put(a.car, a.physSpec);
                    r.way = (x, y, z, dx, dy, dz, dist) -> {
                        terrain.use(world);
                        return terrain.raycast(x, y, z, dx, dy, dz, dist, hit) ? hit.distance : dist;
                    };
                    RemoteCar old = remotes.put(a.car, r);
                    if (old != null && !keepsOldPictures) {
                        others.remove(old);              // (as CarClient: a car told again replaces its old picture)
                    }
                    others.add(r);
                }
                case Net.S_REMOVE -> {
                    RemoteCar r = remotes.remove(in.varint());
                    others.remove(r);
                }
                case Net.S_SNAP -> {
                    CarCodec.Snap s = new CarCodec.Snap();
                    CarCodec.readSnap(in, s);
                    RemoteCar r = remotes.get(s.car);
                    if (r != null) {
                        r.follow(s.by != 0 ? remotes.get(s.by) : null, s.state.seq - s.bySeq);
                        r.snap(s, net.now);
                    }
                }
                case Net.S_CORRECT -> {
                    CarCodec.Correct c = new CarCodec.Correct();
                    CarCodec.readCorrect(in, c);
                    if (pred != null && !modified) {
                        pred.correct(c);
                        corrections++;
                        lastCorrectExact = c.exact;
                        if (pred.refused) {
                            throw new AssertionError("the driver's simulation refused the server's state: " + pred.refusedWhy + " at " + net.now);
                        }
                        if (firstCorrectionAt < 0) {
                            firstCorrectionAt = net.now;
                        }
                    }
                }
                case Net.S_DRIVE -> {
                    CarCodec.Drive d = new CarCodec.Drive();
                    CarCodec.readDrive(in, d);
                    drivesAt.add(net.now);
                    fun.cuzzilla.smp.cars.physics.CarSpec ps = fun.cuzzilla.smp.cars.physics.CarSpec.decode(specs.get(d.car));
                    if (cheatPower != 1) {               // a hacked client: its own idea of the engine
                        ps.torqueScale *= cheatPower;
                        ps.topSpeed *= cheatPower;
                        ps.tcsSlip = 0;
                    }
                    sim = Bench.client(world, ps, d.exact);
                    RemoteCar r = remotes.get(d.car);
                    pred = new Predictor(d.car, d.epoch, sim, r != null ? r.spec : PhysCar.netSpec(ps), d.seq, d.input, d.exact);
                    if (r != null) {
                        r.pose(tmp);
                        pred.startFrom(tmp, lastFrame);
                    }
                    pred.handoff = (car, shown) -> {
                        RemoteCar back = remotes.get(car);
                        if (back != null) {
                            back.handedBack(shown, lastFrame);
                        }
                    };
                }
                case Net.S_TOW -> {
                    CarCodec.Tow w = new CarCodec.Tow();
                    CarCodec.readTow(in, w);
                    RemoteCar r = remotes.get(w.car);
                    if (pred != null && pred.car == w.by && r != null && !modified) {
                        fun.cuzzilla.smp.cars.physics.CarSpec ps = fun.cuzzilla.smp.cars.physics.CarSpec.decode(specs.get(w.car));
                        if (cheatPower != 1) {           // a hacked client: the car it pushes weighs next to nothing
                            ps.mass /= cheatPower * 4;
                        }
                        r.pose(tmp);
                        pred.tow(w.car, Bench.client(world, ps, w.exact), r.spec, w.seq, w.input, w.exact, tmp);
                        tows++;
                    }
                }
                case Net.S_JOINT -> {
                    CarCodec.Joint j = new CarCodec.Joint();
                    CarCodec.readJoint(in, j);
                    if (pred != null && pred.car == j.car && !modified) {
                        for (int i = 0; i < j.others; i++) {
                            RemoteCar r = remotes.get(j.other[i]);
                            if (j.otherExact[i] != null && r != null && pred.jointWants(j.other[i])) {
                                fun.cuzzilla.smp.cars.physics.CarSpec ps = fun.cuzzilla.smp.cars.physics.CarSpec.decode(specs.get(j.other[i]));
                                r.pose(tmp);
                                pred.jointBody(j.other[i], Bench.client(world, ps, j.otherExact[i]), r.spec, shown.getOrDefault(j.other[i], tmp).copy());
                            }
                        }
                        pred.joint(j);
                        if ((j.flags & Net.JOINT_START) != 0) {
                            jointAt.add(net.now);
                        }
                        if ((j.flags & Net.JOINT_END) != 0) {
                            jointEndAt.add(net.now);
                        }
                    }
                }
                case Net.S_TIME -> {
                    byte[] back = CarCodec.time(Net.C_TIME, in.i32());
                    if (lieRtt > 0) {
                        net.at(net.now + lieRtt, () -> echo.add(back));
                    } else {
                        echo.add(back);
                    }
                }
                case Net.S_UNTOW -> {
                    int car = in.varint();
                    if (pred != null) {
                        pred.untow(car);
                    }
                }
                case Net.S_RELEASE -> {
                    int car = in.varint();
                    if (pred != null && pred.car == car) {
                        RemoteCar r = remotes.get(car);
                        if (r != null) {
                            pred.view(tmp);
                            r.handedOver(tmp, lastFrame);
                        }
                        remotes.values().forEach(RemoteCar::past);
                        pred = null;
                        releases++;
                    }
                }
                case Net.S_MODS -> {
                    CarCodec.Mods m = new CarCodec.Mods();
                    CarCodec.readMods(in, m);
                    if (fakeLate > 0) {                  // keeps the old values as long as it can, and claims the link is slow
                        if (honestUp < 0) {
                            honestUp = up.oneWay;
                        }
                        up.oneWay = honestUp + fakeLate;
                        double until = lateUntil = net.now + 2;
                        net.at(until, () -> {
                            if (lateUntil == until) {
                                up.oneWay = honestUp;
                            }
                        });
                    } else if (holdNews != null && holdNews.applyAsDouble(net.now) > 0 && pred != null && pred.car == m.car) {
                        Predictor to = pred;
                        net.at(net.now + holdNews.applyAsDouble(net.now), () -> to.mods(m.version, m.from, m.blob));
                    } else if (pred != null && pred.car == m.car && !modified) {
                        pred.mods(m.version, m.from, m.blob);
                    }
                }
                case Net.S_CLOCKS -> {
                    if (!before19) {
                        clocks.receive(in, net.now, id -> pred == null || pred.car == id ? null : remotes.get(id), remotes.values());
                    }
                }
                case Net.S_BEAT -> {
                    if (pred != null && !modified) {
                        pred.beat(in.u8());
                        pred.link(in.u8() * 0.004);
                    }
                }
                default -> {
                }
            }
        }

        final CarClocks clocks = new CarClocks();
        final Trails trails = new Trails();
        /** A page from before S_CLOCKS: it takes no notice of it. */
        boolean before19;
        /** Answers the server's clock questions this much later than it could (s): a line that claims to be slower than it is. */
        double lieRtt;
        double cheatPower = 1;
        /**
         * A broken or modified client: a car it is told about again (S_ADD) keeps its old picture as well, frozen where
         * it last stood, and its own car collides with both (until 2026-12-24 every Rig client did this by mistake).
         */
        boolean keepsOldPictures;
        /** A cheat: never switches to the server's new values by itself, and holds its reports back this long after each. */
        double fakeLate;
        /** A cheat that takes news this many seconds late when it is told at that instant (0: at once), in order. */
        java.util.function.DoubleUnaryOperator holdNews;
        /** A cheat's car clock against real time, seconds (ahead positive). */
        java.util.function.DoubleUnaryOperator clockShift;

        double clockAt(double t) {
            return t * timeScale + (clockShift == null ? 0 : clockShift.applyAsDouble(t));
        }
        private double honestUp = -1, lateUntil;
        /** A cheat: the client's car clock runs this much faster than real time. */
        double timeScale = 1;
    }

    final NetSim net;
    final CarServer server = new CarServer(this);
    private final fun.cuzzilla.smp.cars.physics.Terrain terrain = new fun.cuzzilla.smp.cars.physics.Terrain();
    private final fun.cuzzilla.smp.cars.physics.Terrain.Hit hit = new fun.cuzzilla.smp.cars.physics.Terrain.Hit();
    final Bench.World serverWorld;
    final Map<Integer, PhysCar> sims = new HashMap<>();
    final Map<Long, Client> clients = new HashMap<>();
    /** Players without a simulated client: every message the server sends them, as sent. */
    final Map<Long, List<byte[]>> taps = new HashMap<>();
    /** The server's main thread hangs for stallLen from stallAt (a GC pause, a slow tick): nothing is processed. */
    double stallAt = -1, stallLen;
    /** The one honest way into a hold is this run's subject (its sendings held for over 1.5 s twice within 5 s). */
    boolean holdExpected;

    /** A client of this run runs its car's clock at another rate or shifts it: the only runs in which the server may hold a car for its clock. */
    private boolean clockCheat() {
        if (holdExpected) {
            return true;
        }
        for (Client c : clients.values()) {
            if (c.timeScale != 1 || c.clockShift != null) {
                return true;
            }
        }
        return false;
    }
    /** Process messages only on the 20 Hz tick (the worst case; Paper normally handles them between ticks). */
    boolean onTicksOnly;
    final List<double[]> crashes = new ArrayList<>();           // {time, a, b, impulse, closing}
    final List<byte[]> pendingRx = new ArrayList<>();
    final List<Long> pendingFrom = new ArrayList<>();
/**
     * Time the server's code took, on this thread's own CPU clock: wall time counted the other programs of a busy
     * machine too (a bar of 200 µs a report read 226 at load 25 and 204 at load 17, 2026-12-22, and under 100 idle).
     */
    private static final java.lang.management.ThreadMXBean CPU = java.lang.management.ManagementFactory.getThreadMXBean();

    static long cpuNanos() {
        return CPU.isCurrentThreadCpuTimeSupported() ? CPU.getCurrentThreadCpuTime() : System.nanoTime();
    }

    long serverNanos;
    int serverCalls;

    /**
     * -Dcars.seed=N: every simulated network of the suite draws its jitter and loss from another sequence (0, the
     * default, is the one the tables in docs/CARS-PLAN.md are from). A row must hold on every one of them.
     */
    static final long SEED = Long.getLong("cars.seed", 0);

    /** Where a table goes: build/reports/name.md, or name-seedN.md for another seed. */
    static java.nio.file.Path report(String name) {
        // (a run with a real pack car writes its own files: the plan's tables are the tier-2 sedan's)
        return java.nio.file.Path.of("build/reports/" + name + (RealPack.MODEL == null ? "" : "-" + RealPack.MODEL) + (SEED == 0 ? "" : "-seed" + SEED) + ".md");
    }

    Rig(long seed, Bench.World serverWorld) {
        net = new NetSim(seed + 1000003L * SEED);
        this.serverWorld = serverWorld;
        net.at(0, this::tick);
    }

    Client client(long id, double rttMs, double jitter, double loss) {
        Client c = new Client(id, new NetSim.Link(rttMs / 2000, jitter, loss), new NetSim.Link(rttMs / 2000, jitter, loss), serverWorld.copy());
        clients.put(id, c);
        return c;
    }

    CarServer.Car car(int id, double x, double z, double yaw) {
        PhysCar sim = Bench.car(serverWorld, x, z, yaw);
        sims.put(id, sim);
        CarServer.Car c = server.add(id, PhysCar.netSpec(sim.spec()), sim, Bench.view(sim), ms());
        c.model = "sedan";
        c.physSpec = Bench.spec();
        return c;
    }

    long ms() {
        return Math.round(net.now * 1000);
    }

    private boolean stalled() {
        return stallAt >= 0 && net.now >= stallAt && net.now < stallAt + stallLen;
    }

    private void serverRx(long from, byte[] data) {
        if (stalled()) {
            net.at(stallAt + stallLen, () -> serverRx(from, data));
            return;
        }
        if (onTicksOnly) {
            pendingFrom.add(from);
            pendingRx.add(data);
            return;
        }
        long t0 = cpuNanos();
        server.receive(from, data, ms());
        serverNanos += cpuNanos() - t0;
        serverCalls++;
    }

    private void tick() {
        if (stalled()) {
            net.at(stallAt + stallLen, this::tick);
            return;
        }
        for (int i = 0; i < pendingRx.size(); i++) {
            server.receive(pendingFrom.get(i), pendingRx.get(i), ms());
        }
        pendingRx.clear();
        pendingFrom.clear();
        long t0 = cpuNanos();
        server.tick(ms());
        serverNanos += cpuNanos() - t0;
        if (server.unsound != 0) {
            throw new AssertionError("the server handed out a state its own simulation refuses: " + server.lastUnsoundWhy + " at " + net.now);
        }
        if (server.rateHolds != 0 && !clockCheat()) {
            // (every run of the suite: the honest grid, every sweep row, every stall, hang and burst)
            throw new AssertionError("the server held a car for 5 s for its clock (CarServer.rateHolds) in a run without a clock cheat, at " + net.now);
        }
        net.at(Math.floor(net.now / 0.05 + 1 + 1e-9) * 0.05, this::tick);
    }

    @Override
    public void send(long player, byte[] msg) {
        Client c = clients.get(player);
        if (c != null && !c.deadUpOnly && (c.dead() || net.now >= c.deadFrom && net.now < c.deadUntil + c.deadSpread * c.deadHeld)) {
            // (also behind what is still on its way out of the held line: a stream keeps its order)
            net.at(c.deadUntil + c.deadSpread * c.deadHeld++, () -> net.send(c.down, msg, c::receive));
        } else if (c != null) {
            net.send(c.down, msg, c::receive);
        }
        List<byte[]> tap = taps.get(player);
        if (tap != null) {
            tap.add(msg);
        }
    }

    /** The host's own rules on every pose (they may have a bug and throw), and what the server reported as failed. */
    Runnable onMoved = () -> { };
    final List<Object[]> failures = new ArrayList<>();

    @Override
    public void failed(long player, int type, RuntimeException e) {
        failures.add(new Object[] {player, type, e});
    }

    /** What the server says each car did (its authoritative path), per car. */
    final Map<Integer, List<Frame>> authority = new HashMap<>();

    @Override
    public void moved(int car, CarView s) {
        onMoved.run();
        Frame f = new Frame();
        f.t = net.now;
        f.x = s.px;
        f.z = s.pz;
        f.yaw = M.yaw(s.qx, s.qy, s.qz, s.qw);
        f.vx = s.vx;
        f.vz = s.vz;
        f.seq = s.seq;
        f.st = server.jointStepMs(car, s.seq) / 1000;
        authority.computeIfAbsent(car, k -> new ArrayList<>()).add(f);
    }

    @Override
    public void crash(int a, int b, double impulse, double closing) {
        crashes.add(new double[] {net.now, a, b, impulse, closing});
    }

    @Override
    public void seat(long player, int car, int seat) {
    }

    @Override
    public int latencyMs(long player) {
        Client c = clients.get(player);
        return c == null ? 0 : (int) Math.round(c.down.oneWay * 1000);
    }

    // ------------------------------------------------------------------ measuring

    /** Position (and yaw) of a recorded track at time t, linear between frames. */
    static double[] at(List<Frame> f, double t) {
        int lo = 0, hi = f.size() - 1;
        if (t <= f.get(0).t) {
            return new double[] {f.get(0).x, f.get(0).z, f.get(0).yaw, f.get(0).vx, f.get(0).vz};
        }
        if (t >= f.get(hi).t) {
            return new double[] {f.get(hi).x, f.get(hi).z, f.get(hi).yaw, f.get(hi).vx, f.get(hi).vz};
        }
        while (hi - lo > 1) {
            int mid = (lo + hi) / 2;
            if (f.get(mid).t <= t) {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        Frame a = f.get(lo), b = f.get(hi);
        double s = (t - a.t) / (b.t - a.t);
        double dyaw = Math.IEEEremainder(b.yaw - a.yaw, 2 * Math.PI);
        return new double[] {a.x + (b.x - a.x) * s, a.z + (b.z - a.z) * s, a.yaw + dyaw * s, a.vx + (b.vx - a.vx) * s, a.vz + (b.vz - a.vz) * s};
    }

    /** Height of a recorded track at time t, linear between frames. */
    static double yAt(List<Frame> f, double t) {
        int lo = 0, hi = f.size() - 1;
        if (t <= f.get(0).t) {
            return f.get(0).y;
        }
        if (t >= f.get(hi).t) {
            return f.get(hi).y;
        }
        while (hi - lo > 1) {
            int mid = (lo + hi) / 2;
            if (f.get(mid).t <= t) {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        Frame a = f.get(lo), b = f.get(hi);
        return a.y + (b.y - a.y) * (t - a.t) / (b.t - a.t);
    }

    /** How one client's picture of a car compares with the car's true motion (the driver's simulated body). */
    static final class Report {
        double lagMs;                 // how far in the past the picture runs
        double errNowMean, errNowMax; // blocks from where the car truly is at that instant (mostly speed × lag)
        double errMean, errP95, errMax;      // blocks from where the car truly was lagMs ago: the playback's own error
        double headP95, headMax;      // degrees, same comparison
        double jerkDrawn, jerkTrue;   // RMS jerk (m/s³) of the drawn and the true path over the same frames, hits left out
        double jerkRatio;             // RMS jerk of the drawn path ÷ RMS jerk of the true path at the same frames, hits left out
        double dvMax, dvTrueMax;      // worst frame-to-frame velocity change, drawn and true (m/s)
        double dvExcess;              // worst drawn frame-to-frame velocity change beyond the biggest true one within 0.12 s (m/s)
        double backtrack;             // furthest the drawn car moved backwards while the true one moved forwards (blocks)
        double pathP95, pathMax;      // blocks from the line the car truly drove (whenever it was there)
        double guessed;               // share of frames drawn more than 50 ms past the newest snapshot
        int frames;
        double pathMaxAt, dvExcessAt;     // when the worst of each happened (to look at it)
        // frames while the true car is pressed against a wall (left out of the jerk; see compare): how many, the
        // furthest from the true line (blocks), and the most a frame's velocity change differs from the true one (m/s)
        int wallFrames;
        double jerkRatioOffWall;      // the jerk ratio with those frames left out
        double wallPath, wallDv, wallDvAt;
    }

    /** A frame's true velocity change (m/s) that makes it a bump against a wall, not pressing or sliding along it. */
    static final double WALL_BUMP = 0.25;

    static Report compare(List<Frame> drawn, List<Frame> truth, double from, double to, double nominalDt) {
        return compare(drawn, truth, from, to, nominalDt, null);
    }

    /**
     * {@code wall}: is the true car pressed against a wall at this instant (null: never asked)? Those frames are left out
     * of the jerk and held to their own measures instead: the body's velocity into a wall is not its motion there (the
     * contact pushes it back every step), and the picture's cubic through positions and velocities ripples by a
     * millimetre or two at the snapshot rate, which an RMS jerk magnifies a hundredfold (see the plan, the cagouille).
     */
    static Report compare(List<Frame> drawn, List<Frame> truth, double from, double to, double nominalDt, java.util.function.DoublePredicate wall) {
        Report r = new Report();
        // the lag: the shift that fits best
        double best = Double.MAX_VALUE;
        for (double lag = 0; lag <= 0.6; lag += 0.004) {
            double sum = 0;
            int n = 0;
            for (Frame f : drawn) {
                if (f.t < from || f.t > to) {
                    continue;
                }
                double[] p = at(truth, f.t - lag);
                sum += Math.hypot(f.x - p[0], f.z - p[1]);
                n++;
            }
            if (n > 0 && sum / n < best) {
                best = sum / n;
                r.lagMs = lag * 1000;
            }
        }
        double lag = r.lagMs / 1000;
        List<Double> errs = new ArrayList<>(), heads = new ArrayList<>(), paths = new ArrayList<>();
        List<double[]> dvs = new ArrayList<>();          // {t, drawn Δv, true Δv}
        int ti = 0;
        double jd = 0, jt = 0;
        List<double[]> jerks = new ArrayList<>();        // {t, drawn jerk², true jerk², pressed against a wall}
        List<double[]> wallDvs = new ArrayList<>();      // {t, |drawn Δv − true Δv|} while pressed against a wall
        int jn = 0, guessed = 0;
        Frame p1 = null, p2 = null, p3 = null;
        double worstPath = -1;
        for (Frame f : drawn) {
            if (f.t < from || f.t > to) {
                continue;
            }
            r.frames++;
            if (f.guess) {
                guessed++;
            }
            double[] now = at(truth, f.t), then = at(truth, f.t - lag);
            double e = Math.hypot(f.x - then[0], f.z - then[1]);
            errs.add(e);
            double en = Math.hypot(f.x - now[0], f.z - now[1]);
            r.errNowMean += en;
            r.errNowMax = Math.max(r.errNowMax, en);
            heads.add(Math.abs(Math.toDegrees(Math.IEEEremainder(f.yaw - then[2], 2 * Math.PI))));
            // nearest point of the true line in the last 0.7 s
            while (ti < truth.size() - 1 && truth.get(ti).t < f.t - 0.7) {
                ti++;
            }
            double near = Double.MAX_VALUE;
            for (int k = ti; k < truth.size() && truth.get(k).t <= f.t + 1e-9; k++) {
                Frame a = truth.get(k), b = truth.get(Math.min(k + 1, truth.size() - 1));
                double ux = b.x - a.x, uz = b.z - a.z, l2 = ux * ux + uz * uz;
                double s = l2 < 1e-12 ? 0 : M.clamp(((f.x - a.x) * ux + (f.z - a.z) * uz) / l2, 0, 1);
                near = Math.min(near, Math.hypot(f.x - a.x - ux * s, f.z - a.z - uz * s));
            }
            paths.add(near);
            if (near > worstPath) {
                worstPath = near;
                r.pathMaxAt = f.t;
            }
            if (p1 != null && f.t - p1.t < nominalDt * 1.8) {
                double dt = f.t - p1.t;
                double[] tPrev = at(truth, p1.t - lag);
                double dvx = (f.x - p1.x) / dt, dvz = (f.z - p1.z) / dt;
                double tvx = (then[0] - tPrev[0]) / dt, tvz = (then[1] - tPrev[1]) / dt;
                double ts = Math.hypot(then[3], then[4]);
                double[] soon = at(truth, f.t - lag + 0.15), ago = at(truth, f.t - lag - 0.15);
                boolean steady = soon[3] * then[3] + soon[4] * then[4] > 0 && ago[3] * then[3] + ago[4] * then[4] > 0;
                if (ts > 2 && steady) {                  // (not while the true car itself is bouncing back off a wall)
                    double along = ((f.x - p1.x) * then[3] + (f.z - p1.z) * then[4]) / ts;
                    r.backtrack = Math.max(r.backtrack, -along);
                }
                if (p2 != null && p1.t - p2.t < nominalDt * 1.8) {
                    double dt1 = p1.t - p2.t;
                    double[] tPrev2 = at(truth, p2.t - lag);
                    double ax = dvx - (p1.x - p2.x) / dt1, az = dvz - (p1.z - p2.z) / dt1;
                    double tax = tvx - (tPrev[0] - tPrev2[0]) / dt1, taz = tvz - (tPrev[1] - tPrev2[1]) / dt1;
                    double dv = Math.hypot(ax, az), tdv = Math.hypot(tax, taz);
                    r.dvMax = Math.max(r.dvMax, dv);
                    r.dvTrueMax = Math.max(r.dvTrueMax, tdv);
                    // (the same true change at the frame's own instant: a car simulated here, in the present, is not
                    // behind by the lag that fits the run as a whole best)
                    double[] nPrev = at(truth, p1.t), nPrev2 = at(truth, p2.t);
                    double ndv = Math.hypot((now[0] - nPrev[0]) / dt - (nPrev[0] - nPrev2[0]) / dt1, (now[1] - nPrev[1]) / dt - (nPrev[1] - nPrev2[1]) / dt1);
                    dvs.add(new double[] {f.t, dv, tdv, ndv});
                    if (wall != null && wall.test(f.t - lag)) {
                        r.wallFrames++;
                        r.wallPath = Math.max(r.wallPath, near);
                        wallDvs.add(new double[] {f.t, Math.hypot(ax - tax, az - taz)});
                    }
                    if (p3 != null && p2.t - p3.t < nominalDt * 1.8) {
                        double dt2 = p2.t - p3.t;
                        double[] tPrev3 = at(truth, p3.t - lag);
                        double pax = (p1.x - p2.x) / dt1 - (p2.x - p3.x) / dt2, paz = (p1.z - p2.z) / dt1 - (p2.z - p3.z) / dt2;
                        double ptax = (tPrev[0] - tPrev2[0]) / dt1 - (tPrev2[0] - tPrev3[0]) / dt2, ptaz = (tPrev[1] - tPrev2[1]) / dt1 - (tPrev2[1] - tPrev3[1]) / dt2;
                        double j = Math.hypot(ax - pax, az - paz) / (dt * dt), tj = Math.hypot(tax - ptax, taz - ptaz) / (dt * dt);
                        jerks.add(new double[] {f.t, j * j, tj * tj, wall != null && wall.test(f.t - lag) ? 1 : 0});
                    }
                }
            }
            p3 = p2;
            p2 = p1;
            p1 = f;
        }
        if (r.frames == 0) {
            return r;
        }
        // Jerk is about how the driving looks. A hit is not driving: whether the true car's stop at a wall falls into
        // one frame or two alone moves an RMS over the whole run by half (seen when the core's wheels became solid
        // against walls: 1.34 → 1.69 in one cell, nothing else changed). Frames within 0.12 s of a true change no tyre
        // can make are left out here; what a hit looks like is measured by the frame Δv excess below.
        List<Double> hits = new ArrayList<>();
        for (double[] d : dvs) {
            if (d[2] > 60 * nominalDt) {
                hits.add(d[0]);
            }
        }
        double wd2 = 0, wt2 = 0;
        // (a bump against the wall, the true car's velocity changing by over WALL_BUMP in a frame, is the frame Δv
        // excess's, below: the picture may take it a frame sooner or later. What is left is the car pressed or sliding
        // along it, where a frame's change on screen should be the true one)
        List<Double> bumps = new ArrayList<>();
        for (double[] d : dvs) {
            if (d[2] > WALL_BUMP || d[3] > WALL_BUMP) {
                bumps.add(d[0]);
            }
        }
        for (double[] w : wallDvs) {
            boolean hit = false;
            for (double h : bumps) {
                hit |= Math.abs(h - w[0]) <= 0.12;
            }
            if (!hit && w[1] > r.wallDv) {
                r.wallDv = w[1];
                r.wallDvAt = w[0];
            }
        }
        for (double[] j : jerks) {
            boolean hit = false;
            for (double h : hits) {
                hit |= Math.abs(h - j[0]) <= 0.12;
            }
            if (!hit) {
                wd2 += j[1];
                wt2 += j[2];
            }
            if (!hit && j[3] == 0) {
                jd += j[1];
                jt += j[2];
                jn++;
            }
        }
        // a sudden true change (a wall) is drawn over the few frames between two snapshots: compare each drawn change
        // with the biggest true one within 0.12 s of it
        int lo = 0;
        for (double[] d : dvs) {
            while (dvs.get(lo)[0] < d[0] - 0.12) {
                lo++;
            }
            // (a hit, which the true car takes over two or three frames, counts as a whole: frames in a row whose
            // true change is more than any tyre can make, about 0.02 m/s per millisecond)
            // (the true change is looked for where the best-fitting lag puts it and at the frame's own instant: a
            // run in which the car only moves while its picture eases into the present fits a lag the hit does not have)
            double most = 0, run = 0, runNow = 0;
            for (int k = lo; k < dvs.size() && dvs.get(k)[0] <= d[0] + 0.12; k++) {
                run = dvs.get(k)[2] > 60 * nominalDt ? run + dvs.get(k)[2] : 0;
                runNow = dvs.get(k)[3] > 60 * nominalDt ? runNow + dvs.get(k)[3] : 0;
                most = Math.max(most, Math.max(Math.max(run, dvs.get(k)[2]), Math.max(runNow, dvs.get(k)[3])));
            }
            if (d[1] - most > r.dvExcess) {
                r.dvExcess = d[1] - most;
                r.dvExcessAt = d[0];
            }
        }
        errs.sort(null);
        heads.sort(null);
        paths.sort(null);
        r.pathP95 = paths.get((int) (paths.size() * 0.95));
        r.pathMax = paths.get(paths.size() - 1);
        r.errNowMean /= r.frames;
        r.errMean = errs.stream().mapToDouble(Double::doubleValue).average().orElse(0);
        r.errP95 = errs.get((int) (errs.size() * 0.95));
        r.errMax = errs.get(errs.size() - 1);
        r.headP95 = heads.get((int) (heads.size() * 0.95));
        r.headMax = heads.get(heads.size() - 1);
        r.jerkRatio = wt2 == 0 ? 1 : Math.sqrt(wd2 / wt2);         // (hits left out, see above)
        r.jerkRatioOffWall = jn == 0 || jt == 0 ? 1 : Math.sqrt(jd / jt);
        r.jerkDrawn = jn == 0 ? 0 : Math.sqrt(jd / jn);
        r.jerkTrue = jn == 0 ? 0 : Math.sqrt(jt / jn);
        r.guessed = guessed / (double) r.frames;
        return r;
    }
}
