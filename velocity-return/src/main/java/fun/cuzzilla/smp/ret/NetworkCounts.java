package fun.cuzzilla.smp.ret;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Map;

/**
 * The tab list's network line (owner 2026-12-23: "6 online: 3 smp · 1 kitpvp · 1 deathmatch · 1 brawl" on every server). Velocity
 * is the one place that knows who is on which server, so smp-return sends every backend the counts per server over
 * plugin messaging (channel {@code smp:network}); smp-polish turns them into the line (labels, order, colours there).
 * Pure encoding here, unit-tested; the Paper side decodes the same layout (core/NetworkLine.java).
 * <p>
 * Layout, version 1: byte 1, short n, then n x (UTF server name, short count). Names are Velocity's server names.
 */
final class NetworkCounts {
    static final String NAMESPACE = "smp", NAME = "network";
    static final int VERSION = 1;

    /**
     * Who is on which side server, for the smp only (friends' join pings, docs/FRIENDS-BASES-PLAN.md § 2; smp-polish
     * core/FriendPings.decode reads it). Version 2 on the same channel, which clients can neither send on nor see: an
     * older smp-polish ignores it. Layout: byte 2, short n, then n x (long, long: the player's UUID, UTF server name).
     */
    static final int VERSION_WHERE = 2;

    static byte[] encodeWhere(Map<java.util.UUID, String> where) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeByte(VERSION_WHERE);
            int n = Math.min(1000, where.size());
            out.writeShort(n);
            for (Map.Entry<java.util.UUID, String> e : where.entrySet()) {
                if (n-- <= 0) break;
                out.writeLong(e.getKey().getMostSignificantBits());
                out.writeLong(e.getKey().getLeastSignificantBits());
                out.writeUTF(e.getValue());
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return bytes.toByteArray();
    }

    private NetworkCounts() {}

    static byte[] encode(Map<String, Integer> counts) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeByte(VERSION);
            out.writeShort(counts.size());
            for (Map.Entry<String, Integer> e : counts.entrySet()) {
                out.writeUTF(e.getKey());
                out.writeShort(Math.max(0, Math.min(Short.MAX_VALUE, e.getValue())));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);       // a byte array never throws
        }
        return bytes.toByteArray();
    }
}
