package fun.cuzzilla.smp.polish.core.race;

import fun.cuzzilla.smp.cars.physics.CarInput;
import fun.cuzzilla.smp.cars.physics.CarSim;
import fun.cuzzilla.smp.cars.physics.CarSpec;
import fun.cuzzilla.smp.cars.physics.CarState;
import fun.cuzzilla.smp.cars.physics.Surfaces;
import fun.cuzzilla.smp.cars.physics.Vec3;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * A scripted person who has practised a drift map, driving it once, start to finish, in a drift car. They know what the car does
 * for the next second: a few times a second they pick the key that keeps the car sideways round the bends, on the road and off the
 * walls (each choice tried in a copy of the car). But the finger is as late as a person's, a key stays down for a
 * moment, and some choices go wrong. So it answers the question a map has to pass: can this be driven sideways in this car?
 */
final class DriftMapDriver {
    /** delay: ticks (0.05 s) from the choice to the finger; keep: ticks between choices; slip: the share of wrong ones; analog: a stick or thumb. */
    record Person(String name, int delay, int keep, double slip, boolean analog) {}

    static final Person KEYS = new Person("keys", 4, 3, 0.05, false), PHONE = new Person("phone", 5, 4, 0.10, true);
    /** Not in ALL: thumbs a third of a second late, and one choice in five is wrong. */
    static final Person LATE = new Person("late", 7, 6, 0.20, true);
    static final Person[] ALL = {KEYS, PHONE};

    /**
     * How a run went. where: blocks along the road at the end (not finished = into a wall there); bend: the share of the bends'
     * length driven at 15 degrees or more; angle: the mean there; wide: the car's middle at its worst, blocks past the road's
     * edge; trace: x, z, speed, angle a tick.
     */
    record Run(boolean finished, boolean spun, double where, double seconds, double bend, double angle, double wide, List<double[]> trace) {}

    /** NEAT: sideways round the bends, on the road (is the map drivable?). POINTS: as many points as they can. LAZY: the throttle always down, no handbrake, the keys only to stay on the road. */
    enum Aim { NEAT, POINTS, LAZY }

    static final double SPEED = Double.parseDouble(System.getProperty("drift.speed", "1.1"));
    /** How much a POINTS driver dares, by seed: from careful to greedy. What suits a car and a map differs, as with people. */
    static final double[] REWARD = {0.5, 1, 1.5};

    /** Bends rounder than this (blocks) are driven straight. */
    static final double BEND = 45;
    /** The speed it wants (b/s): a person learns within a few tries what a slide takes. */
    static final double PACE = 22;

    /**
     * The whole way to the finish, whatever happens (for the time it takes, DriftTime): every wall costs {@code lost} seconds and the speed,
     * from a standstill in the middle of the road; {@code crash}: blocks along the road where they hit one for certain (NaN: not); {@code speed}:
     * what they dare (b/s).
     */
    record Trip(double speed, double lost, double crash) {}

    static double slide(CarState s) {
        Vec3 v = s.velocity(), f = s.rotation().rotate(Vec3.FORWARD), l = s.rotation().rotate(Vec3.LEFT);
        if (v.x * v.x + v.z * v.z < 1) return 0;
        return Math.toDegrees(Math.atan2(v.x * l.x + v.z * l.z, v.x * f.x + v.z * f.z));
    }

    static Run drive(BuiltTrack t, CarSpec spec, Person k, long seed) { return drive(t, spec, k, seed, Aim.NEAT, null, null); }

    /** {@code score}: gets every pose, as the server has it (null: none); {@code said}: what it said. */
    static Run drive(BuiltTrack t, CarSpec spec, Person k, long seed, Aim aim, DriftScore score, List<DriftScore.Event> said) {
        return drive(t, spec, k, seed, aim, score, said, null);
    }

