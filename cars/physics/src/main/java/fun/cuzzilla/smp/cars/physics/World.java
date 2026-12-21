package fun.cuzzilla.smp.cars.physics;

/**
 * What the physics needs to know about the world. The server implements it over Paper's blocks, the client over the
 * client level; both usually through {@link VoxelWorld}, so the answers (and the car) agree.
 */
public interface World {
    /** A ray hit, filled by {@link #raycast}. */
    final class Hit {
        public double distance;
        public double nx, ny = 1, nz;
        /** Surface id for {@link Surfaces} (the block under the wheel). */
        public int surface;
    }

    /** An axis-aligned solid box, filled by {@link #solidBox}. */
    final class Box {
        public double minX, minY, minZ, maxX, maxY, maxZ;

        public void set(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            this.minX = minX;
            this.minY = minY;
            this.minZ = minZ;
            this.maxX = maxX;
            this.maxY = maxY;
            this.maxZ = maxZ;
        }
    }

    /**
     * Casts a ray from (ox,oy,oz) along the unit direction (dx,dy,dz) for at most maxDist. On a hit fills {@code hit}
     * (distance, outward surface normal, surface id) and returns true.
     */
    boolean raycast(double ox, double oy, double oz, double dx, double dy, double dz, double maxDist, Hit hit);

    /** If the point lies inside solid geometry, writes that solid's box into {@code box} and returns true. */
    boolean solidBox(double x, double y, double z, Box box);
}
