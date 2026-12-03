package fun.cuzzilla.smp.polish.core;

import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Validation for player-chosen chat flair. Flair is always rendered as plain text (never parsed for
 * formatting), but we still keep it short, printable and free of blocked words and staff impersonation.
 */
public final class FlairRules {
    /** Letters (any script, incl. combining marks), digits, spaces and a little punctuation. No §, <, >, &, \. */
    private static final Pattern ALLOWED = Pattern.compile("[\\p{L}\\p{M}\\p{N} \\-_.'!?+*~#:()/]+");
    private static final Set<String> RESERVED = Set.of("admin", "owner", "mod", "moderator", "staff", "server",
            "console", "op", "operator", "smp", "system", "helper", "dev", "developer");

    public record Result(boolean ok, String value, String error) {
        static Result ok(String v) { return new Result(true, v, null); }
        static Result no(String why) { return new Result(false, null, why); }
    }

    private final int maxLength;
    private final List<String> blocked; // already normalised

    public FlairRules(int maxLength, List<String> blocklist) {
        this.maxLength = maxLength;
        this.blocked = blocklist.stream().map(FlairRules::squash).filter(s -> !s.isEmpty()).toList();
    }

    public Result validate(String raw) {
        if (raw == null) return Result.no("Give a flair, e.g. /flair the menace");
        String v = Normalizer.normalize(raw, Normalizer.Form.NFC).strip().replaceAll("\\s+", " ");
        if (v.isEmpty()) return Result.no("Give a flair, e.g. /flair the menace");
        int len = v.codePointCount(0, v.length());
        if (len > maxLength) return Result.no("Too long: " + len + "/" + maxLength + " characters.");
        if (!ALLOWED.matcher(v).matches()) return Result.no("Only letters, numbers, spaces and - _ . ' ! ? + * ~ # : ( ) /");
        if (v.codePoints().noneMatch(Character::isLetterOrDigit)) return Result.no("Needs at least one letter or number.");
        for (String word : v.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")) {
            if (RESERVED.contains(word)) return Result.no("That flair is reserved.");
        }
        String s = squash(v);
        for (String b : blocked) if (s.contains(b)) return Result.no("Not that one.");
        return Result.ok(v);
    }

    /** Lowercase, undo common leetspeak, drop accents and everything that is not a letter/digit. */
    static String squash(String s) {
        String n = Normalizer.normalize(s.toLowerCase(Locale.ROOT), Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
        StringBuilder b = new StringBuilder();
        n.codePoints().forEach(c -> {
            int m = switch (c) {
                case '0' -> 'o'; case '1', '!' -> 'i'; case '3' -> 'e'; case '4', '@' -> 'a';
                case '5', '$' -> 's'; case '7', '+' -> 't'; default -> c;
            };
            if (Character.isLetterOrDigit(m)) b.appendCodePoint(m);
        });
        return b.toString();
    }
}
