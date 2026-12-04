package fun.cuzzilla.smp.ret;

/**
 * When to send waiting players back: the smp must answer {@code needed} pings in a row (a server that just opened
 * its port may still be finishing startup), and a player whose transfer failed waits {@code retryMillis} before the
 * next try. Pure logic, no Velocity types (unit-tested).
 */
final class ReturnState {
    private final int needed;
    private int streak;

    ReturnState(int needed) { this.needed = needed; }

    /** Feed one ping result; true = the smp is ready to take players. */
    boolean ping(boolean up) {
        streak = up ? streak + 1 : 0;
        return streak >= needed;
    }

    static boolean mayRetry(long lastFailMillis, long now, long retryMillis) {
        return lastFailMillis == 0 || now - lastFailMillis >= retryMillis;
    }

    /** "reconnecting" with 0-3 dots, cycling with the tick count. */
    static String dots(long tick) {
        return ".".repeat((int) (tick % 4));
    }

    /** Velocity's own commands (/server, /velocity, /glist, /send) are console-only on this proxy. */
    static boolean deniedToPlayers(String perm) {
        return perm.startsWith("velocity.command.");
    }
}
