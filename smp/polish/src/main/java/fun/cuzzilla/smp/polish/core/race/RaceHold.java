package fun.cuzzilla.smp.polish.core.race;

import fun.cuzzilla.smp.cars.physics.CarModifiers;
import fun.cuzzilla.smp.cars.physics.CarState;

/**
 * The server-owned values of a race car (docs/RACING-PLAN.md § Needs 4, § Car-game review "Starts"): held on the grid
 * with the engine running, released at GO. Only existing modifiers: a top speed of 0 makes the governor cut every bit of
 * drive (the engine keeps running, the car's own hold keeps it standing), so pressing the throttle during the lights
 * changes nothing at all and every car leaves the line the same. RaceMods sends these; it is the only place that does.
 */
public final class RaceHold {
    private RaceHold() {
    }

    /** {@code power}, {@code topSpeed}: the race's balance for this car (1, 1 until per-class balance lands). */
    public static CarModifiers mods(CarState now, boolean held, double power, double topSpeed) {
        CarModifiers m = CarModifiers.of(now);
        m.engineEnabled = true;
        m.powerScale = power;
        m.topSpeedScale = held ? 0 : topSpeed;
        return m;
    }
}
