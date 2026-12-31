package fun.cuzzilla.smp.polish.core.race;

import fun.cuzzilla.smp.cars.physics.CarInput;
import fun.cuzzilla.smp.cars.physics.CarSim;
import fun.cuzzilla.smp.cars.physics.CarSpec;
import fun.cuzzilla.smp.cars.physics.CarState;
import fun.cuzzilla.smp.cars.physics.Surfaces;
import fun.cuzzilla.smp.cars.physics.Vec3;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.Random;

/**
 * Scripted people on a drift map without bends to slide round (docs/DRIFT-PLAN.md § The two highways' own rules): they swing the car
 * from side to side down the road. Same fingers as {@link DriftMapDriver}'s people ({@link DriftMapDriver.Person}: late, held for a moment,
 * sometimes wrong). After a wall they go on as a player does: R, back in the middle of the road, three seconds gone, what wasn't banked too.
 */
final class HighwayDriver {
    /**
     * SWING: swings to about {@code angle} degrees and stays on the road, {@code room} blocks from its edge if it can. FLOW: wants what pays (so each car finds its own angle),
     * {@code angle} / 10 = how much they dare. TIDY: the same, but steering from the first moment and swinging once up to speed (3.5 s at the latest): FLOW, the verdict's driver, only holds the throttle for
     * 3.5 s after the start and after every wall, so a wrong key there went into the next wall. All three turn over once the car travels {@code turn} degrees across the road. TURN: the throttle and one
     * key held, the other key when the car travels {@code turn} degrees across; it doesn't look at the road's edge. LAZY: the throttle, and the
     * keys only to stay on the road.
     */
    enum Aim { SWING, FLOW, TIDY, TURN, LAZY }

    record How(Aim aim, double turn, double angle, double room) {
        How(Aim aim, double turn, double angle) { this(aim, turn, angle, 3); }

        /** The one good driver of the verdict of 2026-12-30, the same for every car on both roads. */
        static final How GOOD = new How(Aim.FLOW, 12, 5);
    }

    /** walls: how often they hit one; slides: the share of the way to the finish driven at 15 degrees or more. */
    record Run(boolean finished, boolean spun, int walls, double where, double seconds, double slides, double angle, double wide) {}

    /** The speed below which nobody lifts (b/s), and what a lazy one goes by. */
    private static final double PACE = 22, SPEED = 1.1;

    private static final How STRAIGHT = new How(Aim.LAZY, 0, 0);

    private HighwayDriver() {}

    static Run drive(BuiltTrack t, CarSpec spec, DriftMapDriver.Person k, long seed, How how, DriftScore score) { return drive(t, spec, k, seed, how, score, new ScoreTape()); }

