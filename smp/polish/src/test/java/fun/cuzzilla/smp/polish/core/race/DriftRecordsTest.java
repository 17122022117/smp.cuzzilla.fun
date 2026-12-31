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
        assertEquals(new DriftRecords.Result(true, true, true, null), r.submit("dockyard", "quad", "a", "Ann", 900, 40, 1));
        DriftRecords.Result bob = r.submit("dockyard", "vandal", "b", "Bob", 800, 40, 2);
        assertTrue(bob.personal() && bob.carRecord() && !bob.record());
        assertFalse(r.submit("dockyard", "quad", "a", "Ann", 700, 40, 3).personal(), "a worse run changes nothing");
        assertEquals(900, r.submit("dockyard", "quad", "a", "Ann", 1200, 40, 4).before().points());
        r.submit("dockyard", "vandal", "a", "Ann", 500, 40, 5);
        assertEquals(1200, r.best("dockyard", "a"), "in any car (the tab list)");
        assertEquals(0, r.best("dockyard", "nobody"));
        assertEquals(0, r.best("nowhere", "a"));
        r.submit("dockyard", "vandal", "a", "Ann", 1000, 40, 5);
        r.submit("dockyard", "quad", "c", "Cat", 1200, 40, 6);
        assertEquals(List.of("Ann quad 1200", "Cat quad 1200", "Bob vandal 800"), names(r.board("dockyard")), "each player once, the earlier of equals first");
        assertEquals(List.of("Ann vandal 1000", "Bob vandal 800"), names(r.board("dockyard", "vandal")));
        assertTrue(r.board("old_town").isEmpty());
        assertFalse(r.submit("dockyard", "quad", "d", "Dan", 0, 40, 7).personal(), "nothing scored is no record");
    }

    @Test
    void otherRulesStartANewBoard() {
        DriftRecords r = DriftRecords.memory();
        assertFalse(r.key("dockyard", "quad", "1", 0));
        r.submit("dockyard", "quad", "a", "Ann", 900, 40, 1);
        assertFalse(r.key("dockyard", "quad", "1", 2));
        assertNotNull(r.personal("dockyard", "quad", "a"));
        assertTrue(r.key("dockyard", "quad", "2", 3));
        assertNull(r.personal("dockyard", "quad", "a"));
    }

    /** A car a map no longer offers isn't asked for on the start (DriftRuns.load goes by RaceGame.carsFor): its scores wait in the file. */
    @Test
    void theScoresOfACarLeftOutLaterStay() throws Exception {
        Path f = dir.resolve("left-out.json");
        DriftRecords r = DriftRecords.load(f, 1);
        for (String car : List.of("quad", "hippo")) r.key("bayline", car, "1", 0);
        r.submit("bayline", "hippo", "a", "Ann", 900, 60, 1);
        r.submit("bayline", "quad", "b", "Bob", 800, 60, 2);
        r.save();
        DriftRecords without = DriftRecords.load(f, 3);
        assertFalse(without.key("bayline", "quad", "1", 3));
        without.save();
        DriftRecords back = DriftRecords.load(f, 4);
        assertEquals(List.of("Ann hippo 900", "Bob quad 800"), names(back.board("bayline")), "still on the map's board");
        assertFalse(back.key("bayline", "hippo", "1", 5), "and nothing is set aside when the car is back");
        assertEquals(900, back.personal("bayline", "hippo", "a").points());
    }

    @Test
    void theFileComesBackAndABrokenOneIsKept() throws Exception {
        Path f = dir.resolve("drift.json");
        DriftRecords r = DriftRecords.load(f, 1);
        r.key("dockyard", "quad", "1", 0);
        r.submit("dockyard", "quad", "a", "Ann", 900, 40, 1);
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

    @Test
    void aRunsTimeIsKeptAndRecordsFromBeforeTheTimeLimitStay() throws Exception {
        Path f = dir.resolve("old.json");
        Files.writeString(f, """
                {"format":1,"boards":{"cedar_pass":{"quad":{"key":"k","best":{"a":{"uuid":"a","name":"Ann","car":"quad","points":386036.0,"at":5}}}}},"old":[]}""");
        DriftRecords r = DriftRecords.load(f, 9);
        assertNull(r.broken());
        assertFalse(r.key("cedar_pass", "quad", "k", 9));
        assertEquals(386036, r.personal("cedar_pass", "quad", "a").points());
        assertNull(r.personal("cedar_pass", "quad", "a").seconds(), "nobody knows how long that one took");
        assertFalse(r.submit("cedar_pass", "quad", "a", "Ann", 300000, 40.5, 10).personal());
        assertTrue(r.submit("cedar_pass", "quad", "a", "Ann", 400000, 51.25, 11).record());
        r.save();
        assertEquals(51.25, DriftRecords.load(f, 12).personal("cedar_pass", "quad", "a").seconds());
    }
}
