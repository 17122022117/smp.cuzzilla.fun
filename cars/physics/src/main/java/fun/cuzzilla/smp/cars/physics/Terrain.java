package fun.cuzzilla.smp.cars.physics;

/**
 * Geometry over a {@link World}: rays against the cells' real collision boxes, the boxes near a region, oriented box
 * vs block box overlap (separating axis test with a contact point), and fluid depth. Unknown (unloaded) cells count as
 * full solid blocks. Only + - * / sqrt, abs, floor, min, max: deterministic on both sides.
 *
 * <p>Holds scratch buffers: one instance per {@link CarSim}.
 */
public final class Terrain {
    /** A ray hit: distance along the ray, the face normal, the surface id of the block hit. */
    public static final class Hit {
        public double distance, nx, ny = 1, nz;
        public int surface;
    }

    /** An overlap of an oriented box with a block box: push direction (out of the block), depth, contact point. */
    public static final class Contact {
        public double nx, ny, nz, depth, px, py, pz;
    }

    private final double[] cellBuf = new double[World.MAX_BOXES * 6];
    /** Boxes gathered by {@link #gather}, world coordinates, 6 doubles each; surface per box. */
    public double[] boxes = new double[64 * 6];
    public int boxCount;

    private World world;

    public void use(World w) { this.world = w; }

    public World world() { return world; }

    private int cellShape(int x, int y, int z) {
        int n = world.shape(x, y, z, cellBuf);
        if (n == World.UNKNOWN) {
            System.arraycopy(Shapes.FULL, 0, cellBuf, 0, 6);
            return 1;
        }
        return n;
    }

    // ------------------------------------------------------------------------------------------------ rays
    /**
     * Casts a ray (unit direction) through the block boxes; true on a hit within maxDist. A ray that starts inside a
     * box hits at distance 0 with an up normal.
     */
    public boolean raycast(double ox, double oy, double oz, double dx, double dy, double dz, double maxDist, Hit out) {
        int x = (int) Math.floor(ox), y = (int) Math.floor(oy), z = (int) Math.floor(oz);
        int sx = dx > 0 ? 1 : -1, sy = dy > 0 ? 1 : -1, sz = dz > 0 ? 1 : -1;
        double tdx = dx != 0 ? Math.abs(1 / dx) : Double.POSITIVE_INFINITY;
        double tdy = dy != 0 ? Math.abs(1 / dy) : Double.POSITIVE_INFINITY;
        double tdz = dz != 0 ? Math.abs(1 / dz) : Double.POSITIVE_INFINITY;
        double tmx = dx != 0 ? ((dx > 0 ? x + 1 - ox : ox - x) * tdx) : Double.POSITIVE_INFINITY;
        double tmy = dy != 0 ? ((dy > 0 ? y + 1 - oy : oy - y) * tdy) : Double.POSITIVE_INFINITY;
        double tmz = dz != 0 ? ((dz > 0 ? z + 1 - oz : oz - z) * tdz) : Double.POSITIVE_INFINITY;
        double t = 0;
        for (int steps = 0; steps < 512 && t <= maxDist; steps++) {
            double tExit = Math.min(tmx, Math.min(tmy, tmz));
            double best = Double.POSITIVE_INFINITY;
            // this cell's boxes, and the cell below's boxes that reach up into it (fences, walls: 1.5 high)
            for (int k = 0; k < 2; k++) {
                int cy = y - k;
                int n = cellShape(x, cy, z);
                for (int b = 0; b < n; b++) {
                    int o = b * 6;
                    if (k == 1 && cellBuf[o + 4] <= 1) continue;
                    double hit = slab(ox, oy, oz, dx, dy, dz, x + cellBuf[o], cy + cellBuf[o + 1], z + cellBuf[o + 2],
                            x + cellBuf[o + 3], cy + cellBuf[o + 4], z + cellBuf[o + 5]);
                    if (hit < best && hit <= tExit + 1e-9 && hit <= maxDist) {
                        best = hit;
                        out.distance = hit;
                        out.nx = lastNx;
                        out.ny = lastNy;
                        out.nz = lastNz;
                        out.surface = world.surface(x, cy, z);
                    }
                }
            }
            if (best != Double.POSITIVE_INFINITY) return true;
            t = tExit;
            if (tmx <= tmy && tmx <= tmz) { x += sx; tmx += tdx; }
            else if (tmy <= tmz) { y += sy; tmy += tdy; }
            else { z += sz; tmz += tdz; }
        }
        return false;
    }