    /** The same, and everything the score was told goes on the tape too. */
    static Run drive(BuiltTrack t, CarSpec spec, DriftMapDriver.Person k, long seed, How how, DriftScore score, ScoreTape tape) {
        List<BuiltTrack.Sample> road = t.samples;
        RaceRig.TrackWorld world = new RaceRig.TrackWorld(t);
        CarSim sim = new CarSim(spec, Surfaces.standard()), guess = new CarSim(spec, Surfaces.standard());
        BuiltTrack.Pose g = t.grid.isEmpty() ? t.resets.get(0) : t.grid.get(0);
        CarState s = CarState.spawn(spec, new Vec3(g.x(), g.y(), g.z()), g.yaw(), spec.fuelCapacity);
        s.occupied = true;
        Random rnd = new Random(seed);
        double half = RaceRig.extent(spec)[0];
        double[] keys = k.analog() ? new double[] {-1, -0.5, 0, 0.5, 1} : new double[] {-1, 0, 1};
        Deque<CarInput> coming = new ArrayDeque<>();              // chosen, on the way to the finger
        for (int i = 0; i < k.delay(); i++) coming.add(CarInput.of(1, 0, 0, false));
        int at = 0, tick = 0, since = 0, walls = 0, dir = how.aim == Aim.TURN && seed % 2 == 0 ? -1 : 1;
        double knock = 0, wide = 0, before = 0, slid = 0, angles = 0, lastS = Double.NaN;
        boolean spun = false, up = false;                         // up: TIDY has reached its pace since the last standstill
        while (tick < 20 * 220 && !score.done() && walls <= 60) {
            double a = DriftMapDriver.slide(s), v = s.speed();
            at = near(road, at, s.px, s.pz);
            BuiltTrack.Sample here = road.get(at);
            double[][] c = corners(spec, s, half);
            double[][] wheels = wheels(spec, s), tail = {c[2], c[3]};
            score.pose(tick / 20.0, s.px, s.pz, s.velocity().x, s.velocity().z, yaw(s), wheels, tail, knock);
            tape.pose(tick, s.px, s.pz, s.velocity().x, s.velocity().z, yaw(s), wheels, tail, knock);
            boolean hit = tick > since + 1 && v < before - 4;        // stopped dead by something
            for (double[] q : c) hit |= !t.allowed(q[0], q[1]);
            before = v;
            if (hit) {
                up = false;
                walls++;
                score.reset();
                tape.reset();
                s = CarState.spawn(spec, new Vec3(here.x(), g.y(), here.z()), Math.toDegrees(Math.atan2(-here.hx(), here.hz())), spec.fuelCapacity);
                s.occupied = true;
                coming.clear();
                for (int i = 0; i < k.delay(); i++) coming.add(CarInput.of(1, 0, 0, false));
                tick += 61;
                since = tick - 1;
                knock = before = 0;
                lastS = Double.NaN;
                dir = rnd.nextBoolean() ? 1 : -1;
                if (how.aim == Aim.TURN) dir = -dir;
                continue;
            }
            wide = Math.max(wide, Math.abs(off(here, s.px, s.pz)) - here.width() / 2);
            spun |= Math.abs(a) > 100;
            if (Math.abs(a) >= 15 && here.s() > lastS && here.s() > 0) {
                slid += here.s() - lastS;
                angles += (here.s() - lastS) * Math.abs(a);
            }
            lastS = Double.isNaN(lastS) ? here.s() : Math.max(lastS, here.s());
            if (coming.size() <= k.delay()) {
                CarInput next;
                if (how.aim == Aim.TURN) {
                    if (across(here, s) * dir > how.turn) dir = -dir;
                    next = CarInput.of(1, 0, tick > since + 80 ? dir : 0, tick > since + 84 && tick < since + 89);
                } else {
                    CarState then = s.copy();
                    for (CarInput in : coming) guess.tick(then, in, world);
                    if (how.aim != Aim.LAZY) {
                        BuiltTrack.Sample r = road.get(near(road, at, then.px, then.pz));
                        double way = across(r, then) * dir, side = off(r, then.px, then.pz) * dir, middle = Math.min(r.width() / 4, r.width() / 2 - how.room);
                        if (way > how.turn || side > middle && way > 8) dir = -dir;
                    }
                    boolean start = how.aim != Aim.LAZY && tick < since + 70 && !(how.aim == Aim.TIDY && (up |= v >= PACE));        // up to speed first: SWING and TIDY keep to the road meanwhile, the verdict's driver only holds the throttle
                    if (start && how.aim == Aim.FLOW) next = CarInput.of(1, 0, 0, false);
                    else next = best(t, spec, start ? STRAIGHT : how, guess, world, then, at, dir, keys);
                }
                if (rnd.nextDouble() < k.slip()) next = CarInput.of(1, 0, keys[rnd.nextInt(keys.length)], false);
                for (int i = 0; i < k.keep(); i++) coming.add(next);
            }
            sim.tick(s, coming.remove(), world);
            knock = s.impact;
            tick++;
        }
        double way = t.gates(BuiltTrack.GateKind.FINISH).get(0).s();
        return new Run(score.done(), spun, walls, road.get(at).s(), tick / 20.0, slid / way, slid > 0 ? angles / slid : 0, wide);
    }

