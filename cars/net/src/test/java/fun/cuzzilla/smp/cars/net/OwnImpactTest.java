package fun.cuzzilla.smp.cars.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The driver's own crash, for the crash sound: {@link CarClient#takeOwnImpact} / {@link Predictor#takeImpact}. The
 * core's CarState.impact is cleared at every 20 Hz tick, so a frame that reads it can miss a hit; and a correction runs
 * the steps of a crash again. Here every hit is told once.
 */
class OwnImpactTest {
    /** A sedan floored from rest into a wall 14 blocks ahead; frames every {@code frame} s; a correction from 0.4 s before the hit arrives 0.25 s after it (or never). */
    private static List<double[]> crash(double frame, boolean corrected, double[] hitAt) {
        Bench.World world = new Bench.World().wall(-6, 14, 6, 16);
        PhysCar start = Bench.car(world, 0, 0, 0);
        start.engine(true);
        byte[] exact = start.save();
        PhysCar sim = Bench.client(world, Bench.sedan(), exact);
        Predictor p = new Predictor(1, 1, sim, PhysCar.netSpec(Bench.sedan()), 0, 0, exact);
        List<double[]> told = new ArrayList<>();
        List<Object[]> past = new ArrayList<>();             // {seq, exact} of every frame
        double[] n = new double[3];
        boolean sent = false;
        for (double t = 0; t < 6; t += frame) {
            p.advance(t, CarInput.pack(1, 0, 0, 0));
            p.poll();
            double h = p.takeImpact(n);
            if (h > 0) {
                told.add(new double[] {t, h, n[0], n[1], n[2]});
                if (hitAt[0] == 0) {
                    hitAt[0] = t;
                }
            }
            past.add(new Object[] {p.state().seq, sim.save(), t});
            if (corrected && !sent && hitAt[0] > 0 && t >= hitAt[0] + 0.25) {
                sent = true;
                Object[] from = null;
                for (Object[] o : past) {
                    if ((double) o[2] <= hitAt[0] - 0.4) {
                        from = o;
                    }
                }
                CarCodec.Correct c = new CarCodec.Correct();
                Wire.In in = new Wire.In(CarCodec.correct(1, 1, 1, Net.WHY_MOTION, (int) from[0], (byte[]) from[1]));
                in.u8();
                CarCodec.readCorrect(in, c);
                int before = p.replayedSteps;
                p.correct(c);
                assertTrue(p.replayedSteps - before >= 60, "the steps of the crash were run again: " + (p.replayedSteps - before));
            }
        }
        assertEquals(corrected, sent);
        return told;
    }

    @Test void aCrashIsToldOnceAtAnyFrameRateAndNotAgainWhenACorrectionRunsItAgain() {
        for (double frame : new double[] {1 / 120.0, 1 / 60.0, 1 / 20.0, 1 / 8.0}) {
            double[] at = new double[1], at2 = new double[1];
            List<double[]> plain = crash(frame, false, at), again = crash(frame, true, at2);
            String what = "a frame every " + frame + " s";
            assertTrue(!plain.isEmpty(), what + ": the crash is told");
            double[] first = plain.get(0);
            assertTrue(first[1] > 5, what + ": at its closing speed (about 12 m/s): " + first[1]);
            assertTrue(first[4] < -0.9, what + ": the wall pushed back along -z: " + first[2] + " " + first[3] + " " + first[4]);
            int hard = 0, hardAgain = 0;
            for (double[] h : plain) {
                hard += h[1] > first[1] * 0.5 ? 1 : 0;
            }
            for (double[] h : again) {
                hardAgain += h[1] > first[1] * 0.5 ? 1 : 0;
            }
            assertEquals(1, hard, what + ": once");
            assertEquals(1, hardAgain, what + ": once, with its steps run again by a correction");
            assertEquals(first[1], again.get(0)[1], 1e-9, what + ": the same hit");
        }
    }

    @Test void nothingIsToldWithoutACarToDrive() {
        double[] n = {1, 2, 3};
        assertEquals(0, new CarClient(new Bench.World()).takeOwnImpact(n));
        assertEquals(0, n[0] + n[1] + n[2]);
    }
}
