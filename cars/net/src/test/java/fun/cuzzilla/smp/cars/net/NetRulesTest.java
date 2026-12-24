package fun.cuzzilla.smp.cars.net;

import static org.junit.jupiter.api.Assertions.assertTrue;

import fun.cuzzilla.smp.cars.physics.SourceRules;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The browser-equal rules (CARS-PLAN § Physics "Determinism") over the netcode's sources. */
class NetRulesTest {
    /** Picture-only code: what a screen draws, never what both sides must agree on. */
    static final Set<String> PICTURE_ONLY = Set.of("RemoteCar.java#*", "Seat.java#*", "CarClient.java#*",
            // M (fromRotVec, toRotVec, angle, yaw): pictures (Blend, RemoteCar, the predictor's first drawn step, a rider's yaw), and
            // the server's rotation tolerance (angle: one side only)
            "NetM.java#*");

    static Path mainSources() {
        for (Path d = Path.of(System.getProperty("cars.root", "")).toAbsolutePath(); d != null; d = d.getParent()) {
            Path p = d.resolve("cars/net/src/main/java");
            if (Files.isDirectory(p)) {
                return p;
            }
        }
        throw new IllegalStateException("cars/net/src/main/java not found");
    }

    @Test void theNetcodeSourcesUseNoFormTheBrowserComputesDifferently() throws Exception {
        List<String> bad = new java.util.ArrayList<>(SourceRules.scan(mainSources(), PICTURE_ONLY));
        // (the scan leaves out every M.java as "the helpers themselves"; ours holds more than helpers)
        Path dir = Files.createTempDirectory("netm");
        Files.copy(mainSources().resolve("fun/cuzzilla/smp/cars/net/M.java"), dir.resolve("NetM.java"));
        bad.addAll(SourceRules.scan(dir, PICTURE_ONLY));
        bad.forEach(b -> System.out.println("RULE " + b));
        assertTrue(bad.isEmpty(), bad.size() + " banned forms, first: " + (bad.isEmpty() ? "" : bad.get(0)));
    }
}
