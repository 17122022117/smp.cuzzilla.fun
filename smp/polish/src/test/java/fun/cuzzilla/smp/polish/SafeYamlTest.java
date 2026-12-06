package fun.cuzzilla.smp.polish;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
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
}
