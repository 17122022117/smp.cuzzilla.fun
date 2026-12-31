package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.Gson;
import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/**
 * Every track fits the racing server (its slot, the pose traces' range) and carries what a menu card needs; writes the
 * dumps tools/race_track_picture.py draws the cards from (build/race/&lt;id&gt;.json + .blocks.gz), without driving a lap.
 */
class TrackDumpTest {
    @TestFactory
    Stream<DynamicTest> everyTrackFitsTheServerAndHasACard() throws IOException {
        return TrackLapTest.tracks().stream().map(p -> DynamicTest.dynamicTest(p.getFileName().toString(), () -> {
            BuiltTrack t = TrackLapTest.load(p);
            int[] b = t.bounds();
            assertNull(TrackSlots.tooBig(b), t.spec.id);
            // a lap's trace keeps ± 1024 blocks (PoseTrace): the drivable part must lie inside (a drift map has points, no laps and no traces)
            if (!t.spec.drift) for (BuiltTrack.Sample s : t.samples) assertTrue(Math.abs(s.x()) < 980 && Math.abs(s.z()) < 980, t.spec.id + ": " + s + " is out of a pose trace's range");
            if (t.spec.format != TrackSpec.Format.CLUB) assertFalse(t.spec.about.isEmpty(), t.spec.id + ": one line about the track");
            dump(t, TrackLapTest.DUMP);
        }));
    }

    static void dump(BuiltTrack t, Path dir) throws IOException {
        Files.createDirectories(dir);
        Files.writeString(dir.resolve(t.spec.id + ".json"), t.toJson());
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new GZIPOutputStream(Files.newOutputStream(dir.resolve(t.spec.id + ".blocks.gz")))))) {
            out.write((new Gson().toJson(t.palette) + "\n").getBytes(StandardCharsets.UTF_8));
            for (int i = 0; i < t.bid.length; i++) {
                out.writeShort(t.bx[i]);
                out.writeShort(t.by[i]);
                out.writeShort(t.bz[i]);
                out.writeShort(t.bid[i]);
            }
        }
    }
}
