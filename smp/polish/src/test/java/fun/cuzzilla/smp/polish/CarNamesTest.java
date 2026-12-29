package fun.cuzzilla.smp.polish;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** One name per car, ours, whatever the private pack calls it (owner 2026-12-29). */
class CarNamesTest {
    @TempDir Path dir;

    private static final Path GEOMETRY = Path.of("src/test/resources/cars-geometry-test.json");

    @Test void thePacksOwnNameNeverWins() throws Exception {
        JsonObject g = JsonParser.parseString(Files.readString(GEOMETRY)).getAsJsonObject();
        for (var e : g.getAsJsonObject("cars").entrySet()) {
            e.getValue().getAsJsonObject().addProperty("display", "Packname " + e.getKey());
            e.getValue().getAsJsonObject().addProperty("name", "Packname " + e.getKey());
        }
        Path f = dir.resolve("cars-geometry.json");
        Files.writeString(f, g.toString());
        var conf = ConfigTest.config();
        conf.set("cars.models.vandal.name", "Packname again");       // (an override in the private config: not that way either)
        CarModels m = CarModels.load(f.toFile(), conf.getConfigurationSection("cars.models"), Logger.getAnonymousLogger());
        assertNull(m.why);
        JsonArray launch = JsonParser.parseString(Files.readString(Path.of("../../client/cars.json"))).getAsJsonObject().getAsJsonArray("launch");
        assertEquals(launch.size(), m.all.size());
        for (JsonElement e : launch) {
            JsonObject c = e.getAsJsonObject();
            assertEquals(c.get("name").getAsString(), m.all.get(c.get("id").getAsString()).name(), "the name the pack tool knows and the game's are one");
        }
        assertEquals("sedan", m.all.get("diplomat").kind());
    }
}
