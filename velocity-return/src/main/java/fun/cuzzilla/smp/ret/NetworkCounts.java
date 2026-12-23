package fun.cuzzilla.smp.ret;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Map;

/**
 * The tab list's network line (owner 2026-12-23: "5 online: 3 smp · 1 kitpvp · 1 deathmatch" on every server). Velocity
 * is the one place that knows who is on which server, so smp-return sends every backend the counts per server over
 * plugin messaging (channel {@code smp:network}); smp-polish turns them into the line (labels, order, colours there).
 * Pure encoding here, unit-tested; the Paper side decodes the same layout (core/NetworkLine.java).
 * <p>
 * Layout, version 1: byte 1, short n, then n x (UTF server name, short count). Names are Velocity's server names.
 */
final class NetworkCounts {
    static final String NAMESPACE = "smp", NAME = "network";
    static final int VERSION = 1;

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