    private double lastNx, lastNy, lastNz;

    /** Ray vs box entry distance (≥ 0), or +inf; sets the entry face normal. Inside → 0, normal up. */
    private double slab(double ox, double oy, double oz, double dx, double dy, double dz,
                        double x0, double y0, double z0, double x1, double y1, double z1) {
        double tmin = Double.NEGATIVE_INFINITY, tmax = Double.POSITIVE_INFINITY;
        double nx = 0, ny = 1, nz = 0;
        double[] o = {ox, oy, oz}, d = {dx, dy, dz}, lo = {x0, y0, z0}, hi = {x1, y1, z1};
        for (int a = 0; a < 3; a++) {
            if (d[a] == 0) {
                if (o[a] < lo[a] || o[a] > hi[a]) return Double.POSITIVE_INFINITY;
                continue;
            }
            double inv = 1 / d[a];
            double t0 = (lo[a] - o[a]) * inv, t1 = (hi[a] - o[a]) * inv;
            double sgn = -1;
            if (t0 > t1) { double tt = t0; t0 = t1; t1 = tt; sgn = 1; }
            if (t0 > tmin) {
                tmin = t0;
                nx = a == 0 ? sgn : 0;
                ny = a == 1 ? sgn : 0;
                nz = a == 2 ? sgn : 0;
            }
            if (t1 < tmax) tmax = t1;
            if (tmin > tmax) return Double.POSITIVE_INFINITY;
        }
        if (tmax < 0) return Double.POSITIVE_INFINITY;
        if (tmin < 0) { lastNx = 0; lastNy = 1; lastNz = 0; return 0; }
        lastNx = nx;
        lastNy = ny;
        lastNz = nz;
        return tmin;
    }

    // ------------------------------------------------------------------------------------------------ profile
    /** Results of {@link #profile}: the mean height over the window minus the ground, and its slope along the path. */
    public double profileMean, profileSlope;
    private double[] cut = new double[64];

    /**
     * The ground a wheel rolls on: the block tops along its path, each widened by `reach` (a tyre rides on the steps'
     * edges, not through them), averaged over a window of ±half around the wheel.
     * Exact (piecewise constant tops, integrated between the box edges), so the level is continuous as the wheel moves
     * and the slope is its true derivative: a slab road is a smooth 1:2 slope, a stair flight a smooth 45° one, and
     * climbing costs the height gained. Steps up taller than maxStep are walls and drops deeper than it are edges:
     * the ground is taken as level from there on.
     */
    public void profile(double cx, double ground, double cz, double dx, double dz, double half, double reach, double maxStep) {
        double ax = Math.abs(dx) * (half + reach), az = Math.abs(dz) * (half + reach);
        double x0 = cx - ax - 1e-6, y0 = ground - 2 * maxStep - 1, z0 = cz - az - 1e-6;
        double x1 = cx + ax + 1e-6, y1 = ground + 3 * maxStep + 1, z1 = cz + az + 1e-6;
        int all = gather(x0, y0, z0, x1, y1, z1);
        // the boxes on the path, with where the path enters and leaves each
        if (cut.length < 2 * all) cut = new double[4 * all];
        if (onPath.length < all) onPath = new int[2 * all];
        int count = 0;
        for (int b = 0; b < all; b++) {
            double in = M.neg(half) - reach, out = half + reach;
            for (int a = 0; a < 3; a += 2) {
                double o = a == 0 ? cx : cz, d = a == 0 ? dx : dz, lo = boxes[b * 6 + a] - o, hi = boxes[b * 6 + a + 3] - o;
                if (Math.abs(d) < 1e-9) {
                    if (lo > 0 || hi <= 0) out = in - 1;
                } else {
                    double t0 = lo / d, t1 = hi / d;
                    in = Math.max(in, Math.min(t0, t1));
                    out = Math.min(out, Math.max(t0, t1));
                }
            }
            // a top carries the wheel from `reach` before its edge to `reach` past it (nothing where the path misses it)
            if (!(in < out)) continue;
            cut[2 * count] = in - reach;
            cut[2 * count + 1] = out + reach;
            onPath[count++] = b;
        }
        double sum = 0, ahead = 0, behind = 0;
        for (int side = 1; side >= -1; side -= 2) {
            double at = 0, h = ground;
            for (int guard = 0; at < half && guard < 64; guard++) {
                // the next edge outward, then the top in between
                double next = half;
                for (int i = 0; i < count; i++) {
                    double e0 = side * cut[2 * i], e1 = side * cut[2 * i + 1];
                    if (e0 > at + 1e-9 && e0 < next) next = e0;
                    if (e1 > at + 1e-9 && e1 < next) next = e1;
                }
                double mid = side * (at + next) * 0.5, top = Double.NEGATIVE_INFINITY;
                boolean wall = false;
                for (boolean more = true; more; ) {                 // stacked boxes: from the ground up
                    more = false;
                    for (int i = 0; i < count; i++) {
                        if (mid <= cut[2 * i] || mid >= cut[2 * i + 1]) continue;
                        int b = onPath[i];
                        double by0 = boxes[b * 6 + 1], by1 = boxes[b * 6 + 4];
                        if (by1 <= top || by0 > Math.max(top, h) + 0.6) continue;   // lower, or overhead with room to pass
                        top = by1;
                        more = true;
                    }
                }
                if (top > h + maxStep || top < h - maxStep) wall = true;
                if (wall) next = half; else h = top;
                sum += (next - at) * (h - ground);
                at = next;
            }
            if (side > 0) ahead = h; else behind = h;
        }
        profileMean = sum / (2 * half);
        profileSlope = (ahead - behind) / (2 * half);
    }

