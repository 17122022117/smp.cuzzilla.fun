package fun.cuzzilla.smp.cars.net;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import fun.cuzzilla.smp.cars.physics.CarGeometry;

/**
 * The cars players drive, for the simulator tests: the tuned spec with the pack's real geometry laid over it and
 * calibrated ({@code CarGeometry.forCar}, the server's own way). The geometry is private (smp/private/cars-geometry.json,
 * never committed; {@code -Dcars.geometry=<file>} names another): without it there are no real cars and a run that asks
 * for one ({@code -Dcars.model=<id>}) is skipped, not failed.
 */
final class RealPack {
    private RealPack() {
    }

    /** The car every rig spawns instead of the tier-2 sedan, or null. */
    static final String MODEL = System.getProperty("cars.model");
    private static Map<String, ?> pack;
    private static boolean looked;
    private static final Map<String, byte[]> SPECS = new HashMap<>();

    static Path file() {
        String prop = System.getProperty("cars.geometry");
        if (prop != null) {
            return Files.isRegularFile(Path.of(prop)) ? Path.of(prop) : null;
        }
        String root = System.getProperty("cars.root");
        for (Path d = (root != null ? Path.of(root) : Path.of("")).toAbsolutePath(); d != null; d = d.getParent()) {
            Path p = d.resolve("smp/private/cars-geometry.json");
            if (Files.isRegularFile(p)) {
                return p;
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    static synchronized boolean present() {
        if (!looked) {
            looked = true;
            Path f = file();
            if (f != null) {
                try {
                    pack = (Map<String, ?>) ((Map<String, ?>) new Reader(Files.readString(f)).value()).get("cars");
                } catch (java.io.IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            }
        }
        return pack != null;
    }

    /** Every car of a geometry file (this one need not be the private one: the plugin's test geometry is tracked). */
    @SuppressWarnings("unchecked")
    static Map<String, fun.cuzzilla.smp.cars.physics.CarSpec> all(Path f) {
        Map<String, fun.cuzzilla.smp.cars.physics.CarSpec> out = new java.util.TreeMap<>();
        try {
            Map<String, ?> cars = (Map<String, ?>) ((Map<String, ?>) new Reader(Files.readString(f)).value()).get("cars");
            for (String id : cars.keySet()) {
                out.put(id, CarGeometry.forCar(id, (Map<String, ?>) cars.get(id)));
            }
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        return out;
    }

    /** The real spec of a car, or null when the geometry is not here or does not know it. */
    @SuppressWarnings("unchecked")
    static synchronized fun.cuzzilla.smp.cars.physics.CarSpec spec(String id) {
        if (!present() || !pack.containsKey(id)) {
            return null;
        }
        byte[] b = SPECS.computeIfAbsent(id, k -> CarGeometry.forCar(k, (Map<String, ?>) pack.get(k)).encode());
        return fun.cuzzilla.smp.cars.physics.CarSpec.decode(b);
    }

    /** A minimal JSON reader (objects → Map, arrays → List, numbers → Double). */
    private static final class Reader {
        private final String s;
        private int i;

        Reader(String s) {
            this.s = s;
        }

        private void space() {
            while (i < s.length() && s.charAt(i) <= ' ') {
                i++;
            }
        }

        Object value() {
            space();
            char c = s.charAt(i);
            if (c == '{') {
                Map<String, Object> m = new LinkedHashMap<>();
                i++;
                space();
                if (s.charAt(i) == '}') {
                    i++;
                    return m;
                }
                while (true) {
                    space();
                    String k = string();
                    space();
                    i++;                                     // ':'
                    m.put(k, value());
                    space();
                    if (s.charAt(i++) == '}') {
                        return m;
                    }
                }
            }
            if (c == '[') {
                List<Object> l = new ArrayList<>();
                i++;
                space();
                if (s.charAt(i) == ']') {
                    i++;
                    return l;
                }
                while (true) {
                    l.add(value());
                    space();
                    if (s.charAt(i++) == ']') {
                        return l;
                    }
                }
            }
            if (c == '"') {
                return string();
            }
            if (s.startsWith("true", i)) {
                i += 4;
                return Boolean.TRUE;
            }
            if (s.startsWith("false", i)) {
                i += 5;
                return Boolean.FALSE;
            }
            if (s.startsWith("null", i)) {
                i += 4;
                return null;
            }
            int from = i;
            while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) {
                i++;
            }
            return Double.parseDouble(s.substring(from, i));
        }

        private String string() {
            StringBuilder b = new StringBuilder();
            i++;
            while (s.charAt(i) != '"') {
                char c = s.charAt(i++);
                if (c == '\\') {
                    c = s.charAt(i++);
                    switch (c) {
                        case 'n' -> b.append('\n');
                        case 't' -> b.append('\t');
                        case 'r' -> b.append('\r');
                        case 'b' -> b.append('\b');
                        case 'f' -> b.append('\f');
                        case 'u' -> {
                            b.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                            i += 4;
                        }
                        default -> b.append(c);
                    }
                } else {
                    b.append(c);
                }
            }
            i++;
            return b.toString();
        }
    }
}
