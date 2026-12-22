package fun.cuzzilla.smp.cars.physics;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Lays a car's real geometry from the pack over its tuned spec. The input is one entry of the private geometry file's
 * "cars" map (worker B, docs/CARS-PLAN.md § Private geometry), already parsed into plain Map/List/Number/Boolean/String.
 * Pack frame: blocks, +x left, +y up, +z forward, origin = the rear axle's centre at hub height.
 *
 * <p>From the pack: mass; the wheels (hub positions, radii, which steer, steer ratio; a dual pair becomes one wheel
 * with tyres = 2 at the pair's mean position); the body's extent (bbox) and, where the pack's static collision boxes
 * describe the underside (4 or more boxes), its ground clearance. The packs have no usable shell for driving (their boxes are mostly interior and partial), so the
 * body is a hull of 4 boxes built from those real dimensions: the floor between the axles at the clearance, raised
 * overhangs (approach and departure angles), a cabin. From the tuned spec: everything else (engine, grip, drive layout,
 * centre of mass height above the ground and share of the wheelbase, suspension travel). Suspension rates follow the real mass. Then
 * {@link #calibrate} solves the torque scale for the car's 0→top target on the final body, so the survival pins hold
 * on the cars players drive. The result travels to clients as exact bits ({@link CarSpec#encode}).
 */
public final class CarGeometry {
    private CarGeometry() {}

    /** The spec players drive: the tuned spec for an id, the pack's geometry over it, calibrated. */
    public static CarSpec forCar(String id, Map<String, ?> pack) {
        return forCar(id, pack, Map.of());
    }

    /**
     * The one way a playable spec is built, on the server: the tuned spec, the pack's geometry over it (null: the
     * generic dimensions), then the config's overrides ({@link CarSpec#with}), then the power calibrated on the result
     * (unless the overrides set torqueScale themselves). Clients get the finished spec's exact bytes.
     */
    public static CarSpec forCar(String id, Map<String, ?> pack, Map<String, ?> overrides) {
        CarSpec s = Cars.raw(id);
        if (pack != null) s = apply(s, pack);
        if (!overrides.isEmpty()) s = s.with(overrides);
        return overrides.containsKey("torqueScale") ? s : calibrate(s, Cars.zeroToTop(id));
    }

    /** The geometry overlay alone (no calibration). */
    public static CarSpec apply(CarSpec base, Map<String, ?> car) {
        CarSpec s = CarSpec.decode(base.encode());              // an exact copy to modify
        double baseComH = base.comY - base.originHeight;         // centre of mass above the ground (tuned)
        double baseClear = Double.POSITIVE_INFINITY;
        for (int b = 1; b < base.body.length; b += 6) baseClear = Math.min(baseClear, base.body[b] + baseComH);
        if (car.containsKey("mass")) s.mass = num(car.get("mass"));
        if (list(car.get("seats")) != null && !list(car.get("seats")).isEmpty()) s.seats = list(car.get("seats")).size();
        if (car.containsKey("max_steering_angle") && car.get("max_steering_angle") instanceof Number)
            s.maxSteerTan = StrictMath.tan(StrictMath.toRadians(num(car.get("max_steering_angle"))));

        // --- wheels
        List<?> raw = list(car.get("wheels"));
        if (raw == null || raw.isEmpty()) throw new IllegalArgumentException("no wheels");
        List<double[]> hubs = new ArrayList<>();          // x, y, z, radius, steer, axle, side (1 = left), count
        for (Object o : raw) {
            Map<String, ?> w = map(o);
            double[] p = vec(w.get("pos"));
            double axle = w.containsKey("axle") ? num(w.get("axle")) : p[2];
            double side = w.containsKey("side") ? ("left".equals(w.get("side")) ? 1 : 0) : (p[0] > 0 ? 1 : 0);
            double steer = bool(w.get("steers"))
                    ? (w.get("steer_ratio") instanceof Number && num(w.get("steer_ratio")) != 0 ? num(w.get("steer_ratio")) : 1)
                    : 0;
            double[] found = null;
            for (double[] h : hubs) if (h[5] == axle && h[6] == side) found = h;
            if (found == null) {
                hubs.add(new double[]{p[0], p[1], p[2], num(w.get("radius")), steer, axle, side, 1});
            } else {                                         // the other tyre of a dual pair: mean position
                double k = found[7];
                for (int a = 0; a < 3; a++) found[a] = (found[a] * k + p[a]) / (k + 1);
                found[7] = k + 1;
            }
        }
        // front to back, left before right: the order the anti-roll bars pair them in
        hubs.sort((a, b) -> a[5] != b[5] ? Double.compare(axleZ(hubs, b[5]), axleZ(hubs, a[5])) : Double.compare(b[6], a[6]));
        // left and right of an axle mirror each other about the centre line (the packs are off by a few cm here and
        // there; an asymmetric car would pull to one side and creep at rest)
        for (int i = 0; i + 1 < hubs.size(); i++) {
            double[] l = hubs.get(i), r = hubs.get(i + 1);
            if (l[5] != r[5]) continue;
            double x = (Math.abs(l[0]) + Math.abs(r[0])) / 2, y = (l[1] + r[1]) / 2, z = (l[2] + r[2]) / 2;
            l[0] = x; r[0] = M.neg(x);
            l[1] = r[1] = y;
            l[2] = r[2] = z;
            i++;
        }
        double ground = Double.POSITIVE_INFINITY, front = Double.NEGATIVE_INFINITY, rear = Double.POSITIVE_INFINITY;
        for (double[] h : hubs) {
            ground = Math.min(ground, h[1] - h[3]);
            front = Math.max(front, h[2]);
            rear = Math.min(rear, h[2]);
        }
        s.originHeight = M.neg(ground);                            // the pack origin sits this high above the ground
        // the centre of mass: on the centre line, the tuned height above the ground, and the tuned share of the
        // wheelbase from the rear axle (the weight split is a tuning: engine position, the quad's rider leaning in)
        double baseFront = Double.NEGATIVE_INFINITY, baseRear = Double.POSITIVE_INFINITY;
        for (CarSpec.Wheel w : base.wheels) {
            baseFront = Math.max(baseFront, w.z);
            baseRear = Math.min(baseRear, w.z);
        }
        double share = M.neg(baseRear) / (baseFront - baseRear);
        s.comX = 0;
        s.comY = ground + baseComH;
        s.comZ = rear + share * (front - rear);

        boolean frontDriven = false, rearDriven = false;
        for (CarSpec.Wheel w : base.wheels) {
            if (w.drive <= 0) continue;
            if (w.z > 0) frontDriven = true; else rearDriven = true;
        }
        int driven = 0;
        for (double[] h : hubs) if (axleZ(hubs, h[5]) == front ? frontDriven : rearDriven) driven++;
        CarSpec.Wheel protoF = base.wheels[0], protoR = base.wheels[base.wheels.length - 1];
        CarSpec.Wheel[] wheels = new CarSpec.Wheel[hubs.size()];
        double corner = s.mass * s.gravity / wheels.length, sag = 0.15;
        for (int i = 0; i < wheels.length; i++) {
            double[] h = hubs.get(i);
            boolean isFront = axleZ(hubs, h[5]) == front;
            CarSpec.Wheel from = isFront ? protoF : protoR;
            CarSpec.Wheel w = new CarSpec.Wheel();
            w.radius = h[3];
            w.tyres = (int) h[7];
            w.inertia = from.inertia * (h[3] / from.radius) * (h[3] / from.radius) * w.tyres / Math.max(1, from.tyres);
            w.spring = corner / sag;
            w.damper = 2 * 0.55 * Math.sqrt(w.spring * s.mass / wheels.length);
            w.restLength = from.restLength;
            w.maxCompression = from.maxCompression;
            w.brakeNm = from.brakeNm * s.mass / base.mass * base.wheels.length / wheels.length * (h[3] / from.radius);
            w.handbrake = !isFront;
            w.steer = h[4];
            w.drive = (isFront ? frontDriven : rearDriven) && driven > 0 ? 1.0 / driven : 0;
            // the mount sits so the hub is at its pack position with the car resting on its springs
            w.x = h[0] - s.comX;
            w.y = h[1] + w.restLength - sag - s.comY;
            w.z = h[2] - s.comZ;
            wheels[i] = w;
        }
        s.wheels = wheels;
        List<CarSpec.Axle> axles = new ArrayList<>();
        for (int i = 0; i + 1 < wheels.length; i++) {
            if (hubs.get(i)[5] != hubs.get(i + 1)[5]) continue;
            boolean isFront = axleZ(hubs, hubs.get(i)[5]) == front;
            CarSpec.Axle from = base.axles[isFront ? 0 : base.axles.length - 1];
            double scale = s.mass / base.mass * base.wheels.length / wheels.length;
            axles.add(new CarSpec.Axle(i, i + 1, from.antiRoll * scale, from.lsd * scale));
            i++;
        }
        s.axles = axles.toArray(new CarSpec.Axle[0]);

        // --- body: a hull from the real extent
        // the body without its road wheels (bbox_body: only what is drawn at rest) gives the hull's extent and roof;
        // the floor is the body shell's own underside (`floor`: how low its lowest 0.25 block² reaches, body object only:
        // no sump, axles or wheels hanging below the pan), so the clearance is the car's real one. Older geometry files
        // fall back to bbox_body's min, then to bbox + collisions
        Map<String, ?> body = map(car.get("bbox_body"));
        Map<String, ?> bbox = body != null ? body : map(car.get("bbox"));
        double[] lo = vec(bbox.get("min")), hi = vec(bbox.get("max"));
        double clear = baseClear;
        List<?> cols = list(car.get("collisions"));
        Object floor = car.get("floor");
        if (floor instanceof Number f) clear = f.doubleValue() - ground;
        else if (body != null) clear = Math.max(0.1, lo[1] - ground);
        else if (cols != null) {
            int n = 0;
            double low = Double.POSITIVE_INFINITY;
            for (Object o : cols) {
                Map<String, ?> col = map(o);
                if (bool(col.get("animated")) || col.get("moves_with") != null) continue;
                for (Object bo : list(col.get("boxes"))) {
                    Map<String, ?> b = map(bo);
                    double y = b.containsKey("min") ? vec(b.get("min"))[1] : vec(b.get("pos"))[1] - num(b.get("height")) / 2;
                    low = Math.min(low, y);
                    n++;
                }
            }
            if (n >= 4) clear = Math.max(0.1, low - ground);
        }
        double hw = Math.max(Math.abs(lo[0]), Math.abs(hi[0])) * 0.95;
        double roof = hi[1] - ground, bodyFront = hi[2], bodyBack = lo[2];
        double bumper = Math.max(clear + 0.25, 0.55), waist = clear + (roof - clear) * 0.5;
        double len = bodyFront - bodyBack;
        double cabBack = bodyBack + len * 0.12, cabFront = bodyBack + len * 0.62;
        // in the car frame: model − com, heights from the ground
        double gy = ground - s.comY;
        s.body = Cars.hull(hw, clear, bumper, waist, roof, rear, front, bodyBack, bodyFront, cabBack, cabFront,
                s.comX, ground - s.comY, s.comZ);
        s.inertiaX = s.inertiaY = s.inertiaZ = 0;                 // derived again from the new body
        // gearing: top speed in the upper gears for this wheel size
        s.finalDrive = base.finalDrive * wheels[wheels.length - 1].radius / protoR.radius;
        return s.finish();
    }

    /**
     * Solves the torque scale so the car reaches top speed − 1 on a flat road in its 0→top target (seconds): a
     * deterministic bisection on the simulation itself, so it holds on whatever body the car has. A car whose tyres
     * can't launch it that fast (traction-limited) gets the least power that comes within 3 % of its best time, never
     * the absurd power that more bisection would pile on (it would climb walls with it).
     */
    public static CarSpec calibrate(CarSpec spec, double zeroToTop) {
        // more power isn't always faster (a light car rears up, a loose one spins its wheels): scan upward first
        double[] scale = new double[24], time = new double[24];
        double best = 99;
        for (int k = 0; k < scale.length; k++) {
            scale[k] = k == 0 ? 0.1 : scale[k - 1] * 1.23;
            spec.torqueScale = scale[k];
            spec.fitStartGear();
            time[k] = zeroToTopSeconds(spec);
            best = Math.min(best, time[k]);
        }
        if (best >= 99) throw new IllegalArgumentException(spec.id + " never reaches its top speed");
        double goal = best > zeroToTop ? best * 1.03 : zeroToTop;
        int first = 0;
        while (time[first] > goal) first++;
        double lo = first == 0 ? 0.05 : scale[first - 1], hi = scale[first];
        for (int it = 0; it < 12; it++) {
            double mid = (lo + hi) / 2;
            spec.torqueScale = mid;
            spec.fitStartGear();
            if (zeroToTopSeconds(spec) > goal) lo = mid; else hi = mid;
        }
        spec.torqueScale = hi;
        spec.fitStartGear();
        return spec;
    }

    /** Seconds from a standstill to top speed − 1 on a flat road at full throttle (99 if never). */
    public static double zeroToTopSeconds(CarSpec spec) {
        CarSim sim = new CarSim(spec, Surfaces.standard());
        GridWorld flat = new GridWorld(Surfaces.ROAD);
        CarState s = CarState.spawn(spec, new Vec3(0.5, 0, 0.5), 0, spec.fuelCapacity);
        CarInput full = CarInput.of(1, 0, 0, false);
        for (int t = 1; t <= 20 * 30; t++) {
            sim.tick(s, full, flat);
            if (s.speed() >= spec.topSpeed - 1.0) return t / 20.0;
        }
        return 99;
    }

    private static double axleZ(List<double[]> hubs, double axle) {
        double z = 0;
        int n = 0;
        for (double[] h : hubs) if (h[5] == axle) { z += h[2]; n++; }
        return z / n;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, ?> map(Object o) { return o instanceof Map ? (Map<String, ?>) o : null; }

    private static List<?> list(Object o) { return o instanceof List ? (List<?>) o : null; }

    private static double num(Object o) {
        if (!(o instanceof Number)) throw new IllegalArgumentException("not a number: " + o);
        return ((Number) o).doubleValue();
    }

    private static boolean bool(Object o) { return o instanceof Boolean && (Boolean) o; }

    /** [x, y, z] from a list or a map {x, y, z}. */
    private static double[] vec(Object o) {
        if (o instanceof List) {
            List<?> l = (List<?>) o;
            return new double[]{num(l.get(0)), num(l.get(1)), num(l.get(2))};
        }
        Map<String, ?> m = map(o);
        if (m == null) throw new IllegalArgumentException("not a vector: " + o);
        return new double[]{num(m.get("x")), m.containsKey("y") ? num(m.get("y")) : 0, num(m.get("z"))};
    }
}
