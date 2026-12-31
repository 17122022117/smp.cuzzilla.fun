package fun.cuzzilla.smp.cars.net;

import fun.cuzzilla.smp.cars.physics.Terrain;
import fun.cuzzilla.smp.cars.physics.Vec3;

/**
 * Car against car: oriented boxes (separating axes) and the two-body impulse. The driver's client uses it to answer a
 * hit at once (its own car only), the server uses it to decide what the hit really did (both cars).
 */
public final class Collide {
    private Collide() {
    }

    public static final class Contact {
        /** Unit normal from A towards B, how deep they overlap, and a point in the overlap (world). */
        public double nx, ny, nz, depth, px, py, pz;
        /** Filled by {@link #resolve}: the normal impulse (N·s) and the closing speed along the normal before it. */
        public double impulse, closing;
    }

    private static void axes(CarView s, double[] a) {
        double[] t = new double[3];
        M.rotate(s.qx, s.qy, s.qz, s.qw, 1, 0, 0, t);
        a[0] = t[0]; a[1] = t[1]; a[2] = t[2];
        M.rotate(s.qx, s.qy, s.qz, s.qw, 0, 1, 0, t);
        a[3] = t[0]; a[4] = t[1]; a[5] = t[2];
        M.rotate(s.qx, s.qy, s.qz, s.qw, 0, 0, 1, t);
        a[6] = t[0]; a[7] = t[1]; a[8] = t[2];
    }

    /**
     * Do the two cars' bodies overlap? If so fills c (normal A → B, depth, contact point) with the deepest contact
     * among their body boxes. The box test itself is the physics core's ({@code Terrain.obbObb}): one routine for car
     * against car on every side. The hull spheres are only the early way out.
     */
    public static boolean overlap(CarView a, CarSpec sa, CarView b, CarSpec sb, Contact c) {
        if (sa.apart || sb.apart) {
            return false;                                // (the one place all contact goes through, on every side)
        }
        double[] A = new double[9], B = new double[9];
        axes(a, A);
        axes(b, B);
        double cax = a.px + A[0] * sa.cx + A[3] * sa.cy + A[6] * sa.cz, cay = a.py + A[1] * sa.cx + A[4] * sa.cy + A[7] * sa.cz,
                caz = a.pz + A[2] * sa.cx + A[5] * sa.cy + A[8] * sa.cz;
        double cbx = b.px + B[0] * sb.cx + B[3] * sb.cy + B[6] * sb.cz, cby = b.py + B[1] * sb.cx + B[4] * sb.cy + B[7] * sb.cz,
                cbz = b.pz + B[2] * sb.cx + B[5] * sb.cy + B[8] * sb.cz;
        double dx = cbx - cax, dy = cby - cay, dz = cbz - caz;
        double r = M.len(sa.hx, sa.hy, sa.hz) + M.len(sb.hx, sb.hy, sb.hz);
        if (dx * dx + dy * dy + dz * dz > r * r) {
            return false;
        }
        Vec3[] ua = {new Vec3(A[0], A[1], A[2]), new Vec3(A[3], A[4], A[5]), new Vec3(A[6], A[7], A[8])};
        Vec3[] ub = {new Vec3(B[0], B[1], B[2]), new Vec3(B[3], B[4], B[5]), new Vec3(B[6], B[7], B[8])};
        double[] ea = new double[3], eb = new double[3];
        Terrain.Contact t = new Terrain.Contact();
        boolean any = false;
        double deepest = 0;
        int na = sa.boxCount(), nb = sb.boxCount();
        for (int i = 0; i < na; i++) {
            Vec3 ca = sa.box(i, a.px, a.py, a.pz, ua, ea);
            for (int k = 0; k < nb; k++) {
                Vec3 cb = sb.box(k, b.px, b.py, b.pz, ub, eb);
                if (Terrain.obbObb(ca, ua, ea, cb, ub, eb, t) && t.depth > deepest) {
                    any = true;
                    deepest = t.depth;
                    c.nx = M.neg(t.nx);                  // the core's normal pushes A out of B; ours points from A to B
                    c.ny = M.neg(t.ny);
                    c.nz = M.neg(t.nz);
                    c.depth = t.depth;
                    c.px = t.px;
                    c.py = t.py;
                    c.pz = t.pz;
                }
            }
        }
        return any;
    }

    /** I⁻¹·v for a solid box of the spec's size and mass, in world space. */
    private static void invInertia(CarView s, CarSpec sp, double vx, double vy, double vz, double[] out) {
        if (M.infinite(sp.mass)) {
            out[0] = out[1] = out[2] = 0;
            return;
        }
        M.unrotate(s.qx, s.qy, s.qz, s.qw, vx, vy, vz, out);
        double k = 3 / sp.mass;
        double lx = out[0] * k / (sp.hy * sp.hy + sp.hz * sp.hz);
        double ly = out[1] * k / (sp.hx * sp.hx + sp.hz * sp.hz);
        double lz = out[2] * k / (sp.hx * sp.hx + sp.hy * sp.hy);
        M.rotate(s.qx, s.qy, s.qz, s.qw, lx, ly, lz, out);
    }

