package fun.cuzzilla.smp.polish.core;

/** The world border as the parking rules see it (the physics' wall is cars.physics.Border): how far past it, and the way back in. */
public record CarBorder(double minX, double minZ, double maxX, double maxZ) {
    public static CarBorder of(double centreX, double centreZ, double size) {
        double h = size / 2;
        return new CarBorder(centreX - h, centreZ - h, centreX + h, centreZ + h);
    }

    /** How far this rectangle reaches past the border at its worst side (blocks); 0 or less = all of it is inside. */
    public double past(double x0, double z0, double x1, double z1) {
        return Math.max(Math.max(minX - x0, x1 - maxX), Math.max(minZ - z0, z1 - maxZ));
    }

    /**
     * The shortest move {dx, dz} that has the rectangle inside by {@code margin} on every side it was past or too near;
     * null when the border is too small for it.
     */
    public double[] inside(double x0, double z0, double x1, double z1, double margin) {
        if (x1 - x0 + 2 * margin > maxX - minX || z1 - z0 + 2 * margin > maxZ - minZ) return null;
        return new double[] {axis(x0, x1, minX + margin, maxX - margin), axis(z0, z1, minZ + margin, maxZ - margin)};
    }

    private static double axis(double lo, double hi, double min, double max) {
        return lo < min ? min - lo : hi > max ? max - hi : 0;
    }
}
