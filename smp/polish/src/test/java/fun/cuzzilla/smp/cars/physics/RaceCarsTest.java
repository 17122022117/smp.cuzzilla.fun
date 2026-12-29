package fun.cuzzilla.smp.cars.physics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fun.cuzzilla.smp.polish.core.race.RaceSpec;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;

/**
 * Everything {@link RealCarsTest} asks of the smp's cars (hills, stairs, walls, abuse, ravines), asked of the racing
 * server's faster ones, and what {@link RaceSpec} promises against the smp's car: measured, both cars on the same road.
 */
class RaceCarsTest extends RealCarsTest {
    @Override
    CarSpec spec(String id) {
        return RaceSpec.of(super.spec(id));
    }

    /** One car on a flat road: its steady top speed, the time to 90 % and to 97 % of it, the way from there to a stop, off-road top. */
    record Drive(double top, double launch, double last, double brake, double grass) {
        static Drive of(CarSpec spec) {
            Rig r = at(spec, new GridWorld(R));
            r.s.occupied = true;
            double[] v = new double[20 * 60];
            for (int t = 0; t < v.length; t++) {
                r.run(1, Rig.throttle(1));
                v[t] = r.s.speed();
            }
            double top = v[v.length - 1];
            int t = 0;
            while (v[t] < 0.9 * top) t++;
            int last = t;
            while (v[last] < 0.97 * top) last++;
            double z = r.s.pz;
            assertTrue(r.until(600, k -> Rig.brake(1), s -> s.speed() < 0.2) > 0, spec.id + " stops");
            Rig g = at(spec, new GridWorld(Surfaces.GRASS));
            g.s.occupied = true;
            g.run(20 * 60, Rig.throttle(1));
            return new Drive(top, (t + 1) / 20.0, (last + 1) / 20.0, r.s.pz - z, g.s.speed());
        }
    }

    /**
     * The owner's order: every car's real top speed is 1.2 times the smp car's (on the road and off it), the fastest two
     * at 130 km/h; it gets there in about the same time and stops from there without needing half as much road again.
     */
    @Test
    void everyCarIsAFifthFasterThanOnTheSmpAndStillStops() {
        List<String> bad = new ArrayList<>();
        double fastest = 0;
        for (String id : Cars.IDS) {
            CarSpec model = super.spec(id), race = spec(id);
            Drive a = Drive.of(model), b = Drive.of(race);
            fastest = Math.max(fastest, b.top * 3.6);
            double grip = race.mu / model.mu;
            System.out.printf(Locale.ROOT, "  race car %-16s top %5.1f -> %5.1f km/h (x%.3f)  0-90%% %4.2f -> %4.2f s  0-97%% %4.2f -> %4.2f s  brake from top %4.1f -> %4.1f blocks  grass %5.1f -> %5.1f km/h  grip x%.2f%n",
                    id, a.top * 3.6, b.top * 3.6, b.top / a.top, a.launch, b.launch, a.last, b.last, a.brake, b.brake, a.grass * 3.6, b.grass * 3.6, grip);
            if (Math.abs(b.top / a.top - 1.2) > 0.012) bad.add(id + ": top speed x" + b.top / a.top);
            if (Math.abs(b.grass / a.grass - 1.2) > 0.03) bad.add(id + ": top speed on grass x" + b.grass / a.grass);
            if (b.launch > a.launch * 1.2) bad.add(id + ": 0-90% " + a.launch + " -> " + b.launch);
            if (b.last > a.last * 1.3) bad.add(id + ": 0-97% " + a.last + " -> " + b.last);
            if (b.brake > a.brake * 1.44 / grip * 1.05) bad.add(id + ": brakes worse than its speed and grip explain: " + a.brake + " -> " + b.brake);
        }
        assertTrue(bad.isEmpty(), bad.toString());
        assertEquals(130, fastest, 1.5, "the fastest car, km/h");
    }

    /** The launch table holds the smp's times: here the governor's part of that test (the launch is measured above). */
    @Override
    @Test
    void everyCarHitsItsTopSpeedsAndLaunchTime() {
        for (String id : Cars.IDS) {
            CarSpec spec = spec(id);
            Rig road = at(spec, new GridWorld(R));
            road.run(900, Rig.throttle(1));
            assertTrue(road.s.speed() > spec.topSpeed - 1.5 && road.maxSpeed <= spec.topSpeed + 0.3, id + " road " + road.s.speed());
            Rig sand = at(spec, new GridWorld(Surfaces.SAND));
            sand.run(800, Rig.throttle(1));
            assertTrue(sand.s.speed() <= spec.offRoadTopSpeed * 0.85 + 0.3, id + " sand " + sand.s.speed());
        }
    }

    /** Handbrake turns from the same share of its top speed as the smp's car (14 b/s x 1.2). */
    @Override
    @Test
    void theRearHandbrakePackCarsTurnAndRecover() {
        HandlingTest.handbrakePin(this::spec, "race cars", 14 * RaceSpec.SPEED, 0.1);
    }

    @Test
    void aStartWithTheRevsHeldBeatsTheFlooredOneAndNoRevsAtAll() { GearboxTest.aStartWithTheRevsHeldBeats(this::spec); }
}
