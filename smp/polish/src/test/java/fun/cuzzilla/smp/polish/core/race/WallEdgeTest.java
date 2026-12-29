package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.*;

import fun.cuzzilla.smp.cars.physics.CarInput;
import fun.cuzzilla.smp.cars.physics.CarSim;
import fun.cuzzilla.smp.cars.physics.CarSpec;
import fun.cuzzilla.smp.cars.physics.CarState;
import fun.cuzzilla.smp.cars.physics.Surfaces;
import fun.cuzzilla.smp.cars.physics.Vec3;
import fun.cuzzilla.smp.polish.core.race.BuiltTrack.Sample;
import org.junit.jupiter.api.Test;

/**
 * The throw that found it (2026-12-28): on Quarry Dash's climb a crocodile bounces off the wall, drives away over the steps
 * leaning 33 degrees, and its bumper comes down across the outer wall's top edge. It stood there 0.21 deep for as long as the gas
 * was held (the limit is 0.2, RaceWallTest). Only the real shape reaches the edge; StairWallTest sets the built-in ones onto one.
 */
class WallEdgeTest {
    @Test
    void theCrocodileOnTheOuterWallsEdgeIsPushedOffItWhileTheGasIsHeld() throws Exception {
        BuiltTrack t = TrackLapTest.load(TrackLapTest.DIR.resolve("quarry_dash.yml"));
        RaceRig.TrackWorld world = new RaceRig.TrackWorld(t);
        CarSpec spec = RaceRig.spec("crocodile");
        Sample m = t.samples.get(0);
        for (Sample x : t.samples) if (Math.abs(x.s() - 637) < Math.abs(m.s() - 637)) m = x;
        double yaw = m.yaw() + 45, rad = Math.toRadians(yaw), deepest = 0;
        CarSim sim = new CarSim(spec, Surfaces.standard());
        CarState s = CarState.spawn(spec, new Vec3(m.x(), m.y(), m.z()), yaw, spec.fuelCapacity);
        s.occupied = true;
        s.running = true;
        s.vx = -Math.sin(rad) * spec.topSpeed;
        s.vz = Math.cos(rad) * spec.topSpeed;
        for (int tick = 0; tick < 200; tick++) {
            sim.tick(s, CarInput.of(1, 0, 0, false), world);
            deepest = Math.max(deepest, sim.maxPenetration(s, world));
            assertNotEquals(BuiltTrack.Kind.NONE, t.kind(s.px, s.pz), "behind the wall at tick " + tick);
        }
        System.out.printf("  the crocodile's throw: %.3f at the deepest in ten seconds%n", deepest);
        assertTrue(deepest <= 0.1, deepest + " deep in a block");
    }
}
