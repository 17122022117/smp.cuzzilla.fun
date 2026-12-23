package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

class RefLapsTest {
    private static String json(String hash, String line) {
        return "{\"id\":\"testloop\",\"hash\":\"" + hash + "\",\"cars\":{"
                + "\"diplomat\":{\"lap\":30.0,\"sectors\":[10.0,10.0,10.0]},"
                + "\"quad\":{\"t100\":8.1}}" + (line == null ? "" : ",\"line\":" + line) + "}";
    }

    @Test void onlyTheLayoutItWasWrittenForUsesIt() {
        BuiltTrack t = TrackBuildTest.loop;
        RefLaps ok = RefLaps.parse(json(t.hash(), "{\"car\":\"diplomat\",\"step\":2,\"lateral\":[1,2,3]}"));
        assertTrue(ok.matches(t));
        assertEquals(30.0, ok.car(t, "diplomat").lap());
        assertNull(ok.car(t, "quad"), "rows without a lap (proving numbers) aren't laps");
        assertNotNull(ok.line(t));
        assertEquals(1.5, ok.line(t).lateral(1), 1e-9);
        RefLaps old = RefLaps.parse(json("0123", "{\"car\":\"diplomat\",\"step\":2,\"lateral\":[1,2,3]}"));
        assertFalse(old.matches(t));
        assertNull(old.car(t, "diplomat"), "another layout's file times nothing");
        assertNull(old.line(t));
        assertNull(old.reference(t, "diplomat"));
    }

    @Test void aLineWithItsOwnHashMustMatchTheFile() {
        BuiltTrack t = TrackBuildTest.loop;
        assertNull(RefLaps.parse(json(t.hash(), "{\"car\":\"d\",\"step\":2,\"lateral\":[1,2],\"hash\":\"x\"}")).line);
        assertNotNull(RefLaps.parse(json(t.hash(), "{\"car\":\"d\",\"step\":2,\"lateral\":[1,2],\"hash\":\"" + t.hash() + "\"}")).line);
        assertNull(RefLaps.parse(json(t.hash(), "{\"car\":\"d\",\"step\":0,\"lateral\":[1,2]}")).line, "no step");
        assertNull(RefLaps.parse(json(t.hash(), null)).line);
        assertNull(RefLaps.none("x").line(t));
    }

    @Test void theReferenceUsesEachSectorsPace() {
        BuiltTrack t = TrackBuildTest.loop;
        String j = "{\"id\":\"testloop\",\"hash\":\"" + t.hash() + "\",\"cars\":{\"diplomat\":{\"lap\":40.0,\"sectors\":[10.0,10.0,20.0]}}}";
        Limits.Reference r = RefLaps.parse(j).reference(t, "diplomat");
        double s1 = t.spec.sectors.get(0) * t.length, s2 = t.spec.sectors.get(1) * t.length;
        assertEquals(40.0, r.seconds(0, t.length), 1e-6, "a whole lap is the lap");
        assertEquals(10.0, r.seconds(0, s1), 1e-6);
        assertEquals(20.0, r.seconds(s2, t.length - s2), 1e-6);
        double half = (t.length - s2) / 2;
        assertEquals(10.0 + 5.0, r.seconds(s2 + half, half + s1 / 2), 1e-6, "across the line: wraps into sector 1");
        assertEquals(0, r.seconds(5, 0));
    }

    @Test void theShippedFilesParseAndAddUp() throws Exception {
        Path dir = TrackLapTest.DIR;
        if (!Files.isDirectory(dir)) return;
        try (var s = Files.list(dir)) {
            for (Path p : s.filter(f -> f.toString().endsWith(".ref.json")).toList()) {
                RefLaps r = RefLaps.parse(Files.readString(p));
                assertFalse(r.hash.isEmpty(), p.toString());
                assertEquals(List.of(), RefLaps.problems(r), p.toString());
            }
        }
    }

    /**
     * Every shipped circuit and sprint carries the bot's racing line for exactly its layout (open item 1): the file's
     * hash is the built track's, the line covers every sample of the centreline, and ResetPoses uses it (every reset
     * moves to the edge, on the road).
     */
    @Test void everyShippedCircuitAndSprintHasItsLine() throws Exception {
        int checked = 0;
        for (Path yml : TrackLapTest.tracks()) {
            BuiltTrack t = TrackLapTest.load(yml);
            if (t.spec.kind == TrackSpec.Kind.PROVING) continue;
            Path f = yml.resolveSibling(t.spec.id + ".ref.json");
            assertTrue(Files.isRegularFile(f), "no " + f.getFileName());
            RefLaps r = RefLaps.parse(Files.readString(f));
            assertEquals(t.hash(), r.hash, t.spec.id + ": ref.json is for another layout");
            assertNotNull(r.line, t.spec.id + ": no racing line");
            double end = (r.line.lateral().length - 1) * r.line.step();
            if (t.spec.kind == TrackSpec.Kind.CIRCUIT) {   // the sample at s = length is s = 0 again: left out, so the line wraps from its last step
                assertTrue(t.length - end < 2 * r.line.step(), t.spec.id + ": the line stops at " + end + " of a " + t.length + " lap");
            } else {
                double last = t.samples.get(t.samples.size() - 1).s();
                assertTrue(end >= last - r.line.step(), t.spec.id + ": the line stops at " + end + " of " + last);
            }
            ResetPoses.Line line = r.line(t);
            assertNotNull(line);
            int moved = 0;
            for (BuiltTrack.Pose p : t.resets) {
                BuiltTrack.Pose e = ResetPoses.edge(t, p, 1.0, line);
                assertTrue(t.onTrack(e.x(), e.z()), t.spec.id + ": a reset off the road " + e);
                if (!e.equals(p)) moved++;
            }
            assertTrue(moved > t.resets.size() / 2, t.spec.id + ": most resets go to the edge (" + moved + "/" + t.resets.size() + ")");
            checked++;
        }
        assertTrue(checked >= 3, "circuits and sprints checked: " + checked);
    }
}
