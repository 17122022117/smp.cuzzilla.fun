package fun.cuzzilla.smp.cars.physics;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fun.cuzzilla.smp.polish.core.race.DriftSpec;
import fun.cuzzilla.smp.polish.core.race.DriftTuning;
import fun.cuzzilla.smp.polish.core.race.DriftTuning.Knob;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

/** The drift values in config.yml ({@link DriftTuning}): what is shipped, what a change does, and that no allowed value breaks a car. */
class DriftTuningTest {
    @BeforeAll
    static void load() throws Exception { DriftCarsTest.load(); }

    private static DriftTuning with(Map<String, Object> v) { return DriftTuning.read(v::get, w -> { throw new AssertionError(w); }); }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> shipped() {
        Map<String, Object> all = new Yaml().load(new InputStreamReader(DriftTuningTest.class.getResourceAsStream("/config.yml"), StandardCharsets.UTF_8));
        return (Map<String, Object>) ((Map<String, Object>) ((Map<String, Object>) all.get("race")).get("tuning")).get("drift");
    }

    /** The config has every value, no other, and they are the ones the owner drove. */
    @Test
    void theConfigShipsWhatWasDriven() {
        assertEquals(Arrays.stream(Knob.values()).map(k -> k.key).collect(Collectors.toSet()), Set.copyOf(shipped().keySet()));
        for (String id : Cars.IDS) assertArrayEquals(DriftSpec.of(DriftCarsTest.model(id)).encode(), DriftSpec.of(DriftCarsTest.model(id), with(shipped())).encode(), id);
    }

    /** What the server makes of a changed value is in the bytes the client gets, and both then drive bit for bit the same. */
    @Test
    void aChangedValueReachesTheClient() {
        for (Knob k : Knob.values()) for (String id : new String[] {"thunderclap", "quad", "longhauler"}) {
            CarSpec old = DriftSpec.of(DriftCarsTest.model(id)), server = DriftSpec.of(DriftCarsTest.model(id), with(Map.of(k.key, k.low)));
            CarSpec client = CarSpec.decode(server.encode());
            assertArrayEquals(server.encode(), client.encode());
            assertEquals(k.of(server), k.of(client), 0, k.key);
            assertFalse(k.of(old) == k.of(client), k.key + " changed nothing");
            Rig a = new Rig(server, new GridWorld(Surfaces.ROAD), new Vec3(0.5, 0, 0.5), 0), b = new Rig(client, new GridWorld(Surfaces.ROAD), new Vec3(0.5, 0, 0.5), 0);
            a.s.occupied = b.s.occupied = true;
            for (int t = 0; t < 400; t++) {
                CarInput in = CarInput.of(t > 330 ? 0 : 1, 0, t < 120 ? 0 : t % 60 < 30 ? 1 : t % 60 < 45 ? -1 : 0, t % 90 == 0 && t > 0);
                a.run(1, in);
                b.run(1, in);
                assertArrayEquals(a.s.encode(), b.s.encode(), k.key + ", " + id + ", tick " + t);
            }
        }
    }

    @Test
    void aValueThatCannotBeUsedIsNotUsedAndSaid() {
        List<String> said = new ArrayList<>();
        Map<String, Object> v = Map.of("help", 200, "widest", "wide", "swing-speed", Double.NaN, "rear-grip", 0.9);
        CarSpec s = DriftSpec.of(DriftCarsTest.model("diplomat"), DriftTuning.read(v::get, said::add)), old = DriftSpec.of(DriftCarsTest.model("diplomat"));
        assertEquals(3, said.size(), said.toString());
        assertTrue(said.stream().anyMatch(x -> x.contains("race.tuning.drift.help: 200 is not a number from 1.0 to 12.0")), said.toString());
        assertEquals(old.drift.free.help, s.drift.free.help);
        assertEquals(old.drift.free.wide, s.drift.free.wide);
        assertEquals(old.drift.free.swing, s.drift.free.swing);
        assertEquals(0.9, s.drift.rear);
    }

    /** At either limit of every value, every car: a key held for 3 s doesn't spin it, and with everything let go it stops turning. */
    @Test
    void noAllowedValueBreaksACar() {
        List<String> bad = new ArrayList<>();
        for (Knob k : Knob.values()) for (double value : new double[] {k.low, k.high}) for (String id : Cars.IDS) {
            CarSpec s = DriftSpec.of(DriftCarsTest.model(id), with(Map.of(k.key, value)));
            double v = Math.min(19, 0.85 * s.topSpeed), most = 0;
            Rig r = new Rig(s, new GridWorld(Surfaces.ROAD), new Vec3(0.5, 0, 0.5), 0);
            r.s.occupied = true;
            r.until(1600, t -> TerrainTest.hold(r, v), q -> q.speed() >= v - 0.3);
            for (int t = 0; t < 120; t++) {
                r.run(1, CarInput.of(1, 0, t < 60 ? 1 : -1, t < 5));
                most = Math.max(most, Math.abs(DriftDriver.slide(r.s)));
            }
            r.run(100, CarInput.NONE);
            if (most > 75 || Math.abs(r.s.wy) > 0.2 || !r.s.sane(s)) bad.add(String.format(Locale.ROOT, "%s %.2f, %s: widest %.0f degrees, 5 s after letting go turning %.2f", k.key, value, id, most, r.s.wy));
        }
        assertTrue(bad.isEmpty(), String.join("\n", bad));
    }
}
