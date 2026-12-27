package fun.cuzzilla.smp.polish.core.race;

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
 * comes out on the other side and its body is never deep in the wall.
 */
class RaceWallTest {
    static final double EVERY = 40;
    static final double[] ANGLES = {20, 45, 90};

    @Test void noCarGoesThroughABarrierAtTopSpeed() throws Exception {
        List<String> bad = new ArrayList<>();
        int runs = 0, hits = 0;
        for (Path p : TrackLapTest.tracks()) {
            BuiltTrack t = TrackLapTest.load(p);
            RaceRig.TrackWorld world = new RaceRig.TrackWorld(t);
            for (String car : RaceRig.carsFor(t.spec)) {
                CarSpec spec = RaceRig.spec(car);
                double deepest = 0, fastest = 0;
                for (double at = t.samples.get(0).s() + 10; at < t.samples.get(0).s() + t.length - 10; at += EVERY) {
                    Sample m = t.samples.get(0);
                    for (Sample x : t.samples) if (Math.abs(x.s() - at) < Math.abs(m.s() - at)) m = x;
                    for (double angle : ANGLES) {
                        for (int side : new int[]{-1, 1}) {
                            double yaw = m.yaw() + side * angle, rad = Math.toRadians(yaw);
                            CarSim sim = new CarSim(spec, Surfaces.standard());
                            CarState s = CarState.spawn(spec, new Vec3(m.x(), m.y(), m.z()), yaw, spec.fuelCapacity);
                            s.occupied = true;
                            s.running = true;
                            s.vx = -Math.sin(rad) * spec.topSpeed;
                            s.vz = Math.cos(rad) * spec.topSpeed;
                            boolean hit = false;
                            String what = t.spec.id + " " + car + " s=" + Math.round(at) + " at " + Math.round(side * angle) + "°";
                            for (int tick = 0; tick < 60; tick++) {
                                sim.tick(s, CarInput.of(1, 0, 0, false), world);
                                hit |= s.impact > 3;
                                fastest = Math.max(fastest, s.impact);
                                deepest = Math.max(deepest, sim.maxPenetration(s, world));
                                if (t.kind(s.px, s.pz) == BuiltTrack.Kind.NONE) {
                                    bad.add(what + ": out at " + s.px + " " + s.py + " " + s.pz + " after " + tick + " ticks");
                                    break;
                                }
                            }
                            runs++;
                            if (hit) hits++;
                        }
                    }
                }
                System.out.printf("  %-12s %-16s hardest hit %.1f b/s, deepest in a block %.3f%n", t.spec.id, car, fastest, deepest);
                if (deepest > 0.2) bad.add(t.spec.id + " " + car + ": " + deepest + " deep in a block");
            }
        }
        System.out.println("  " + runs + " runs at a barrier, " + hits + " crashed into it");
        assertTrue(bad.isEmpty(), bad.size() + ": " + bad.subList(0, Math.min(12, bad.size())));
        assertTrue(hits > runs / 2, "the runs do hit the barriers: " + hits + " of " + runs);
    }
}
