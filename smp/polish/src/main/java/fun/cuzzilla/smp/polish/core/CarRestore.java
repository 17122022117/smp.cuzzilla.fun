package fun.cuzzilla.smp.polish.core;

import fun.cuzzilla.smp.cars.physics.CarSpec;
import fun.cuzzilla.smp.cars.physics.CarState;
import fun.cuzzilla.smp.cars.physics.Vec3;
import java.util.Arrays;

/** A stored car standing up again (from cars.yml, or set back on its wheels): at rest, empty, engine off, parked. */
public final class CarRestore {
    private CarRestore() {
    }

    /**
     * Still, nobody in it, the engine off, with what the registry says it has. Parked at once (supervisor 2026-12-22):
     * an empty car at rest would set its parking brake after its first awake idle substep by itself, but a stored car
     * on a slope must not get that one substep of rolling.
     */
    public static void atRest(CarState s, CarSpec spec, double fuel, double[] wear, boolean engine, double topSpeedScale) {
        s.setVelocity(Vec3.ZERO);
        s.setAngularVelocity(Vec3.ZERO);
        Arrays.fill(s.spin, 0);
        s.running = false;
        s.gear = 1;
        s.fuel = Math.max(0, Math.min(spec.fuelCapacity, fuel));
        for (int i = 0; i < s.wheels; i++) s.wear[i] = i < wear.length ? Math.max(0, Math.min(1, wear[i])) : 0;
        s.engineEnabled = engine;
        s.powerScale = 1;
        s.topSpeedScale = topSpeedScale;
        s.flatMask = 0;
        s.occupied = false;
        s.parked = true;
        s.wake();
    }
}
