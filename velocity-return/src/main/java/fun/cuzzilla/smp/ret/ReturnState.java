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
     * detail). {@code to}: where the new tab goes ("season 0", "kitpvp", "brawl"; null = the smp, see {@link #destination});
     * {@code fromSmp}: the old session was on the smp.
     */
    static String[] replacedLines(String to, boolean fromSmp) {
        String title = (to == null ? "the smp" : to) + " opened in another tab";
        return new String[] {title, fromSmp ? "this one's done · your smp spot is saved" : "this one's done"};
    }

    /** Where a handshake host leads: "season 0" (/connect/season0), "kitpvp" (/connect/kitpvp), "brawl" …, or null (the smp). */
    /** A session younger than this isn't replaced by a newer tab (two loading tabs used to kick each other in turn). */
    static final long REPLACE_COOLDOWN_MS = 10_000;

    static boolean tooSoon(Long joinedAt, long now) {
        return joinedAt != null && now - joinedAt < REPLACE_COOLDOWN_MS;
    }

    /** The Velocity server name behind a destination label (null = the smp). */
    static String serverFor(String destination) {
        if ("season 0".equals(destination)) return "museum";
        if ("kitpvp".equals(destination)) return "kitpvp";
        if ("deathmatch".equals(destination)) return "fps";
        if ("racing".equals(destination)) return "race";
        if ("plots".equals(destination)) return "plots";
        if ("brawl".equals(destination)) return "brawl";
        return null;
    }

    static String destination(String host, String museumHost, String kitpvpHost) {
        return destination(host, museumHost, kitpvpHost, null);
    }

    /** ... plus "deathmatch" (/connect/fps, the guns test range). */
    static String destination(String host, String museumHost, String kitpvpHost, String fpsHost) {
        return destination(host, museumHost, kitpvpHost, fpsHost, null);
    }

    /** ... plus "racing" (/connect/race, the racing server: docs/RACING-PLAN.md). */
    static String destination(String host, String museumHost, String kitpvpHost, String fpsHost, String raceHost) {
        return destination(host, museumHost, kitpvpHost, fpsHost, raceHost, null);
    }

    /** ... plus "plots" (/connect/plots, the plot server: docs/PLOTWORLD-PLAN.md). */
    static String destination(String host, String museumHost, String kitpvpHost, String fpsHost, String raceHost, String plotsHost) {
        return destination(host, museumHost, kitpvpHost, fpsHost, raceHost, plotsHost, null);
    }

    /** ... plus "brawl" (/connect/brawl: docs/BRAWL-PLAN.md). */
    static String destination(String host, String museumHost, String kitpvpHost, String fpsHost, String raceHost, String plotsHost,
                              String brawlHost) {
        if (isHost(host, brawlHost)) return "brawl";
        if (isHost(host, museumHost)) return "season 0";
        if (isHost(host, kitpvpHost)) return "kitpvp";
        if (isHost(host, fpsHost)) return "deathmatch";
        if (isHost(host, raceHost)) return "racing";
        if (isHost(host, plotsHost)) return "plots";
        return null;
    }

    /**
     * A side server's handshake host while it is live (env RACE_LIVE, PLOTS_LIVE or BRAWL_LIVE "1"/"true"/"yes"), else null (nothing is
     * ever called "racing", "plots" or "brawl" before it opens).
     */
    static String liveHost(String live, String host) {
        if (live == null) return null;
        String v = live.strip().toLowerCase(java.util.Locale.ROOT);
        return v.equals("1") || v.equals("true") || v.equals("yes") ? host : null;
    }

    /** The handshake host the gateway uses for a side server (any case, port or trailing dot ignored). */
    static boolean isHost(String host, String museumHost) {
        if (host == null || museumHost == null || museumHost.isEmpty()) return false;
        String h = host.strip().toLowerCase(java.util.Locale.ROOT);
        int colon = h.lastIndexOf(':');
        if (colon > 0 && h.indexOf(':') == colon) h = h.substring(0, colon);
        while (h.endsWith(".")) h = h.substring(0, h.length() - 1);
        return h.equals(museumHost.toLowerCase(java.util.Locale.ROOT));
    }

    /**
     * Newest tab wins only for a real new tab: the incoming connection must still be open and this must be its first
     * login attempt. A dead or repeated attempt never kicks the player who is online.
     */
    static boolean mayReplace(boolean connectionActive, boolean firstLoginOnConnection) {
        return connectionActive && firstLoginOnConnection;
    }

    /** Remembers connections that already tried to log in (weak: forgotten when Velocity drops them). */
    static final class SeenConnections {
        private final java.util.Set<Object> seen =
                java.util.Collections.synchronizedSet(java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>()));

        /** True the first time a connection is offered, false on every later call. */
        boolean first(Object connection) { return seen.add(connection); }
    }

    /**
     * A kick from the smp: true = keep Velocity's redirect to the waiting room (a shutdown/restart, or no reason at
     * all, i.e. a crash), false = really disconnect with the smp's reason (/kick, /ban, anti-cheat). {@code reason} is
     * the plain text, or the translation key for a translatable reason; null when there was none.
     */
    static boolean keepsLimboRedirect(String reason) {
        if (reason == null || reason.isBlank()) return true;
        String r = reason.toLowerCase(java.util.Locale.ROOT);
        return r.contains("server closed") || r.contains("restarting") || r.contains("server_shutdown")
                || r.contains("shutting down") || r.contains("server_restart") || velocityConnectionError(r);
    }

    /**
     * Not a kick at all: the backend's socket just closed (kill -9, the OOM killer, a container that lost power) and
     * Velocity makes up the reason itself ("An internal server connection error occurred.", or "Your connection to smp
     * encountered a problem."). Both the translation key and the English text, whichever the event carries.
     */
    private static boolean velocityConnectionError(String lower) {
        return lower.contains("velocity.error.internal-server-connection-error")
                || lower.contains("velocity.error.connected-server-error")
                || lower.contains("internal server connection error")
                || (lower.startsWith("your connection to ") && lower.contains("encountered a problem"));
    }

    /**
     * Is the smp frozen? Fed one ping result per tick while players are on it; true once {@code needed} pings in a row
     * went unanswered (and on every further miss). Pings are answered off the main thread, so a slow tick or a world
     * save never counts: only a JVM that stands still (a long GC pause, a disk stall) or a dead network path.
     */
    static final class Outage {
        private final int needed;
        private int misses;

        Outage(int needed) { this.needed = needed; }

        boolean ping(boolean up) {
            misses = up ? 0 : misses + 1;
            return misses >= needed;
        }

        void reset() { misses = 0; }
    }

    /** What players call a side server, by its Velocity name; null = not a side server (the smp, the waiting room). */
    static String calledBy(String server) {
        for (String label : new String[] {"season 0", "kitpvp", "deathmatch", "racing", "plots", "brawl"}) {
            if (server.equals(serverFor(label))) return label;
        }
        return null;
    }

    /**
     * A side server that didn't say goodbye (crashed, no power, its computer or the way to it gone): the lines the player reads
     * instead of Velocity's "internal server connection error". Null = it did say something (a kick, a restart): keep that.
     */
    static String[] lostLines(String server, String reason) {
        String label = calledBy(server);
        boolean said = reason != null && !reason.isBlank() && !velocityConnectionError(reason.toLowerCase(java.util.Locale.ROOT));
        if (label == null || said) return null;
        return new String[] {label + " isn't answering right now", "the smp runs as always · reload this page to wait or go back"};
    }

    /** Velocity's own commands (/server, /velocity, /glist, /send) are console-only on this proxy. */
    static boolean deniedToPlayers(String perm) {
        return perm.startsWith("velocity.command.");
    }
}
