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

    /**
     * Newest tab wins: the disconnect text for the OLD session when the same player connects again. Two lines (title,
     * detail). {@code toMuseum}: the new tab goes to Season 0; {@code fromSmp}: the old session was on the smp.
     */
    static String[] replacedLines(boolean toMuseum, boolean fromSmp) {
        String title = toMuseum ? "season 0 opened in another tab" : "the smp opened in another tab";
        return new String[] {title, fromSmp ? "this one's done · your smp spot is saved" : "this one's done"};
    }

    /** The handshake host the gateway uses for /connect/season0 (any case, port or trailing dot ignored). */
    static boolean isMuseumHost(String host, String museumHost) {
        if (host == null || museumHost == null || museumHost.isEmpty()) return false;
        String h = host.strip().toLowerCase(java.util.Locale.ROOT);
        int colon = h.lastIndexOf(':');
        if (colon > 0 && h.indexOf(':') == colon) h = h.substring(0, colon);
        while (h.endsWith(".")) h = h.substring(0, h.length() - 1);
        return h.equals(museumHost.toLowerCase(java.util.Locale.ROOT));
    }

    /** Velocity's own commands (/server, /velocity, /glist, /send) are console-only on this proxy. */
    static boolean deniedToPlayers(String perm) {
        return perm.startsWith("velocity.command.");
    }
}
