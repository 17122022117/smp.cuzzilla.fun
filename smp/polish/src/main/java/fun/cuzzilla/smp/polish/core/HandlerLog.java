package fun.cuzzilla.smp.polish.core;

import java.util.HashMap;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The log for what throws while a client's message is handled: who sent it and the stack trace, one entry a minute per
 * kind (the message, the exception's class and the line of ours it came from), so a bad client can't flood the log and
 * a second bug isn't hidden behind the first. The next entry of a kind says how many were left out. Server thread only.
 */
public final class HandlerLog {
    private static final long EVERY_MS = 60_000;
    private final Logger log;
    /** Per kind: {when it was logged last, how many were left out since}. Kinds are places in our code: a handful. */
    private final Map<String, long[]> kinds = new HashMap<>();

    public HandlerLog(Logger log) {
        this.log = log;
    }

    public void failed(String message, String player, Throwable e, long nowMs) {
        String kind = message + " " + e.getClass().getName() + " " + place(e);
        long[] k = kinds.get(kind);
        if (k != null && nowMs - k[0] < EVERY_MS) {
            k[1]++;
            return;
        }
        log.log(Level.WARNING, message + " from " + player + " failed" + (k != null && k[1] > 0 ? " (and " + k[1] + " more like it since the last entry)" : ""), e);
        kinds.put(kind, new long[] {nowMs, 0});
    }

    private static String place(Throwable e) {
        StackTraceElement[] at = e.getStackTrace();          // (empty: the JVM leaves it out of one thrown very often)
        for (StackTraceElement s : at) {
            if (s.getClassName().startsWith("fun.cuzzilla.")) return s.getClassName() + ":" + s.getLineNumber();
        }
        return at.length == 0 ? "" : at[0].getClassName() + ":" + at[0].getLineNumber();
    }
}
