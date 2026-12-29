package fun.cuzzilla.smp.cars.physics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Owner 12-24: cars drove past the world border. With the border's wall from {@link Border} in the world (as both the
 * server's and the client's adapters add it), every car flat out at its top speed head-on into the border, and at a
 * glancing 30°, stops at it: no part of the car ever passes the border plane (no tunnelling at 120 steps a second).
 */
class BorderTest {
    /** A flat road world with a border at z = {@code edge} (and far away on every other side). */
    private static World bordered(double edge) {
        GridWorld g = new GridWorld(Surfaces.ROAD);
        return new World() {
            public int shape(int x, int y, int z, double[] out) {
                return Border.clip(-1e6, -1e6, 1e6, edge, x, z, g.shape(x, y, z, out), out);
            }

            public int surface(int x, int y, int z) { return g.surface(x, y, z); }

            public int fluid(int x, int y, int z) { return g.fluid(x, y, z); }

            public double fluidHeight(int x, int y, int z) { return g.fluidHeight(x, y, z); }
        };
    }

    /** The farthest z any corner of the car's body boxes reaches. */
    private static double front(CarState s, CarSpec spec) {
        double far = -1e9;
        Quat q = s.rotation();
        for (int b = 0; b + 5 < spec.body.length; b += 6)
            for (int c = 0; c < 8; c++) {
                Vec3 p = q.rotate(new Vec3(spec.body[b + ((c & 1) == 0 ? 0 : 3)], spec.body[b + ((c & 2) == 0 ? 1 : 4)], spec.body[b + ((c & 4) == 0 ? 2 : 5)]));
                far = Math.max(far, s.pz + p.z);
            }
        return far;
    }

    @Test void clipAddsOnlyTheOutsidePart() {
        double[] out = new double[6 * World.MAX_BOXES];
        assertEquals(0, Border.clip(-10, -10, 10, 10, 3, 3, 0, out), "inside: nothing");
        assertEquals(1, Border.clip(-10, -10, 10.25, 10, 10, 3, 0, out));
        assertEquals(0.25, out[0], 0, "the outside part of a cut cell starts at the border");
        assertEquals(1, Border.clip(-10, -10, 10, 10, 12, 3, 0, out));
        assertEquals(0, out[0], 0, "a cell wholly outside is a whole box");
        assertEquals(1.5, out[4], 0, "as tall as a fence: nothing climbs it");
        assertEquals(World.UNKNOWN, Border.clip(-10, -10, 10, 10, 12, 3, World.UNKNOWN, out), "unloaded stays a wall");
    }

    @Test void everyCarStopsAtTheBorderFlatOutAndAtAnAngle() {
        for (String id : Cars.IDS) {
            for (double yaw : new double[] {0, Math.toRadians(30)}) {
                CarSpec spec = Cars.spec(id);
                double reach = 0;                              // the farthest any body box reaches from the centre of mass
                for (int b = 0; b + 5 < spec.body.length; b += 6)
                    for (int k = 0; k < 6; k++) if (k != 1 && k != 4) reach = Math.max(reach, Math.abs(spec.body[b + k]));
                double edge = 0.5 + Math.ceil(spec.topSpeed * 14) + 40.37;    // room to reach top speed (calm: PullTest), then the border
                Rig r = new Rig(spec, bordered(edge), new Vec3(0.5, 0, 0.5), yaw);
                r.s.occupied = true;
                double most = -1e9, top = 0;
                for (int t = 0; t < 20 * 100; t++) {
                    r.run(1, Rig.throttle(1));
                    top = Math.max(top, r.s.speed());
                    most = Math.max(most, front(r.s, spec));
                }
                System.out.printf("  %-15s yaw %2.0f: top %.1f b/s, body's farthest point %+.3f from the border%n", id, Math.toDegrees(yaw), top, most - edge);
                assertTrue(most < edge + 0.05, id + " yaw " + yaw + ": the body went past the border by " + (most - edge));
                assertTrue(r.s.pz < edge && r.s.pz > edge - reach - 3, id + ": it stands at the border, not elsewhere: " + (edge - r.s.pz));
                assertTrue(top > 0.8 * spec.topSpeed, id + ": hit it at speed (" + top + " of " + spec.topSpeed + ")");
            }
        }
    }
}
