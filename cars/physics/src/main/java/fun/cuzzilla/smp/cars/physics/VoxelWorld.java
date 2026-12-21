package fun.cuzzilla.smp.cars.physics;

/**
 * {@link World} over a block grid: each cell is empty or a solid box from the cell's floor up to {@link Blocks#top}
 * (1 = full block, 0.5 = bottom slab, 0.9375 = dirt path, 0.125 = one snow layer...). Server and client both wrap their
 * block access in this, so a wheel's ray hits exactly the same box on both sides.
 */
public final class VoxelWorld implements World {
    /** The caller's block access (Paper world on the server, the client level in the browser). */
    public interface Blocks {
        /** Height of the solid part of cell (x,y,z), measured from the cell floor: 0 = empty (or passable), 1 = full. */
        double top(int x, int y, int z);

        /** Surface id of the cell for {@link Surfaces} (e.g. a road id for concrete or paths). */
        int surface(int x, int y, int z);
    }

    private static final double INF = Double.POSITIVE_INFINITY;
    private final Blocks blocks;

    public VoxelWorld(Blocks blocks) {
        this.blocks = blocks;
    }

    private static int floor(double v) { return (int) Math.floor(v); }

    @Override
    public boolean raycast(double ox, double oy, double oz, double dx, double dy, double dz, double maxDist, Hit hit) {
        int ix = floor(ox), iy = floor(oy), iz = floor(oz);
        int sx = dx > 0 ? 1 : dx < 0 ? -1 : 0, sy = dy > 0 ? 1 : dy < 0 ? -1 : 0, sz = dz > 0 ? 1 : dz < 0 ? -1 : 0;
        double tdx = dx != 0 ? 1 / Math.abs(dx) : INF, tdy = dy != 0 ? 1 / Math.abs(dy) : INF, tdz = dz != 0 ? 1 / Math.abs(dz) : INF;
        double tmx = dx > 0 ? (ix + 1 - ox) * tdx : dx < 0 ? (ox - ix) * tdx : INF;
        double tmy = dy > 0 ? (iy + 1 - oy) * tdy : dy < 0 ? (oy - iy) * tdy : INF;
        double tmz = dz > 0 ? (iz + 1 - oz) * tdz : dz < 0 ? (oz - iz) * tdz : INF;
        double t = 0;
        for (int n = 0; n < 512 && t <= maxDist; n++) {
            double h = blocks.top(ix, iy, iz);
            if (h > 0 && boxHit(ox, oy, oz, dx, dy, dz, ix, iy, iz, ix + 1, iy + h, iz + 1, maxDist, hit)) {
                hit.surface = blocks.surface(ix, iy, iz);
                return true;
            }
            if (tmx <= tmy && tmx <= tmz) {
                t = tmx;
                tmx += tdx;
                ix += sx;
            } else if (tmy <= tmz) {
                t = tmy;
                tmy += tdy;
                iy += sy;
            } else {
                t = tmz;
                tmz += tdz;
                iz += sz;
            }
        }
        return false;
    }

    /** Ray vs box (slab method); a ray starting inside the box hits at 0 with an upward normal. */
    static boolean boxHit(double ox, double oy, double oz, double dx, double dy, double dz,
                          double x0, double y0, double z0, double x1, double y1, double z1, double maxDist, Hit hit) {
        double near = -INF, far = INF;
        int axis = -1;
        double[] o = {ox, oy, oz}, d = {dx, dy, dz}, lo = {x0, y0, z0}, hi = {x1, y1, z1};
        for (int a = 0; a < 3; a++) {
            if (d[a] == 0) {
                if (o[a] < lo[a] || o[a] > hi[a]) return false;
                continue;
            }
            double t0 = (lo[a] - o[a]) / d[a], t1 = (hi[a] - o[a]) / d[a];
            if (t0 > t1) {
                double s = t0;
                t0 = t1;
                t1 = s;
            }
            if (t0 > near) {
                near = t0;
                axis = a;
            }
            if (t1 < far) far = t1;
            if (near > far) return false;
        }
        if (far < 0 || near > maxDist) return false;
        if (near < 0 || axis < 0) {                    // starts inside: sunk into the block
            hit.distance = 0;
            hit.nx = 0;
            hit.ny = 1;
            hit.nz = 0;
            return true;
        }
        hit.distance = near;
        hit.nx = axis == 0 ? -Math.signum(dx) : 0;
        hit.ny = axis == 1 ? -Math.signum(dy) : 0;
        hit.nz = axis == 2 ? -Math.signum(dz) : 0;
        return true;
    }

    @Override
    public boolean solidBox(double x, double y, double z, Box box) {
        int ix = floor(x), iy = floor(y), iz = floor(z);
        double h = blocks.top(ix, iy, iz);
        if (h <= 0 || y >= iy + h) return false;
        box.set(ix, iy, iz, ix + 1, iy + h, iz + 1);
        return true;
    }
}
