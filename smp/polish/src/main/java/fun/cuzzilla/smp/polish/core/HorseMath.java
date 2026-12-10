package fun.cuzzilla.smp.polish.core;

/**
 * Horse stats (owner 2026-12-10): what a horse's attributes mean in blocks. Speed: the movement_speed attribute times
 * 42.16 is blocks per second (vanilla's ground movement per tick ×20 with the 0.91·0.6 friction loop). Jump: the
 * Minecraft wiki's fit of measured heights for the jump_strength attribute (0.4 → 1.1 blocks, 1.0 → 5.29; plain
 * player-jump gravity would overshoot, horses don't jump like players).
 */
public final class HorseMath {
    private HorseMath() {}

    public static double blocksPerSecond(double movementSpeed) {
        return movementSpeed * 42.157787584;
    }

    public static double jumpHeight(double s) {
        return Math.max(0, -0.1817584952 * s * s * s + 3.689713992 * s * s + 2.128599134 * s - 0.343930367);
    }

    /** "11.2" style, one decimal, dot separator whatever the server locale. */
    public static String one(double v) {
        return String.format(java.util.Locale.ROOT, "%.1f", v);
    }
}
