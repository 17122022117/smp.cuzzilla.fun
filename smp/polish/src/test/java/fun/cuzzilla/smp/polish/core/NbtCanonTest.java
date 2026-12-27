package fun.cuzzilla.smp.polish.core;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;

/** Red team 12-24 #9: equal items whose NBT keys come in another order are the same item. */
class NbtCanonTest {

    /** {id: "minecraft:diamond_sword", count: 1, components: {a: 1b, b: "x", c: [1, 2]}} in the given key order. */
    static byte[] item(boolean swapped, boolean gzip, String b) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        DataOutputStream o = new DataOutputStream(bo);
        o.writeByte(10); o.writeUTF("");
        Runnable[] parts = new Runnable[2];
        o.writeByte(8); o.writeUTF("id"); o.writeUTF("minecraft:diamond_sword");
        o.writeByte(3); o.writeUTF("DataVersion"); o.writeInt(4700);
        o.writeByte(10); o.writeUTF("components");
        if (!swapped) {
            o.writeByte(1); o.writeUTF("a"); o.writeByte(1);
            o.writeByte(8); o.writeUTF("b"); o.writeUTF(b);
        } else {
            o.writeByte(8); o.writeUTF("b"); o.writeUTF(b);
            o.writeByte(1); o.writeUTF("a"); o.writeByte(1);
        }
        o.writeByte(9); o.writeUTF("c"); o.writeByte(3); o.writeInt(2); o.writeInt(1); o.writeInt(2);
        o.writeByte(11); o.writeUTF("d"); o.writeInt(1); o.writeInt(7);
        o.writeByte(12); o.writeUTF("e"); o.writeInt(1); o.writeLong(8);
        o.writeByte(7); o.writeUTF("f"); o.writeInt(2); o.writeByte(1); o.writeByte(2);
        o.writeByte(5); o.writeUTF("g"); o.writeFloat(1.5f);
        o.writeByte(6); o.writeUTF("h"); o.writeDouble(2.5);
        o.writeByte(2); o.writeUTF("i"); o.writeShort(3);
        o.writeByte(4); o.writeUTF("j"); o.writeLong(4);
        o.writeByte(0);
        o.writeByte(0);
        o.flush();
        if (!gzip) return bo.toByteArray();
        ByteArrayOutputStream gz = new ByteArrayOutputStream();
        try (GZIPOutputStream g = new GZIPOutputStream(gz)) { g.write(bo.toByteArray()); }
        return gz.toByteArray();
    }

    @Test
    void keyOrderDoesNotChangeTheIdentity() throws IOException {
        assertFalse(java.util.Arrays.equals(item(false, true, "x"), item(true, true, "x")), "the bytes differ");
        assertEquals(NbtCanon.hash(item(false, true, "x")), NbtCanon.hash(item(true, true, "x")));
        assertEquals(NbtCanon.hash(item(false, false, "x")), NbtCanon.hash(item(true, true, "x")), "gzipped or not");
        assertNotEquals(NbtCanon.hash(item(false, true, "x")), NbtCanon.hash(item(false, true, "y")), "a different value");
    }

    @Test
    void bytesThatArentNbtHashAsTheyAre() throws IOException {
        byte[] junk = "sword+sharp5".getBytes();
        assertEquals(64, NbtCanon.hash(junk).length());
        assertNotEquals(NbtCanon.hash(junk), NbtCanon.hash("sword".getBytes()));
        assertThrows(IOException.class, () -> NbtCanon.canonical(new byte[]{9, 0, 0}));       // root not a compound
        byte[] ok = item(false, false, "x");
        byte[] trailing = java.util.Arrays.copyOf(ok, ok.length + 1);
        assertThrows(IOException.class, () -> NbtCanon.canonical(trailing));
        byte[] badType = ok.clone();
        badType[3] = 99;                                         // the first child's tag type
        assertThrows(IOException.class, () -> NbtCanon.canonical(badType));
        // a duplicate key is not an item
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        DataOutputStream o = new DataOutputStream(bo);
        o.writeByte(10); o.writeUTF(""); o.writeByte(1); o.writeUTF("a"); o.writeByte(1); o.writeByte(1); o.writeUTF("a"); o.writeByte(2); o.writeByte(0);
        assertThrows(IOException.class, () -> NbtCanon.canonical(bo.toByteArray()));
        // negative length
        ByteArrayOutputStream b2 = new ByteArrayOutputStream();
        DataOutputStream o2 = new DataOutputStream(b2);
        o2.writeByte(10); o2.writeUTF(""); o2.writeByte(7); o2.writeUTF("a"); o2.writeInt(-1); o2.writeByte(0);
        assertThrows(IOException.class, () -> NbtCanon.canonical(b2.toByteArray()));
    }
}
