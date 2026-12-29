package fun.cuzzilla.smp.polish.core.race;

import fun.cuzzilla.smp.cars.physics.CarSpec;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.ObjDoubleConsumer;
import java.util.function.ToDoubleFunction;

/**
 * The drift values that decide the feel, from {@code race.tuning.drift} in config.yml (what each does stands there). The server puts
 * them into the car's spec and the spec goes to the client as exact bits, so a change needs no new client: {@code smppolish reload},
 * then a new car. A value that is missing, no number or outside its limits is not used: the shipped one is.
 */
public final class DriftTuning {
    /** A value: its key, the limits every car still drives within (DriftTuningTest), and where it goes. */
    public enum Knob {
        TURN_IN("turn-in", 0.3, 0.9, s -> s.drift.turnIn, (s, v) -> s.drift.turnIn = v),
        SWING_SPEED("swing-speed", 0.6, 1.8, s -> s.drift.free.swing, (s, v) -> s.drift.free.swing = v),
        WIDEST("widest", 0.55, 0.80, s -> s.drift.free.wide, (s, v) -> s.drift.free.wide = v),
        HELP("help", 1, 12, s -> s.drift.free.help, (s, v) -> s.drift.free.help = v),
        WHEELS("wheels", 0.2, 1.2, s -> s.drift.free.firm, (s, v) -> s.drift.free.firm = v),
        EVENS_OUT("evens-out", 0, 2, s -> s.drift.free.keep, (s, v) -> s.drift.free.keep = v),
        LIFT_STRAIGHTENS("lift-straightens", 0.5, 5, s -> s.drift.free.calm, (s, v) -> s.drift.free.calm = v),
        REAR_GRIP("rear-grip", 0.70, 0.95, s -> s.drift.rear, (s, v) -> s.drift.rear = v),
        /** Times the car's own engine; it goes on last, when that is known (DriftSpec). */
        PULL("pull", 0.6, 1.3, s -> s.torqueScale, (s, v) -> s.torqueScale *= v);

        public final String key;
        public final double low, high;
        private final ToDoubleFunction<CarSpec> get;
        private final ObjDoubleConsumer<CarSpec> set;

        Knob(String key, double low, double high, ToDoubleFunction<CarSpec> get, ObjDoubleConsumer<CarSpec> set) {
            this.key = key;
            this.low = low;
            this.high = high;
            this.get = get;
            this.set = set;
        }

        public double of(CarSpec s) { return get.applyAsDouble(s); }
    }

    /** Nothing changed: the shipped values. */
    public static final DriftTuning SHIPPED = new DriftTuning(Map.of());

    private final Map<Knob, Double> values;

    private DriftTuning(Map<Knob, Double> values) { this.values = values; }

    /** {@code config}: the value under a knob's key, or null. {@code warn} is told of every one that can't be used. */
    public static DriftTuning read(Function<String, Object> config, Consumer<String> warn) {
        Map<Knob, Double> m = new EnumMap<>(Knob.class);
        for (Knob k : Knob.values()) {
            Object o = config.apply(k.key);
            if (o == null) continue;
            if (o instanceof Number n && n.doubleValue() >= k.low && n.doubleValue() <= k.high) m.put(k, n.doubleValue());
            else warn.accept("race.tuning.drift." + k.key + ": " + o + " is not a number from " + k.low + " to " + k.high + ", the shipped value stays");
        }
        return new DriftTuning(Collections.unmodifiableMap(m));
    }

    /** The handling's values, before what follows from them is worked out. */
    void handling(CarSpec s) { values.forEach((k, v) -> { if (k != Knob.PULL) k.set.accept(s, v); }); }

    void pull(CarSpec s) { if (values.containsKey(Knob.PULL)) Knob.PULL.set.accept(s, values.get(Knob.PULL)); }
}
