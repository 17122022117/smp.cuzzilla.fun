package fun.cuzzilla.smp.cars.physics;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The determinism rules as a source scan (CARS-PLAN § Physics "Determinism"): forms a browser build (TeaVM to
 * WebAssembly) computes differently from the JVM, banned in the car code's main sources. Comments and strings are
 * ignored. Used by the physics tests for cars/physics and by the netcode's tests for cars/net:
 * <ul>
 * <li>unary minus on anything but a number literal (TeaVM: 0.0 − x, +0.0 for x = +0.0): write {@code M.neg(x)};</li>
 * <li>{@code Math.round} / {@code StrictMath.round} (TeaVM rounds halves away from zero): {@code M.round};</li>
 * <li>{@code Double/Float.isInfinite}, {@code isNaN}, {@code isFinite} (TeaVM: isInfinite(NaN) is true): {@code M.finite},
 * {@code M.nan}, {@code M.infinite} (== and != only);</li>
 * <li>trigonometry, exp, log, pow and degree conversions from Math or StrictMath outside the named setup-only methods
 * (one side computes them by design).</li>
 * </ul>
 */
public final class SourceRules {
    private SourceRules() {
    }

    private static final Pattern LIBRARY = Pattern.compile(
            "\\b(?:Math|StrictMath)\\s*\\.\\s*round\\b|\\b(?:Double|Float)\\s*\\.\\s*(?:isInfinite|isNaN|isFinite)\\b");
    private static final Pattern TRIG = Pattern.compile("\\b(?:Math|StrictMath)\\s*\\.\\s*(sin|cos|tan|asin|acos|atan|atan2|"
            + "sinh|cosh|tanh|exp|expm1|log|log10|log1p|pow|cbrt|hypot|toRadians|toDegrees|IEEEremainder)\\b");
    private static final Pattern METHOD = Pattern.compile(
            "(?m)^\\s*(?:(?:public|private|protected|static|final|synchronized)\\s+)*[\\w<>\\[\\],.? ]+\\s+(\\w+)\\s*\\([^;{]*\\)\\s*(?:throws [\\w., ]+)?\\{");
    private static final String PREV = "([,=?:+-*/<>!&|{;~%^";

    /**
     * Every violation under the main source dir, as "File.java:line: what"; setupOnly holds "File.java#method" (or
     * "File.java#*" for a whole setup-only file) where trigonometry is allowed.
     */
    public static List<String> scan(Path dir, Set<String> setupOnly) throws IOException {
        List<String> out = new ArrayList<>();
        List<Path> files;
        try (Stream<Path> s = Files.walk(dir)) {
            files = s.filter(p -> p.toString().endsWith(".java")).sorted().toList();
        }
        for (Path f : files) {
            String name = f.getFileName().toString();
            if (name.equals("M.java")) continue;                  // the helpers themselves
            String src = strip(Files.readString(f));
            for (int k = 0; k < src.length(); k++) {
                if (src.charAt(k) != '-' || !unary(src, k)) continue;
                int j = k + 1;
                while (j < src.length() && Character.isWhitespace(src.charAt(j))) j++;
                if (j < src.length() && (Character.isDigit(src.charAt(j))
                        || (src.charAt(j) == '.' && j + 1 < src.length() && Character.isDigit(src.charAt(j + 1))))) continue;
                out.add(name + ":" + line(src, k) + ": unary minus (use M.neg)");
            }
            Matcher m = LIBRARY.matcher(src);
            while (m.find()) out.add(name + ":" + line(src, m.start()) + ": " + m.group().replaceAll("\\s", "") + " (use M)");
            m = TRIG.matcher(src);
            while (m.find()) {
                String in = method(src, m.start());
                if (setupOnly.contains(name + "#*") || setupOnly.contains(name + "#" + in)) continue;
                out.add(name + ":" + line(src, m.start()) + ": " + m.group().replaceAll("\\s", "") + " outside the setup-only methods (in " + in + ")");
            }
        }
        return out;
    }

    private static boolean unary(String s, int k) {
        if (k + 1 < s.length() && "-=>".indexOf(s.charAt(k + 1)) >= 0) return false;  // --, -=, ->
        if (k > 0 && s.charAt(k - 1) == '-') return false;
        int p = k - 1;
        while (p >= 0 && Character.isWhitespace(s.charAt(p))) p--;
        if (p < 0) return true;
        char c = s.charAt(p);
        if (PREV.indexOf(c) >= 0) {
            if ((c == '+' || c == '-') && p > 0 && s.charAt(p - 1) == c) return false;   // x++ - y
            return true;
        }
        int e = p + 1;
        while (p >= 0 && Character.isJavaIdentifierPart(s.charAt(p))) p--;
        String word = s.substring(p + 1, e);
        return word.equals("return") || word.equals("case") || word.equals("throw") || word.equals("yield") || word.equals("else");
    }

    private static int line(String s, int at) {
        int n = 1;
        for (int i = 0; i < at; i++) if (s.charAt(i) == '\n') n++;
        return n;
    }

    /** The name of the last method declared before this position. */
    private static String method(String s, int at) {
        Matcher m = METHOD.matcher(s);
        String last = "?";
        while (m.find() && m.start() < at) last = m.group(1);
        return last;
    }

    /** Comments and string/char literals blanked (same length, newlines kept). */
    static String strip(String src) {
        StringBuilder out = new StringBuilder(src.length());
        int i = 0, n = src.length();
        while (i < n) {
            char c = src.charAt(i);
            if (src.startsWith("//", i)) {
                int j = src.indexOf('\n', i);
                if (j < 0) j = n;
                out.append(" ".repeat(j - i));
                i = j;
            } else if (src.startsWith("/*", i)) {
                int j = src.indexOf("*/", i + 2) + 2;
                for (int k = i; k < j; k++) out.append(src.charAt(k) == '\n' ? '\n' : ' ');
                i = j;
            } else if (c == '"' || c == '\'') {
                int j = i + 1;
                while (src.charAt(j) != c) j += src.charAt(j) == '\\' ? 2 : 1;
                out.append(c).append("_".repeat(j - i - 1)).append(c);
                i = j + 1;
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }
}
