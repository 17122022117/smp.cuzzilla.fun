package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fun.cuzzilla.smp.cars.physics.CarInput;
import fun.cuzzilla.smp.cars.physics.CarSim;
import fun.cuzzilla.smp.cars.physics.CarSpec;
import fun.cuzzilla.smp.cars.physics.CarState;
import fun.cuzzilla.smp.cars.physics.Surfaces;
import fun.cuzzilla.smp.cars.physics.Vec3;
import fun.cuzzilla.smp.polish.core.race.BuiltTrack.Sample;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The barriers hold the race cars at their top speed: every track, every car it allows, thrown at the wall on both
 * sides from places all along the lap, head on and at slants, flat out for three seconds. The car's centre never
 * comes out on the other side and its body is never deep in the wall. Every 10 blocks: at every 40 a track could pass by
 * luck (2026-12-27: about 1 throw in 3,000 ended up to 0.9 deep in a step of a slanting wall, and on top of it).
 */
class RaceWallTest {
    static final double EVERY = 10, DEEP = 0.2;
    static final double[] ANGLES = {20, 45, 90};

    private record Throw(String track, String car, double at, double angle) {
        @Override public String toString() { return track + " " + car + " s=" + Math.round(at) + " at " + Math.round(angle) + "°"; }
    }

    /** The throws that did end deep in a wall before the physics' rule for a block inside a wall got its limit. */
    private static final List<Throw> KNOWN = List.of(
            new Throw("foundry", "diplomat", 80, -20), new Throw("foundry", "highwayman", 110, -45),
            new Throw("coldlight", "cagouille", 1130, 45), new Throw("coldlight", "highwayman", 1870, 45),
            new Throw("coldlight", "vandal", 1530, 20), new Throw("coldlight", "vandal", 1680, -20),
            new Throw("night_shift", "highwayman", 480, -45), new Throw("night_shift", "highwayman", 1230, 20),
            new Throw("night_shift", "thunderclap", 1230, 20), new Throw("quarry_dash", "crocodile", 247, 45));    // (the last: right through)

    /** What one throw did; out: where the car's centre left the track's box of road and wall (null: it never did). */
    private record Result(double deepest, double hardest, String out) {}

    private static Result run(BuiltTrack t, RaceRig.TrackWorld world, CarSpec spec, double at, double angle) {
        Sample m = t.samples.get(0);
        for (Sample x : t.samples) if (Math.abs(x.s() - at) < Math.abs(m.s() - at)) m = x;
        double yaw = m.yaw() + angle, rad = Math.toRadians(yaw), deepest = 0, hardest = 0;
        CarSim sim = new CarSim(spec, Surfaces.standard());
        CarState s = CarState.spawn(spec, new Vec3(m.x(), m.y(), m.z()), yaw, spec.fuelCapacity);
        s.occupied = true;
        s.running = true;
        s.vx = -Math.sin(rad) * spec.topSpeed;
        s.vz = Math.cos(rad) * spec.topSpeed;
        for (int tick = 0; tick < 60; tick++) {
            sim.tick(s, CarInput.of(1, 0, 0, false), world);
            hardest = Math.max(hardest, s.impact);
            deepest = Math.max(deepest, sim.maxPenetration(s, world));
            if (t.kind(s.px, s.pz) == BuiltTrack.Kind.NONE)
                return new Result(deepest, hardest, "out at " + s.px + " " + s.py + " " + s.pz + " after " + tick + " ticks");
        }
        return new Result(deepest, hardest, null);
    }

    private static void judge(Throw w, Result r, List<String> bad) {
        if (r.out != null) bad.add(w + ": " + r.out);
        if (r.deepest > DEEP) bad.add(w + ": " + r.deepest + " deep in a block");
    }

    @Test void theThrowsThatOnceWentIntoTheWall() throws Exception {
        List<String> bad = new ArrayList<>();
        int found = 0;
        for (Path p : TrackLapTest.tracks()) {
            BuiltTrack t = TrackLapTest.load(p);
            for (Throw w : KNOWN) {
                if (!w.track.equals(t.spec.id)) continue;
                found++;
                judge(w, run(t, new RaceRig.TrackWorld(t), RaceRig.spec(w.car), w.at, w.angle), bad);
            }
        }
        assertEquals(KNOWN.size(), found, "every known throw has its track");
        assertTrue(bad.isEmpty(), bad.size() + ": " + bad);
    }

    @Test void noCarGoesThroughABarrierAtTopSpeed() throws Exception {
        List<String> bad = new ArrayList<>();
        int runs = 0, hits = 0;
        for (Path p : TrackLapTest.tracks()) {
            BuiltTrack t = TrackLapTest.load(p);
            double from = t.samples.get(0).s();
            for (String car : RaceRig.carsFor(t.spec)) {
                CarSpec spec = RaceRig.spec(car);
                List<Throw> all = new ArrayList<>();
                for (double at = from + 10; at < from + t.length - 10; at += EVERY)
                    for (double angle : ANGLES) for (int side : new int[]{-1, 1}) all.add(new Throw(t.spec.id, car, at, side * angle));
                // each throw is its own car in its own world: the order they run in changes nothing
                List<Result> done = all.parallelStream().map(w -> run(t, new RaceRig.TrackWorld(t), spec, w.at, w.angle)).toList();
                double deepest = 0, fastest = 0;
                for (int i = 0; i < all.size(); i++) {
                    Result r = done.get(i);
                    judge(all.get(i), r, bad);
                    deepest = Math.max(deepest, r.deepest);
                    fastest = Math.max(fastest, r.hardest);
                    runs++;
                    if (r.hardest > 3) hits++;
                }
                System.out.printf("  %-12s %-16s hardest hit %.1f b/s, deepest in a block %.3f%n", t.spec.id, car, fastest, deepest);
            }
        }
        System.out.println("  " + runs + " runs at a barrier, " + hits + " crashed into it");
        assertTrue(bad.isEmpty(), bad.size() + ": " + bad.subList(0, Math.min(12, bad.size())));
        assertTrue(hits > runs / 2, "the runs do hit the barriers: " + hits + " of " + runs);
    }
}
