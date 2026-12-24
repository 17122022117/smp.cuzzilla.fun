package fun.cuzzilla.smp.polish.core;

import static org.junit.jupiter.api.Assertions.*;

import fun.cuzzilla.smp.cars.physics.*;
import org.junit.jupiter.api.Test;

/** A car stored on a 1:2 slab road comes back parked: it never creeps; a hand push still moves it, and it holds again. */
class CarRestoreTest {
    /** Flat road, then a 1:2 slab road up +z (half a block per block from z = 10), then flat on top. */
    static GridWorld slabRoad() {
        GridWorld w = new GridWorld(Surfaces.ROAD);
        int top = 8;
        for (int k = 1; k <= top; k++) {
            int z = 9 + k;
            if (k >= 2) w.fill(-30, 0, z, 30, k / 2 - 1, z, Shapes.FULL, Surfaces.ROAD);
            if (k % 2 == 1) w.fill(-30, k / 2, z, 30, k / 2, z, Shapes.BOTTOM_SLAB, Surfaces.ROAD);
        }
        w.fill(-30, 0, 9 + top + 1, 30, top / 2 - 1, 40, Shapes.FULL, Surfaces.ROAD);
        return w;
    }

    @Test
    void storedOnASlabRoadItComesBackParkedAndHoldsAndAPushStillMovesIt() {
        for (String id : Cars.IDS) {
            CarSpec spec = Cars.spec(id);
            CarSim sim = new CarSim(spec, Surfaces.standard());
            GridWorld w = slabRoad();
            // driven up the road, stopped there, the driver gets out: that state is what cars.yml keeps
            CarState s = CarState.spawn(spec, new Vec3(0.5, 0, 0.5), 0, spec.fuelCapacity);
            s.occupied = true;
            for (int t = 0; t < 2400 && s.pz < 14.5; t++) sim.tick(s, new CarInput(s.vz < 5 ? 255 : 60, 0, 0, false), w);
            for (int t = 0; t < 600 && s.vz > 0.3; t++) sim.tick(s, new CarInput(0, 255, 0, false), w);
            for (int t = 0; t < 60; t++) sim.tick(s, new CarInput(0, 0, 0, true), w);   // (a brake held at a standstill is reverse)
            String trace = " up to z " + s.pz + " speed " + s.speed() + " gear " + s.gear;
            s.running = false;
            s.occupied = false;
            for (int t = 0; t < 120; t++) sim.tick(s, CarInput.NONE, w);
            assertTrue(s.rotation().rotate(Vec3.FORWARD).y > 0.2, id + " stands on the slope, nose up: " + s.rotation().rotate(Vec3.FORWARD) + " at " + s.position() + trace);
            byte[] stored = s.encode();

            CarState r = CarState.decode(stored, spec);
            CarRestore.atRest(r, spec, spec.fuelCapacity / 2, new double[0], true, 1);
            assertTrue(r.parked && !r.occupied && !r.running, id);
            Vec3 at = r.position();
            for (int t = 0; t < 1200; t++) sim.tick(r, CarInput.NONE, w);           // a minute
            assertTrue(r.position().sub(at).length() < 0.02, id + " creeps after the restore: " + r.position().sub(at));

            // a hand push downhill (along -z) moves it ...
            Vec3 before = r.position();
            for (int t = 0; t < 60; t++) sim.tick(r, CarInput.NONE, w, new Vec3(0, 0, -spec.mass * 1.5));
            double pushed = before.z - r.position().z;
            assertTrue(pushed > 0.3, id + " moved by the push: " + pushed);
            // ... and let go it is held again: it stops and stays
            for (int t = 0; t < 240; t++) sim.tick(r, CarInput.NONE, w);
            Vec3 held = r.position();
            for (int t = 0; t < 1200; t++) sim.tick(r, CarInput.NONE, w);
            assertTrue(r.position().sub(held).length() < 0.02, id + " creeps after the push: " + r.position().sub(held));
            assertTrue(r.parked, id + " parked again");
        }
    }
}
