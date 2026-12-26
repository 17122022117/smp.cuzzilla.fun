package fun.cuzzilla.smp.polish.core.schem;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.zip.GZIPOutputStream;

/**
 * One region as a .litematic (gzip NBT, Litematica version 6), the layout gateway/smpgate/schematics.py reads: palette
 * + indices packed back to back across 64-bit words, lowest bits first. No tile entities, no entities.
 */
public final class LitematicWriter {
    private static final int END = 0, INT = 3, STRING = 8, LIST = 9, COMPOUND = 10, LONG_ARRAY = 12;

    private LitematicWriter() {}

    static int bitsFor(int paletteSize) {
        return Math.max(2, 32 - Integer.numberOfLeadingZeros(paletteSize - 1));
    }

    public static byte[] write(String name, int dataVersion, BuildCells b) {
        var bytes = new ByteArrayOutputStream(1 << 16);
        try (var out = new DataOutputStream(new GZIPOutputStream(bytes, 1 << 13))) {
            nbt(out, name, dataVersion, b);
        } catch (IOException e) {
            throw new UncheckedIOException(e);      // (memory only: can't happen)
        }
        return bytes.toByteArray();
    }

    static void nbt(DataOutputStream out, String name, int dataVersion, BuildCells b) throws IOException {
        tag(out, COMPOUND, "");
        intTag(out, "Version", 6);
        intTag(out, "MinecraftDataVersion", dataVersion);
        tag(out, COMPOUND, "Metadata");
        stringTag(out, "Name", name);
        out.writeByte(END);
        tag(out, COMPOUND, "Regions");
        tag(out, COMPOUND, "build");
        xyz(out, "Position", 0, 0, 0);
        xyz(out, "Size", b.sx, b.sy, b.sz);
        List<String> palette = b.palette();
        tag(out, LIST, "BlockStatePalette");
        out.writeByte(COMPOUND);
        out.writeInt(palette.size());
        for (String state : palette) state(out, state);
        states(out, b);
        out.writeByte(END);     // build
        out.writeByte(END);     // Regions
        out.writeByte(END);     // the root
    }

    /** "minecraft:oak_stairs[facing=north,half=bottom]" -> {Name, Properties}. */
    private static void state(DataOutputStream out, String state) throws IOException {
        int open = state.indexOf('[');
        stringTag(out, "Name", open < 0 ? state : state.substring(0, open));
        if (open >= 0 && open + 2 < state.length()) {
            tag(out, COMPOUND, "Properties");
            for (String kv : state.substring(open + 1, state.length() - 1).split(",")) {
                int eq = kv.indexOf('=');
                stringTag(out, kv.substring(0, eq), kv.substring(eq + 1));
            }
            out.writeByte(END);
        }
        out.writeByte(END);
    }

    private static void states(DataOutputStream out, BuildCells b) throws IOException {
        int bits = bitsFor(b.paletteSize());
        tag(out, LONG_ARRAY, "BlockStates");
        out.writeInt(Math.toIntExact(((long) b.cells.length * bits + 63) / 64));
        long word = 0;
        int used = 0;
        for (short c : b.cells) {
            long v = c;
            word |= v << used;
            used += bits;
            if (used >= 64) {
                out.writeLong(word);
                used -= 64;
                word = used == 0 ? 0 : v >>> (bits - used);      // the part that didn't fit
            }
        }
        if (used > 0) out.writeLong(word);
    }

    private static void xyz(DataOutputStream out, String name, int x, int y, int z) throws IOException {
        tag(out, COMPOUND, name);
        intTag(out, "x", x);
        intTag(out, "y", y);
        intTag(out, "z", z);
        out.writeByte(END);
    }

    private static void tag(DataOutputStream out, int type, String name) throws IOException {
        out.writeByte(type);
        out.writeUTF(name);
    }

    private static void intTag(DataOutputStream out, String name, int v) throws IOException {
        tag(out, INT, name);
        out.writeInt(v);
    }

    private static void stringTag(DataOutputStream out, String name, String v) throws IOException {
        tag(out, STRING, name);
        out.writeUTF(v);
    }
}
