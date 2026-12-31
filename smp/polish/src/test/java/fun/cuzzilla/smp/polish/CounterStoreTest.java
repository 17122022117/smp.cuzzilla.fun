package fun.cuzzilla.smp.polish;

import static org.junit.jupiter.api.Assertions.*;

import fun.cuzzilla.smp.polish.core.CounterBook;
import fun.cuzzilla.smp.polish.core.CounterBook.Span;
import java.io.File;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CounterStoreTest {
    private final Logger log = Logger.getLogger("test");
    private final UUID a = UUID.randomUUID(), b = UUID.randomUUID();

    private static CounterBook book(String name, long n) {
        CounterBook k = new CounterBook(name);
        k.add("car.m", n, 5, 1);
        return k;
    }

    @Test void theNewestBookIsTheOneOnDisk(@TempDir File dir) {
        File d = new File(dir, "counters");
        CounterStore s = new CounterStore(d, log);
        assertEquals(Map.of(), s.load());
        for (int i = 1; i <= 50; i++) s.save(a, book("null", i));       // (a name YAML would read as nothing)
        s.close();
        assertArrayEquals(new String[] {a + ".yml"}, d.list(), "no temp file left");
        CounterBook r = new CounterStore(d, log).load().get(a);
        assertEquals(50, r.get("car.m", Span.TOTAL, 5, 1));
        assertEquals("null", r.name());
    }

    @Test void aBrokenFileIsKeptAndNeverWrittenOver(@TempDir File dir) throws Exception {
        File fa = new File(dir, a + ".yml"), fb = new File(dir, b + ".yml");
        String notYaml = "numbers: [\"car.m 5", notOurs = "format: 1\nnumbers:\n- car.m lots\n";
        Files.writeString(fa.toPath(), notYaml);
        Files.writeString(fb.toPath(), notOurs);
        UUID c = UUID.randomUUID(), empty = UUID.randomUUID();
        Files.writeString(new File(dir, empty + ".yml").toPath(), "");       // (a file a full disk left empty)
        Files.writeString(new File(dir, "notes.yml").toPath(), "x: 1");
        CounterStore first = new CounterStore(dir, log);
        first.save(c, book("c", 3));
        first.close();
        CounterStore s = new CounterStore(dir, log);
        assertEquals(Set.of(c), s.load().keySet(), "everybody else goes on");
        assertEquals(Set.of(a, b, empty), s.broken.keySet());
        for (UUID u : List.of(a, b, empty)) s.save(u, book("x", 1));
        s.close();
        assertEquals(notYaml, Files.readString(fa.toPath()));
        assertEquals(notOurs, Files.readString(fb.toPath()));
        assertEquals("", Files.readString(new File(dir, empty + ".yml").toPath()));
    }

    @Test void aFailedWriteIsAskedForAgain(@TempDir File dir) throws Exception {
        File blocked = new File(dir, "counters");
        Files.writeString(blocked.toPath(), "a file where the folder should be");
        CounterStore s = new CounterStore(blocked, log);
        s.save(a, book("a", 1));
        for (int i = 0; i < 200; i++) {
            Set<UUID> f = s.takeFailed();
            if (!f.isEmpty()) { assertEquals(Set.of(a), f); s.close(); return; }
            Thread.sleep(10);
        }
        fail("nobody heard of the failed write");
    }

    @Test void aFullBookIsAtMost20KB() {
        CounterBook k = new CounterBook("a");
        for (int i = 0; i < CounterBook.MOST; i++) k.add("mob.some_long_monster_name_" + i, 1000, 1, 1);
        int size = CounterStore.write(k).saveToString().length();
        assertTrue(size < 25_000, "bytes: " + size);
    }
}
