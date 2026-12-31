package fun.cuzzilla.smp.cars.net;

import java.nio.ByteBuffer;
import java.util.Collections;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fun.cuzzilla.smp.cars.check.LibCheck;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.DoubleToIntFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;

/** The Java half of "the browser answers what Java answers" ({@link LibCheck}); the browser half is client/test/test_car_determinism.py. */
class LibCheckTest {
    /** Used, and not in the table: why that is all right. */
    private static final Map<String, String> LEFT_OUT = Map.of(
            "Math.random", "nothing to compare",
            "Math.clamp", "Java 21, the check is compiled for 17; only on plain numbers",
            "Math.IEEEremainder", "banned (NetRulesTest)",
            "Integer.intValue", "a method name, no arithmetic",
            "Integer.sum", "an addition (CarCheck.ops)",
            "Integer.decode", "only on the client's own colour words");
    private static final String TAPE = "cars/check/src/test/resources/race-300.tape.gz";

    private static Path root() {
        for (Path d = Path.of(System.getProperty("cars.root", "")).toAbsolutePath(); d != null; d = d.getParent()) {
            if (Files.isDirectory(d.resolve("cars/net/src/main/java"))) {
                return d;
            }
        }
        throw new IllegalStateException("cars/net/src/main/java not found");
    }

    /** Whoever uses a new library function has it compared with the browser's too: add it to LibCheck. */
    @Test void everyLibraryFunctionInUseIsCompared() throws IOException {
        Set<String> known = new HashSet<>(LEFT_OUT.keySet()), missing = new TreeSet<>();
        known.addAll(List.of(LibCheck.ONE));
        known.addAll(List.of(LibCheck.TWO));
        Pattern call = Pattern.compile("(?<![\\w.])(?:java\\.lang\\.)?(Strict)?(Math|Double|Float|Integer|Long)\\s*(?:\\.|::)\\s*([a-z]\\w*)(?=\\s*[(,);])");
        for (String dir : new String[] {"cars/net/src/main/java", "cars/physics/src/main/java", "client/overlay"}) {
            if (!Files.isDirectory(root().resolve(dir))) {
                continue;
            }
            try (Stream<Path> all = Files.walk(root().resolve(dir))) {
                for (Path p : (Iterable<Path>) all.filter(q -> q.toString().endsWith(".java"))::iterator) {
                    Matcher m = call.matcher(Files.readString(p).replaceAll("(?s)/\\*.*?\\*/|//[^\n]*", ""));
                    while (m.find()) {
                        String name = m.group(2) + "." + m.group(3);
                        if (!known.contains(name)) {
                            missing.add(name + " (" + p.getFileName() + ")");
                        }
                    }
                }
            }
        }
        assertTrue(missing.isEmpty(), "not compared with the browser yet (LibCheck.ONE / TWO): " + missing);
        for (int k = 0; k < LibCheck.ONE.length + LibCheck.TWO.length; k++) {
            String rows = LibCheck.table(k);
            assertFalse(rows.isEmpty() || rows.contains("|?;"), "function " + k + " of the lists has no answer");
        }
    }

    /** The recording still plays, and it goes through what once went wrong: a car whose heading crosses ±180° again and again. */
    @Test void theRecordedRacePlays() throws IOException {
        Path file = root().resolve(TAPE);
        if (Boolean.getBoolean("cars.record")) {
            Files.createDirectories(file.getParent());
            try (GZIPOutputStream out = new GZIPOutputStream(Files.newOutputStream(file))) {
                out.write(record());
            }
        }
        byte[] tape;
        try (GZIPInputStream in = new GZIPInputStream(Files.newInputStream(file))) {
            tape = in.readAllBytes();
        }
        List<double[]> truth = truth(tape);
        List<Double> off = new ArrayList<>();
        int frames = 0, crossed = 0, frame0 = 0;
        double before = Double.NaN, x = 0, z = 0, fastest = 0;
        for (String frame : LibCheck.race(tape).split(";")) {
            String[] w = frame.trim().split(" ");
            for (int i = 0; i + 7 < w.length; i += 8) {
                if (!w[i].equals("1")) {
                    continue;                                // (car 2 is the recorded driver's own)
                }
                double[] v = new double[7];
                for (int k = 0; k < 7; k++) {
                    v[k] = Double.longBitsToDouble(Long.parseUnsignedLong(w[i + 1 + k], 16));
                }
                double yaw = M.yaw(v[3], v[4], v[5], v[6]);
                if (before == before) {
                    fastest = Math.max(fastest, Math.hypot(v[0] - x, v[2] - z) * 60);
                    crossed += Math.abs(yaw - before) > 5 ? 1 : 0;
                }
                before = yaw;
                if (frame0 > 12 * 60) {
                    off.add(Math.hypot(v[0] - truth.get(frame0)[0], v[2] - truth.get(frame0)[1]));
                }
                x = v[0];
                z = v[2];
                frames++;
            }
            frame0++;
        }
        System.out.println("recorded race: " + frames + " frames, " + crossed + " crossings of 180 degrees, fastest " + fastest + " blocks/s");
        assertTrue(frames > 2000 && crossed >= 3, frames + " frames, " + crossed + " crossings: record it again (-Dcars.record=true, after a change of the wire)");
        Collections.sort(off);
        double usual = off.get(off.size() / 2), late = off.get(off.size() * 95 / 100);
        System.out.println("  off the truth: half the frames " + usual + ", 95 % " + late + " blocks");
        assertTrue(usual < 1 && late < 3, "the replay isn't the race: " + usual + " / " + late + " blocks off the truth");
        assertTrue(fastest < 75, "drawn at " + fastest + " blocks a second");
    }

    /** What the second of two race cars' clients got and drew over 50 s at 300 ms, door to door and up to 20 blocks apart. */
    private static List<double[]> truth(byte[] tape) {
        List<double[]> to = new ArrayList<>();
        ByteBuffer b = ByteBuffer.wrap(tape);
        while (b.hasRemaining()) {
            int kind = b.get();
            b.getDouble();
            int n = b.getInt();
            if (kind == 2) {
                to.add(new double[] {b.getDouble(), b.getDouble()});
            } else if (kind == 0) {
                b.position(b.position() + n);
            }
        }
        return to;
    }

    private static byte[] record() {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        RaceScene s = new RaceScene();
        s.open = true;                                   // (the tape is in a public repository)
        s.seed = 7;
        s.ping1 = s.ping2 = 300;
        s.gap = t -> 9 - 10 * Math.cos(t * 0.25);
        s.seconds = 50;
        s.ready = rig -> {
            Rig.Client c = rig.clients.get(2L);
            DoubleToIntFunction keys = c.script;
            c.script = t -> {
                int k = keys.applyAsInt(t);
                double[] p = Rig.at(rig.clients.get(1L).body, t);
                put(out, 2, t, 16, ByteBuffer.allocate(16).putDouble(p[0]).putDouble(p[1]).array());
                put(out, 1, t, k, null);
                return k;
            };
            c.heard = m -> put(out, 0, rig.net.now, m.length, m);
        };
        s.run();
        return bytes.toByteArray();
    }

    private static void put(DataOutputStream out, int kind, double at, int n, byte[] m) {
        try {
            out.writeByte(kind);
            out.writeDouble(at);
            out.writeInt(n);
            if (m != null) {
                out.write(m);
            }
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }
}