    /**
     * The collision impulse at c for the two bodies (restitution = the smaller of the two, friction = the mean),
     * applied to A and/or B as asked. A touch slower than REST is a resting one: the closing speed is taken out, no bounce. Returns the normal impulse in N·s (0 when they are already moving apart).
     * {@code scale} applies only that share of it (the server's "what this driver still owes").
     */
    public static double resolve(CarView a, CarSpec sa, CarView b, CarSpec sb, Contact c, boolean applyA, boolean applyB, double scale) {
        return resolve(a, sa, b, sb, c, applyA, applyB, scale, -1);
    }

    /** Below this closing speed two cars that touch stay together (no bounce): leaning, pushing. */
    public static final double REST = 1.0;

    /** {@link #resolve} with the bounce given (0 = they stay together; negative = the cars' own above REST, none below). */
    public static double resolve(CarView a, CarSpec sa, CarView b, CarSpec sb, Contact c, boolean applyA, boolean applyB, double scale, double e) {
        // lever arms from the centres of mass (a view's position is the centre of mass)
        double rax = c.px - a.px, ray = c.py - a.py, raz = c.pz - a.pz;
        double rbx = c.px - b.px, rby = c.py - b.py, rbz = c.pz - b.pz;
        // velocity of B's contact point relative to A's
        double rvx = b.vx + (b.wy * rbz - b.wz * rby) - a.vx - (a.wy * raz - a.wz * ray);
        double rvy = b.vy + (b.wz * rbx - b.wx * rbz) - a.vy - (a.wz * rax - a.wx * raz);
        double rvz = b.vz + (b.wx * rby - b.wy * rbx) - a.vz - (a.wx * ray - a.wy * rax);
        double vn = rvx * c.nx + rvy * c.ny + rvz * c.nz;
        c.closing = M.neg(vn);
        c.impulse = 0;
        if (vn >= 0) {
            return 0;
        }
        if (e < 0) {
            e = M.neg(vn) > REST ? Math.min(sa.restitution, sb.restitution) : 0;
        }
        double ima = M.infinite(sa.mass) ? 0 : 1 / sa.mass, imb = M.infinite(sb.mass) ? 0 : 1 / sb.mass;
        double mu = (sa.friction + sb.friction) / 2;
        double jn = M.neg(1 + e) * vn / (ima + imb + angular(a, sa, rax, ray, raz, c.nx, c.ny, c.nz) + angular(b, sb, rbx, rby, rbz, c.nx, c.ny, c.nz));
        // friction along the sliding direction, at most mu × the normal impulse
        double tx = rvx - vn * c.nx, ty = rvy - vn * c.ny, tz = rvz - vn * c.nz;
        double vt = M.len(tx, ty, tz), jt = 0;
        if (vt > 1e-6) {
            tx /= vt; ty /= vt; tz /= vt;
            jt = Math.min(mu * jn, vt / (ima + imb + angular(a, sa, rax, ray, raz, tx, ty, tz) + angular(b, sb, rbx, rby, rbz, tx, ty, tz)));
        }
        double jx = (jn * c.nx - jt * tx) * scale, jy = (jn * c.ny - jt * ty) * scale, jz = (jn * c.nz - jt * tz) * scale;
        if (applyA) {
            push(a, sa, rax, ray, raz, M.neg(jx), M.neg(jy), M.neg(jz));
        }
        if (applyB) {
            push(b, sb, rbx, rby, rbz, jx, jy, jz);
        }
        c.impulse = jn;
        return jn;
    }

    private static double angular(CarView s, CarSpec sp, double rx, double ry, double rz, double nx, double ny, double nz) {
        double[] t = new double[3];
        invInertia(s, sp, ry * nz - rz * ny, rz * nx - rx * nz, rx * ny - ry * nx, t);
        double cx = t[1] * rz - t[2] * ry, cy = t[2] * rx - t[0] * rz, cz = t[0] * ry - t[1] * rx;
        return cx * nx + cy * ny + cz * nz;
    }

    /** Apply the impulse (jx,jy,jz) at offset r from the body's centre. */
    public static void push(CarView s, CarSpec sp, double rx, double ry, double rz, double jx, double jy, double jz) {
        if (M.infinite(sp.mass)) {
            return;
        }
        s.vx += jx / sp.mass;
        s.vy += jy / sp.mass;
        s.vz += jz / sp.mass;
        double[] t = new double[3];
        invInertia(s, sp, ry * jz - rz * jy, rz * jx - rx * jz, rx * jy - ry * jx, t);
        s.wx += t[0];
        s.wy += t[1];
        s.wz += t[2];
    }

    /** Move s out of the overlap along ±normal by {@code share} of the depth (minus a little slop that may stay). */
    public static void separate(CarView s, Contact c, double sign, double share) {
        double d = Math.max(0, c.depth - 0.01) * share * sign;
        s.px += c.nx * d;
        s.py += c.ny * d;
        s.pz += c.nz * d;
    }
}
