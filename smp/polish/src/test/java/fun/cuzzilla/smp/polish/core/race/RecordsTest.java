package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RecordsTest {
    static final Map<String, String> CLS = Map.of("vandal", "sport", "thunderclap", "sport", "diplomat", "road");
    static final double[] S = {0, 10, 20, 30};

    @Test void personalBestsAndRecordsPerCarAndPerClass() {
        Records r = Records.memory();
        Records.Result a = r.submit("harbour", "vandal", CLS, "u1", "amy", 62.0, S, 1);
        assertTrue(a.personal() && a.carRecord() && a.classRecord(), "the first lap is all three");
        assertNull(a.before());
        Records.Result b = r.submit("harbour", "thunderclap", CLS, "u2", "bob", 61.0, S, 2);
        assertTrue(b.personal() && b.carRecord() && b.classRecord(), "a different car of the same class beats the class record");
        assertEquals(62.0, b.classBefore().lap());
        Records.Result c = r.submit("harbour", "vandal", CLS, "u1", "amy", 63.0, S, 3);
        assertFalse(c.any(), "slower than her best: nothing");
        assertEquals(62.0, r.personal("harbour", "vandal", "u1").lap(), "the best stays");
        Records.Result d = r.submit("harbour", "vandal", CLS, "u3", "cat", 61.5, S, 4);
        assertTrue(d.personal() && d.carRecord());
        assertFalse(d.classRecord(), "bob's 61.0 in the thunderclap still holds the sport record");
        assertEquals("bob", r.classRecord("harbour", "sport", CLS).name());
        assertEquals("cat", r.carRecord("harbour", "vandal").name());
        Records.Result e = r.submit("harbour", "diplomat", CLS, "u1", "amy", 70.0, S, 5);
        assertTrue(e.classRecord(), "its own class");
        Records.Result f = r.submit("harbour", "quad", CLS, "u1", "amy", 90.0, S, 6);
        assertTrue(f.carRecord() && !f.classRecord(), "a car without a class has no class record");
        assertEquals(List.of("cat", "amy"), r.board("harbour", "vandal").stream().map(Records.Best::name).toList());
        assertNull(r.carRecord("elsewhere", "vandal"));
        assertEquals(Map.of("harbour", List.of("diplomat", "quad", "thunderclap", "vandal")), r.tracks());
    }

    @Test void aTieKeepsTheEarlierRecord() {
        Records r = Records.memory();
        r.submit("t", "vandal", CLS, "u1", "amy", 60.0, S, 1);
        Records.Result b = r.submit("t", "vandal", CLS, "u2", "bob", 60.0, S, 2);
        assertTrue(b.personal() && !b.carRecord(), "equal is not better");
        assertEquals("amy", r.carRecord("t", "vandal").name());
    }

    @Test void aLapNeedsATimeAndSplits() {
        Records r = Records.memory();
        assertThrows(IllegalArgumentException.class, () -> r.submit("t", "vandal", CLS, "u", "n", 0, S, 1));
        assertThrows(IllegalArgumentException.class, () -> r.submit("t", "vandal", CLS, "u", "n", Double.NaN, S, 1));
        assertThrows(IllegalArgumentException.class, () -> r.submit("t", "vandal", CLS, "u", "n", 5, null, 1));
    }

    @Test void raceCountsForTheStatsPage() {
        Records r = Records.memory();
        r.raced("u1", "amy", 1);
        r.raced("u1", "amy", 3);
        r.raced("u1", "amy", 4);
        r.raced("u1", "amy", 0);
        r.drove("u1", "amy", 2500);
        r.drove("u1", "amy", -5);
        r.drove("u1", null, Double.NaN);
        Records.Tally t = r.tally("u1");
        assertEquals(4, t.races);
        assertEquals(1, t.wins);
        assertEquals(2, t.podiums);
        assertEquals(2.5, t.km, 1e-9);
        assertEquals("amy", t.name);
        assertEquals(0, r.tally("nobody").races);
        assertEquals(1, r.tallies().size());
    }

    @Test void savedAndLoadedAgainExactly(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("race-records.json");
        Records r = Records.load(f, 0);
        assertNull(r.broken(), "no file yet: empty, fine");
        r.submit("harbour", "vandal", CLS, "u1", "amy", 62.125, new double[] {0, 10.5, Double.NaN, 62.125}, 7);
        r.raced("u1", "amy", 1);
        r.drove("u1", "amy", 1234);
        r.save();
        assertFalse(Files.exists(dir.resolve("race-records.json.tmp")), "the temp file was moved over");
        Records back = Records.load(f, 0);
        assertNull(back.broken());
        Records.Best b = back.personal("harbour", "vandal", "u1");
        assertEquals(62.125, b.lap());
        assertEquals(7, b.at());
        assertArrayEquals(new double[] {0, 10.5, Double.NaN, 62.125}, b.splits());
        assertEquals(1, back.tally("u1").wins);
        assertEquals(1.234, back.tally("u1").km, 1e-9);
        Records.memory().save();                                     // in memory: nothing to write, no error
    }

    @Test void anUnreadableFileIsSetAsideNeverSavedOver(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("race-records.json");
        Files.writeString(f, "{ this is not json");
        Records r = Records.load(f, 42);
        assertNotNull(r.broken());
        assertTrue(Files.exists(dir.resolve("race-records.json.bad-42")), "kept for a person to look at");
        assertTrue(r.tracks().isEmpty());
        Files.writeString(f, "{\"format\": 9}");
        assertNotNull(Records.load(f, 43).broken(), "another format: not ours to guess");
        Files.writeString(f, "{\"format\": 1, \"best\": {\"t\": {\"vandal\": {\"u\": {\"lap\": -1, \"splits\": []}}}}}");
        assertNotNull(Records.load(f, 44).broken(), "a nonsense lap");
    }

    @Test void aNewLayoutArchivesTheBoardAndStartsAFreshOne(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("race-records.json");
        Records r = Records.load(f, 0);
        assertFalse(r.layout("harbour", "vandal", "h1:v1", 0), "the first key: nothing to archive");
        r.submit("harbour", "vandal", CLS, "u1", "amy", 62.0, S, 1, "AAAA");
        r.submit("harbour", "diplomat", CLS, "u1", "amy", 70.0, S, 1);
        assertFalse(r.layout("harbour", "vandal", "h1:v1", 5), "same layout: kept");
        assertEquals(62.0, r.carRecord("harbour", "vandal").lap());
        assertEquals("AAAA", r.carRecord("harbour", "vandal").trace());
        assertTrue(r.layout("harbour", "vandal", "h2:v1", 10), "the track changed: archived");
        assertNull(r.carRecord("harbour", "vandal"), "a fresh board on the new layout");
        assertEquals(70.0, r.carRecord("harbour", "diplomat").lap(), "the other car's board isn't touched");
        assertEquals(1, r.archive().size());
        Records.Archived a = r.archive().get(0);
        assertEquals("h1:v1", a.layout());
        assertEquals(62.0, a.board().get("u1").lap());
        r.save();
        Records back = Records.load(f, 20);
        assertEquals("h2:v1", back.layoutOf("harbour", "vandal"));
        assertEquals(1, back.archive().size());
        assertEquals("AAAA", back.archive().get(0).board().get("u1").trace());
    }

    @Test void recordsFromBeforeLayoutsAreAdoptedByTheFirstKey() {
        Records r = Records.memory();
        r.submit("harbour", "vandal", CLS, "u1", "amy", 62.0, S, 1);
        assertFalse(r.layout("harbour", "vandal", "h1:v1", 0));
        assertEquals(62.0, r.carRecord("harbour", "vandal").lap());
        assertNull(r.carRecord("harbour", "vandal").trace());
    }

    /**
     * The race cars got faster (RaceSpec): the first start with them sets the old boards aside with their laps and paths,
     * starts empty ones, and no later start does anything more.
     */
    @Test void theFasterCarsStartFreshBoardsOnceAndTheOldLapsAreKept(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("race-records.json");
        String hash = "0123456789abcdef0123";
        List<String> cars = List.of("vandal", "thunderclap", "diplomat");
        Records old = Records.load(f, 0);
        for (String c : cars) old.layout("ridgeway", c, RaceSpecTest.slowKey(hash, RaceRig.model(c), 1), 1);
        old.submit("ridgeway", "vandal", CLS, "u1", "amy", 45.2, S, 2, "PATH1");
        old.submit("ridgeway", "vandal", CLS, "u2", "bob", 46.0, S, 3, "PATH2");
        old.submit("ridgeway", "thunderclap", CLS, "u1", "amy", 45.4, S, 4, "PATH3");
        old.tally("u1").km = 3.5;
        old.save();

        for (int start = 1; start <= 3; start++) {                       // the server starts, again and again
            Records r = Records.load(f, 100 * start);
            int archived = 0;
            for (String c : cars) if (r.layout("ridgeway", c, RaceSpec.layoutKey(hash, RaceRig.model(c), 1), 100 * start)) archived++;
            r.save();
            assertEquals(start == 1 ? 2 : 0, archived, "start " + start + ": the two boards with laps, once");
            assertEquals(2, r.archive().size(), "start " + start);
            Records.Archived v = r.archive().stream().filter(a -> a.car().equals("vandal")).findFirst().orElseThrow();
            assertEquals(100, v.archivedAt());
            assertEquals(RaceSpecTest.slowKey(hash, RaceRig.model("vandal"), 1), v.layout());
            assertEquals(45.2, v.board().get("u1").lap());
            assertEquals("PATH1", v.board().get("u1").trace());
            assertEquals("PATH2", v.board().get("u2").trace());
            assertEquals(3.5, r.tally("u1").km, "races and distance driven are the player's: kept");
            if (start == 1) {
                assertNull(r.carRecord("ridgeway", "vandal"), "no old lap (nor its path, a ghost's) on the new board");
                assertNull(r.personal("ridgeway", "vandal", "u1"));
                assertNull(r.classRecord("ridgeway", "sport", CLS), "nor in the class record");
                Records.Result first = r.submit("ridgeway", "vandal", CLS, "u1", "amy", 47.0, S, 150, "NEW");
                assertTrue(first.personal() && first.carRecord() && first.classRecord(), "slower than the old lap, and the first record");
                r.save();
            } else {
                assertEquals("NEW", r.carRecord("ridgeway", "vandal").trace(), "the new board stays across starts");
            }
        }
    }
}