    private int[] onPath = new int[64];

    // ------------------------------------------------------------------------------------------------ boxes
    /** Collects every block box overlapping the world-axis region into {@link #boxes} (world coordinates). */
    public int gather(double x0, double y0, double z0, double x1, double y1, double z1) {
        boxCount = 0;
        // bounded work whatever the caller asks: the world border, at most 48 cells along each axis
        x0 = Math.max(-3e7, x0); z0 = Math.max(-3e7, z0); y0 = Math.max(-1e4, y0);
        x1 = Math.min(Math.min(3e7, x1), x0 + 48); y1 = Math.min(Math.min(1e4, y1), y0 + 48); z1 = Math.min(Math.min(3e7, z1), z0 + 48);
        if (!(x1 >= x0 && y1 >= y0 && z1 >= z0)) return 0;
        int cx0 = (int) Math.floor(x0), cx1 = (int) Math.floor(x1);
        int cy0 = (int) Math.floor(y0) - 1, cy1 = (int) Math.floor(y1);
        int cz0 = (int) Math.floor(z0), cz1 = (int) Math.floor(z1);
        for (int x = cx0; x <= cx1; x++)
            for (int y = cy0; y <= cy1; y++)
                for (int z = cz0; z <= cz1; z++) {
                    int n = cellShape(x, y, z);
                    for (int b = 0; b < n; b++) {
                        int o = b * 6;
                        double bx0 = x + cellBuf[o], by0 = y + cellBuf[o + 1], bz0 = z + cellBuf[o + 2];
                        double bx1 = x + cellBuf[o + 3], by1 = y + cellBuf[o + 4], bz1 = z + cellBuf[o + 5];
                        if (bx1 <= x0 || bx0 >= x1 || by1 <= y0 || by0 >= y1 || bz1 <= z0 || bz0 >= z1) continue;
                        if (boxCount * 6 == boxes.length) grow();
                        int p = boxCount * 6;
                        boxes[p] = bx0; boxes[p + 1] = by0; boxes[p + 2] = bz0;
                        boxes[p + 3] = bx1; boxes[p + 4] = by1; boxes[p + 5] = bz1;
                        boxCount++;
                    }
                }
        return boxCount;
    }

    private void grow() {
        double[] nb = new double[boxes.length * 2];
        System.arraycopy(boxes, 0, nb, 0, boxes.length);
        boxes = nb;
    }

