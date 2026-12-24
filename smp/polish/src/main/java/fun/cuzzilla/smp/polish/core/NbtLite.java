package fun.cuzzilla.smp.polish.core;

import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.util.zip.GZIPInputStream;

/**
 * Reads one long out of a saved player file (gzipped NBT), for the chest shops' save read-back
 * (docs/CHEST-SHOPS-PLAN.md § 4 step 6): {@code root.BukkitValues["smp:shop-pseq"]}. Only walks the structure; never
 * builds the whole tree. A file that isn't valid NBT throws {@link IOException}.
 */
public final class NbtLite {
    private NbtLite() {}

    private static final int MAX_DEPTH = 512;

    /** The long at {@code root.<compound>.<key>}, or {@code missing} when the compound or the key isn't there. */
    public static long readLong(InputStream gz, String compound, String key, long missing) throws IOException {
        try (DataInputStream in = new DataInputStream(new GZIPInputStream(gz))) {
            int type = in.readUnsignedByte();
            if (type != 10) throw new IOException("root is not a compound (" + type + ")");
            in.readUTF();                                   // root name
            long[] out = {missing};
            boolean[] found = {false};
            compound(in, 0, (name, t, s) -> {
                if (!name.equals(compound) || t != 10) return false;
                compound(s, 1, (k, tt, ss) -> {
                    if (!k.equals(key) || tt != 4) return false;
                    out[0] = ss.readLong();
                    found[0] = true;
                    return true;
                });
                return true;
            });
            return out[0];
        } catch (EOFException e) {
            throw new IOException("truncated NBT", e);
        }
    }

    @FunctionalInterface
    private interface Visitor {
        /** true = this visitor consumed the payload itself. */
        boolean visit(String name, int type, DataInputStream in) throws IOException;
    }

    private static void compound(DataInputStream in, int depth, Visitor v) throws IOException {
        if (depth > MAX_DEPTH) throw new IOException("NBT too deep");
        while (true) {
            int t = in.readUnsignedByte();
            if (t == 0) return;
            String name = in.readUTF();
            if (v == null || !v.visit(name, t, in)) skip(in, t, depth + 1);
        }
    }

    private static void skip(DataInputStream in, int t, int depth) throws IOException {
        if (depth > MAX_DEPTH) throw new IOException("NBT too deep");
        switch (t) {
            case 1 -> skipN(in, 1);
            case 2 -> skipN(in, 2);
            case 3, 5 -> skipN(in, 4);
            case 4, 6 -> skipN(in, 8);
            case 7 -> skipN(in, len(in));
            case 8 -> skipN(in, in.readUnsignedShort());
            case 9 -> {
                int et = in.readUnsignedByte();
                int n = len(in);
                for (int i = 0; i < n; i++) skip(in, et, depth + 1);
            }
            case 10 -> compound(in, depth, null);
            case 11 -> skipN(in, 4L * len(in));
            case 12 -> skipN(in, 8L * len(in));
            default -> throw new IOException("bad NBT tag " + t);
        }
    }

    private static int len(DataInputStream in) throws IOException {
        int n = in.readInt();
        if (n < 0) throw new IOException("negative NBT length");
        return n;
    }

    private static void skipN(DataInputStream in, long n) throws IOException {
        while (n > 0) {
            long s = in.skip(n);
            if (s <= 0) {
                if (in.read() < 0) throw new EOFException();
                s = 1;
            }
            n -= s;
        }
    }
}
