package fun.cuzzilla.smp.cars.net;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Past the newest snapshot the picture is a guess, and a guess never drives into a block. Along a wall it slides: a car
 * that scraped a wall and goes on at 15 m/s was stopped dead for the length of a stall (three frames at 5 % loss) and
 * started again, 5 m/s in one frame. Blocks are square to the axes, so each axis is asked on its own.
 */
class GuessTest {
    /** A wall filling x ≥ 60. */
    private static final RemoteCar.Way WALL = (x, y, z, dx, dy, dz, dist) -> dx > 1e-9 ? Math.max(0, Math.min(dist, (60 - x) / dx)) : x >= 60 ? 0 : dist;

    private static double[] after(double x, double vx, double vz, double seconds) {
        CarSpec spec = PhysCar.netSpec(Bench.sedan());
        CarView v = new CarView();
        v.px = x;
        v.py = 1;
        v.qw = 1;
        v.vx = vx;
        v.vz = vz;
        v.seq = 1200;
        RemoteCar r = new RemoteCar(1, spec, v, 0, 10);
        r.way = WALL;
        CarView out = new CarView();
        double worst = 0;
        for (double t = 0; t <= seconds + 1e-9; t += 1 / 60.0) {
            double px = out.px, pz = out.pz;
            r.view(10 + t, out);
            if (t > 0) {
                worst = Math.max(worst, Math.abs(Math.hypot(out.px - px, out.pz - pz) * 60 - Math.hypot(vx, vz)));
            }
        }
        return new double[] {out.px, out.pz, worst};
    }

    @Test void alongAWallTheGuessSlides() {
        double nose = PhysCar.netSpec(Bench.sedan()).hz + PhysCar.netSpec(Bench.sedan()).cz;
        double[] p = after(59.8, 2, 15, 0.2);                // 0.2 block from the wall, mostly along it, a little into it
        assertTrue(p[1] > 2.4, "it went on along the wall: " + p[1]);
        assertTrue(p[0] <= 60, "and not into it: " + p[0]);
        p = after(59.8, -2, 15, 0.2);                        // away from it: untouched
        assertTrue(p[1] > 2.4 && p[0] < 59.8, p[0] + " " + p[1]);
        p = after(50, 15, 0, 0.6);                           // straight at it: stops at the wall, as before
        assertTrue(p[0] <= 60 - nose + 1e-6 && p[0] > 55, "it stopped at the wall: " + p[0]);
        p = after(50, 15, 0.2, 0.6);                         // (a touch of sideways speed is not a way out)
        assertTrue(p[0] <= 60 - nose + 1e-6, "it stopped at the wall: " + p[0]);
    }

    /**
     * The guess is worked out again every frame, in arcs whose length depends on how far past the snapshot the frame
     * is. Where the blocked axis ended depended on where an arc happened to end: up to one arc's way (17 m/s × 1/60 s,
     * 0.28 block) this way or that from frame to frame, once the arcs stop growing by a whole frame each (when the
     * guess eases out after 0.25 s, and at every frame rate that is not 60). On draw 4 at ping 250 with 2 % loss a car
     * scraping the arena wall was drawn 0.13 block back and 0.27 forward in two frames (7.7 m/s back and 16.4 forward,
     * frame Δv excess 21.6). The blocked axis now ends where the nose meets the wall, whatever the arcs.
     */
    @Test void againstAWallTheGuessDoesNotTwitchSideways() {
        for (double fps : new double[] {60, 144, 30}) {
            CarSpec spec = PhysCar.netSpec(Bench.sedan());
            CarView v = new CarView();
            v.px = 57.5;
            v.py = 1;
            v.qw = 1;
            v.vx = 17;
            v.vz = -19;
            v.seq = 1200;
            RemoteCar r = new RemoteCar(1, spec, v, 0, 10);
            r.way = WALL;
            CarView out = new CarView();
            double back = 0, fast = 0, px = Double.NaN;
            for (double t = 0; t <= 0.7 + 1e-9; t += 1 / fps) {
                r.view(10 + t, out);
                if (!Double.isNaN(px)) {
                    back = Math.max(back, px - out.px);
                    fast = Math.max(fast, (out.px - px) * fps);
                }
                px = out.px;
            }
            assertTrue(back < 1e-6, fps + " fps: the car never moves back off the wall: " + back);
            assertTrue(fast < 17 + 0.5, fps + " fps: nor towards it faster than it drives: " + fast);
            assertTrue(out.px <= 60 && out.px > 58, fps + " fps: it ended at the wall: " + out.px);
            assertTrue(out.pz < -19 * 0.3, fps + " fps: and went on along it: " + out.pz);
        }
    }

    /**
     * A car handed back at speed lands on its playback's past: its speed × the lag (30 m/s at ping 250: 13 blocks). That
     * is past what a blend takes for a teleport (12 blocks) and was drawn as a jump back; a landing says how big it may be.
     */
    @Test void aLandingAtSpeedIsABlendNotAJump() {
        CarView before = new CarView(), after = new CarView();
        before.qw = after.qw = 1;
        before.pz = 13.1;
        Blend b = new Blend();
        b.moved(before, after);
        assertTrue(!b.active() && b.size() == 0, "13 blocks out of nowhere is a teleport: shown as it is");
        b.expect(29 + 2);
        b.moved(before, after);
        assertTrue(b.active() && Math.abs(b.size() - 13.1) < 1e-9, "a landing: the picture stays where it was drawn");
        b.advance(10);
        assertTrue(!b.active(), "and the ease ends");
        b.moved(before, after);
        assertTrue(!b.active(), "the room was that landing's, not the next move's");
    }
}
