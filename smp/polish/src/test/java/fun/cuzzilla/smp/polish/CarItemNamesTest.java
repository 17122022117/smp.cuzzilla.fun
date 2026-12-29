package fun.cuzzilla.smp.polish;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Which car an old item is (the items themselves need a server: qol/test_car_names.py). */
class CarItemNamesTest {
    @TempDir Path dir;
    private static final Map<String, String> OLD = Map.of("Test vandal", "vandal", "Test hippo", "hippo", "9$ (x)", "quad");

    @Test void theRegistryKnowsBestThenTheName() {
        assertEquals("quad", CarItemNames.model("quad", "Test vandal", OLD));
        assertEquals("vandal", CarItemNames.model(null, "Test vandal", OLD), "before the registry is read (the shops load first)");
        assertEquals("diplomat_estate", CarItemNames.model(null, "Diplomat Estate", OLD));
        assertNull(CarItemNames.model(null, "Car", OLD), "no telling: it stays as it is");
    }

    @Test void theLettersOfReturnedCars() {
        assertEquals("From x\n\nYour Vandal was walled in where you left it, so here it is.",
                CarItemNames.letter("From x\n\nYour Test vandal was walled in where you left it, so here it is.", OLD));
        assertEquals("An admin brought your Hippo back.", CarItemNames.letter("An admin brought your Test hippo back.", OLD));
        assertEquals("your Quad.", CarItemNames.letter("your 9$ (x).", OLD));
        String other = "Your Test vandals and a Test hippo";
        assertEquals(other, CarItemNames.letter(other, OLD));
        String now = "Your Vandal fell out of the world.";
        assertEquals(now, CarItemNames.letter(now, OLD));
    }

    @Test void thePacksNamesComeFromTheGeometryOrNowhere() throws Exception {
        Path f = dir.resolve("g.json");
        Files.writeString(f, "{\"cars\": {\"vandal\": {\"display\": \"Test vandal\"}, \"quad\": {\"display\": \"Quad\"}, \"hippo\": {}}}");
        assertEquals(Map.of("Test vandal", "vandal"), CarItemNames.old(f.toFile()));
        assertEquals(Map.of(), CarItemNames.old(dir.resolve("none").toFile()));
    }
}