    /** Every key for 0.3 s and then every key again, tried in a copy of the car: the first of the pair that comes out best. */
    private static CarInput best(BuiltTrack t, CarSpec spec, How how, CarSim guess, RaceRig.TrackWorld world, CarState then, int at, int dir, double[] keys) {
        List<BuiltTrack.Sample> road = t.samples;
        boolean slow = then.speed() < PACE - 4, slides = Math.abs(DriftMapDriver.slide(then)) > 14;
        CarInput best = null;
        double least = Double.MAX_VALUE;
        for (double first : keys) for (double second : new double[] {-1, 0, 1}) for (int way = 0; way < (how.aim == Aim.LAZY ? 1 : 3); way++) {
            if (way == 1 && slow || way == 2 && (slides || first == 0)) continue;       // (nothing to lift for; no need of the handbrake)
            CarInput one = CarInput.of(way == 1 ? 0 : 1, 0, first, way == 2), two = CarInput.of(1, 0, second, false);
            CarState c = then.copy();
            double cost = way == 2 ? 6 : 0;
            int from = at;
            for (int i = 0; i < 20; i++) {
                guess.tick(c, i < 6 ? one : two, world);
                from = near(road, from, c.px, c.pz);
                BuiltTrack.Sample r = road.get(from);
                double edge = r.width() / 2, out = Math.abs(off(r, c.px, c.pz)), slide = DriftMapDriver.slide(c), mine = slide * dir, want = 0;
                if (how.aim == Aim.SWING) want = Math.min(40, Math.abs(how.angle - mine)) * 0.5;
                if (how.aim == Aim.FLOW || how.aim == Aim.TIDY) {
                    want = (5 - (mine > 0 ? DriftScore.depth(mine) : 0) * Math.min(DriftScore.FASTEST, c.speed() / spec.drift.pace)) * 0.4 * how.angle
                            + (mine < 0 ? -mine * 0.2 : 0) + Math.max(0, mine - 45);
                    if (out > edge + 1) cost += 15;
                }
                if (how.aim != Aim.LAZY) cost += Math.max(0, out - edge + how.room) * 2 - out * 0.15;
                cost += want * 0.1 + out * 0.15 + Math.max(0, out - edge) * 3
                        + (how.aim == Aim.LAZY ? Math.abs(c.speed() - PACE) * 0.15 : Math.abs(c.speed() - spec.drift.pace * SPEED) * 0.1)
                        + (Math.abs(slide) > 70 ? 50 : 0) + (out > edge + 8 ? 40 : 0);
            }
            cost -= Math.max(-10, Math.min(20, road.get(from).s() - road.get(at).s()));       // onward
            if (cost < least) { least = cost; best = one; }
        }
        return best;
    }

    /** Degrees the car travels to the right of the road's way. */
    private static double across(BuiltTrack.Sample r, CarState s) {
        Vec3 v = s.velocity();
        return Math.toDegrees(Math.atan2(r.hx() * v.z - r.hz() * v.x, r.hx() * v.x + r.hz() * v.z));
    }

    private static double yaw(CarState s) {
        Vec3 f = s.rotation().rotate(Vec3.FORWARD);
        return Math.toDegrees(Math.atan2(-f.x, f.z));
    }

    private static double[][] wheels(CarSpec spec, CarState s) {
        return Arrays.stream(spec.wheels).map(w -> s.rotation().rotate(w.mount().sub(spec.comOffset()))).map(m -> new double[] {s.px + m.x, s.pz + m.z}).toArray(double[][]::new);
    }

    /** Blocks to the right of the road's middle. */
    private static double off(BuiltTrack.Sample r, double x, double z) { return (z - r.z()) * r.hx() - (x - r.x()) * r.hz(); }

    private static int near(List<BuiltTrack.Sample> road, int from, double x, double z) {
        int best = from;
        double d = Double.MAX_VALUE;
        for (int i = Math.max(0, from - 12); i < Math.min(road.size(), from + 24); i++) {
            double e = Math.hypot(road.get(i).x() - x, road.get(i).z() - z);
            if (e < d) { d = e; best = i; }
        }
        return best;
    }

    private static double[][] corners(CarSpec spec, CarState s, double half) {
        double[] e = RaceRig.extent(spec);
        Vec3 o = RaceRig.origin(spec, s), f = s.rotation().rotate(Vec3.FORWARD), l = s.rotation().rotate(Vec3.LEFT);
        double[][] c = new double[4][];
        for (int i = 0; i < 4; i++) {
            double a = i < 2 ? e[1] : -e[2], b = i % 2 == 0 ? half : -half;
            c[i] = new double[] {o.x + f.x * a + l.x * b, o.z + f.z * a + l.z * b};
        }
        return c;
    }
}
