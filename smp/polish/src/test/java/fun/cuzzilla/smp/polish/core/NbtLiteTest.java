package fun.cuzzilla.smp.polish.core;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.*;

/** The player-file read-back of the chest shops: one long out of gzipped NBT, every tag type skipped right. */
class NbtLiteTest {

    interface Body { void write(DataOutputStream o) throws IOException; }

    static byte[] gz(Body b) throws IOException {
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        try (DataOutputStream o = new DataOutputStream(new GZIPOutputStream(raw))) {
            b.write(o);
        }
        return raw.toByteArray();
    }

    static void tag(DataOutputStream o, int t, String name) throws IOException {
        o.writeByte(t);
        o.writeUTF(name);
    }

    /** A player file with every tag type before the BukkitValues compound. */
    static byte[] player(boolean withValues, boolean withKey, long pseq) throws IOException {
        return gz(o -> {
            tag(o, 10, "");
            tag(o, 1, "b"); o.writeByte(1);
            tag(o, 2, "s"); o.writeShort(2);
            tag(o, 3, "i"); o.writeInt(3);
            tag(o, 4, "l"); o.writeLong(4);
            tag(o, 5, "f"); o.writeFloat(5);
            tag(o, 6, "d"); o.writeDouble(6);
            tag(o, 7, "ba"); o.writeInt(3); o.write(new byte[3]);
            tag(o, 8, "str"); o.writeUTF("hello");
            tag(o, 9, "list"); o.writeByte(10); o.writeInt(2);
            for (int i = 0; i < 2; i++) { tag(o, 4, "smp:shop-pseq"); o.writeLong(999); o.writeByte(0); }   // a decoy inside a list
            tag(o, 11, "ia"); o.writeInt(2); o.writeInt(1); o.writeInt(2);
            tag(o, 12, "la"); o.writeInt(1); o.writeLong(9);
            tag(o, 10, "Inventory"); tag(o, 4, "smp:shop-pseq"); o.writeLong(777); o.writeByte(0);   // a decoy elsewhere
            if (withValues) {
                tag(o, 10, "BukkitValues");
                tag(o, 8, "smppolish:radio"); o.writeUTF("x");
                tag(o, 3, "smp:shop-pseq-int"); o.writeInt(5);
                if (withKey) { tag(o, 4, "smp:shop-pseq"); o.writeLong(pseq); }
                o.writeByte(0);
            }
            tag(o, 8, "after"); o.writeUTF("tail");
            o.writeByte(0);
        });
    }

    long read(byte[] b) throws IOException {
        return NbtLite.readLong(new ByteArrayInputStream(b), "BukkitValues", "smp:shop-pseq", 0);
    }

    @Test
    void readsTheStampAndIgnoresDecoys() throws IOException {
        assertEquals(42, read(player(true, true, 42)));
        assertEquals(0, read(player(true, false, 0)), "no stamp yet: 0");
        assertEquals(0, read(player(false, false, 0)));
    }

    @Test
    void brokenFilesThrow() throws IOException {
        byte[] ok = player(true, true, 42);
        assertThrows(IOException.class, () -> read(Arrays.copyOf(ok, ok.length / 2)));
        assertThrows(IOException.class, () -> read(new byte[]{1, 2, 3}));
        assertThrows(IOException.class, () -> read(gz(o -> { tag(o, 8, ""); o.writeUTF("x"); })));
        assertThrows(IOException.class, () -> read(gz(o -> { tag(o, 10, ""); tag(o, 13, "bad"); })));
        assertThrows(IOException.class, () -> read(gz(o -> { tag(o, 10, ""); tag(o, 7, "neg"); o.writeInt(-1); })));
        assertThrows(IOException.class, () -> read(gz(o -> { tag(o, 10, ""); tag(o, 8, "s"); o.writeShort(100); })));
        assertThrows(IOException.class, () -> read(gz(o -> {
            tag(o, 10, "");
            for (int i = 0; i < 600; i++) tag(o, 10, "deep");
        })));
    }
}
