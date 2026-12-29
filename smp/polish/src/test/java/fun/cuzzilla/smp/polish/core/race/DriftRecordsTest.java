package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DriftRecordsTest {
    @TempDir
    Path dir;

    private static List<String> names(List<DriftRecords.Best> l) {
        return l.stream().map(b -> b.name() + " " + b.car() + " " + (int) b.points()).toList();
    }

    @Test
    void highestFirstOverAllCarsAndPerCar() {
        DriftRecords r = DriftRecords.memory();
        assertEquals(new DriftRecords.Result(true, true, true, null), r.submit("dockyard", "quad", "a", "Ann", 900, 1));
        DriftRecords.Result bob = r.submit("dockyard", "vandal", "b", "Bob", 800, 2);
        assertTrue(bob.personal() && bob.carRecord() && !bob.record());
        assertFalse(r.submit("dockyard", "quad", "a", "Ann", 700, 3).personal(), "a worse run changes nothing");
        assertEquals(900, r.submit("dockyard", "quad", "a", "Ann", 1200, 4).before().points());
        r.submit("dockyard", "vandal", "a", "Ann", 500, 5);
        assertEquals(1200, r.best("dockyard", "a"), "in any car (the tab list)");
        assertEquals(0, r.best("dockyard", "nobody"));
        assertEquals(0, r.best("nowhere", "a"));
        r.submit("dockyard", "vandal", "a", "Ann", 1000, 5);
        r.submit("dockyard", "quad", "c", "Cat", 1200, 6);
        assertEquals(List.of("Ann quad 1200", "Cat quad 1200", "Bob vandal 800"), names(r.board("dockyard")), "each player once, the earlier of equals first");
        assertEquals(List.of("Ann vandal 1000", "Bob vandal 800"), names(r.board("dockyard", "vandal")));
        assertTrue(r.board("old_town").isEmpty());
        assertFalse(r.submit("dockyard", "quad", "d", "Dan", 0, 7).personal(), "nothing scored is no record");
    }

    @Test
    void otherRulesStartANewBoard() {
        DriftRecords r = DriftRecords.memory();
        assertFalse(r.key("dockyard", "quad", "1", 0));
        r.submit("dockyard", "quad", "a", "Ann", 900, 1);
        assertFalse(r.key("dockyard", "quad", "1", 2));
        assertNotNull(r.personal("dockyard", "quad", "a"));
        assertTrue(r.key("dockyard", "quad", "2", 3));
        assertNull(r.personal("dockyard", "quad", "a"));
    }

    @Test
    void theFileComesBackAndABrokenOneIsKept() throws Exception {
        Path f = dir.resolve("drift.json");
        DriftRecords r = DriftRecords.load(f, 1);
        r.key("dockyard", "quad", "1", 0);
        r.submit("dockyard", "quad", "a", "Ann", 900, 1);
        r.save();
        DriftRecords back = DriftRecords.load(f, 2);
        assertNull(back.broken());
        assertEquals(List.of("Ann quad 900"), names(back.board("dockyard")));
        assertFalse(back.key("dockyard", "quad", "1", 3));
        Files.writeString(f, "{\"format\":1,");
        DriftRecords bad = DriftRecords.load(f, 9);
        assertNotNull(bad.broken());
        assertTrue(bad.board("dockyard").isEmpty());
        assertTrue(Files.exists(dir.resolve("drift.json.bad-9")));
    }
}
