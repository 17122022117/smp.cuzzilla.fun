package fun.cuzzilla.smp.cars.net;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/**
 * A group of four pushing against a wall (docs/CARS-PLAN.md § Physics, "Physics items found from the netcode side" 1):
 * car 2 faces car 1 with a wall behind it, cars 3 and 4 behind car 1, all four flat out from 2 s to 8 s, run to 12 s,
 * no network. For every pack car as car 2 among every pack car (and the tier-2 sedan): how far any car's ride height
 * leaves its rest height. Car-car and car-wall contacts solved together ({@code Push.JOINT} rounds) and a push-out that
 * never moves a car into terrain: at most 0.15 block for every pair, and no pair noticeably worse than before
 * (f4ca41eb, one round: {@link #BEFORE}): never more than 0.025 above it, never above 0.10 where it is above it.
 */
class GroupWedgeTest {
    static final String[] IDS = {"sedan", "cagouille", "crocodile", "diplomat", "diplomat_estate", "highwayman", "hippo",
            "longhauler", "prospector", "quad", "thunderclap", "vandal"};
    /** The worst ride-height change (blocks) on f4ca41eb: row = car 2, column = cars 1, 3 and 4. */
    static final double[][] BEFORE = {
            {0.046, 0.052, 0.067, 0.067, 0.071, 0.065, 0.055, 2.336, 1.286, 0.055, 0.076, 0.052},
            {0.028, 0.064, 0.087, 0.043, 0.060, 0.084, 0.062, 0.209, 0.117, 0.017, 0.105, 0.042},
            {0.017, 0.027, 0.031, 0.030, 1.066, 0.030, 0.048, 2.516, 0.049, 0.029, 0.056, 0.034},
            {0.052, 0.401, 0.093, 0.015, 0.045, 0.024, 0.077, 0.236, 0.157, 0.018, 0.163, 0.030},
            {0.030, 0.042, 0.092, 0.010, 0.013, 0.030, 0.070, 0.183, 0.124, 0.019, 0.111, 0.030},
            {0.050, 0.067, 0.087, 0.073, 0.081, 0.020, 0.070, 0.249, 0.123, 0.018, 0.107, 0.062},
            {0.015, 0.032, 0.132, 0.029, 0.075, 0.035, 0.018, 3.011, 0.056, 0.019, 0.094, 0.041},
            {0.014, 0.030, 0.021, 0.037, 0.030, 0.039, 0.011, 0.015, 0.017, 0.145, 0.016, 0.043},
            {1.231, 0.267, 0.040, 0.249, 1.352, 0.187, 1.370, 0.871, 0.050, 0.092, 0.055, 0.105},
            {0.350, 1.694, 0.432, 0.295, 1.621, 1.455, 0.383, 0.575, 0.685, 0.970, 1.725, 1.457},
            {0.023, 0.025, 0.048, 0.024, 0.209, 0.024, 0.043, 0.150, 0.060, 0.025, 0.038, 0.037},
            {0.030, 0.037, 0.092, 0.077, 0.082, 0.053, 0.071, 0.306, 0.154, 0.019, 0.142, 0.021}
    };

    @Test void aGroupOfFourAgainstAWallKeepsEveryCarOnItsWheels() {
        Assumptions.assumeTrue(RealPack.present(), "no private geometry: skipped");
        List<String> bad = new ArrayList<>();
        StringBuilder out = new StringBuilder();
        double deepest = 0;
        for (int x = 0; x < IDS.length; x++) {
            out.append(String.format("WEDGE %-16s", IDS[x]));
            for (int y = 0; y < IDS.length; y++) {
                double[] r = run(new String[] {IDS[y], IDS[x], IDS[y], IDS[y]});
                out.append(String.format(" %5.3f", r[0]));
                deepest = Math.max(deepest, r[1]);
                String what = IDS[x] + " among " + IDS[y];
                if (r[0] > 0.15) bad.add(what + String.format(": %.3f block", r[0]));
                if (r[0] > BEFORE[x][y] + 0.025 || r[0] > BEFORE[x][y] && r[0] > 0.10)
                    bad.add(what + String.format(": %.3f, was %.3f", r[0], BEFORE[x][y]));
            }
            out.append('\n');
        }
        System.out.print(out);
        System.out.printf("WEDGE deepest any car went into terrain: %.4f block%n", deepest);
        assertTrue(deepest < 0.05, "a car pushed into the wall: " + deepest);
        assertTrue(bad.isEmpty(), "ride heights: " + bad);
    }

    /** {worst |height - rest| of any car after 1.9 s, deepest any car's body went into terrain} */
    static double[] run(String[] ids) {
        fun.cuzzilla.smp.cars.physics.CarSpec[] ps = new fun.cuzzilla.smp.cars.physics.CarSpec[4];
        CarSpec[] ns = new CarSpec[4];
        double[] nose = new double[4], tail = new double[4];
        for (int i = 0; i < 4; i++) {
            ps[i] = ids[i].equals("sedan") ? fun.cuzzilla.smp.cars.physics.CarSpec.tier(2) : RealPack.spec(ids[i]);
            ns[i] = PhysCar.netSpec(ps[i]);
            nose[i] = ns[i].hz + ns[i].cz;
            tail[i] = ns[i].hz - ns[i].cz;
        }
        double z2 = nose[0] + nose[1] + 0.1;
        double z3 = -(tail[0] + nose[2] + 0.1), z4 = z3 - (tail[2] + nose[3] + 0.1);
        Bench.World w = new Bench.World();
        double face = Math.ceil(z2 + tail[1] + 0.3);
        w.wall(-6, face, 6, face + 2);
        PhysCar[] c = {Bench.car(w, ps[0], 0, 0, 0), Bench.car(w, ps[1], 0, z2, Math.PI), Bench.car(w, ps[2], 0, z3, 0),
                Bench.car(w, ps[3], 0, z4, 0)};
        for (PhysCar p : c) p.engine(true);
        Push push = new Push();
        double[] rest = new double[4];
        double worst = 0, deepest = 0;
        int full = CarInput.pack(1, 0, 0, 0);
        for (int i = 1; i <= 12 * Net.STEP_HZ; i++) {
            double t = i / (double) Net.STEP_HZ;
            int in = t >= 2 && t <= 8 ? full : 0;
            push.step(c, ns, new int[] {in, in, in, in}, 4, in);
            if (i == (int) (1.9 * Net.STEP_HZ)) for (int k = 0; k < 4; k++) rest[k] = c[k].state().py;
            if (t > 1.9) for (int k = 0; k < 4; k++) worst = Math.max(worst, Math.abs(c[k].state().py - rest[k]));
            if (i % 12 == 0) for (int k = 0; k < 4; k++) deepest = Math.max(deepest, c[k].terrainDepth());
        }
        return new double[] {worst, deepest};
    }
}
