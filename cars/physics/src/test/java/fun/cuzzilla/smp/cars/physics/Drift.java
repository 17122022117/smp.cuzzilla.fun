package fun.cuzzilla.smp.cars.physics;
public class Drift {
    public static void main(String[] a) {
        CarSpec spec = CarSpec.sedan(); spec.tcsSlip = 0;
        Rig r = new Rig(spec, new GridWorld(Surfaces.ROAD), new Vec3(0.5, 0, 0.5), 0);
        r.until(400, t -> Rig.throttle(1), s -> s.speed() >= 16);
        r.run(Integer.parseInt(a[0]), CarInput.of(0.3, 0, 0.7, true));
        for (int t = 0; t < 100; t++) {
            double ang = r.driftAngle();
            Vec3 f = r.fwd(), v = r.s.velocity();
            double side = f.x * v.z - f.z * v.x;
            double steer = Math.max(-1, Math.min(1, Math.signum(side) * (ang - 10) / 25));
            double thr = Math.max(0.1, Math.min(0.8, 0.35 + (28 - ang) / 40));
            r.run(1, CarInput.of(thr, 0, steer, false));
            if (t % 5 == 0) System.out.printf("t=%d angle=%.1f side=%.2f steer=%.2f thr=%.2f v=%.1f yawrate=%.2f slipR=%.1f%n", t, ang, side, steer, thr, r.s.speed(), r.s.wy, r.s.slip[2]);
        }
    }
}
