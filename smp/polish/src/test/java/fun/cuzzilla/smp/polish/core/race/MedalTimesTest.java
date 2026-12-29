package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.*;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

/** The medal times as shipped (config.yml, race.medal-times). */
class MedalTimesTest {
    private static final Path TRACKS = Path.of("../../race/tracks");

    /** Every car a circuit or sprint lets in has times; gold is near the quickest lap found with a keyboard (a strong player was up to 2 % quicker than that search);
     *  where none was found yet, for more than the simple driver's. */
    @Test void everyCarOnEveryTrackHasTimesThatCanBeDriven() throws Exception {
        var c = YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml"));
        assertTrue(c.getBoolean("race.medals"));
        List<String> bad = new ArrayList<>();
        int n = 0;
        for (Path yml : TrackLapTest.tracks()) {
            BuiltTrack t = TrackLapTest.load(yml);
            if (t.spec.kind == TrackSpec.Kind.PROVING || Files.readString(yml).contains("mode: drift")) continue;
            List<String> cars = new ArrayList<>();
            for (String cls : c.getConfigurationSection("race.classes").getKeys(false))
                if (t.spec.classes.contains(cls) || t.spec.classes.contains(cls.replace("-", ""))) cars.addAll(c.getStringList("race.classes." + cls));
            for (String car : c.getConfigurationSection("race.one-make-only").getKeys(false))
                if (t.spec.classes.contains(c.getString("race.one-make-only." + car))) cars.add(car);
            RefLaps keys = RefLaps.parse(Files.readString(TRACKS.resolve(t.spec.id + ".keys.json"))), ref = RefLaps.parse(Files.readString(TRACKS.resolve(t.spec.id + ".ref.json")));
            for (String car : cars) {
                String at = t.spec.id + " " + car;
                RefLaps.Car k = keys.car(t, car), r = ref.car(t, car);
                Medals.Times m = Medals.Times.read(c.getDoubleList("race.medal-times." + t.spec.id + "." + car), k != null ? k.lap() : r == null ? Double.NaN : r.lap());
                n++;
                if (m == null) bad.add(at + ": no times");
                else if (k != null && (m.gold() < k.lap() * 0.98 || m.gold() > k.lap() * 1.02)) bad.add(at + ": gold " + m.gold() + ", the quickest lap known " + k.lap());
                else if (k == null && r != null && m.gold() >= r.lap()) bad.add(at + ": gold " + m.gold() + " is no quicker than the simple driver's " + r.lap());
            }
        }
        assertEquals(List.of(), bad);
        assertEquals(34, n, "cars on tracks");
    }
}
