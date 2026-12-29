package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import fun.cuzzilla.smp.cars.physics.CarSpec;
import fun.cuzzilla.smp.cars.physics.Cars;
import fun.cuzzilla.smp.cars.physics.Pull;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

/** The race cars' and the slipstream's values come from {@code race.tuning} (RaceTuning). */
class RaceTuningTest {
    @SuppressWarnings("unchecked")
    private static Object shipped(String key) {
        Object at = new Yaml().load(new InputStreamReader(RaceTuningTest.class.getResourceAsStream("/config.yml"), StandardCharsets.UTF_8));
        for (String k : ("race.tuning." + key).split("\\.")) at = ((Map<String, Object>) at).get(k);
        return at;
    }

    /** What the tests drive is what the config ships, and every key in it is read. */
    @Test
    void theConfigShipsWhatIsTested() {
        List<String> asked = new ArrayList<>();
        assertEquals(RaceTuning.SHIPPED, RaceTuning.read(k -> {
            asked.add(k);
            assertNotEquals(null, shipped(k), k);
            return shipped(k);
        }, w -> { throw new AssertionError(w); }));
        for (String part : new String[] {"handbrake", "slipstream"})
            for (Object k : ((Map<?, ?>) shipped(part)).keySet()) assertEquals(true, asked.contains(part + "." + k), part + "." + k + " is not read");
        assertEquals(Set.of("drift", "handbrake", "slipstream"), ((Map<?, ?>) shippedAll()).keySet());
    }

    private static Object shippedAll() {
        Object all = new Yaml().load(new InputStreamReader(RaceTuningTest.class.getResourceAsStream("/config.yml"), StandardCharsets.UTF_8));
        return ((Map<?, ?>) ((Map<?, ?>) all).get("race")).get("tuning");
    }

    /** The catcher's values reach the client in the car's bytes; other values are another car, so other records. The shipped ones change nothing. */
    @Test
    void theCatchersValuesAreInTheCarAndInItsRecords() {
        CarSpec model = Cars.spec("diplomat");
        assertArrayEquals(RaceSpec.of(model).encode(), RaceTuning.SHIPPED.on(RaceSpec.of(model)).encode());
        RaceTuning other = RaceTuning.read(Map.of("handbrake.hold", (Object) 20, "handbrake.loose", 0.5)::get, w -> { throw new AssertionError(w); });
        CarSpec client = CarSpec.decode(other.on(RaceSpec.of(model)).encode());
        assertEquals(20, client.spinCatch.most);
        assertEquals(0.5, client.spinCatch.loose);
        String track = "0123456789abcdef0123";
        String mine = RaceSpec.layoutKey(track, model, Pull.CALM, 1);
        assertEquals(mine, RaceSpec.layoutKey(track, model, Pull.CALM, RaceTuning.SHIPPED, 1));
        assertNotEquals(mine, RaceSpec.layoutKey(track, model, Pull.CALM, other, 1));
    }

    @Test
    void aValueThatCannotBeUsedIsNotUsedAndSaid() {
        List<String> said = new ArrayList<>();
        Map<String, Object> v = Map.of("handbrake.hold", 300, "slipstream.top-speed", "fast", "slipstream.engine", Double.NaN, "slipstream.run-out", 3);
        RaceTuning t = RaceTuning.read(v::get, said::add);
        assertEquals(3, said.size(), said.toString());
        assertEquals(RaceTuning.SHIPPED.hold(), t.hold());
        assertEquals(RaceTuning.SHIPPED.tow().top(), t.tow().top());
        assertEquals(RaceTuning.SHIPPED.tow().engine(), t.tow().engine());
        assertEquals(3, t.tow().empty());
    }
}
