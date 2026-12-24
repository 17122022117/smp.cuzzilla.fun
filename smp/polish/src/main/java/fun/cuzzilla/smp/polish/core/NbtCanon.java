package fun.cuzzilla.smp.polish.core;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.GZIPInputStream;

/**
 * The identity hash of a serialized item (red team 12-24 #9). ItemStack.serializeAsBytes writes NBT compounds in their
 * map's iteration order, so two items that are equal (isSimilar: the component maps are equal) can serialize to
 * different bytes. The hash is taken over a canonical form instead: every compound's keys sorted, recursively. Lists
 * and arrays keep their order (it is part of the value). Bytes that aren't NBT hash as they are (tests, fakes).
 */
public final class NbtCanon {
    private static final int MAX_DEPTH = 512;

    private NbtCanon() {}

    /** SHA-256 (hex) of the canonical form; of the raw bytes when they don't parse as (gzipped) NBT. */
    public static String hash(byte[] serialized) {
        byte[] c;
        try {
            c = canonical(serialized);
        } catch (IOException | RuntimeException e) {
            c = null;
        }
        try {
            MessageDigest d = MessageDigest.getInstance("SHA-256");
            if (c == null) return HexFormat.of().formatHex(d.digest(serialized));
            d.update((byte) 'N');                               // (a canonical form never hashes like some raw bytes)
            return HexFormat.of().formatHex(d.digest(c));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The canonical encoding: root tag type + name + payload, compounds sorted by key. */
    public static byte[] canonical(byte[] serialized) throws IOException {
        InputStream raw = new ByteArrayInputStream(serialized);
        if (serialized.length >= 2 && (serialized[0] & 0xff) == 0x1f && (serialized[1] & 0xff) == 0x8b) raw = new GZIPInputStream(raw);
        DataInputStream in = new DataInputStream(raw);
        int type = in.readUnsignedByte();
        if (type != 10) throw new IOException("root is not a compound: " + type);
        String name = in.readUTF();
        Object v = read(in, type, 0);
        if (in.read() != -1) throw new IOException("trailing bytes");
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bo);
        out.writeByte(type);
        out.writeUTF(name);
        write(out, type, v);
        out.flush();
        return bo.toByteArray();
    }

    private record Tag(int type, Object value) {}
    private record ListTag(int elem, java.util.List<Object> values) {}

    private static Object read(DataInputStream in, int t, int depth) throws IOException {
        if (depth > MAX_DEPTH) throw new IOException("too deep");
        return switch (t) {
            case 1 -> in.readByte();
            case 2 -> in.readShort();
            case 3 -> in.readInt();
            case 4 -> in.readLong();
            case 5 -> in.readInt();                              // float/double: kept as their bits (exact)
            case 6 -> in.readLong();
            case 7 -> { byte[] b = new byte[len(in)]; in.readFully(b); yield b; }
            case 8 -> in.readUTF();
            case 9 -> {
                int et = in.readUnsignedByte(), n = len(in);
                java.util.List<Object> l = new java.util.ArrayList<>(Math.min(n, 4096));
                for (int i = 0; i < n; i++) l.add(read(in, et, depth + 1));
                yield new ListTag(et, l);
            }
            case 10 -> {
                Map<String, Tag> m = new TreeMap<>();
                while (true) {
                    int ct = in.readUnsignedByte();
                    if (ct == 0) break;
                    String k = in.readUTF();
                    if (m.put(k, new Tag(ct, read(in, ct, depth + 1))) != null) throw new IOException("duplicate key " + k);
                }
                yield m;
            }
            case 11 -> { int n = len(in); int[] a = new int[n]; for (int i = 0; i < n; i++) a[i] = in.readInt(); yield a; }
            case 12 -> { int n = len(in); long[] a = new long[n]; for (int i = 0; i < n; i++) a[i] = in.readLong(); yield a; }
            default -> throw new IOException("bad tag type " + t);
        };
    }

    @SuppressWarnings("unchecked")
    private static void write(DataOutputStream out, int t, Object v) throws IOException {
        switch (t) {
            case 1 -> out.writeByte((Byte) v);
            case 2 -> out.writeShort((Short) v);
            case 3, 5 -> out.writeInt((Integer) v);
            case 4, 6 -> out.writeLong((Long) v);
            case 7 -> { byte[] b = (byte[]) v; out.writeInt(b.length); out.write(b); }
            case 8 -> out.write(utf((String) v));
            case 9 -> {
                ListTag l = (ListTag) v;
                out.writeByte(l.elem());
                out.writeInt(l.values().size());
                for (Object o : l.values()) write(out, l.elem(), o);
            }
            case 10 -> {
                for (Map.Entry<String, Tag> e : ((Map<String, Tag>) v).entrySet()) {
                    out.writeByte(e.getValue().type());
                    out.write(utf(e.getKey()));
                    write(out, e.getValue().type(), e.getValue().value());
                }
                out.writeByte(0);
            }
            case 11 -> { int[] a = (int[]) v; out.writeInt(a.length); for (int x : a) out.writeInt(x); }
            case 12 -> { long[] a = (long[]) v; out.writeInt(a.length); for (long x : a) out.writeLong(x); }
            default -> throw new IOException("bad tag type " + t);
        }
    }

    /** writeUTF without its 64 KB limit surprise: same encoding (modified UTF-8 is what readUTF read). */
    private static byte[] utf(String s) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        new DataOutputStream(b).writeUTF(s);
        return b.toByteArray();
    }

    private static int len(DataInputStream in) throws IOException {
        int n = in.readInt();
        if (n < 0 || n > 64 * 1024 * 1024) throw new IOException("bad length " + n);
        return n;
    }
}
