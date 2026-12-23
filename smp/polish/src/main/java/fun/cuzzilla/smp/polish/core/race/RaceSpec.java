package fun.cuzzilla.smp.polish.core.race;

import fun.cuzzilla.smp.cars.physics.CarSpec;

/**
 * A race car's physics (owner 2026-12-23: no tyre wear, no fuel in races): a copy of the model's spec that burns no
 * fuel and wears no tyre; everything that drives is the model's own. The copy is what the car is spawned with, so the
 * driver's client simulates the same spec (it comes in the car's S_ADD like any car's). The model's spec is untouched.
 */
public final class RaceSpec {
    private RaceSpec() {
    }

    public static CarSpec of(CarSpec model) {
        CarSpec s = CarSpec.decode(model.encode());
        s.fuelIdle = 0;
        s.fuelPerBlock = 0;
        s.wearPerMeter = 0;
        s.wearPerSlipMeter = 0;
        return s;
    }
}
