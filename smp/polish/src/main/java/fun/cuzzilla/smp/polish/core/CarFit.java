package fun.cuzzilla.smp.polish.core;

import fun.cuzzilla.smp.cars.physics.CarSpec;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

/**
 * What the plugin needs of each car in the private geometry file (tools/cars_pack.py) beyond its driving spec: seats,
 * paints, the display name and where the ground is. The spec itself comes from the physics core's one builder,
 * {@code CarGeometry.forCar(id, entry, overrides)}, handed in by the caller.
 *
 * Frame: the pack's (x left, y up, z forward, origin at the rear axle's hub height), so {@code spec.com*} is the model
 * origin → centre of mass, which is what the client needs to place the model.
 */
public final class CarFit {
    private CarFit() {
    }

    /** One paint of the model: its name in the pack and its representative colour. */
    public record Paint(String name, int r, int g, int b) {
    }

    /**
     * A car ready to spawn. {@code seats}: per seat left, up, forward from the model origin, the driver first.
     * {@code ground}: the height of the ground under a car at rest, from the model origin (negative).
     * {@code trunk}: the joke place lying in the closed trunk (the saloons, owner 2026-12-22), or null: never one of
     * {@code seats}, never offered by seat choice, never counted for "the car is full".
     */
    public record Fitted(CarSpec spec, double[][] seats, double ground, String display, List<Paint> paints, double[] trunk) {
        /** Every rider place: the seats, then the trunk place if the car has one. */
        public double[][] places() {
            if (trunk == null) return seats;
            double[][] all = java.util.Arrays.copyOf(seats, seats.length + 1);
            all[seats.length] = trunk;
            return all;
        }
    }

    /** @param g one car's entry in the geometry file (parsed JSON); {@code spec} built from it by CarGeometry */
    public static Fitted fit(CarSpec spec, Map<String, ?> g) {
        List<double[]> seats = new ArrayList<>();
        for (Object o : list(g, "seats")) {
            double[] p = vec(((Map<?, ?>) o).get("pos"));
            if (Boolean.TRUE.equals(((Map<?, ?>) o).get("driver"))) {
                seats.add(0, p);
            } else {
                seats.add(p);
            }
        }
        if (seats.isEmpty()) {
            throw new IllegalArgumentException(spec.id + ": no seats");
        }
        List<Paint> paints = new ArrayList<>();
        for (Object o : g.get("paints") instanceof List<?> l ? l : List.of()) {
            Map<?, ?> p = (Map<?, ?>) o;
            double[] c = vec(p.get("rgb"));
            paints.add(new Paint(String.valueOf(p.get("paint")), (int) c[0], (int) c[1], (int) c[2]));
        }
        Object display = g.get("display") != null ? g.get("display") : g.get("name");
        double[] trunk = g.get("trunk_seat") instanceof Map<?, ?> t ? vec(t.get("pos")) : null;
        return new Fitted(spec, seats.toArray(new double[0][]), -spec.originHeight, display == null ? null : display.toString(), List.copyOf(paints), trunk);
    }

    /**
     * Every car of a geometry file. {@code make}: (id, the car's entry) → its spec (CarGeometry.forCar with the config's
     * overrides). A car that can't be built is left out with the reason in {@code errors}.
     */
    public static Map<String, Fitted> all(Map<String, ?> file, BiFunction<String, Map<String, ?>, CarSpec> make, Map<String, String> errors) {
        Map<String, Fitted> out = new LinkedHashMap<>();
        if (!(file.get("cars") instanceof Map<?, ?> cars) || num(file.get("format")) != 1) {
            errors.put("file", "not a cars geometry file (format 1)");
            return out;
        }
        for (Map.Entry<?, ?> e : cars.entrySet()) {
            String id = String.valueOf(e.getKey());
            try {
                @SuppressWarnings("unchecked") Map<String, ?> g = (Map<String, ?>) e.getValue();
                out.put(id, fit(make.apply(id, g), g));
            } catch (RuntimeException ex) {
                errors.put(id, String.valueOf(ex.getMessage() == null ? ex : ex.getMessage()));
            }
        }
        return out;
    }

    private static List<?> list(Map<String, ?> g, String key) {
        if (!(g.get(key) instanceof List<?> l)) {
            throw new IllegalArgumentException("no " + key);
        }
        return l;
    }

    private static double num(Object o) {
        if (!(o instanceof Number n)) {
            throw new IllegalArgumentException("not a number: " + o);
        }
        return n.doubleValue();
    }

    private static double[] vec(Object o) {
        List<?> l = (List<?>) o;
        return new double[] {num(l.get(0)), num(l.get(1)), num(l.get(2))};
    }
}
