package fun.cuzzilla.smp.polish.core;

import fun.cuzzilla.smp.cars.physics.CarSpec;
import java.util.function.Consumer;

/**
 * The handbrake of the smp's cars (owner 2026-12-27: not as forgiving as racing's, not as it was): racing's spin catcher
 * ({@link CarSpec.SpinCatch}) at a sixth of its strength, {@code cars.handbrake-hold} in config.yml. It is in the model's spec, which the server
 * sends, so another value needs no new client. Race and drift cars have their own (RaceSpec, DriftSpec): this one never reaches them.
 */
public final class SmpHandbrake {
    /** Shipped, and the most: racing's. */
    public static final double HOLD = 2.5, MOST = 16;
    /** How much of it is lost on loose ground (as racing's): on grass and dirt a car may still come round. */
    public static final double LOOSE = 1.5;

    private SmpHandbrake() {
    }

    /** The config's value; a missing one is the shipped one, one that can't be used too, and {@code warn} is told. */
    public static double read(Object config, Consumer<String> warn) {
        if (config == null) return HOLD;
        if (config instanceof Number n && n.doubleValue() >= 0 && n.doubleValue() <= MOST) return n.doubleValue();
        warn.accept("cars.handbrake-hold: " + config + " is not a number from 0 to " + MOST + ", the shipped value stays");
        return HOLD;
    }

    /** This model with that much hold after a pull; 0: the plain handbrake. */
    public static CarSpec on(CarSpec model, double hold) {
        model.spinCatch = null;
        if (hold > 0) {
            model.spinCatch = new CarSpec.SpinCatch();
            model.spinCatch.most = hold;
            model.spinCatch.loose = LOOSE;
        }
        return model;
    }
}
