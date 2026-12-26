package fun.cuzzilla.smp.polish.core;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * When a friend's arrival is worth a ping (docs/FRIENDS-BASES-PLAN.md § 2): joining the smp or a side server, never within
 * {@link #RELOG_MS} of having been on that same server (a relog, a page refresh, hopping back and forth). Side servers come
 * from smp-return's list of who is where ({@link #decode}, velocity-return NetworkCounts.encodeWhere). Pure.
 */
public final class FriendPings {
    public static final long RELOG_MS = 60_000;
    /** A list older than this says nothing about who arrived since (nobody was on the smp to carry the next one). */
    public static final long STALE_MS = 20_000;

    public record Arrival(UUID who, String server) {}
    private record Spot(UUID who, String server) {}

    private final Map<Spot, Long> lastSeen = new HashMap<>();
    private Map<UUID, String> where = Map.of();
    private long whereAt = Long.MIN_VALUE / 2;

    /** Someone left {@code server} just now. */
    public void left(UUID who, String server, long now) {
        lastSeen.put(new Spot(who, server), now);
        lastSeen.values().removeIf(t -> now - t >= RELOG_MS);
    }

    /** Someone came onto {@code server} just now: worth a ping? */
    public boolean arrived(UUID who, String server, long now) {
        Long t = lastSeen.get(new Spot(who, server));
        return t == null || now - t >= RELOG_MS;
    }

    /** A new list of who is on which side server; returns who arrived somewhere since the last one. */
    public List<Arrival> update(Map<UUID, String> list, long now) {
        List<Arrival> out = new ArrayList<>();
        boolean known = now - whereAt <= STALE_MS;
        if (known) {
            where.forEach((who, server) -> { if (!server.equals(list.get(who))) left(who, server, now); });
            list.forEach((who, server) -> {
                if (!server.equals(where.get(who)) && arrived(who, server, now)) out.add(new Arrival(who, server));
            });
        }
        where = Map.copyOf(list);
        whereAt = now;
        return out;
    }

    /** The side server this player is on, or null (not known counts as not there). */
    public String whereIs(UUID who, long now) {
        return now - whereAt <= STALE_MS ? where.get(who) : null;
    }

    /** smp:network version 2: byte 2, short n, n x (long, long, UTF server); null for anything else. */
    public static Map<UUID, String> decode(byte[] data) {
        if (data == null) return null;
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(data))) {
            if (in.readByte() != 2) return null;
            int n = in.readShort();
            if (n < 0 || n > 1000) return null;
            Map<UUID, String> out = new LinkedHashMap<>();
            for (int i = 0; i < n; i++) out.put(new UUID(in.readLong(), in.readLong()), in.readUTF());
            return in.read() == -1 ? out : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }
}
