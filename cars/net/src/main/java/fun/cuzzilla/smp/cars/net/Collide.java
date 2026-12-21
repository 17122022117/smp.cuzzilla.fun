package fun.cuzzilla.smp.cars.net;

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

    /** Do the two cars' boxes overlap? If so fills c (normal A → B, depth, contact point). */
    public static boolean overlap(CarView a, CarSpec sa, CarView b, CarSpec sb, Contact c) {
        double[] A = new double[9], B = new double[9];
        axes(a, A);
        axes(b, B);
        double[] ha = {sa.hx, sa.hy, sa.hz}, hb = {sb.hx, sb.hy, sb.hz};
        double cax = a.px + A[0] * sa.cx + A[3] * sa.cy + A[6] * sa.cz, cay = a.py + A[1] * sa.cx + A[4] * sa.cy + A[7] * sa.cz,
                caz = a.pz + A[2] * sa.cx + A[5] * sa.cy + A[8] * sa.cz;
        double cbx = b.px + B[0] * sb.cx + B[3] * sb.cy + B[6] * sb.cz, cby = b.py + B[1] * sb.cx + B[4] * sb.cy + B[7] * sb.cz,
                cbz = b.pz + B[2] * sb.cx + B[5] * sb.cy + B[8] * sb.cz;
        double dx = cbx - cax, dy = cby - cay, dz = cbz - caz;
        double r = M.len(sa.hx, sa.hy, sa.hz) + M.len(sb.hx, sb.hy, sb.hz);
        if (dx * dx + dy * dy + dz * dz > r * r) {
            return false;
        }
        double best = Double.MAX_VALUE, bx = 0, by = 0, bz = 0;
        for (int i = 0; i < 15; i++) {
            double lx, ly, lz;
            double bias = 1;
            if (i < 3) {
                lx = A[i * 3]; ly = A[i * 3 + 1]; lz = A[i * 3 + 2];
            } else if (i < 6) {
                lx = B[i * 3 - 9]; ly = B[i * 3 - 8]; lz = B[i * 3 - 7];
            } else {
                int ia = (i - 6) / 3, ib = (i - 6) % 3;
                double ux = A[ia * 3], uy = A[ia * 3 + 1], uz = A[ia * 3 + 2];
                double wx = B[ib * 3], wy = B[ib * 3 + 1], wz = B[ib * 3 + 2];
                lx = uy * wz - uz * wy; ly = uz * wx - ux * wz; lz = ux * wy - uy * wx;
                double l = M.len(lx, ly, lz);
                if (l < 1e-6) {
                    continue;                      // parallel edges: the face axes already cover it
                }
                lx /= l; ly /= l; lz /= l;
                bias = 1.05;                       // prefer a face normal when it is about as good as an edge pair
            }
            double ra = 0, rb = 0;
            for (int k = 0; k < 3; k++) {
                ra += ha[k] * Math.abs(A[k * 3] * lx + A[k * 3 + 1] * ly + A[k * 3 + 2] * lz);
                rb += hb[k] * Math.abs(B[k * 3] * lx + B[k * 3 + 1] * ly + B[k * 3 + 2] * lz);
            }
            double dist = dx * lx + dy * ly + dz * lz;
            double pen = ra + rb - Math.abs(dist);
            if (pen <= 0) {
                return false;
            }
            if (pen * bias < best) {
                best = pen * bias;
                double sgn = dist < 0 ? -1 : 1;
                bx = lx * sgn; by = ly * sgn; bz = lz * sgn;
                c.depth = pen;
            }
        }
        c.nx = bx; c.ny = by; c.nz = bz;
        // contact point: the corners of each box that are inside the other one, averaged
        double sx = 0, sy = 0, sz = 0;
        int n = 0;
        double[] loc = new double[3];
        for (int pass = 0; pass < 2; pass++) {
            double[] P = pass == 0 ? A : B, O = pass == 0 ? B : A;
            double[] hp = pass == 0 ? ha : hb, ho = pass == 0 ? hb : ha;
            double pcx = pass == 0 ? cax : cbx, pcy = pass == 0 ? cay : cby, pcz = pass == 0 ? caz : cbz;
            double ocx = pass == 0 ? cbx : cax, ocy = pass == 0 ? cby : cay, ocz = pass == 0 ? cbz : caz;
            for (int v = 0; v < 8; v++) {
                double ex = (v & 1) == 0 ? -hp[0] : hp[0], ey = (v & 2) == 0 ? -hp[1] : hp[1], ez = (v & 4) == 0 ? -hp[2] : hp[2];
                double wx = pcx + P[0] * ex + P[3] * ey + P[6] * ez;
                double wy = pcy + P[1] * ex + P[4] * ey + P[7] * ez;
                double wz = pcz + P[2] * ex + P[5] * ey + P[8] * ez;
                double rx = wx - ocx, ry = wy - ocy, rz = wz - ocz;
                loc[0] = rx * O[0] + ry * O[1] + rz * O[2];
                loc[1] = rx * O[3] + ry * O[4] + rz * O[5];
                loc[2] = rx * O[6] + ry * O[7] + rz * O[8];
                if (Math.abs(loc[0]) <= ho[0] + 1e-6 && Math.abs(loc[1]) <= ho[1] + 1e-6 && Math.abs(loc[2]) <= ho[2] + 1e-6) {
                    sx += wx; sy += wy; sz += wz;
                    n++;
                }
            }
        }
        if (n > 0) {
            c.px = sx / n; c.py = sy / n; c.pz = sz / n;
        } else {                                   // edge against edge: halfway into the overlap along the normal
            double ra = 0;
            for (int k = 0; k < 3; k++) {
                ra += ha[k] * Math.abs(A[k * 3] * bx + A[k * 3 + 1] * by + A[k * 3 + 2] * bz);
            }
            c.px = cax + bx * (ra - c.depth / 2); c.py = cay + by * (ra - c.depth / 2); c.pz = caz + bz * (ra - c.depth / 2);
        }
        return true;
    }

    /** I⁻¹·v for a solid box of the spec's size and mass, in world space. */
    private static void invInertia(CarView s, CarSpec sp, double vx, double vy, double vz, double[] out) {
        if (Double.isInfinite(sp.mass)) {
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
     * applied to A and/or B as asked. Returns the normal impulse in N·s (0 when they are already moving apart).
     * {@code scale} applies only that share of it (the server's "what this driver still owes").
     */
    public static double resolve(CarView a, CarSpec sa, CarView b, CarSpec sb, Contact c, boolean applyA, boolean applyB, double scale) {
        // lever arms from the centres of mass (a view's position is the centre of mass)
        double rax = c.px - a.px, ray = c.py - a.py, raz = c.pz - a.pz;
        double rbx = c.px - b.px, rby = c.py - b.py, rbz = c.pz - b.pz;
        // velocity of B's contact point relative to A's
        double rvx = b.vx + (b.wy * rbz - b.wz * rby) - a.vx - (a.wy * raz - a.wz * ray);
        double rvy = b.vy + (b.wz * rbx - b.wx * rbz) - a.vy - (a.wz * rax - a.wx * raz);
        double rvz = b.vz + (b.wx * rby - b.wy * rbx) - a.vz - (a.wx * ray - a.wy * rax);
        double vn = rvx * c.nx + rvy * c.ny + rvz * c.nz;
        c.closing = -vn;
        c.impulse = 0;
        if (vn >= 0) {
            return 0;
        }
        double ima = Double.isInfinite(sa.mass) ? 0 : 1 / sa.mass, imb = Double.isInfinite(sb.mass) ? 0 : 1 / sb.mass;
        double e = Math.min(sa.restitution, sb.restitution), mu = (sa.friction + sb.friction) / 2;
        double jn = -(1 + e) * vn / (ima + imb + angular(a, sa, rax, ray, raz, c.nx, c.ny, c.nz) + angular(b, sb, rbx, rby, rbz, c.nx, c.ny, c.nz));
        // friction along the sliding direction, at most mu × the normal impulse
        double tx = rvx - vn * c.nx, ty = rvy - vn * c.ny, tz = rvz - vn * c.nz;
        double vt = M.len(tx, ty, tz), jt = 0;
        if (vt > 1e-6) {
            tx /= vt; ty /= vt; tz /= vt;
            jt = Math.min(mu * jn, vt / (ima + imb + angular(a, sa, rax, ray, raz, tx, ty, tz) + angular(b, sb, rbx, rby, rbz, tx, ty, tz)));
        }
        double jx = (jn * c.nx - jt * tx) * scale, jy = (jn * c.ny - jt * ty) * scale, jz = (jn * c.nz - jt * tz) * scale;
        if (applyA) {
            push(a, sa, rax, ray, raz, -jx, -jy, -jz);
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
        if (Double.isInfinite(sp.mass)) {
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
