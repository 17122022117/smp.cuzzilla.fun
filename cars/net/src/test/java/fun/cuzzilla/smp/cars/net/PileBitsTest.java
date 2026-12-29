package fun.cuzzilla.smp.cars.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fun.cuzzilla.smp.cars.physics.CarPair;
import fun.cuzzilla.smp.cars.physics.CarState;
import fun.cuzzilla.smp.cars.physics.Cars;
import fun.cuzzilla.smp.cars.physics.Quat;
import fun.cuzzilla.smp.cars.physics.Shapes;
import fun.cuzzilla.smp.cars.physics.Vec3;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Piles of two to four mixed cars on uneven ground, and pairs in poses no drive reaches, bit for bit: every number the
 * contact solver gives, hashed, against the hashes of the solver as it was before it was made cheaper (2026-12-26,
 * commit 46cc3def). The goldens of the physics core drive one car and the browser check two; the server and the
 * drivers' clients run piles, and a faster solver may not change one bit of them. A change that is meant to change the
 * physics records them again: run {@link #main} with "record".
 *
 * <p>2026-12-27, a car is no longer pushed far through a wall the way it already moves (CarSim.collide, StairWallTest):
 * piles 0, 8, 11 and 13 recorded again. They hold the five scenes that differ (seeds 4, 208, 296, 334, 339), each with a car
 * that starts inside a block; the other 395 scenes and every pair kept their bits.
 *
 * <p>2026-12-27, the gearbox (docs/GEARBOX-PLAN.md): all recorded again. The solver is the same: hashed by position and motion
 * alone, all 16,000 pairs came out as before. The pairs' hashes hold the encoded state, which has new fields; in the piles the cars
 * drive with the new gears and the calm acceleration.
 *
 * <p>2026-12-28, a body across a wall's top edge (CarSim, 925fa73f): one hash of the piles recorded again. Pile by pile, the new line
 * acts in two of the 400 and changes one, number 38.
 */
class PileBitsTest {
    private static final long FNV = 0xcbf29ce484222325L;
    /** One hash per {@link #BLOCK} seeds. */
    private static final int BLOCK = 25;
    private static final long[] PILES = {
            0xc4bbe1824db9bbdbL, 0x21e557a8e530be6fL, 0x909effe5130bcd13L, 0x656a10ba8a32ef5L,
            0x55bba595f38d22f8L, 0xfb6e4890c15eff87L, 0x78b70fad15cd2fc4L, 0xe312c701a636832cL,
            0x5b4a8d852d91378bL, 0x401b6d738b478e1L, 0xe5c6d3418affd21aL, 0x90fa1a5545d11a1dL,
            0x9f9efcead0d9a232L, 0xd9ad6c7b4e6122ceL, 0x386e493ca8cf338eL, 0x1a5eab52638fdb7dL
    };
    private static final long[] PAIRS = {
            0xf6a480a272ea48daL, 0xd5ef3c67cd7eeffL, 0x72efed627cc09e4fL, 0xfc3df3e047a41c4fL,
            0x9b2ba87ae153d50fL, 0xad26772d43e6951cL, 0x311f3108846659dL, 0x567ce9164ea8676cL,
            0x4f45174c6f884d38L, 0x330e85ed4cf3bc78L, 0x31c5dc9d5e8de759L, 0xdd325e9b0998f19eL,
            0x818f2fe31b056c7bL, 0x81b141c771e67cb7L, 0x9513d2784feb04c5L, 0x3b69531f8126c4acL
    };

    /** What the scenes met, so equal hashes mean something. */
    static final class Met {
        int steps, touching, pairs, crowded, impacts, airborne, hits, fixed;
    }

    private static long mix(long h, double v) {
        long b = Double.doubleToRawLongBits(v);
        for (int i = 0; i < 64; i += 8) h = (h ^ (b >>> i & 0xff)) * 0x100000001b3L;
        return h;
    }

    private static long mix(long h, byte[] bytes) {
        for (byte b : bytes) h = (h ^ (b & 0xff)) * 0x100000001b3L;
        return h;
    }

    private static long state(long h, CarState s) {
        h = mix(h, s.encode());
        // (what encode leaves out: damage and sounds are made of these)
        for (double v : new double[] {s.impact, s.impactNx, s.impactNy, s.impactNz, s.impactPx, s.impactPy, s.impactPz, s.impactVx, s.impactVy, s.impactVz})
            h = mix(h, v);
        return h;
    }

    /** Slabs, stairs, carpets, posts, full blocks and a few walls, strewn over the flat road. */
    private static Bench.World ground(Random r) {
        Bench.World w = new Bench.World();
        double[][] kinds = {Shapes.BOTTOM_SLAB, Shapes.CARPET, Shapes.TRAPDOOR_BOTTOM, Shapes.BOTTOM_SLAB, Shapes.stairs(0), Shapes.stairs(1),
                Shapes.stairs(2), Shapes.stairs(3), Shapes.FENCE_POST, Shapes.FULL};
        int n = r.nextInt(4) == 0 ? 0 : 20 + r.nextInt(160);
        for (int i = 0; i < n; i++) w.set(r.nextInt(31) - 15, 0, r.nextInt(31) - 15, kinds[r.nextInt(kinds.length)]);
        if (r.nextInt(3) == 0) {
            int z = 5 + r.nextInt(8);
            w.wall(-8, z, 8, z + 2);
        }
        return w;
    }

    /** One pile: two to four cars thrown at one spot, their pedals and wheels changing, 2.5 s. */
    static long pile(long seed, Met met) {
        Random r = new Random(seed * 7919 + 17);
        Bench.World w = ground(r);
        int n = 2 + r.nextInt(3);
        PhysCar[] c = new PhysCar[n];
        CarSpec[] ns = new CarSpec[n];
        int[] in = new int[n];
        double turn = r.nextDouble() * 6.28;
        for (int i = 0; i < n; i++) {
            int pick = r.nextInt(Cars.IDS.length + 1);
            fun.cuzzilla.smp.cars.physics.CarSpec sp = pick == Cars.IDS.length ? fun.cuzzilla.smp.cars.physics.CarSpec.tier(2) : Cars.spec(Cars.IDS[pick]);
            double a = turn + i * 6.28 / n + r.nextDouble() * 0.4, far = 3 + r.nextDouble() * 3;
            double x = StrictMath.sin(a) * far, z = StrictMath.cos(a) * far;
            c[i] = Bench.car(w, sp, x, z, a + Math.PI + (r.nextDouble() - 0.5) * (r.nextInt(4) == 0 ? 6 : 0.6));
            ns[i] = PhysCar.netSpec(sp);
            if (r.nextInt(5) != 0) c[i].engine(true);
            CarState s = c[i].state();
            double v = r.nextInt(4) == 0 ? 0 : r.nextDouble() * 22;
            s.vx = StrictMath.sin(a) * -1 * v;
            s.vz = StrictMath.cos(a) * -1 * v;
            if (r.nextInt(4) == 0) s.py += 0.5 + r.nextDouble() * 1.5;       // dropped onto the others
        }
        Push push = new Push();
        long h = FNV;
        double[] normal = new double[3];
        for (int step = 0; step < 300; step++) {
            for (int i = 0; i < n; i++) {
                if (step == 0 || r.nextInt(60) == 0) {
                    in[i] = r.nextInt(6) == 0 ? 0 : CarInput.pack(r.nextInt(5) == 0 ? 0 : 1, r.nextInt(6) == 0 ? 1 : 0,
                            r.nextInt(3) == 0 ? r.nextDouble() * 2 - 1 : 0, r.nextInt(8) == 0 ? CarInput.HANDBRAKE : 0);
                }
            }
            push.clear();
            push.step(c, ns, in, n, in[0]);
            met.steps++;
            if (push.touching) {
                met.touching++;
                if (n > 2) met.crowded++;
            }
            h = mix(mix(h, push.closing), push.impulse);
            for (PhysCar p : c) {
                h = state(h, p.state());
                h = mix(h, p.takeImpact(normal));
                if (p.state().airborne) met.airborne++;
                if (p.state().impact > 0) met.impacts++;
            }
        }
        return h;
    }

    /**
     * One pair in an arbitrary pose (one on its roof on the other, nose down, inside each other, just apart), solved as
     * {@link Push} does it: rounds of speeds at one pose, then the push-out, some with a car pinned or asleep.
     */
    static long pair(long seed, Met met) {
        Random r = new Random(seed * 104729 + 5);
        fun.cuzzilla.smp.cars.physics.CarSpec a = Cars.spec(Cars.IDS[r.nextInt(Cars.IDS.length)]), b = Cars.spec(Cars.IDS[r.nextInt(Cars.IDS.length)]);
        CarPair p = new CarPair(a, b);
        long h = FNV;
        for (int k = 0; k < 40; k++) {
            CarState s = CarState.spawn(a, new Vec3(r.nextInt(3) * 1000, 60, 0), 0, 10), t = CarState.spawn(b, new Vec3(0, 60, 0), 0, 10);
            boolean straight = r.nextInt(4) == 0;                    // axis-aligned: ties and exact zeros
            double reach = 1.5 + r.nextDouble() * 5;
            t.px = s.px + (straight ? 0 : (r.nextDouble() - 0.5) * 2 * reach);
            t.py = s.py + (straight ? 0 : (r.nextDouble() - 0.5) * 3);
            t.pz = s.pz + (r.nextDouble() - 0.5) * 2 * reach;
            if (!straight) {
                s.setRotation(turned(r));
                t.setRotation(turned(r));
            }
            double fast = r.nextInt(3) == 0 ? 0 : r.nextInt(2) == 0 ? 1 : 40;
            s.setVelocity(some(r, fast, straight));
            t.setVelocity(some(r, fast, straight));
            s.setAngularVelocity(some(r, fast / 6, straight));
            t.setAngularVelocity(some(r, fast / 6, straight));
            s.occupied = r.nextBoolean();
            t.occupied = r.nextBoolean();
            t.asleep = r.nextInt(4) == 0;
            int rounds = 1 + r.nextInt(8);
            for (int round = 0; round <= rounds; round++) {
                boolean last = round == rounds;
                p.velocities = !last || r.nextInt(4) == 0;
                p.fixPositions = last;
                p.pinA = last && r.nextInt(4) == 0;
                p.pinB = last && r.nextInt(4) == 0;
                boolean pushed = p.solve(s, t);
                if (pushed) met.hits++;
                if (last && p.overlap > 0) met.fixed++;
                h = mix(h, pushed ? 1.0 : 0.0);
                for (double v : new double[] {p.closing, p.impulseX, p.impulseY, p.impulseZ, p.overlap, p.pointX, p.pointY, p.pointZ}) h = mix(h, v);
                h = state(state(h, s), t);
                if (r.nextInt(3) == 0) s.setVelocity(s.velocity().add(some(r, 0.5, straight)));      // its wall pushes back
            }
            met.pairs++;
        }
        return h;
    }

    private static Vec3 some(Random r, double size, boolean flat) {
        return flat ? new Vec3(0, 0, (r.nextDouble() - 0.5) * 2 * size)
                : new Vec3((r.nextDouble() - 0.5) * 2 * size, (r.nextDouble() - 0.5) * size, (r.nextDouble() - 0.5) * 2 * size);
    }

    private static Quat turned(Random r) {
        Quat yaw = Quat.fromYawDegrees(r.nextDouble() * 360);
        if (r.nextInt(3) == 0) return yaw;
        double tilt = r.nextInt(3) == 0 ? 3.1 : 0.5;
        return yaw.mul(Quat.axisAngle(new Vec3(r.nextDouble() - 0.5, 0, r.nextDouble() - 0.5), (r.nextDouble() - 0.5) * 2 * tilt)).normalize();
    }

    private static long[] blocks(boolean piles, int from, int blocks, Met met) {
        long[] out = new long[blocks];
        for (int b = 0; b < blocks; b++) {
            long h = FNV;
            for (int i = 0; i < BLOCK; i++) {
                long seed = from + (long) b * BLOCK + i;
                h = (h ^ (piles ? pile(seed, met) : pair(seed, met))) * 0x100000001b3L;
            }
            out[b] = h;
        }
        return out;
    }

    @Test void pilesOnUnevenGroundKeepEveryBit() {
        Met met = new Met();
        long[] now = blocks(true, 0, PILES.length, met);
        for (int b = 0; b < PILES.length; b++)
            assertEquals(Long.toHexString(PILES[b]), Long.toHexString(now[b]), "piles " + b * BLOCK + " to " + (b * BLOCK + BLOCK - 1));
        assertTrue(met.touching > met.steps / 4 && met.crowded > met.steps / 6, "the cars touch: " + met.touching + " and " + met.crowded + " of " + met.steps);
        assertTrue(met.airborne > 1000 && met.impacts > 1000, "they are thrown about: " + met.airborne + ", " + met.impacts);
    }

    @Test void pairsInAnyPoseKeepEveryBit() {
        Met met = new Met();
        long[] now = blocks(false, 0, PAIRS.length, met);
        for (int b = 0; b < PAIRS.length; b++)
            assertEquals(Long.toHexString(PAIRS[b]), Long.toHexString(now[b]), "pairs " + b * BLOCK + " to " + (b * BLOCK + BLOCK - 1));
        assertTrue(met.hits > met.pairs / 2 && met.fixed > met.pairs / 5, "they meet: " + met.hits + ", " + met.fixed + " of " + met.pairs);
    }

    /** "record": the arrays above. "FROM BLOCKS": one line per block of seeds, to compare two builds over far more of them. */
    public static void main(String[] a) {
        Met met = new Met();
        boolean record = a[0].equals("record");
        int from = record ? 0 : Integer.parseInt(a[0]), blocks = record ? 16 : Integer.parseInt(a[1]);
        for (int kind = 0; kind < 2; kind++) {
            for (long h : blocks(kind == 0, from, blocks, met)) System.out.print((record ? "0x" : "") + Long.toHexString(h) + (record ? "L, " : "\n"));
            System.out.println();
        }
        System.out.println("steps " + met.steps + " touching " + met.touching + " crowded " + met.crowded + " airborne " + met.airborne + " impacts " + met.impacts
                + " | pairs " + met.pairs + " hits " + met.hits + " fixed " + met.fixed);
    }
}
