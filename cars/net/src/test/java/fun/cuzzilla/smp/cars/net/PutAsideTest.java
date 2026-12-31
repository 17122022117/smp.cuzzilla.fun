package fun.cuzzilla.smp.cars.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Another car's picture lies inside our own car from one step to the next (a joint simulation that ends with the two
 * touching: from then on the other car is a picture again): our car is put aside at once, and drawn easing there.
 */
class PutAsideTest {
    private static final double FRAME = 1 / 60.0;

    /** Rolls straight on; after 1 s a car of the same kind and speed is beside it, {@code deep} blocks inside. {biggest sideways move of the drawn car in a frame, of the simulated one, drawn at the end, simulated at the end} */
    private static double[] beside(double deep) {
        Bench.World world = new Bench.World();
        PhysCar start = Bench.car(world, 0, 0, 0);
        start.engine(true);
        CarView v = Bench.view(start);
        v.vz = 20;
        start.motion(v);
        byte[] exact = start.save();
        PhysCar sim = Bench.client(world, Bench.sedan(), exact);
        CarSpec spec = PhysCar.netSpec(Bench.sedan());
        Predictor p = new Predictor(1, 1, sim, spec, 0, 0, exact);
        CarView drawn = new CarView(), body = new CarView();
        double wasDrawn = 0, wasBody = 0, jump = 0, moved = 0;
        for (int f = 0; f < 180; f++) {
            double t = f * FRAME;
            if (f == 60) {
                CarView there = p.state().copy();
                there.px += 2 * spec.hx - deep;
                there.seq = 0;
                RemoteCar other = new RemoteCar(2, spec, there, 0, t - FRAME);
                p.others(List.of(other));
            }
            if (f == 63) {
                p.others(null);                          // (it drives off: only the one push counts)
            }
            p.advance(t, 0);
            p.poll();
            p.view(drawn);
            p.bodyNow(body);
            if (f > 1) {
                jump = Math.max(jump, Math.abs(drawn.px - wasDrawn));
                moved = Math.max(moved, Math.abs(body.px - wasBody));
            }
            wasDrawn = drawn.px;
            wasBody = body.px;
        }
        return new double[] {jump, moved, wasDrawn, wasBody};
    }

    @Test void ourCarIsDrawnEasingToWhereItIsPut() {
        double[] r = beside(0.5);
        assertTrue(r[3] < -0.15, "the simulated car is put aside, by " + r[3]);
        assertTrue(r[0] < 0.04, "drawn " + r[0] + " blocks aside in one frame");
        assertEquals(r[3], r[2], 0.01, "and in the end it is drawn where it is");
    }

    @Test void aTouchStaysAsItWas() {
        double[] r = beside(0.06);
        assertEquals(r[1], r[0], 1e-9, "a small push is drawn as it is");
        assertEquals(r[3], r[2], 1e-9);
    }
}
