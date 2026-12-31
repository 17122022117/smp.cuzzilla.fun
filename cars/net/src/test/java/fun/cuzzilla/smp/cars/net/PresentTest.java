package fun.cuzzilla.smp.cars.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.function.DoubleFunction;
import org.junit.jupiter.api.Test;

/**
 * The others in the present (docs/CARS-PLAN.md § Netcode): the picture is carried on over up to a second of no news. A
 * guess may be wrong but never silly: not into a wall, not under the ground or off it, not on when the car has stopped,
 * not out of a bend it has driven before, and what was wrong is worked off without a jump.
 */
class PresentTest {
    private static final CarSpec SPEC = PhysCar.netSpec(Bench.sedan());
    private static final double GROUND = 0, REST = 0.6;

    /** Flat ground at 0, blocks from x ≥ wall. */
    private static RemoteCar.Way way(double wall, double drop) {
        return (x, y, z, dx, dy, dz, dist) -> {
            if (dy < 0) {
                return Math.max(0, Math.min(dist, y - (x > drop ? GROUND - 2 : GROUND)));
            }
            return dx > 1e-9 ? Math.max(0, Math.min(dist, (wall - x) / dx)) : dist;
        };
    }

    private static CarView at(double x, double z, double vx, double vz, int seq) {
        CarView v = new CarView();
        v.px = x;
        v.py = REST;
        v.pz = z;
        v.vx = vx;
        v.vz = vz;
        double h = Math.atan2(vx, vz) / 2;
        v.qy = Math.sin(h);
        v.qw = Math.cos(h);
        v.seq = seq;
        return v;
    }

    /** What is drawn of a car driving {@code line} (state at t), its news {@code late} s old, none sent between a and b (then all at once). */
    private static double[][] draw(DoubleFunction<CarView> line, RemoteCar.Way way, Trails trails, double late, double a, double b, double end) {
        RemoteCar r = new RemoteCar(1, SPEC, line.apply(0), 0, late);
        r.way = way;
        if (trails != null) {
            r.trails(trails);
        }
        double[][] out = new double[(int) (end * 60)][];
        double sent = 0;
        CarView p = new CarView();
        for (int f = 0; f < out.length; f++) {
            double now = f / 60.0;
            r.present(0, now);
            while (sent + Net.SEND_EVERY * Net.STEP + late <= now && !(now >= a && now < b)) {
                sent += Net.SEND_EVERY * Net.STEP;
                CarView s = line.apply(sent);
                s.seq = (int) Math.round(sent * Net.STEP_HZ);
                CarCodec.Snap m = new CarCodec.Snap();
                m.car = 1;
                m.state.set(s);
                r.snap(m, now);
            }
            r.view(now, p);
            out[f] = new double[] {p.px, p.py, p.pz, r.inPresent() ? 1 : 0};
        }
        return out;
    }

    private static double speed(double[][] d, int f) {
        return Math.hypot(d[f][0] - d[f - 1][0], d[f][2] - d[f - 1][2]) * 60;
    }

    @Test void aSteadyCarIsDrawnWhereItIsNow() {
        double[][] d = draw(t -> at(3, 30 * t, 0, 30, 0), way(1e9, 1e9), null, 0.35, 9, 9, 6);
        for (int f = 180; f < d.length; f++) {
            assertEquals(30 * f / 60.0, d[f][2], 0.1);
            assertEquals(30, speed(d, f), 0.2);
            assertEquals(1, d[f][3]);
        }
    }

    @Test void theGuessStopsAtAWall() {
        double wall = 95;
        // it brakes in time and stops short of the wall; the line is dead from before that
        DoubleFunction<CarView> line = t -> t < 3 ? at(30 * t, 0, 30, 0, 0) : at(90, 0, 0, 0, 0);
        double[][] d = draw(line, way(wall, 1e9), null, 0.35, 3, 5, 7);
        for (double[] p : d) {
            assertTrue(p[0] < wall - SPEC.hz + 0.5, "drawn into the wall: " + p[0]);
        }
        assertEquals(90, d[d.length - 1][0], 0.2);
    }

