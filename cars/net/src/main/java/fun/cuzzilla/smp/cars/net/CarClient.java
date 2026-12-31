package fun.cuzzilla.smp.cars.net;

import fun.cuzzilla.smp.cars.physics.CarState;
import fun.cuzzilla.smp.cars.physics.Surfaces;
import fun.cuzzilla.smp.cars.physics.Terrain;
import fun.cuzzilla.smp.cars.physics.World;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * One client's whole car netcode behind three calls: {@link #receive} for every smp:car payload, {@link #frame} once a
 * rendered frame (it returns what to send), {@link #view} for where to draw each car. It only wires the pieces
 * together (Predictor, RemoteCar) in the order they need; no rule of its own lives here.
 *
 * Not thread-safe: call everything from the render thread. Time is seconds on one monotonic clock.
 */
public final class CarClient {
    /** A car this client has been told about (S_ADD … S_REMOVE). */
    public static final class Known {
        public final int id, entity;
        public final String model;
        public final byte[] physSpec;
        public final RemoteCar remote;
        public final CarCodec.Add add;
        /** Where it was last drawn; its velocity is the one the eye saw (frame to frame). */
        final CarView shown = new CarView();
        double shownAt = Double.NaN;
        /**
         * Each wheel's rolling angle in radians (wrapped to ±π), turned on every frame by the drawn spin: the same for
         * the car you drive, a car you push and a car you only watch, with no jump when it changes between them.
         */
        public final double[] wheelAngle = new double[Net.MAX_WHEELS];

        Known(CarCodec.Add a, double now) {
            id = a.car;
            entity = a.entity;
            model = a.model;
            physSpec = a.physSpec;
            add = a;
            remote = new RemoteCar(a.car, a.spec, a.state, a.track, now);
        }
    }

    private final World world;
    private final Terrain terrain = new Terrain();
    private final Terrain.Hit hit = new Terrain.Hit();
    private final Map<Integer, Known> cars = new HashMap<>();
    private final List<RemoteCar> others = new ArrayList<>();
    private final List<byte[]> out = new ArrayList<>(), echo = new ArrayList<>();
    private final CarView tmp = new CarView();
    private Predictor pred;
    private final CarClocks clocks = new CarClocks();
    /** Where cars drove lately, for the guesses. */
    private final Trails trails = new Trails();
    private double lastFrame;
    /** Counters, for tests and a debug overlay. */
    public int corrections, tows, joints, jointEnds, releases;

    public CarClient(World world) {
        this.world = world;
    }

    /** We are in another world now: what is remembered of the last one does not hold here. */
    public void elsewhere() {
        trails.clear();
    }

    /** The first message to send, once the channel is registered. */
    public byte[] hello() {
        return CarCodec.hello();
    }

    public Known car(int id) {
        return cars.get(id);
    }

    public Iterable<Known> cars() {
        return cars.values();
    }

    /** The car this client drives now (0: none). */
    public int driving() {
        return pred != null ? pred.car : 0;
    }

    /** The driven car's predictor (null when not driving, or while the car is being pushed with no pedal down). */
    public Predictor predictor() {
        return pred;
    }

    /**
     * The physics core's full state of the car you drive, for the dashboard and the sounds (per wheel slip and surface,
     * fuel, wear, the last impact); null when you drive nothing. Read only, and only between frames: it is the newest
     * simulated step, up to a step ahead of the picture.
     */
    public CarState ownState() {
        return own != null && pred != null ? own.state() : null;
    }

    /**
     * The hardest hit of the car you drive against blocks since the last call: closing speed in m/s (0 = none, also
     * when you drive nothing or your car is being pushed with no pedal down) and, in {@code normal}, the direction the
     * blocks pushed back. For the crash sound: call it once a frame. Every hit is told once, at any frame rate (the
     * core's own CarState.impact is cleared 20 times a second), and not again when a correction runs its steps again.
     */
    public double takeOwnImpact(double[] normal) {
        if (pred == null) {
            normal[0] = normal[1] = normal[2] = 0;
            return 0;
        }
        return pred.takeImpact(normal);
    }

    private PhysCar own;

    private PhysCar sim(int car, byte[] exact) {
        fun.cuzzilla.smp.cars.physics.CarSpec ps = fun.cuzzilla.smp.cars.physics.CarSpec.decode(cars.get(car).physSpec);
        return new PhysCar(new fun.cuzzilla.smp.cars.physics.CarSim(ps, Surfaces.standard()), world, CarState.decode(exact));
    }

    /** One smp:car payload from the server. Malformed input throws (the caller drops the payload). */
    public void receive(byte[] data, double now) {
        if (pred != null) {
            pred.heard(now);
        }
        Wire.In in = new Wire.In(data);
        switch (in.u8()) {
            case Net.S_ADD -> {
                CarCodec.Add a = new CarCodec.Add();
                CarCodec.readAdd(in, a);
                Known old = cars.remove(a.car);
                if (old != null) {
                    others.remove(old.remote);
                }
                Known k = new Known(a, now);
                k.remote.trails(trails);
                k.remote.way = (x, y, z, dx, dy, dz, dist) -> {
                    terrain.use(world);
                    return terrain.raycast(x, y, z, dx, dy, dz, dist, hit) ? hit.distance : dist;
                };
                cars.put(a.car, k);
                others.add(k.remote);
            }
            case Net.S_REMOVE -> {
                Known k = cars.remove(in.varint());
                if (k != null) {
                    others.remove(k.remote);
                    if (pred != null && pred.pushes(k.id)) {
                        pred.untow(k.id);
                    }
                }
            }
            case Net.S_SNAP -> {
                CarCodec.Snap s = new CarCodec.Snap();
                CarCodec.readSnap(in, s);
                Known k = cars.get(s.car);
                if (k != null) {
                    Known by = s.by != 0 ? cars.get(s.by) : null;
                    k.remote.follow(by != null ? by.remote : null, s.state.seq - s.bySeq);
                    k.remote.snap(s, now);
                }
            }
            case Net.S_DRIVE -> {
                CarCodec.Drive d = new CarCodec.Drive();
                CarCodec.readDrive(in, d);
                Known k = cars.get(d.car);
                if (k == null) {
                    return;
                }
                try {
                    own = sim(d.car, d.exact);
                    pred = new Predictor(d.car, d.epoch, own, k.remote.spec, d.seq, d.input, d.exact);
                    pred.heard(now);
                } catch (IllegalArgumentException e) {       // a state the simulation refuses: out of the seat, never a throw
                    pred = null;
                    refused(String.valueOf(e.getMessage()), d.exact);
                    return;
                }
                k.remote.pose(tmp);
                pred.startFrom(tmp, lastFrame);
                pred.handoff = (car, drawn) -> {
                    Known back = cars.get(car);
                    if (back != null) {
                        back.remote.handedBack(drawn, lastFrame);
                    }
                };
            }
            case Net.S_CORRECT -> {
                CarCodec.Correct c = new CarCodec.Correct();
                CarCodec.readCorrect(in, c);
                if (pred != null) {
                    pred.correct(c);
                    corrections++;
                    if (pred.refused) {
                        String why = pred.refusedWhy;
                        handOver(pred.car);
                        refused(why, c.exact);
                    }
                }
            }
            case Net.S_MODS -> {
                CarCodec.Mods m = new CarCodec.Mods();
                CarCodec.readMods(in, m);
                if (pred != null && pred.car == m.car) {
                    pred.mods(m.version, m.from, m.blob);
                }
            }
            case Net.S_TOW -> {
                CarCodec.Tow w = new CarCodec.Tow();
                CarCodec.readTow(in, w);
                Known k = cars.get(w.car);
                if (pred != null && pred.car == w.by && k != null) {
                    k.remote.pose(tmp);
                    pred.tow(w.car, sim(w.car, w.exact), k.remote.spec, w.seq, w.input, w.exact, tmp);
                    tows++;
                }
            }
            case Net.S_UNTOW -> {
                int car = in.varint();
                if (pred != null) {
                    pred.untow(car);
                }
            }
            case Net.S_JOINT -> {
                CarCodec.Joint j = new CarCodec.Joint();
                CarCodec.readJoint(in, j);
                if (pred == null || pred.car != j.car) {
                    return;
                }
                for (int i = 0; i < j.others; i++) {     // every other member the predictor does not simulate yet
                    Known k = cars.get(j.other[i]);
                    if (j.otherExact[i] != null && k != null && pred.jointWants(j.other[i])) {
                        if (M.nan(k.shownAt)) {
                            k.remote.pose(k.shown);
                        }
                        pred.jointBody(j.other[i], sim(j.other[i], j.otherExact[i]), k.remote.spec, k.shown);
                    }
                }
                pred.joint(j);
                if ((j.flags & Net.JOINT_START) != 0) {
                    joints++;
                }
                if ((j.flags & Net.JOINT_END) != 0) {
                    jointEnds++;
                }
            }
            case Net.S_TIME -> echo.add(CarCodec.time(Net.C_TIME, in.i32()));
            case Net.S_RELEASE -> {
                int car = in.varint();
                if (pred != null && pred.car == car) {
                    handOver(car);
                    releases++;
                }
            }
            case Net.S_CLOCKS -> clocks.receive(in, now, id -> {
                Known k = pred == null || pred.car == id ? null : cars.get(id);
                return k == null ? null : k.remote;
            }, others);
            case Net.S_BEAT -> {
                if (pred != null) {
                    pred.beat(in.u8());
                    pred.link(in.u8() * 0.004);
                }
            }
            default -> {
            }
        }
    }

    /** States from the server that our simulation refused (each one put us out of the seat); the last one, for the log. */
    public int refused;
    public String refusedWhy;
    public byte[] refusedExact;

    private void refused(String why, byte[] exact) {
        refused++;
        refusedWhy = why;
        refusedExact = exact.clone();
        echo.add(CarCodec.exit());                           // (goes out with the next frame)
    }

    private void handOver(int car) {
        Known k = cars.get(car);
        if (k != null) {
            pred.view(tmp);
            k.remote.handedOver(tmp, lastFrame);
        }
        for (Known o : cars.values()) {
            o.remote.past();                             // (on foot, or in another's car: as every watcher sees them)
        }
        pred = null;
    }

    /**
     * Once a rendered frame, before drawing: steps the driven car to {@code now} with the controls as they are
     * ({@link CarInput#pack}) and works out every car's picture. Returns the payloads to send, in order (the list is
     * reused: send them before the next call).
     */
    public List<byte[]> frame(double now, int input) {
        out.clear();
        out.addAll(echo);                                // the server times the link: straight back
        echo.clear();
        lastFrame = now;
        if (pred != null) {
            pred.others(others);
            pred.advance(now, input);
            byte[] m;
            while ((m = pred.poll()) != null) {
                out.add(m);
            }
        }
        for (Known k : cars.values()) {
            double px = k.shown.px, py = k.shown.py, pz = k.shown.pz, at = k.shownAt;
            if (pred != null && k.id == pred.car) {
                pred.view(k.shown);
                trails.note(k.shown, k.id);
            } else if (pred != null && pred.draws(k.id)) {
                for (int i = 0; i < pred.pushed(); i++) {
                    if (pred.pushedCar(i) == k.id) {
                        pred.pushedView(i, k.shown);
                    }
                }
            } else {
                k.remote.view(now, k.shown);
                if (pred != null) {
                    pred.keepOff(k.remote, k.shown);
                    pred.shownHeld(k.id, k.shown);
                }
                if (!M.nan(at) && now - at > 1e-4 && now - at < 0.1) {
                    k.shown.vx = (k.shown.px - px) / (now - at);
                    k.shown.vy = (k.shown.py - py) / (now - at);
                    k.shown.vz = (k.shown.pz - pz) / (now - at);
                }
            }
            if (!M.nan(at) && now > at && now - at < 0.25) {
                for (int i = 0; i < k.shown.wheels; i++) {
                    k.wheelAngle[i] = M.halfTurn(k.wheelAngle[i] + k.shown.spin[i] * (now - at));
                }
            }
            k.shownAt = now;
        }
        return out;
    }

    /** Where to draw a car this frame (after {@link #frame}): position of the centre of mass, rotation, wheels, flags. */
    public CarView view(int car) {
        Known k = cars.get(car);
        return k != null && !M.nan(k.shownAt) ? k.shown : null;
    }
}