    /**
     * Separating axis test of an oriented box (centre c, unit axes u0 u1 u2, half extents e) against gathered box b.
     * On overlap fills out with the direction that pushes the oriented box out by the least depth (face axes are
     * preferred over edge-edge axes by 5 %, for stable resting contacts) and a contact point: the average of the
     * oriented box's corners inside the block box, else of the block box's corners inside the oriented box, else
     * the middle of the overlap of their bounds (edge against edge).
     */
    /**
     * Is the point inside a block? Asks the world for the point's cell (and the one below, whose fences and walls
     * reach up into it) without touching the gathered boxes, so the answer never depends on what was gathered before
     * (a call like {@link CarSim#maxPenetration} in between) and a caller looping over the gathered boxes may ask.
     */
    public boolean solidCell(double x, double y, double z) {
        int cx = (int) Math.floor(x), cy = (int) Math.floor(y), cz = (int) Math.floor(z);
        for (int k = 0; k < 2; k++) {
            int n = cellShape(cx, cy - k, cz);
            for (int b = 0; b < n; b++) {
                int o = b * 6;
                if (k == 1 && cellBuf[o + 4] <= 1) continue;
                if (x > cx + cellBuf[o] && x < cx + cellBuf[o + 3] && y > cy - k + cellBuf[o + 1] && y < cy - k + cellBuf[o + 4]
                        && z > cz + cellBuf[o + 2] && z < cz + cellBuf[o + 5]) return true;
            }
        }
        return false;
    }

    /** Is the point inside one of the gathered boxes? (a face between two of them is no surface) */
    public boolean solidAt(double x, double y, double z) {
        for (int k = 0; k < boxCount; k++) {
            int p = k * 6;
            if (x > boxes[p] && x < boxes[p + 3] && y > boxes[p + 1] && y < boxes[p + 4] && z > boxes[p + 2] && z < boxes[p + 5])
                return true;
        }
        return false;
    }