    @Test void itStaysOnTheGroundAndFallsOffAnEdge() {
        double[][] d = draw(t -> at(30 * t, 0, 30, 0, 0), way(1e9, 1e9), null, 0.35, 3, 5, 6);
        for (double[] p : d) {
            assertEquals(REST, p[1], 0.05);
        }
        d = draw(t -> at(30 * t, 0, 30, 0, 0), way(1e9, 100), null, 0.35, 3, 5, 4.9);
        assertEquals(REST - 2, d[d.length - 1][1], 0.2, "over the edge it comes down");
        for (double[] p : d) {
            assertTrue(p[1] > REST - 2.2, "under the ground: " + p[1]);
        }
    }

    /** He stood on the brake in the very moment the line died, for 0.5 to 2 s: it runs on a little, then eases back. */
    @Test void aCarThatStoppedInAStallComesBackWithoutAJump() {
        for (double stall : new double[] {0.5, 1, 2}) {
            DoubleFunction<CarView> line = t -> {
                double u = Math.min(Math.max(0, t - 3), 2);           // 30 m/s, 15 m/s² from t = 3
                return at(0, 30 * Math.min(t, 3) + 30 * u - 7.5 * u * u, 0, Math.max(0, 30 - 15 * u), 0);
            };
            double[][] d = draw(line, way(1e9, 1e9), null, 0.35, 3.3, 3.3 + stall, 14);
            for (int f = 120; f < d.length; f++) {
                assertTrue(speed(d, f) < 34, "stall " + stall + ": " + speed(d, f) + " m/s at " + f / 60.0);
                assertTrue(Math.abs(speed(d, f) - speed(d, f - 1)) < 3, "stall " + stall + ": a jolt of " + (speed(d, f) - speed(d, f - 1)) + " at " + f / 60.0);
                assertTrue(d[f][2] < 30 * 3 + 30 + 45, "stall " + stall + ": it drove on: " + d[f][2]);
            }
            assertEquals(120, d[d.length - 1][2], 0.3, "stall " + stall);
        }
    }

    /** A connection that died for good: the car comes to a stand instead of driving through the world. */
    @Test void withoutNewsItComesToAStand() {
        double[][] d = draw(t -> at(0, 30 * t, 0, 30, 0), way(1e9, 1e9), null, 0.35, 3, 99, 6);
        assertTrue(speed(d, d.length - 1) < 0.01, "still at " + speed(d, d.length - 1));
        assertTrue(d[d.length - 1][2] < 90 + 30 * 1.6, "it went on to " + d[d.length - 1][2]);
    }

    /** Into a bend somebody drove before, with the line dead as it begins: on the road, not straight on. */
    @Test void aGuessFollowsTheBendDrivenBefore() {
        double r = 40, v = 24, in = 3;                    // straight on for 3 s, then left round a circle of 40
        DoubleFunction<CarView> line = t -> {
            if (t < in) {
                return at(0, v * t, 0, v, 0);
            }
            double a = v * (t - in) / r;
            return at(r - r * Math.cos(a), v * in + r * Math.sin(a), v * Math.sin(a), v * Math.cos(a), 0);
        };
        Trails trails = new Trails();
        for (double t = 0; t < 6; t += 0.02) {
            trails.note(line.apply(t), 2);
        }
        double with = 0, without = 0;
        double[][] a = draw(line, way(1e9, 1e9), trails, 0.35, 3.1, 4.1, 5), b = draw(line, way(1e9, 1e9), null, 0.35, 3.1, 4.1, 5);
        for (int f = 120; f < (int) (4.1 * 60); f++) {
            CarView p = line.apply(f / 60.0);
            with = Math.max(with, Math.hypot(a[f][0] - p.px, a[f][2] - p.pz));
            without = Math.max(without, Math.hypot(b[f][0] - p.px, b[f][2] - p.pz));
        }
        assertTrue(with < 2, "off the way by " + with + " (without a way known: " + without + ")");
        assertTrue(without > 4, "(the test has a point: " + without + ")");
    }
}
