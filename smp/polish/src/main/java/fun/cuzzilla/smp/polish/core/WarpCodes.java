package fun.cuzzilla.smp.polish.core;

import java.security.SecureRandom;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.random.RandomGenerator;

/**
 * Secret warp codes: 6 characters from an alphabet without look-alikes (no 0/o, 1/l/i), shown as "k7q-2mx".
 * 31^6 ≈ 887 million codes; with the wrong-code limit, guessing one is hopeless. Input is forgiving: case, dashes and
 * spaces don't matter.
 */
public final class WarpCodes {
    public static final String ALPHABET = "abcdefghjkmnpqrstuvwxyz23456789";
    public static final int LENGTH = 6;
    private static final RandomGenerator SECURE = new SecureRandom();

    private WarpCodes() {}

    public static final int LABEL_MAX = 32;

    /**
     * A warp label as stored: control characters dropped, trimmed, at most {@link #LABEL_MAX} characters. Empty
     * (refused) when it holds {@code $ { }}: labels land in a plain-text data file, and placeholder syntax has no
     * business there.
     */
    public static Optional<String> label(String raw) {
        String label = raw.replaceAll("\\p{Cntrl}", "").strip();
        if (label.matches(".*[${}].*")) return Optional.empty();
        return Optional.of(label.length() > LABEL_MAX ? label.substring(0, LABEL_MAX) : label);
    }

    /** A new code not taken yet (tries a few times; with 887M codes a collision is already rare). */
    public static String generate(Predicate<String> taken) {
        return generate(taken, SECURE);
    }

    public static String generate(Predicate<String> taken, RandomGenerator rnd) {
        for (int attempt = 0; attempt < 100; attempt++) {
            StringBuilder b = new StringBuilder(LENGTH);
            for (int i = 0; i < LENGTH; i++) b.append(ALPHABET.charAt(rnd.nextInt(ALPHABET.length())));
            String c = b.toString();
            if (!taken.test(c)) return c;
        }
        throw new IllegalStateException("no free warp code after 100 tries");
    }

    /** "k7q2mx" → "k7q-2mx" (how codes are shown). */
    public static String pretty(String code) {
        return code.substring(0, 3) + "-" + code.substring(3);
    }

    /** What a player typed → the stored form, or empty when it can't be a code. */
    public static Optional<String> normalise(String typed) {
        if (typed == null) return Optional.empty();
        String s = typed.toLowerCase(Locale.ROOT).replace("-", "").replace(" ", "").strip();
        if (s.length() != LENGTH) return Optional.empty();
        for (char ch : s.toCharArray()) if (ALPHABET.indexOf(ch) < 0) return Optional.empty();
        return Optional.of(s);
    }
}
