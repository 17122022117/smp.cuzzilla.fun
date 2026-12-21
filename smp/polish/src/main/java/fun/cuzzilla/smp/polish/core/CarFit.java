package fun.cuzzilla.smp.polish.core;

import fun.cuzzilla.smp.cars.physics.CarSpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Puts a car's tuned driving numbers (cars/physics Cars, docs/CARS-PLAN.md § The launch cars) on its real shape from the
 * private geometry file (tools/cars_pack.py): wheel positions and radii, body boxes, seats, paints. The engine, gearing,
 * grip and mass stay the tuned ones, scaled where the shape changes what they do at the road (wheel radius), so a car
 * drives as the table says and collides where it is drawn.
 *
 * Frame: the pack's (x left, y up, z forward, origin at the rear axle's hub height), so {@code spec.com*} is the pack's
 * model origin → centre of mass, which is what the client needs to place the model.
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
     */
    public record Fitted(CarSpec spec, double[][] seats, double ground, String display, List<Paint> paints) {
    }

    /** STOPGAP until the core's standstill friction is stable for it (then drop this, keep the test): the most a tyre's sideways hold may turn the car, against how much it slides it (1.6 shivers, 0.8 still does). */
    private static final double MOST_ROLL = 0.6;
    /** Never higher than this over the ground (a model with no floor box). */
    private static final double MOST_CLEARANCE = 0.6;

    /** @param g one car's entry in the geometry file (parsed JSON) */
    public static Fitted fit(CarSpec base, Map<String, ?> g) {
        CarSpec s = CarSpec.decode(base.encode());
        // ---- wheels: front-most axle first, the left one (x > 0) first; a dual pair is one wheel with two tyres
        Map<Integer, double[][]> axles = new java.util.TreeMap<>();
        for (Object o : list(g, "wheels")) {
            Map<?, ?> w = (Map<?, ?>) o;
            double[] pos = vec(w.get("pos"));
            double[] acc = axles.computeIfAbsent((int) num(w.get("axle")), k -> new double[2][6])[pos[0] > 0 ? 0 : 1];
            acc[0] += pos[0];
            acc[1] += pos[1];
            acc[2] += pos[2];
            acc[3] += num(w.get("radius"));
            acc[4] += 1;
            acc[5] = Boolean.TRUE.equals(w.get("steers")) ? 1 : 0;
        }
        if (axles.size() * 2 != s.wheels.length) {
            throw new IllegalArgumentException(base.id + ": " + axles.size() + " axles, the tuning has " + s.wheels.length / 2);
        }
        CarSpec.Wheel[] was = base.wheels, now = new CarSpec.Wheel[was.length];
        double[][] hubs = new double[was.length][];
        double ground = 0;
        int i = 0;
        for (double[][] pair : axles.values()) {
            for (double[] a : pair) {
                if (a[4] == 0) {
                    throw new IllegalArgumentException(base.id + ": an axle with a wheel on one side only");
                }
                double[] h = {a[0] / a[4], a[1] / a[4], a[2] / a[4], a[3] / a[4], a[4]};
                hubs[i++] = h;
                ground += (h[1] - h[3]) / was.length;
            }
        }
        // ---- the centre of mass: as high over the road, and the same share of the way to the front axle, as tuned
        int last = was.length - 1;
        double share = (0 - was[last].z) / (was[0].z - was[last].z);
        s.comX = 0;
        s.comY = ground + base.comY;
        s.comZ = hubs[last][2] + share * (hubs[0][2] - hubs[last][2]);
        double scale = hubs[last][3] / was[last].radius;
        for (int k = 0; k < now.length; k++) {
            CarSpec.Wheel o = was[k], n = new CarSpec.Wheel();
            double[] h = hubs[k];
            n.radius = h[3];
            n.x = h[0];
            n.y = h[1] - s.comY + (o.y + base.comY - o.radius);     // the same spring, on the real hub height
            n.z = h[2] - s.comZ;
            n.steer = o.steer;
            n.drive = o.drive;
            n.handbrake = o.handbrake;
            n.brakeNm = o.brakeNm * h[3] / o.radius;
            n.inertia = o.inertia * (h[3] / o.radius) * (h[3] / o.radius);
            n.restLength = o.restLength;
            n.spring = o.spring;
            n.damper = o.damper;
            n.maxCompression = o.maxCompression;
            n.tyres = (int) h[4];
            now[k] = n;
        }
        s.wheels = now;
        s.finalDrive = base.finalDrive * scale;                     // the same pull and road speed per rev on bigger wheels
        s.handbrakeNm = base.handbrakeNm * scale;
        // ---- the body
        double tuned = Double.POSITIVE_INFINITY;
        for (int b = 0; b < base.body.length; b += 6) {
            tuned = Math.min(tuned, base.body[b + 1] + base.comY);
        }
        s.body = body(boxes(g), hubs, s, ground, tuned);
        s.inertiaX = s.inertiaY = s.inertiaZ = 0;                   // derived again from the real body
        s.finish();
        // The body boxes of a small open car (the quad) leave out its wheels and its rider, so the derived roll inertia
        // is far too low: standing still, each tyre's sideways hold then rolls the car more than it stops it and the car
        // shivers forever (never sleeps). Keep the roll the hold causes well under the slide it stops.
        double arm = s.comY - ground - s.rollCenterHeight;
        s.inertiaZ = Math.max(s.inertiaZ, s.mass * arm * arm / MOST_ROLL);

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
            throw new IllegalArgumentException(base.id + ": no seats");
        }
        List<Paint> paints = new ArrayList<>();
        for (Object o : g.get("paints") instanceof List<?> l ? l : List.of()) {
            Map<?, ?> p = (Map<?, ?>) o;
            double[] c = vec(p.get("rgb"));
            paints.add(new Paint(String.valueOf(p.get("paint")), (int) c[0], (int) c[1], (int) c[2]));
        }
        Object display = g.get("display") != null ? g.get("display") : g.get("name");
        return new Fitted(s, seats.toArray(new double[0][]), ground, display == null ? null : display.toString(), List.copyOf(paints));
    }

    /** The model's solid boxes, {min xyz, max xyz}: not the ones that move while driving (steering wheel, needles). */
    private static List<double[]> boxes(Map<String, ?> g) {
        List<double[]> out = new ArrayList<>();
        for (Object o : list(g, "collisions")) {
            Map<?, ?> c = (Map<?, ?>) o;
            if (Boolean.TRUE.equals(c.get("animated"))) {
                continue;
            }
            for (Object b : (List<?>) c.get("boxes")) {
                double[] lo = vec(((Map<?, ?>) b).get("min")), hi = vec(((Map<?, ?>) b).get("max"));
                out.add(new double[] {lo[0], lo[1], lo[2], hi[0], hi[1], hi[2]});
            }
        }
        if (out.isEmpty()) {
            throw new IllegalArgumentException("no body boxes");
        }
        return out;
    }

    private static final double STEP = 0.25;

    /**
     * Four boxes about the centre of mass: the hull between the axles down to the floor, nose and tail with their
     * bumpers higher (a slab step passes under them), and the cabin. Where the cabin starts and ends is read off the
     * height profile of the model's own boxes: the split into "low" and "high" that covers it with the least air.
     */
    private static double[] body(List<double[]> boxes, double[][] hubs, CarSpec s, double ground, double tunedClearance) {
        double x = 0, floor = Double.POSITIVE_INFINITY, back = Double.POSITIVE_INFINITY, front = Double.NEGATIVE_INFINITY;
        for (double[] b : boxes) {
            x = Math.max(x, Math.max(-b[0], b[3]));
            floor = Math.min(floor, b[1]);
            back = Math.min(back, b[2]);
            front = Math.max(front, b[5]);
        }
        double frontHub = hubs[0][2], rearHub = hubs[hubs.length - 1][2];
        for (double[] h : hubs) {
            x = Math.max(x, Math.abs(h[0]));
        }
        back = Math.min(back, rearHub - 0.05);
        front = Math.max(front, frontHub + 0.05);
        double clearance = Math.max(tunedClearance, Math.min(MOST_CLEARANCE, floor - ground));
        int n = (int) Math.ceil((front - back) / STEP);
        double[] top = new double[n], wide = new double[n];
        Arrays.fill(top, Double.NEGATIVE_INFINITY);
        for (double[] b : boxes) {
            for (int k = 0; k < n; k++) {
                double z0 = back + k * STEP, z1 = z0 + STEP;
                if (b[5] > z0 + 1e-6 && b[2] < z1 - 1e-6 && b[4] >= top[k] - 1e-9) {
                    wide[k] = b[4] > top[k] + 1e-9 ? 0 : wide[k];
                    top[k] = b[4];
                    wide[k] = Math.max(wide[k], Math.max(-b[0], b[3]));
                }
            }
        }
        double low = ground + clearance + 0.1;
        for (int k = 0; k < n; k++) {
            top[k] = Math.max(top[k], low);
        }
        int from = 0, to = n;
        double best = Double.POSITIVE_INFINITY, belt = 0, roof = 0;
        for (int a = 0; a < n; a++) {
            for (int b = a + 1; b <= n; b++) {
                double in = low, out = low;
                for (int k = 0; k < n; k++) {
                    if (k >= a && k < b) {
                        in = Math.max(in, top[k]);
                    } else {
                        out = Math.max(out, top[k]);
                    }
                }
                double air = (b - a) * in + (n - (b - a)) * out;
                if (in >= out && air < best - 1e-9) {
                    best = air;
                    from = a;
                    to = b;
                    belt = out;
                    roof = in;
                }
            }
        }
        double cabin = 0;
        for (int k = from; k < to; k++) {
            cabin = Math.max(cabin, wide[k]);
        }
        double belly = ground + clearance, bumper = Math.min(ground + Math.max(clearance + 0.25, 0.55), belt - 0.05);
        List<Double> out = new ArrayList<>();
        add(out, s, x, belly, rearHub, belt, frontHub);
        add(out, s, x, bumper, frontHub, belt, front);
        add(out, s, x, bumper, back, belt, rearHub);
        if (roof > belt + 0.05) {
            add(out, s, cabin > 0 ? cabin : x, belt, back + from * STEP, roof, Math.min(front, back + to * STEP));
        }
        return out.stream().mapToDouble(Double::doubleValue).toArray();
    }

    private static void add(List<Double> out, CarSpec s, double x, double y0, double z0, double y1, double z1) {
        for (double v : new double[] {-x, y0 - s.comY, z0 - s.comZ, x, y1 - s.comY, z1 - s.comZ}) {
            out.add(v);
        }
    }

    /** Every car of a geometry file by id; one bad entry never takes the others down (its error is in {@code errors}). */
    public static Map<String, Fitted> all(Map<String, ?> file, java.util.function.Function<String, CarSpec> tuned, Map<String, String> errors) {
        Map<String, Fitted> out = new LinkedHashMap<>();
        if (!(file.get("cars") instanceof Map<?, ?> cars) || num(file.get("format")) != 1) {
            errors.put("file", "not a cars geometry file (format 1)");
            return out;
        }
        for (Map.Entry<?, ?> e : cars.entrySet()) {
            String id = String.valueOf(e.getKey());
            try {
                @SuppressWarnings("unchecked") Map<String, ?> g = (Map<String, ?>) e.getValue();
                out.put(id, fit(tuned.apply(id), g));
            } catch (RuntimeException ex) {
                errors.put(id, String.valueOf(ex.getMessage() == null ? ex : ex.getMessage()));
            }
        }
        return out;
    }

    private static List<?> list(Map<String, ?> g, String key) {
        if (g.get(key) instanceof List<?> l) {
            return l;
        }
        throw new IllegalArgumentException("no " + key);
    }

    private static double num(Object o) {
        if (o instanceof Number n) {
            return n.doubleValue();
        }
        throw new IllegalArgumentException("not a number: " + o);
    }

    private static double[] vec(Object o) {
        if (!(o instanceof List<?> l) || l.size() != 3) {
            throw new IllegalArgumentException("not a vector: " + o);
        }
        return new double[] {num(l.get(0)), num(l.get(1)), num(l.get(2))};
    }
}