    static Run drive(BuiltTrack t, CarSpec spec, Person k, long seed, Aim aim, DriftScore score, List<DriftScore.Event> said, Trip trip) {
        List<BuiltTrack.Sample> road = t.samples;
        double[] side = new double[road.size()];                     // +1 in a right-hand bend, -1 in a left-hand one, 0 straight
        for (int i = 0; i < side.length; i++) {
            BuiltTrack.Sample a = road.get(Math.max(0, i - 2)), b = road.get(Math.min(side.length - 1, i + 2));
            double turn = a.hx() * b.hz() - a.hz() * b.hx();           // + = toward +z from +x = right
            side[i] = Math.abs(turn) / (b.s() - a.s()) > 1 / BEND ? Math.signum(turn) : 0;
        }
        RaceRig.TrackWorld world = new RaceRig.TrackWorld(t);
        CarSim sim = new CarSim(spec, Surfaces.standard()), guess = new CarSim(spec, Surfaces.standard());
        BuiltTrack.Pose g = t.grid.isEmpty() ? t.resets.get(0) : t.grid.get(0);
        CarState s = CarState.spawn(spec, new Vec3(g.x(), g.y(), g.z()), g.yaw(), spec.fuelCapacity);
        s.occupied = true;
        Random rnd = new Random(seed);
        double half = RaceRig.extent(spec)[0], end = t.gates(BuiltTrack.GateKind.FINISH).get(0).s();
        double[] keys = k.analog ? new double[] {-1, -0.5, 0, 0.5, 1} : new double[] {-1, 0, 1};
        java.util.ArrayDeque<CarInput> coming = new java.util.ArrayDeque<>();        // chosen, on the way to the finger
        for (int i = 0; i < k.delay; i++) coming.add(CarInput.of(1, 0, 0, false));
        List<double[]> trace = new ArrayList<>();
        int at = 0, bendN = 0, sideN = 0;
        double sum = 0, wide = 0;
        boolean spun = false, finished = false;
        int tick = 0;
        double knock = 0, lost = 0, pace = trip == null ? PACE : trip.speed, crash = trip == null ? Double.NaN : trip.crash;
        for (; tick < 20 * (trip == null ? 90 : 400) && !finished; tick++) {
            double a = slide(s), v = s.speed();
            at = near(road, at, s.px, s.pz);
            if (score != null) {
                double[][] c = corners(spec, s, half);
                said.addAll(score.pose(tick / 20.0, s.px, s.pz, s.velocity().x, s.velocity().z, yaw(s), wheels(spec, s), new double[][] {c[2], c[3]}, knock));
            }
            boolean hit = tick > 0 && v < trace.get(tick - 1)[2] - 4;            // stopped dead by something
            for (double[] c : corners(spec, s, half)) hit |= !t.allowed(c[0], c[1]);
            trace.add(new double[] {s.px, s.pz, v, a});
            if (trip != null && (hit || road.get(at).s() >= crash)) {
                if (road.get(at).s() >= crash) crash = Double.NaN;
                BuiltTrack.Sample r = road.get(at);
                lost += trip.lost;
                s = CarState.spawn(spec, new Vec3(r.x(), t.surfaceY(r.x(), r.z()), r.z()), r.yaw(), spec.fuelCapacity);
                s.occupied = true;
                coming.clear();
                for (int i = 0; i < k.delay; i++) coming.add(CarInput.of(1, 0, 0, false));
                trace.set(tick, new double[] {s.px, s.pz, 0, 0});
                hit = false;
            }
            if (hit) break;                                                   // what the car does after a wall isn't the map's question
            wide = Math.max(wide, Math.abs(off(road.get(at), s.px, s.pz)) - road.get(at).width() / 2);
            if (Math.abs(a) > 100) spun = true;
            if (side[at] != 0) {
                bendN++;
                if (a * side[at] >= 15) sideN++;
                sum += Math.max(0, a * side[at]);
            }
            finished = score != null ? score.done() : road.get(at).s() >= end;
            if (coming.size() <= k.delay) {
                CarState then = s.copy();
                for (CarInput in : coming) guess.tick(then, in, world);
                CarInput best = null;
                double least = Double.MAX_VALUE;
                boolean slow = then.speed() < pace - 4, slides = Math.abs(slide(then)) > 14;
                for (double first : keys) for (double second : new double[] {-1, 0, 1}) for (int way = 0; way < 3; way++) {
                    if (aim == Aim.LAZY && way != 0) continue;
                    if (way == 1 && slow || way == 2 && (slides || first == 0)) continue;       // (nothing to lift for; no need of the handbrake)
                    CarInput one = CarInput.of(way == 1 ? 0 : 1, 0, first, way == 2), two = CarInput.of(1, 0, second, false);
                    CarState c = then.copy();
                    double cost = way == 2 ? 6 : 0;
                    int from = at;
                    for (int i = 0; i < 6 + (aim == Aim.POINTS ? 22 : 14); i++) {
                        guess.tick(c, i < 6 ? one : two, world);
                        from = near(road, from, c.px, c.pz);
                        BuiltTrack.Sample r = road.get(from);
                        double out = Math.abs(off(r, c.px, c.pz)), slide = slide(c);
                        double want = side[from] != 0 ? Math.max(0, 25 - slide * side[from]) : Math.abs(slide) * 0.3;
                        if (aim == Aim.LAZY) want = 0;
                        if (aim == Aim.POINTS) {
                            want = -DriftScore.depth(slide) * Math.min(DriftScore.FASTEST, c.speed() / spec.drift.pace) * REWARD[(int) (seed % REWARD.length)];
                            cost += Math.max(0, out - r.width() / 2 + 2) * 2 + (out > r.width() / 2 + 1 ? 15 : 0);      // off the road costs them the combo
                        }
                        if (aim == Aim.POINTS && Math.abs(slide) > 15) for (TrackSpec.Zone q : t.spec.zones) {
                            double left = (c.px - r.x()) * r.hz() - (c.pz - r.z()) * r.hx();
                            if (r.s() >= q.from() && r.s() <= q.to() && (q.left() ? left : -left) > r.width() / 2 - q.depth() - 0.5) cost -= 2.5;
                        }
                        cost += want * 0.1 + out * 0.15 + Math.max(0, out - r.width() / 2) * 3 + (aim == Aim.POINTS ? Math.abs(c.speed() - spec.drift.pace * SPEED) * 0.1 : Math.abs(c.speed() - pace) * 0.15)
                                + (Math.abs(slide) > 70 ? 50 : 0) + (out > r.width() / 2 + 8 ? 40 : 0);
                    }
                    cost -= Math.max(-10, Math.min(20, road.get(from).s() - road.get(at).s()));       // onward: a neat circle on the spot is no way round
                    if (cost < least) { least = cost; best = one; }
                }
                if (rnd.nextDouble() < k.slip) best = CarInput.of(1, 0, keys[rnd.nextInt(keys.length)], false);
                for (int i = 0; i < k.keep; i++) coming.add(best);
            }
            sim.tick(s, coming.remove(), world);
            knock = s.impact;
        }
        return new Run(finished, spun, road.get(at).s(), tick / 20.0 + lost, bendN == 0 ? 0 : (double) sideN / bendN, bendN == 0 ? 0 : sum / bendN, wide, trace);
    }

    private static double yaw(CarState s) {
        Vec3 f = s.rotation().rotate(Vec3.FORWARD);
        return Math.toDegrees(Math.atan2(-f.x, f.z));
    }

    private static double[][] wheels(CarSpec spec, CarState s) {
        double[][] out = new double[spec.wheels.length][];
        for (int i = 0; i < out.length; i++) {
            Vec3 m = s.rotation().rotate(spec.wheels[i].mount().sub(spec.comOffset()));
            out[i] = new double[] {s.px + m.x, s.pz + m.z};
        }
        return out;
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