    public boolean overlap(Vec3 c, Vec3 u0, Vec3 u1, Vec3 u2, double e0, double e1, double e2, int b, Contact out) {
        int p = b * 6;
        double bx0 = boxes[p], by0 = boxes[p + 1], bz0 = boxes[p + 2], bx1 = boxes[p + 3], by1 = boxes[p + 4], bz1 = boxes[p + 5];
        double hx = (bx1 - bx0) / 2, hy = (by1 - by0) / 2, hz = (bz1 - bz0) / 2;
        // the 3 world axes first, without allocating (the same arithmetic as the loop below, so the same answer):
        // most gathered blocks are rejected here
        if (hx + (e0 * Math.abs(u0.x) + e1 * Math.abs(u1.x) + e2 * Math.abs(u2.x)) - Math.abs(c.x - (bx0 + hx)) <= 0
                || hy + (e0 * Math.abs(u0.y) + e1 * Math.abs(u1.y) + e2 * Math.abs(u2.y)) - Math.abs(c.y - (by0 + hy)) <= 0
                || hz + (e0 * Math.abs(u0.z) + e1 * Math.abs(u1.z) + e2 * Math.abs(u2.z)) - Math.abs(c.z - (bz0 + hz)) <= 0)
            return false;
        Vec3 bc = new Vec3(bx0 + hx, by0 + hy, bz0 + hz);
        Vec3 d = c.sub(bc);                                   // from the block box to the oriented box
        Vec3[] u = {u0, u1, u2};
        double[] e = {e0, e1, e2};
        double bestDepth = Double.POSITIVE_INFINITY, bestScore = Double.POSITIVE_INFINITY;
        double bnx = 0, bny = 1, bnz = 0;
        // 3 world axes, 3 box axes, 9 cross products
        for (int k = 0; k < 15; k++) {
            Vec3 a;
            boolean edge = false;
            if (k < 3) a = k == 0 ? new Vec3(1, 0, 0) : k == 1 ? Vec3.UP : new Vec3(0, 0, 1);
            else if (k < 6) a = u[k - 3];
            else {
                Vec3 w = (k - 6) / 3 == 0 ? new Vec3(1, 0, 0) : (k - 6) / 3 == 1 ? Vec3.UP : new Vec3(0, 0, 1);
                a = w.cross(u[(k - 6) % 3]);
                double l = a.length();
                if (l < 1e-6) continue;
                a = a.scale(1 / l);
                edge = true;
            }
            double rb = hx * Math.abs(a.x) + hy * Math.abs(a.y) + hz * Math.abs(a.z);
            double ro = e[0] * Math.abs(a.dot(u[0])) + e[1] * Math.abs(a.dot(u[1])) + e[2] * Math.abs(a.dot(u[2]));
            double dist = a.dot(d);
            double depth = rb + ro - Math.abs(dist);
            if (depth <= 0) return false;
            double score = edge ? depth * 1.05 : depth;
            if (score < bestScore) {
                bestScore = score;
                bestDepth = depth;
                double sg = dist >= 0 ? 1 : -1;
                bnx = a.x * sg;
                bny = a.y * sg;
                bnz = a.z * sg;
            }
        }
        out.nx = bnx;
        out.ny = bny;
        out.nz = bnz;
        out.depth = bestDepth;
        // contact point
        double sx = 0, sy = 0, sz = 0;
        int n = 0;
        for (int i = 0; i < 8; i++) {
            Vec3 v = c.addScaled(u0, (i & 1) == 0 ? M.neg(e0) : e0).addScaled(u1, (i & 2) == 0 ? M.neg(e1) : e1)
                    .addScaled(u2, (i & 4) == 0 ? M.neg(e2) : e2);
            if (v.x >= bx0 && v.x <= bx1 && v.y >= by0 && v.y <= by1 && v.z >= bz0 && v.z <= bz1) {
                sx += v.x; sy += v.y; sz += v.z; n++;
            }
        }
        if (n == 0) {
            for (int i = 0; i < 8; i++) {
                Vec3 v = new Vec3((i & 1) == 0 ? bx0 : bx1, (i & 2) == 0 ? by0 : by1, (i & 4) == 0 ? bz0 : bz1);
                Vec3 r = v.sub(c);
                if (Math.abs(r.dot(u0)) <= e0 && Math.abs(r.dot(u1)) <= e1 && Math.abs(r.dot(u2)) <= e2) {
                    sx += v.x; sy += v.y; sz += v.z; n++;
                }
            }
        }
        if (n > 0) {
            out.px = sx / n;
            out.py = sy / n;
            out.pz = sz / n;
        } else {
            double ex = e0 * Math.abs(u0.x) + e1 * Math.abs(u1.x) + e2 * Math.abs(u2.x);
            double ey = e0 * Math.abs(u0.y) + e1 * Math.abs(u1.y) + e2 * Math.abs(u2.y);
            double ez = e0 * Math.abs(u0.z) + e1 * Math.abs(u1.z) + e2 * Math.abs(u2.z);
            out.px = (Math.max(bx0, c.x - ex) + Math.min(bx1, c.x + ex)) / 2;
            out.py = (Math.max(by0, c.y - ey) + Math.min(by1, c.y + ey)) / 2;
            out.pz = (Math.max(bz0, c.z - ez) + Math.min(bz1, c.z + ez)) / 2;
        }
        return true;
    }

