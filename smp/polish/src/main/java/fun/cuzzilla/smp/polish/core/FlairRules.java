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
        if (tooManyMarks(Normalizer.normalize(v, Normalizer.Form.NFD))) return Result.no("Too many accents stacked on one letter.");
        for (String word : v.split("[\\s\\-_.'?*~#:()/]+")) {
            // folded like the blocklist: 4dmin, 0wner, Cyrillic аdmin and s̶e̶r̶v̶e̶r̶ are all reserved words too
            if (RESERVED.contains(squash(word))) return Result.no("That flair is reserved.");
        }
        String s = squash(v);
        for (String b : blocked) if (s.contains(b)) return Result.no("Not that one.");
        return Result.ok(v);
    }

    /** More than 2 combining marks on one letter (zalgo text that draws over other chat lines). */
    static boolean tooManyMarks(String s) {
        int run = 0;
        for (int i = 0; i < s.length(); ) {
            int c = s.codePointAt(i);
            run = Character.getType(c) == Character.NON_SPACING_MARK || Character.getType(c) == Character.ENCLOSING_MARK
                    || Character.getType(c) == Character.COMBINING_SPACING_MARK ? run + 1 : 0;
            if (run > 2) return true;
            i += Character.charCount(c);
        }
        return false;
    }

    /** Lowercase, undo common leetspeak and Cyrillic/Greek look-alikes, drop accents and everything that is not a
     *  letter/digit. */
    static String squash(String s) {
        String n = Normalizer.normalize(s.toLowerCase(Locale.ROOT), Normalizer.Form.NFKD).replaceAll("\\p{M}+", "");
        StringBuilder b = new StringBuilder();
        n.codePoints().forEach(c -> {
            int m = switch (c) {
                case '0' -> 'o'; case '1', '!' -> 'i'; case '3' -> 'e'; case '4', '@' -> 'a';
                case '5', '$' -> 's'; case '7', '+' -> 't';
                case 'а', 'α' -> 'a'; case 'е', 'ε' -> 'e'; case 'о', 'ο' -> 'o'; case 'р', 'ρ' -> 'p'; case 'с' -> 'c';
                case 'х', 'χ' -> 'x'; case 'у' -> 'y'; case 'і', 'ι' -> 'i'; case 'ѕ' -> 's'; case 'ԁ' -> 'd';
                case 'ո' -> 'n'; case 'ν' -> 'v'; case 'к', 'κ' -> 'k'; case 'м', 'μ' -> 'm'; case 'т', 'τ' -> 't';
                case 'ԝ', 'ω' -> 'w'; case 'һ' -> 'h'; case 'ј' -> 'j'; case 'ӏ' -> 'l';
                default -> c;
            };
            if (Character.isLetterOrDigit(m)) b.appendCodePoint(m);
        });
        return b.toString();
    }
}
