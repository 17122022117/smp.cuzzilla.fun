package fun.cuzzilla.smp.cars.physics;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * The car sheets' lean probe (client/test/qol/test_car_sheets.py test_lean): every car's physics (the real specs with
 * the pack's geometry, CarGeometry.forCar) in a steady 8 m/s² corner at 50 km/h and in a hard stop from 50 km/h: roll
 * (right +), pitch (nose down +) and each wheel's suspension travel from rest, as JSON. Arg: smp/private/cars-geometry.json.
 */
public final class LeanProbe {
    static double[] rp(CarState s) {
        Quat q = s.rotation();
        Vec3 f = q.rotate(Vec3.FORWARD), r = q.rotate(Vec3.RIGHT);
        return new double[] {Math.toDegrees(Math.asin(-r.y)), Math.toDegrees(Math.asin(-f.y))};   // roll right +, pitch nose down +
    }

    static double fwd(CarState s) { return s.velocity().dot(s.rotation().rotate(Vec3.FORWARD)); }

    static String travel(CarSpec spec, CarState s, double[] rest) {
        StringBuilder b = new StringBuilder("[");
        for (int i = 0; i < spec.wheelCount(); i++) {
            CarSpec.Wheel w = spec.wheels[i];
            b.append(i == 0 ? "" : ",").append(String.format(java.util.Locale.ROOT, "[%.4f,%.4f,%.5f]", w.x, w.z, s.compression[i] - rest[i]));
        }
        return b.append(']').toString();
    }

    @SuppressWarnings("unchecked")
    public static void main(String[] a) throws Exception {
        Map<String, ?> pack = (Map<String, ?>) ((Map<String, ?>) Json.parse(Files.readString(Path.of(a[0])))).get("cars");
        double target = 50 / 3.6, lat = 8;
        StringBuilder out = new StringBuilder("{");
        boolean first = true;
        for (String id : Cars.IDS) {
            CarSpec spec = CarGeometry.forCar(id, (Map<String, ?>) pack.get(id));
            CarSim sim = new CarSim(spec, Surfaces.standard());
            World world = new GridWorld(Surfaces.ROAD);
            CarState s = CarState.spawn(spec, new Vec3(0.5, 0, 0.5), 0, spec.fuelCapacity);
            for (int t = 0; t < 100; t++) sim.tick(s, CarInput.NONE, world);
            double[] rest = s.compression.clone();
            double[] rest0 = rp(s);
            // up to speed, straight
            for (int t = 0; t < 1200 && fwd(s) < target; t++) sim.tick(s, CarInput.of(1, 0, 0, false), world);
            // steady corner (to the right): steer and throttle held by feedback until lateral = 8 b/s² at 50 km/h
            double steer = 0.1, sumR = 0, sumP = 0, sumLat = 0, sumV = 0;
            int n = 0;
            double[] trav = new double[spec.wheelCount()];
            for (int t = 0; t < 600; t++) {
                double v = fwd(s), lnow = v * Math.abs(s.wy);
                steer = Math.max(-1, Math.min(1, steer + 0.002 * (lat - lnow)));
                double thr = Math.max(0, Math.min(1, 0.3 + 0.5 * (target - v)));
                sim.tick(s, CarInput.of(thr, v > target + 0.5 ? 0.2 : 0, steer, false), world);
                if (t >= 500) {
                    double[] x = rp(s);
                    sumR += x[0]; sumP += x[1]; sumLat += lnow; sumV += v; n++;
                    for (int i = 0; i < trav.length; i++) trav[i] += s.compression[i] - rest[i];
                }
            }
            StringBuilder tc = new StringBuilder("[");
            for (int i = 0; i < trav.length; i++) {
                tc.append(i == 0 ? "" : ",").append(String.format(java.util.Locale.ROOT, "[%.4f,%.4f,%.5f]", spec.wheels[i].x, spec.wheels[i].z, trav[i] / n));
            }
            tc.append(']');
            String corner = String.format(java.util.Locale.ROOT, "{\"speed\":%.3f,\"lateral\":%.3f,\"yawRight\":%s,\"steer\":%.3f,\"roll\":%.3f,\"pitch\":%.3f,\"travel\":%s}",
                sumV / n, sumLat / n, s.wy < 0, steer, sumR / n - rest0[0], sumP / n - rest0[1], tc);
            // hard stop from 50 km/h, straight
            CarState b = CarState.spawn(spec, new Vec3(0.5, 0, 0.5), 0, spec.fuelCapacity);
            for (int t = 0; t < 100; t++) sim.tick(b, CarInput.NONE, world);
            for (int t = 0; t < 1200 && fwd(b) < target; t++) sim.tick(b, CarInput.of(1, 0, 0, false), world);
            double v0 = fwd(b), peakP = 0, peakAt = 0, decelAt = 0;
            String travAt = travel(spec, b, rest);
            int ticks = 0;
            double last = v0;
            for (int t = 0; t < 400 && fwd(b) > 0.05; t++, ticks++) {
                sim.tick(b, CarInput.of(0, 1, 0, false), world);
                double[] x = rp(b);
                double v = fwd(b);
                if (x[1] - rest0[1] > peakP) {
                    peakP = x[1] - rest0[1];
                    peakAt = v;
                    decelAt = (last - v) * 20;
                    travAt = travel(spec, b, rest);
                }
                last = v;
            }
            String stop = String.format(java.util.Locale.ROOT, "{\"from\":%.3f,\"ticks\":%d,\"decel\":%.3f,\"peakPitch\":%.3f,\"atSpeed\":%.3f,\"decelAtPeak\":%.3f,\"travel\":%s}",
                v0, ticks, v0 / (ticks / 20.0), peakP, peakAt, decelAt, travAt);
            out.append(first ? "" : ",").append('"').append(id).append("\":{\"corner\":").append(corner).append(",\"stop\":").append(stop).append('}');
            first = false;
        }
        System.out.println(out.append('}'));
    }
}
