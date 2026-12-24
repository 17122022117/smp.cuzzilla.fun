package fun.cuzzilla.smp.polish;

import static org.junit.jupiter.api.Assertions.*;

import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

/** Every car the race config names (classes, one-make-only, one-make per track) loads as a model from the shipped config. */
class RaceCarListsTest {
    @Test void everyRaceCarIsAModel() throws Exception {
        YamlConfiguration cfg = YamlConfiguration.loadConfiguration(new InputStreamReader(
                RaceCarListsTest.class.getResourceAsStream("/config.yml"), StandardCharsets.UTF_8));
        File geo = new File(RaceCarListsTest.class.getResource("/cars-geometry-test.json").toURI());
        CarModels m = CarModels.load(geo, cfg.getConfigurationSection("cars.models"), Logger.getLogger("test"));
        assertNull(m.why, m.why);
        List<String> named = new ArrayList<>();
        var classes = cfg.getConfigurationSection("race.classes");
        for (String k : classes.getKeys(false)) named.addAll(classes.getStringList(k));
        named.addAll(cfg.getConfigurationSection("race.one-make-only").getKeys(false));
        var one = cfg.getConfigurationSection("race.one-make");
        for (String k : one.getKeys(false)) named.add(one.getString(k));
        for (String car : named) assertTrue(m.all.containsKey(car), car + " is no model: " + m.all.keySet());
    }

    /** The racing server's private polish.yml has its own race: section: the shipped classes must still come through. */
    @Test void aPrivateRaceSectionKeepsTheShippedClasses() {
        YamlConfiguration pub = YamlConfiguration.loadConfiguration(new InputStreamReader(
                RaceCarListsTest.class.getResourceAsStream("/config.yml"), StandardCharsets.UTF_8));
        YamlConfiguration own = new YamlConfiguration();
        own.set("race.server", true);
        own.setDefaults(pub);
        assertTrue(own.getConfigurationSection("race").getConfigurationSection("classes").getKeys(false).isEmpty(),
                "the trap this guards against: a merged section's getKeys leaves the defaults out");
        assertEquals(pub.getConfigurationSection("race.classes").getKeys(false), Racing.section(own, "race.classes").getKeys(false));
        assertEquals(4, own.getConfigurationSection("race").getInt("instances"), "scalars without a default reach the shipped value");
        own.set("race.classes.road", List.of("diplomat"));
        assertEquals(List.of("diplomat"), Racing.section(own, "race.classes").getStringList("road"), "a private section wins whole");
    }
}
