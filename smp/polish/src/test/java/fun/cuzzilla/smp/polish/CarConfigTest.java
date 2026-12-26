package fun.cuzzilla.smp.polish;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.bukkit.configuration.ConfigurationSection;
import org.junit.jupiter.api.Test;

/** The shipped cars config (item ids are checked on a real server: qol test_cars) (docs/CARS-PLAN.md § Survival): every line the code says exists, every cost is real. */
class CarConfigTest {
    private static final Path SRC = Path.of("src/main/java/fun/cuzzilla/smp/polish");

    /** Keys the car code passes to say / send / offer (hints are "hint-" + the id). */
    private static Set<String> used() throws Exception {
        Set<String> out = new TreeSet<>();
        Pattern msg = Pattern.compile("(?:say\\(\\w+, |send\\(\\w+, |messenger\\(\\)\\.render\\()\"(car-[a-z-]+)\"");
        Pattern hint = Pattern.compile("hints\\(\\)\\.offer(?:AfterScreen)?\\([\\w.\\[\\]]+, \"([a-z-]+)\"");
        for (String f : new String[] {"SurvivalCars.java", "CarMenus.java", "CarParts.java", "CarWorkshop.java"}) {
            String s = Files.readString(SRC.resolve(f));
            Matcher m = msg.matcher(s);
            while (m.find()) out.add(m.group(1));
            m = hint.matcher(s);
            while (m.find()) out.add("hint-" + m.group(1));
        }
        out.remove("car-letter-");                                 // (+ why: void, buried, border, restored)
        out.addAll(Set.of("car-letter-void", "car-letter-buried", "car-letter-border", "car-letter-restored"));
        return out;
    }

    @Test void everyLineAndHintTheCarsUseExists() throws Exception {
        var messages = ConfigTest.config().getConfigurationSection("messages");
        Set<String> keys = used();
        assertTrue(keys.size() > 40, "the scan found the car lines: " + keys);
        for (String k : keys) assertTrue(messages.contains(k), "no message " + k);
        for (String k : new String[] {"hint-cars", "hint-car-workshop", "hint-car-enter", "hint-car-keys", "hint-car-fuel", "hint-car-tyres",
                "hint-car-wrecked", "hint-car-not-yours", "hint-car-steep", "hint-car-new-land"})
            assertTrue(keys.contains(k), "every § Discovery hint is offered somewhere: " + k);
    }

    @Test void everyCostIsAPartOrARealItem() throws Exception {
        var c = ConfigTest.config();
        ConfigurationSection parts = c.getConfigurationSection("cars.workshop.parts");
        Set<String> ids = parts.getKeys(false);
        for (String id : ids) for (String k : parts.getConfigurationSection(id + ".cost").getKeys(false)) real(ids, k, id);
        for (String t : new String[] {"t1", "t2", "t3"}) {
            for (String k : c.getConfigurationSection("cars.workshop.tiers." + t).getKeys(false)) assertTrue(ids.contains(k), t + ": " + k);
            for (String k : c.getConfigurationSection("cars.workshop.repair." + t).getKeys(false)) real(ids, k, "repair " + t);
        }
        ConfigurationSection models = c.getConfigurationSection("cars.models");
        assertEquals(Set.of("quad", "cagouille", "crocodile", "prospector", "diplomat", "diplomat_estate", "hippo", "highwayman", "thunderclap",
                "vandal", "longhauler"), models.getKeys(false), "the launch cars, by client/cars.json id");
        for (String id : models.getKeys(false)) {
            var m = models.getConfigurationSection(id);
            assertTrue(m.getInt("tier") >= 1 && m.getInt("tier") <= 3, id);
            assertTrue(m.getDouble("health") > 0 && m.getDouble("ram") > 0, id);
            var cost = m.getConfigurationSection("cost");
            if (cost != null) for (String k : cost.getKeys(false)) real(ids, k, id);
        }
        assertTrue(models.getBoolean("highwayman.open"), "the convertible doesn't shield who sits in it");
        assertEquals(3, c.getInt("cars.limit"));
    }

    private static void real(Set<String> parts, String key, String where) {
        if (parts.contains(key) || key.startsWith("#minecraft:")) return;
        // (Material needs a running server: the real-server test checks them against the registry, `state garage` "unknown")
        assertTrue(key.matches("[a-z_]+"), where + ": " + key);
    }

    @Test void helpHasACarsPageFoundFromFeatures() throws Exception {
        var help = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(Path.of("../config/help.yml").toFile());
        String page = help.getString("general-topics.Cars.fullText");
        assertNotNull(page);
        // how many lines it is on screen (closed chat, as drawn): client/test/test_configs.py, for every page
        assertTrue(page.contains("Immersive Vehicles"), "the pack's credit");
        assertTrue(page.contains("/help driving") && page.contains("/help upkeep"));
        assertNotNull(help.getString("general-topics.Driving.fullText"));
        assertNotNull(help.getString("general-topics.Upkeep.fullText"));
        // features is full (10 lines): features names cars on its building line, building ("getting around and
        // building") names them on its flying line, and flying links /help cars
        assertTrue(help.getString("general-topics.Features.fullText").matches("(?s).*/help building:[^\n]*cars.*"));
        assertTrue(help.getString("general-topics.Building.fullText").matches("(?s).*/help flying:[^\n]*cars.*"));
        assertTrue(help.getString("general-topics.Flying.fullText").contains("/help cars"));
    }
}
