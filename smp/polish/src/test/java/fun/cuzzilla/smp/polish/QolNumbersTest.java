package fun.cuzzilla.smp.polish;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

/** Features are built side by side and merged: no two may claim the same smp:qol message number or feature bit. */
class QolNumbersTest {
    private static final Path SRC = Path.of("src/main/java/fun/cuzzilla/smp/polish");
    private static final Pattern CONST = Pattern.compile("\\b([A-Z][A-Z_]*) = (\\d+)\\b(?: << (\\d+)\\b)?");      // (8192 or 1 << 13)

    private static Map<String, String> files() throws Exception {
        Map<String, String> out = new TreeMap<>();
        try (var l = Files.list(SRC)) {
            for (Path p : l.filter(x -> x.toString().endsWith(".java")).toList()) {
                String s = Files.readString(p);
                if (s.contains("qolNet()") || p.endsWith("QolNet.java")) out.put(p.getFileName().toString(), s);
            }
        }
        return out;
    }

    private static Map<String, Integer> constants(String file) {
        Map<String, Integer> out = new TreeMap<>();
        for (String line : file.lines().toList()) if (line.contains("static final int ")) {
            Matcher m = CONST.matcher(line);
            while (m.find()) out.put(m.group(1), Integer.parseInt(m.group(2)) << (m.group(3) == null ? 0 : Integer.parseInt(m.group(3))));
        }
        return out;
    }

    @Test
    void everyFeatureHasItsOwnBit() throws Exception {
        List<Integer> bits = new ArrayList<>();
        for (String s : files().values()) constants(s).forEach((k, v) -> { if (k.equals("FEATURE") || k.startsWith("F_")) bits.add(v); });
        assertTrue(bits.contains(8192) && bits.contains(2048) && bits.contains(1) && bits.contains(1 << 18), "found " + bits);
        assertEquals(bits.size(), new HashSet<>(bits).size(), "the same bit twice: " + bits);
        for (int b : bits) assertEquals(1, Integer.bitCount(b), "not one bit: " + b);
    }

    @Test
    void everyMessageFromTheClientHasOneHandler() throws Exception {
        List<Integer> types = new ArrayList<>();
        Pattern on = Pattern.compile("(?:qolNet\\(\\)\\.|^\\s+)on\\(([A-Z_]+), ");
        for (var f : files().entrySet()) for (String line : f.getValue().lines().toList()) {
            Matcher m = on.matcher(line);
            if (!m.find()) continue;
            Integer n = constants(f.getValue()).get(m.group(1));
            assertTrue(n != null, f.getKey() + ": no number for " + m.group(1));
            types.add(n);
        }
        assertTrue(types.contains(0) && types.contains(9) && types.contains(11), "found " + types);
        assertEquals(types.size(), new HashSet<>(types).size(), "the same number twice: " + types);
        // every table of QolNet that is looked up by message number (a merge once left one of them at 16 places: the race menu's
        // cards, number 22, then ended in an exception for every player)
        String net = files().get("QolNet.java");
        Matcher table = Pattern.compile("private final [\\w\\[\\]]+ (\\w+) = new \\w+\\[(\\w+)]").matcher(net);
        Map<String, Integer> places = new TreeMap<>();
        while (table.find()) places.put(table.group(1), table.group(2).matches("\\d+") ? Integer.valueOf(table.group(2)) : constants(net).get(table.group(2)));
        assertEquals(java.util.Set.of("handlers", "lengths", "maxBytes", "ownBudget"), places.keySet());
        for (var e : places.entrySet()) for (int t : types) assertTrue(t < e.getValue(), "no place in QolNet." + e.getKey() + " for " + t);
    }
}
