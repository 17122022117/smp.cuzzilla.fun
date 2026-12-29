package fun.cuzzilla.smp.polish.core.race;

import static fun.cuzzilla.smp.polish.core.race.Medals.Medal.*;
import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A medal is kept from the moment it is won (12-29): the times can be changed on the running server, and nobody loses one. */
class KeptMedalsTest {
    static final Map<String, String> CLS = Map.of("diplomat", "road");
    static final double[] S = {10, 20, 30};
    static final Medals.Times EASY = new Medals.Times(40, 42, 44), HARD = new Medals.Times(36, 37, 38);

    @Test void stricterTimesTakeNoMedal(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("r.json");
        Records r = Records.load(f, 0);
        r.submit("foundry", "diplomat", CLS, "u1", "amy", 41.0, S, 1);
        assertEquals(NONE, r.medal("foundry", "diplomat", "u1"), "not looked at yet");
        assertEquals(1, r.earn("foundry", "diplomat", EASY));
        assertEquals(SILVER, r.medal("foundry", "diplomat", "u1"));
        assertEquals(0, r.earn("foundry", "diplomat", HARD));
        assertEquals(SILVER, r.medal("foundry", "diplomat", "u1"), "won is won");
        r.save();
        r = Records.load(f, 0);
        assertEquals(SILVER, r.medal("foundry", "diplomat", "u1"), "in the file");
        assertEquals(41.0, r.personal("foundry", "diplomat", "u1").lap());
        r.submit("foundry", "diplomat", CLS, "u1", "amy", 35.9, S, 2);
        assertEquals(1, r.earn("foundry", "diplomat", HARD));
        assertEquals(GOLD, r.medal("foundry", "diplomat", "u1"), "a better one replaces it");
        assertEquals(0, r.earn("foundry", "diplomat", null), "no times for this car: nothing happens");
    }

    @Test void aNewLayoutTakesTheTimesNotTheMedal() {
        Records r = Records.memory();
        r.layout("foundry", "diplomat", "k1", 0);
        r.submit("foundry", "diplomat", CLS, "u1", "amy", 39.0, S, 1);
        r.earn("foundry", "diplomat", EASY);
        assertTrue(r.layout("foundry", "diplomat", "k2", 5));
        assertNull(r.personal("foundry", "diplomat", "u1"));
        assertEquals(GOLD, r.medal("foundry", "diplomat", "u1"));
        r.submit("foundry", "diplomat", CLS, "u1", "amy", 43.0, S, 9);
        assertEquals(0, r.earn("foundry", "diplomat", EASY), "a bronze lap takes no gold");
        assertEquals(GOLD, r.medal("foundry", "diplomat", "u1"));
        assertEquals(NONE, r.medal("foundry", "diplomat", "u2"));
        assertEquals(NONE, r.medal("ridgeway", "diplomat", "u1"));
    }

    /** Until 12-29 nothing was stored: who had one by the rule of then has it in the first start, before the boards are archived. */
    @Test void theMedalsFromBeforeAreTakenOverOnce(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("r.json");
        String best = "{\"uuid\":\"%s\",\"name\":\"n\",\"lap\":%s,\"splits\":[1.0],\"at\":1}";
        Files.writeString(f, "{\"format\":1,\"best\":{\"foundry\":{\"diplomat\":{\"u1\":" + best.formatted("u1", "40.98") + ",\"u2\":" + best.formatted("u2", "43.02")
                + ",\"u3\":" + best.formatted("u3", "45.89") + ",\"u4\":" + best.formatted("u4", "45.91") + "},\"highwayman\":{\"u1\":" + best.formatted("u1", "30.0") + "}}},"
                + "\"layouts\":{\"foundry\":{\"diplomat\":\"7307ddcc90eea804:bc8bae6e:b1\",\"highwayman\":\"0123456789abcdef:957700b7:b1\"}}}");
        Records r = Records.load(f, 0);
        assertEquals(3, r.medalsFromBefore());
        assertEquals(0, r.medalsFromBefore(), "once");
        r.layout("foundry", "diplomat", "new", 5);
        assertEquals(List.of(GOLD, SILVER, BRONZE, NONE), List.of("u1", "u2", "u3", "u4").stream().map(u -> r.medal("foundry", "diplomat", u)).toList());
        assertEquals(NONE, r.medal("foundry", "highwayman", "u1"), "another layout had no medals");
        r.save();
        assertEquals(0, Records.load(f, 0).medalsFromBefore(), "a file with medals in it was looked at already");
        assertEquals(0, Records.load(dir.resolve("none.json"), 0).medalsFromBefore());
    }

    @Test void timesFromTheConfig() {
        assertEquals(new Medals.Times(38.2, 39.4, 41.6), Medals.Times.read(List.of(38.2, 39.4, 41.6), 37.84));
        for (List<Double> bad : List.of(List.<Double>of(), List.of(38.2, 39.4), List.of(41.0, 39.0, 38.0), List.of(0.0, 1.0, 2.0), List.of(382.0, 394.0, 416.0), List.of(3.8, 39.4, 41.6)))
            assertNull(Medals.Times.read(bad, 37.84), bad + " is a slip: it would give everybody a medal for good, or nobody");
        assertNotNull(Medals.Times.read(List.of(382.0, 394.0, 416.0), Double.NaN), "no lap known to compare with");
        assertEquals(SILVER, new Medals.Times(38.2, 39.4, 41.6).of(39.4));
        assertEquals(NONE, new Medals.Times(38.2, 39.4, 41.6).of(Double.NaN));
        assertEquals(39.4, new Medals.Times(38.2, 39.4, 41.6).target(SILVER));
    }
}
