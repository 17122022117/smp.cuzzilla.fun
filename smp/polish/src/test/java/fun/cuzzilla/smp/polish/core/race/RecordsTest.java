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
        assertEquals(List.of("cat", "amy"), r.board(Records.Board.TRIAL, "harbour", "vandal").stream().map(Records.Best::name).toList());
        assertNull(r.carRecord("elsewhere", "vandal"));
        assertEquals(Map.of("harbour", List.of("diplomat", "quad", "thunderclap", "vandal")), r.tracks());
    }

    /** Owner 2026-12-27: a slipstream helps, so a race lap never counts as a time trial's best, nor the other way round. */
    @Test void raceLapsAndTimeTrialsNeverMeet(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("race-records.json");
        Records r = Records.load(f, 0);
        r.layout("harbour", "vandal", "k1" + RaceSpec.SPLIT, 0);
        r.submit("harbour", "vandal", CLS, "u1", "amy", 62.0, S, 1);
        Records.Result race = r.submit(Records.Board.RACE, "harbour", "vandal", CLS, "u1", "amy", 60.0, S, 2, "TOW", true);
        assertTrue(race.personal() && race.carRecord() && race.classRecord(), "the first race lap is the race record");
        assertNull(race.before(), "compared with race laps only");
        assertEquals(62.0, r.personal("harbour", "vandal", "u1").lap(), "the time trial best stays");
        assertEquals(62.0, r.carRecord("harbour", "vandal").lap());
        assertEquals(62.0, r.classRecord("harbour", "sport", CLS).lap());
        assertEquals(62.0, r.personalOnTrack("harbour", "u1").lap());
        assertFalse(r.submit(Records.Board.RACE, "harbour", "vandal", CLS, "u1", "amy", 61.0, S, 3, null, false).any(), "slower than the race best");
        assertTrue(r.submit("harbour", "vandal", CLS, "u1", "amy", 61.0, S, 4).carRecord(), "a time trial record all the same");
        r.submit(Records.Board.DISTANCE, "harbour", "vandal", CLS, "u1", "amy", 190.0, new double[0], 5, null, true);
        r.save();
        Records back = Records.load(f, 6);
        assertNull(back.broken());
        assertEquals(61.0, back.personal("harbour", "vandal", "u1").lap());
        assertEquals(60.0, back.personal(Records.Board.RACE, "harbour", "vandal", "u1").lap());
        assertEquals("TOW", back.carRecord(Records.Board.RACE, "harbour", "vandal").trace());
        assertEquals(190.0, back.carRecord(Records.Board.DISTANCE, "harbour", "vandal").lap());
        assertTrue(back.carRecord(Records.Board.RACE, "harbour", "vandal").manual() && back.carRecord(Records.Board.DISTANCE, "harbour", "vandal").manual(), "by hand: the M is on every board");
        assertFalse(back.personal("harbour", "vandal", "u1").manual());
        assertTrue(back.layout("harbour", "vandal", "k2" + RaceSpec.SPLIT, 7), "a new layout sets all three aside");
        assertEquals(List.of("trial", "race", "distance"), back.archive().stream().map(Records.Archived::kind).toList());
        for (Records.Board b : Records.Board.values()) assertNull(back.carRecord(b, "harbour", "vandal"), b.id);
    }

    /** A file from before the split loads as it is; the new key then archives its mixed boards, laps and all. */
    @Test void theMixedBoardsFromBeforeAreArchivedNotDeleted(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("race-records.json");
        Files.writeString(f, "{\"format\":1,\"best\":{\"harbour\":{\"vandal\":{\"u1\":{\"uuid\":\"u1\",\"name\":\"amy\",\"lap\":61.5,"
                + "\"splits\":[0,10,20,61.5],\"at\":3,\"trace\":\"P\"}}}},\"tally\":{},\"layouts\":{\"harbour\":{\"vandal\":\"h:m:v1:b1\"}},\"archive\":[]}");
        Records r = Records.load(f, 1);
        assertNull(r.broken());
        assertEquals(61.5, r.carRecord("harbour", "vandal").lap());
        assertTrue(r.layout("harbour", "vandal", "h:m:v1:b1" + RaceSpec.SPLIT, 2));
        r.save();
        Records back = Records.load(f, 3);
        assertEquals(1, back.archive().size());
        assertNull(back.archive().get(0).kind(), "race and time trial together: said so");
        assertEquals("P", back.archive().get(0).board().get("u1").trace());
        for (Records.Board b : Records.Board.values()) assertNull(back.carRecord(b, "harbour", "vandal"), b.id);
        Files.writeString(f, "{\"format\":1,\"boards\":{\"hovercraft\":{}}}");
        assertNotNull(Records.load(f, 4).broken(), "a board this version doesn't know: set aside, never saved over");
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
        r.submit("harbour", "vandal", CLS, "u1", "amy", 62.0, S, 1, "AAAA", false);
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

    /** Who is told why their times are gone: whoever had one that is in the archive now, also after a restart; nobody else. */
    @Test void whoHadATimeKnowsThatItStartedOver(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("race-records.json");
        Records r = Records.load(f, 0);
        r.layout("harbour", "vandal", "h1:v1", 0);
        r.submit("harbour", "vandal", CLS, "u1", "amy", 62.0, S, 1);
        r.raced("u2", "bob", 1);
        assertFalse(r.startedOver("u1"), "the time still counts");
        r.layout("harbour", "vandal", "h1:v2", 10);
        r.submit("harbour", "vandal", CLS, "u3", "cat", 64.0, S, 11);
        r.save();
        Records back = Records.load(f, 20);
        assertTrue(back.startedOver("u1"));
        assertFalse(back.startedOver("u2"), "raced, but had no time");
        assertFalse(back.startedOver("u3"), "new since then");
        assertEquals(1, back.tally("u2").wins, "the race counts stay");
    }

    /** One board for both gearboxes: a time driven by hand says so, through a save, and a file from before has none. */
    @Test void aManualTimeCarriesAnM(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("race-records.json");
        Records r = Records.load(f, 0);
        r.submit("harbour", "vandal", CLS, "u1", "amy", 62.0, S, 1, "AAAA", true);
        r.submit("harbour", "vandal", CLS, "u2", "bob", 61.0, S, 2, "BBBB", false);
        r.save();
        Records back = Records.load(f, 20);
        assertEquals(LapTime.format(62.0) + " M", back.personal("harbour", "vandal", "u1").time());
        assertEquals(LapTime.format(61.0), back.carRecord("harbour", "vandal").time(), "the same board, the faster one first");
        String old = Files.readString(f).replace("\"manual\":true", "\"x\":0").replace("\"manual\":false", "\"x\":0");
        Files.writeString(f, old);
        Records before = Records.load(f, 30);
        assertNull(before.broken());
        assertFalse(before.personal("harbour", "vandal", "u1").manual());
    }

    /** A file from before layouts were kept says no key for its boards: nobody knows what those laps were driven with, so they start over too. */
    @Test void recordsFromBeforeLayoutsAreArchivedByTheFirstKey(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("race-records.json");
        Records old = Records.load(f, 0);
        old.submit("harbour", "vandal", CLS, "u1", "amy", 62.0, S, 1);
        old.raced("u1", "amy", 2);
        old.save();
        Records r = Records.load(f, 5);
        assertTrue(r.layout("harbour", "vandal", "h1:v1" + RaceSpec.SPLIT, 10));
        assertNull(r.carRecord("harbour", "vandal"));
        assertEquals(1, r.archive().size());
        assertEquals("", r.archive().get(0).layout(), "no key was known");
        assertNull(r.archive().get(0).kind(), "races and time trials together");
        assertEquals(62.0, r.archive().get(0).board().get("u1").lap());
        assertEquals(1, r.tally("u1").podiums, "the race counts stay");
        assertFalse(r.layout("harbour", "vandal", "h1:v1" + RaceSpec.SPLIT, 20), "once");
        r.save();
        assertNull(Records.load(f, 30).broken());
        assertEquals("", Records.load(f, 30).archive().get(0).layout());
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
        old.submit("ridgeway", "vandal", CLS, "u1", "amy", 45.2, S, 2, "PATH1", false);
        old.submit("ridgeway", "vandal", CLS, "u2", "bob", 46.0, S, 3, "PATH2", false);
        old.submit("ridgeway", "thunderclap", CLS, "u1", "amy", 45.4, S, 4, "PATH3", false);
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
                Records.Result first = r.submit("ridgeway", "vandal", CLS, "u1", "amy", 47.0, S, 150, "NEW", false);
                assertTrue(first.personal() && first.carRecord() && first.classRecord(), "slower than the old lap, and the first record");
                r.save();
            } else {
                assertEquals("NEW", r.carRecord("ridgeway", "vandal").trace(), "the new board stays across starts");
            }
        }
    }
}
