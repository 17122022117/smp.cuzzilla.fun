package fun.cuzzilla.smp.polish.core.race;

import fun.cuzzilla.smp.cars.physics.CarSpec;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * The race cars' values that decide the feel, from {@code race.tuning} in config.yml (what each does stands there): the spin catcher
 * ({@code handbrake}), which goes into the car's spec, and the slipstream, whose effect the server sends as it changes. So neither needs
 * a new client: {@code smppolish reload}, then a new car (the catcher) or a new race (the slipstream). A value that is missing, no number
 * or outside its limits is not used: the shipped one is.
 */
public record RaceTuning(double hold, double loose, Slipstream.Tow tow) {
    public static final RaceTuning SHIPPED = new RaceTuning(new CarSpec.SpinCatch().most, new CarSpec.SpinCatch().loose, Slipstream.Tow.SHIPPED);

    /** {@code config}: the value under {@code handbrake.hold} and so on, or null. {@code warn} is told of every one that can't be used. */
    public static RaceTuning read(Function<String, Object> config, Consumer<String> warn) {
        Slipstream.Tow t = Slipstream.Tow.SHIPPED;
        return new RaceTuning(value(config, warn, "handbrake.hold", 8, 30, SHIPPED.hold), value(config, warn, "handbrake.loose", 0, 2, SHIPPED.loose),
                new Slipstream.Tow(value(config, warn, "slipstream.top-speed", 0, 0.12, t.top()), value(config, warn, "slipstream.engine", 0, 0.3, t.engine()),
                        value(config, warn, "slipstream.run-out", 1, 8, t.empty()), value(config, warn, "slipstream.wide", 2, 5, t.wide()),
                        value(config, warn, "slipstream.degrees", 8, 30, t.degrees())));
    }

    private static double value(Function<String, Object> config, Consumer<String> warn, String key, double low, double high, double shipped) {
        Object o = config.apply(key);
        if (o == null) return shipped;
        if (o instanceof Number n && n.doubleValue() >= low && n.doubleValue() <= high) return n.doubleValue();
        warn.accept("race.tuning." + key + ": " + o + " is not a number from " + low + " to " + high + ", the shipped value stays");
        return shipped;
    }

    /** This race car with these values. */
    public CarSpec on(CarSpec race) {
        race.spinCatch.most = hold;
        race.spinCatch.loose = loose;
        return race;
    }
}
