package fun.cuzzilla.smp.polish;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.WritableByteChannel;
import java.nio.file.Files;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class SafeYamlTest {
    private final Logger log = Logger.getLogger("test");

    @Test
    void roundTripIsAtomicAndLeavesNoTempFile(@TempDir File dir) throws Exception {
        File f = new File(dir, "vaults.yml");
        YamlConfiguration y = new YamlConfiguration();
        y.set("vaults.a", java.util.List.of("x", ""));
        SafeYaml.save(y, f);
        SafeYaml.Loaded l = SafeYaml.load(f, log);
        assertFalse(l.broken());
        assertEquals(java.util.List.of("x", ""), l.yaml().getStringList("vaults.a"));
        assertFalse(new File(dir, "vaults.yml.tmp").exists());
    }

    @Test
    void aCorruptFileIsKeptCopiedAndReportedNotEmptied(@TempDir File dir) throws Exception {
        File f = new File(dir, "graves.yml");
        Files.writeString(f.toPath(), "graves:\n  a: [unclosed\n");
        SafeYaml.Loaded l = SafeYaml.load(f, log);
        assertTrue(l.broken());
        assertTrue(l.note().contains("graves.yml"));
        assertEquals("graves:\n  a: [unclosed\n", Files.readString(f.toPath()), "the original must stay untouched");
        File[] copies = dir.listFiles((d, n) -> n.startsWith("graves.yml.corrupt-"));
        assertNotNull(copies);
        assertEquals(1, copies.length);
    }

    @Test
    void aMissingFileIsEmptyNotBroken(@TempDir File dir) {
        SafeYaml.Loaded l = SafeYaml.load(new File(dir, "warps.yml"), log);
        assertFalse(l.broken());
        assertTrue(l.yaml().getKeys(false).isEmpty());
    }

    /** A disk that takes at most {@code most} bytes a call and is full after {@code room}. */
    private static WritableByteChannel disk(WritableByteChannel to, int most, int room, boolean throwsWhenFull) {
        return new WritableByteChannel() {
            int left = room;
            @Override public int write(ByteBuffer b) throws IOException {
                int n = Math.min(Math.min(most, left), b.remaining());
                if (n == 0 && throwsWhenFull) throw new IOException("No space left on device");
                ByteBuffer part = b.slice(b.position(), n);
                while (part.hasRemaining()) to.write(part);
                b.position(b.position() + n);
                left -= n;
                return n;
            }
            @Override public boolean isOpen() { return to.isOpen(); }
            @Override public void close() throws IOException { to.close(); }
        };
    }

    @Test
    void aDiskThatTakesOnlyAPartGetsTheRestToo(@TempDir File dir) throws Exception {
        File f = new File(dir, "vaults.yml");
        YamlConfiguration y = new YamlConfiguration();
        for (int i = 0; i < 50; i++) y.set("vaults.v" + i, "item " + i);
        SafeYaml.save(y, f, ch -> disk(ch, 7, Integer.MAX_VALUE, true));
        assertEquals(y.saveToString(), Files.readString(f.toPath()));
    }

    /** Nearly full: a part fits, then nothing. The file from before must still be there, whole. */
    @Test
    void aFullDiskNeverReplacesAGoodFileWithACutOffOne(@TempDir File dir) throws Exception {
        for (boolean throwsWhenFull : new boolean[]{true, false}) {
            File f = new File(dir, "vaults.yml");
            YamlConfiguration old = new YamlConfiguration(), y = new YamlConfiguration();
            old.set("a", "good");
            SafeYaml.save(old, f);
            for (int i = 0; i < 50; i++) y.set("vaults.v" + i, "item " + i);
            assertThrows(IOException.class, () -> SafeYaml.save(y, f, ch -> disk(ch, 64, 100, throwsWhenFull)));
            assertEquals(old.saveToString(), Files.readString(f.toPath()));
        }
    }
}
