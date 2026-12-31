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
    static final Set<String> PICTURE_ONLY = Set.of("RemoteCar.java#*", "RunOn.java#*", "Settle.java#*", "Trails.java#*", "Seat.java#*", "CarClient.java#*",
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

    /** The browser's Math.IEEEremainder is another function (M.halfTurn): not even a picture may use it. */
    @Test void nobodyAsksForTheIeeeRemainder() throws Exception {
        List<String> bad = new java.util.ArrayList<>();
        Path root = mainSources().resolve("../../../../..").normalize();
        for (String dir : new String[] {"cars/net/src/main/java", "cars/physics/src/main/java", "client/overlay"}) {
            if (!Files.isDirectory(root.resolve(dir))) {
                continue;                                // (the client's sources aren't there on every machine that runs this)
            }
            try (java.util.stream.Stream<Path> all = Files.walk(root.resolve(dir))) {
                for (Path p : (Iterable<Path>) all.filter(q -> q.toString().endsWith(".java"))::iterator) {
                    if (Files.readString(p).contains("Math.IEEEremainder(")) {
                        bad.add(p.getFileName().toString());
                    }
                }
            }
        }
        assertTrue(bad.isEmpty(), "Math.IEEEremainder in " + bad);
    }

    @Test void aHalfTurnIsTheShortWayRound() {
        for (double a = -30; a < 30; a += 0.0137) {
            double h = M.halfTurn(a);
            assertTrue(Math.abs(h) <= Math.PI + 1e-12 && Math.abs(Math.sin(h) - Math.sin(a)) < 1e-9 && Math.abs(Math.cos(h) - Math.cos(a)) < 1e-9, a + " gave " + h);
        }
        assertTrue(Math.abs(M.halfTurn(6.2) - (6.2 - 2 * Math.PI)) < 1e-12);
    }
}