    /**
     * Two oriented boxes (car vs car): centre, unit axes, half extents each. On overlap fills out with the direction
     * that pushes box A out of box B by the least depth and a contact point (A's corners inside B, else B's inside A,
     * else the midpoint between the centres' projections). Static: no world needed.
     */
    public static boolean obbObb(Vec3 ca, Vec3[] ua, double[] ea, Vec3 cb, Vec3[] ub, double[] eb, Contact out) {
        Vec3 d = ca.sub(cb);
        double bestScore = Double.POSITIVE_INFINITY, bestDepth = 0;
        Vec3 best = Vec3.UP;
        for (int k = 0; k < 15; k++) {
            Vec3 a;
            boolean edge = false;
            if (k < 3) a = ua[k];
            else if (k < 6) a = ub[k - 3];
            else {
                a = ua[(k - 6) / 3].cross(ub[(k - 6) % 3]);
                double l = a.length();
                if (l < 1e-6) continue;
                a = a.scale(1 / l);
                edge = true;
            }
            double ra = ea[0] * Math.abs(a.dot(ua[0])) + ea[1] * Math.abs(a.dot(ua[1])) + ea[2] * Math.abs(a.dot(ua[2]));
            double rb = eb[0] * Math.abs(a.dot(ub[0])) + eb[1] * Math.abs(a.dot(ub[1])) + eb[2] * Math.abs(a.dot(ub[2]));
            double dist = a.dot(d);
            double depth = ra + rb - Math.abs(dist);
            if (depth <= 0) return false;
            // cars mostly meet side on: up or down only where that overlap is clearly the shallow one (one lands on the
            // other), or a low nose would slip under a tall side
            double score = (edge ? depth * 1.05 : depth) * (Math.abs(a.y) > 0.7 ? 3 : 1);
            if (score < bestScore) {
                bestScore = score;
                bestDepth = depth;
                best = dist >= 0 ? a : a.scale(-1);
            }
        }
        out.nx = best.x;
        out.ny = best.y;
        out.nz = best.z;
        out.depth = bestDepth;
        overlapPoint(ca, ua, ea, cb, ub, eb, out);
        return true;
    }

    /** The contact point of two oriented boxes that overlap (see {@link #obbObb}), into out.px, py, pz alone. */
    static void overlapPoint(Vec3 ca, Vec3[] ua, double[] ea, Vec3 cb, Vec3[] ub, double[] eb, Contact out) {
        Vec3 sum = Vec3.ZERO;
        int n = 0;
        for (int pass = 0; pass < 2 && n == 0; pass++) {
            Vec3 c = pass == 0 ? ca : cb, oc = pass == 0 ? cb : ca;
            Vec3[] u = pass == 0 ? ua : ub, ou = pass == 0 ? ub : ua;
            double[] e = pass == 0 ? ea : eb, oe = pass == 0 ? eb : ea;
            for (int i = 0; i < 8; i++) {
                Vec3 v = c.addScaled(u[0], (i & 1) == 0 ? M.neg(e[0]) : e[0]).addScaled(u[1], (i & 2) == 0 ? M.neg(e[1]) : e[1])
                        .addScaled(u[2], (i & 4) == 0 ? M.neg(e[2]) : e[2]);
                Vec3 r = v.sub(oc);
                if (Math.abs(r.dot(ou[0])) <= oe[0] && Math.abs(r.dot(ou[1])) <= oe[1] && Math.abs(r.dot(ou[2])) <= oe[2]) {
                    sum = sum.add(v);
                    n++;
                }
            }
        }
        Vec3 p = n > 0 ? sum.scale(1.0 / n) : ca.add(cb).scale(0.5);
        out.px = p.x;
        out.py = p.y;
        out.pz = p.z;
    }

    // ------------------------------------------------------------------------------------------------ fluids
    /** Fluid kind at a world point's column: the kind of the fluid whose surface is above y, else NONE. */
    public int fluidKindAt(double x, double y, double z) {
        int cx = (int) Math.floor(x), cy = (int) Math.floor(y), cz = (int) Math.floor(z);
        int k = world.fluid(cx, cy, cz);
        if (k != World.FLUID_NONE && y - cy <= world.fluidHeight(cx, cy, cz)) return k;
        return World.FLUID_NONE;
    }

    /**
     * Depth of fluid above a world point (0 = dry), looking up at most 3 cells; kind into kindOut[0].
     */
    public double fluidDepth(double x, double y, double z, int[] kindOut) {
        int cx = (int) Math.floor(x), cy = (int) Math.floor(y), cz = (int) Math.floor(z);
        kindOut[0] = World.FLUID_NONE;
        double top = Double.NEGATIVE_INFINITY;
        for (int k = 0; k < 4; k++) {
            int f = world.fluid(cx, cy + k, cz);
            if (f == World.FLUID_NONE) break;
            kindOut[0] = f;
            top = cy + k + world.fluidHeight(cx, cy + k, cz);
            if (world.fluidHeight(cx, cy + k, cz) < 1) break;
        }
        return top == Double.NEGATIVE_INFINITY ? 0 : Math.max(0, top - y);
    }
}
