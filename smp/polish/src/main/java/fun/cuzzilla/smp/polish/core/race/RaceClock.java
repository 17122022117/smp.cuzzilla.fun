package fun.cuzzilla.smp.polish.core.race;

/**
 * The one seam where a race car's own step becomes server time (docs/RACING-PLAN.md § Named limit: the timing clock):
 * every start, checkpoint, split, finish and penalty is judged in server view through here, never by a client-stated
 * time or a latency. The cars team's N6 brings {@code CarNet.serverMs(Body, int seq)} (the CarServer's own clock offset
 * for the car); until then {@link Anchored} anchors the car's steps to the server clock at one moment the server chose.
 */
public interface RaceClock {
    /** Server seconds at the end of car step {@code seq} (NaN before the clock knows the car). */
    double seconds(int seq);

    /** Steps per second of the cars' simulation (Net.STEP_HZ). */
    int STEP_HZ = 120;

    /**
     * Interim (named limit): step {@code seq} at server time {@code at}, the rest by the step rate. Anchored at the run's
     * first pose, and again at a race's GO from the server's current step of the car. A client that held back its sends
     * at the anchor shifts all its times by up to the clock rule's 1.5 s, until CarNet.serverMs lands.
     */
    final class Anchored implements RaceClock {
        private double offset = Double.NaN;

        public void anchor(int seq, double at) {
            offset = at - seq / (double) STEP_HZ;
        }

        public boolean anchored() {
            return !Double.isNaN(offset);
        }

        @Override
        public double seconds(int seq) {
            return seq / (double) STEP_HZ + offset;
        }
    }
}
