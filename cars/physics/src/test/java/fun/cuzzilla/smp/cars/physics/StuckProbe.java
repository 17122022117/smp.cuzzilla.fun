package fun.cuzzilla.smp.cars.physics;

import java.util.Locale;

/**
 * A lab tool, not a test: the ravine drops of {@link CarsTest} (nose down into a trench its own length wide) from many
 * heights instead of three. Those three can miss or hit a bad spot by luck when anything about a car changes; the rates
 * here show whether the push-out between two walls got better or worse. Run with the test classes on the class path:
 * {@code java fun.cuzzilla.smp.cars.physics.StuckProbe [car ...]} (default quad longhauler), each with today's box and,
 * for comparison, as it was before the gearbox ({@link CarGeometry#classic}). Counted: cars not asleep after 12 s, asleep only
 * after 8 s, and, from 2 s on, ticks with the body more than 0.05 block inside a block (the bounds of CarsTest).
 */
final class StuckProbe {
    private StuckProbe() {}

    public static void main(String[] args) {
        for (String id : args.length > 0 ? args : new String[] {"quad", "longhauler"}) {
            for (boolean classic : new boolean[] {true, false}) {
                CarSpec spec = classic ? CarGeometry.classic(Cars.spec(id)) : Cars.spec(id);
                int runs = 0, never = 0, late = 0, deep = 0, longest = 0;
                double worst = 0;
                for (int base : new int[] {3, 10, 30}) {
                    for (int k = 0; k < 150; k++) {
                        for (int roll : new int[] {0, 90}) {
                            double[] r = drop(spec, base + k * 0.047, roll);
                            runs++;
                            if (r[0] < 0) never++;
                            else if (r[0] > 8) late++;
                            if (r[1] > 0.05) {
                                deep++;
                                System.out.printf(Locale.ROOT, "    %s from %.3f, roll %d: %.3f deep, %.0f ticks%n", id, base + k * 0.047, roll, r[1], r[2]);
                            }
                            worst = Math.max(worst, r[1]);
                            longest = Math.max(longest, (int) r[2]);
                        }
                    }
                }
                System.out.printf(Locale.ROOT, "%-16s %-7s %d drops: never asleep %d, only after 8 s %d, over 0.05 deep %d (worst %.3f, longest %d ticks)%n",
                        id, classic ? "before" : "now", runs, never, late, deep, worst, longest);
            }
        }
    }

    /** {asleep after s (-1: never), deepest from 2 s on, most ticks in a row over 0.05} */
    static double[] drop(CarSpec spec, double height, int roll) {
        double z0 = 1e9, z1 = -1e9;
        for (int b = 0; b < spec.body.length; b += 6) {
            z0 = Math.min(z0, spec.body[b + 2]);
            z1 = Math.max(z1, spec.body[b + 5]);
        }
        double len = z1 - z0;
        int wedge = Math.max(1, (int) Math.floor(len - 0.3));
        Rig r = new Rig(spec, CarsTest.trench(-20, 20, 10, 9 + wedge, 12), new Vec3(0.5, 0, 0.5), 0);
        r.s.setRotation(Quat.axisAngle(Vec3.LEFT, Math.toRadians(80)).mul(Quat.axisAngle(Vec3.FORWARD, Math.toRadians(roll))));
        r.s.setPosition(new Vec3(0.5, height + len / 2 + 0.5, 10 + wedge / 2.0));
        r.s.occupied = r.s.running = false;
        double deepest = 0;
        int row = 0, longest = 0;
        for (int t = 0; t < 240; t++) {
            r.sim.tick(r.s, CarInput.NONE, r.world);
            if (t >= 40) {
                double d = r.penetration();
                deepest = Math.max(deepest, d);
                row = d > 0.05 ? row + 1 : 0;
                longest = Math.max(longest, row);
            }
            if (r.s.asleep) return new double[] {(t + 1) / 20.0, deepest, longest};
        }
        return new double[] {-1, deepest, longest};
    }
}
