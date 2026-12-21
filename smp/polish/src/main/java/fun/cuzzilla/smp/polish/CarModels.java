package fun.cuzzilla.smp.polish;

import com.google.gson.Gson;
import fun.cuzzilla.smp.cars.physics.CarSpec;
import fun.cuzzilla.smp.cars.physics.Cars;
import fun.cuzzilla.smp.polish.core.CarFit;
import java.io.File;
import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;

/**
 * The cars that can be built: gameplay numbers per id from config {@code cars.models} (tracked, neutral ids), the tuned
 * driving specs of the physics core with that car's {@code physics:} overrides, on the shape from the private geometry
 * file ({@code cars-geometry.json} beside the private config; tools/cars_pack.py makes it). No file, no cars.
 */
final class CarModels {
    record Model(String id, String name, String kind, int tier, double health, double ram, boolean open,
                 Map<String, Integer> cost, CarFit.Fitted fit) {
        CarSpec spec() { return fit.spec(); }
        int seats() { return fit.seats().length; }
        double tank() { return fit.spec().fuelCapacity; }
    }

    static final String FILE = "cars-geometry.json";

    final Map<String, Model> all = new LinkedHashMap<>();
    /** Why there are none (null = there are). */
    String why;

    static File file() {
        String own = System.getenv("SMP_CARS_GEOMETRY");
        if (own != null && !own.isBlank()) return new File(own);
        return new File(new File(System.getenv().getOrDefault("SMP_POLISH_PRIVATE", "/private/polish.yml")).getAbsoluteFile().getParentFile(), FILE);
    }

    @SuppressWarnings("unchecked")
    static CarModels load(File geometry, ConfigurationSection models, Logger log) {
        CarModels out = new CarModels();
        if (!geometry.isFile()) {
            out.why = "no " + geometry + " (tools/cars_pack.py builds it)";
            return out;
        }
        Map<String, Object> json;
        try (Reader r = Files.newBufferedReader(geometry.toPath())) {
            json = new Gson().fromJson(r, Map.class);
        } catch (IOException | RuntimeException e) {
            out.why = geometry + " can't be read: " + e.getMessage();
            return out;
        }
        if (json == null || models == null) {
            out.why = json == null ? geometry + " is empty" : "no cars.models in the config";
            return out;
        }
        Map<String, String> errors = new TreeMap<>();
        Map<String, CarFit.Fitted> fits = CarFit.all(json, id -> {
            CarSpec s = Cars.spec(id);
            ConfigurationSection over = models.getConfigurationSection(id + ".physics");
            return over == null || over.getKeys(false).isEmpty() ? s : s.with(over.getValues(false));
        }, errors);
        for (String id : models.getKeys(false)) {
            ConfigurationSection c = models.getConfigurationSection(id);
            CarFit.Fitted f = fits.get(id);
            if (c == null || f == null) {
                errors.putIfAbsent(id, "not in " + geometry.getName());
                continue;
            }
            Map<String, Integer> cost = new LinkedHashMap<>();
            ConfigurationSection cs = c.getConfigurationSection("cost");
            if (cs != null) for (String k : cs.getKeys(false)) cost.put(k, cs.getInt(k));
            String name = c.getString("name");                 // a private override, else the private file's, else the kind
            if (name == null) name = f.display() != null ? f.display() : c.getString("kind", id);
            out.all.put(id, new Model(id, name, c.getString("kind", id), c.getInt("tier", 1), c.getDouble("health", 40), c.getDouble("ram", 1),
                    c.getBoolean("open"), cost, f));
        }
        errors.forEach((id, why) -> log.warning("cars: " + id + " left out: " + why));
        if (out.all.isEmpty()) out.why = "no car in " + geometry + " could be used";
        return out;
    }
}
