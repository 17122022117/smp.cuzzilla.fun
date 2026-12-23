package fun.cuzzilla.smp.polish.core;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Set;

/**
 * [item] in chat (QoL batch 4 #15): a small, safe card of an item: name, rarity, and a few hover lines. Built from a
 * sanitised copy (never the item's raw data), so a giant lore, odd components or a book can't bloat chat, the bot or
 * the other servers. The same caps are applied again when a card arrives from another server (never trusted).
 */
public final class ItemCard {
    public static final int MAX_NAME = 40;
    public static final int MAX_LINE = 64;
    public static final int MAX_LORE = 6;
    public static final int MAX_ENCHANTS = 8;
    public static final int MAX_LINES = 1 + MAX_ENCHANTS + MAX_LORE + 2;
    public static final int MAX_CODE = 1200;
    public static final Set<String> RARITIES = Set.of("common", "uncommon", "rare", "epic");
    private static final char SEP = '\u001f';

    public record Card(String name, String rarity, List<String> lines) {}

    private ItemCard() {}

    /** Printable text only (no control or formatting characters), trimmed and capped with an ellipsis. */
    public static String clean(String s, int max) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder();
        s.codePoints().forEach(cp -> {
            if (cp == '§' || Character.isISOControl(cp) || Character.getType(cp) == Character.FORMAT
                    || Character.getType(cp) == Character.PRIVATE_USE || Character.getType(cp) == Character.SURROGATE) return;
            b.appendCodePoint(cp);
        });
        String t = b.toString().strip().replaceAll("\\s+", " ");
        if (t.codePointCount(0, t.length()) > max) t = t.substring(0, t.offsetByCodePoints(0, max - 1)).strip() + "…";
        return t;
    }

    /**
     * @param enchants already-worded enchantments ("Sharpness V"), in order
     * @param lore     plain lore lines
     * @param durability e.g. "durability 120 / 250", or null
     */
    public static Card of(String name, String rarity, int count, List<String> enchants, List<String> lore, String durability) {
        String n = clean(name, MAX_NAME);
        if (n.isEmpty()) n = "item";
        List<String> lines = new ArrayList<>();
        if (count > 1) lines.add("× " + Math.min(count, 99));
        int e = 0;
        for (String en : enchants) {
            if (e == MAX_ENCHANTS) { lines.add("and " + (enchants.size() - MAX_ENCHANTS) + " more enchantments"); break; }
            String c = clean(en, MAX_LINE);
            if (!c.isEmpty()) { lines.add(c); e++; }
        }
        int l = 0;
        for (String lo : lore) {
            if (l == MAX_LORE) break;
            String c = clean(lo, MAX_LINE);
            lines.add(c);
            l++;
        }
        if (durability != null && !durability.isBlank()) lines.add(clean(durability, MAX_LINE));
        return new Card(n, RARITIES.contains(rarity) ? rarity : "common", List.copyOf(lines));
    }

    /** A compact base64url form for the bot relay (rarity, name, lines). Null when it would be over MAX_CODE. */
    public static String encode(Card c) {
        StringBuilder b = new StringBuilder(c.rarity()).append(SEP).append(c.name());
        for (String l : c.lines()) b.append(SEP).append(l);
        String code = Base64.getUrlEncoder().withoutPadding().encodeToString(b.toString().getBytes(StandardCharsets.UTF_8));
        return code.length() > MAX_CODE ? null : code;
    }

    /** Back from the relay, re-sanitised with the same caps; null for anything that isn't a card. */
    public static Card decode(String code) {
        if (code == null || code.isEmpty() || code.length() > MAX_CODE || !code.matches("[A-Za-z0-9_-]+")) return null;
        String raw;
        try {
            raw = new String(Base64.getUrlDecoder().decode(code), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return null;
        }
        String[] p = raw.split(String.valueOf(SEP), -1);
        if (p.length < 2 || !RARITIES.contains(p[0])) return null;
        String n = clean(p[1], MAX_NAME);
        if (n.isEmpty()) return null;
        List<String> lines = new ArrayList<>();
        for (int i = 2; i < p.length && lines.size() < MAX_LINES; i++) lines.add(clean(p[i], MAX_LINE));
        return new Card(n, p[0], List.copyOf(lines));
    }

    /** Roman numerals for enchantment levels (vanilla shows 1-10 that way, higher as digits). */
    public static String roman(int n) {
        String[] r = {"", "I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X"};
        return n >= 1 && n <= 10 ? r[n] : Integer.toString(n);
    }
}
