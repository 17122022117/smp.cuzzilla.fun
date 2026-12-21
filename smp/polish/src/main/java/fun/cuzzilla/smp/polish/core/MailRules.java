package fun.cuzzilla.smp.polish.core;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Mailboxes (owner, 2026-12-21): the decisions that don't need a server. Pure: the plugin feeds what exists.
 * One mailbox per player (the mail belongs to the player, not the block: breaking it and placing it elsewhere moves it,
 * mail kept). A letter is short plain text that becomes a written book; deliveries the owner hasn't seen yet are
 * summarised per sender for the "you've got mail" line.
 */
public final class MailRules {
    /** One placed mailbox. {@code facing} 0..3 = the side its front looks at (south, west, north, east). */
    public record Box(UUID owner, String ownerName, String world, int x, int y, int z, int facing) {
        public String key() { return world + ":" + x + ":" + y + ":" + z; }
    }

    /** A delivery the owner hasn't seen yet: who, how many items (stacks counted by amount), with a letter or not. */
    public record Delivery(String sender, int items, boolean letter, long at) {}

    public enum Verdict { OK, OWN_LIMIT }

    /** Written-book page limit we keep to: the book screen's 14 lines hold about this many characters. */
    public static final int PAGE_CHARS = 200;

    private MailRules() {
    }

    public static Verdict place(Collection<Box> existing, UUID owner, int perPlayer) {
        long mine = existing.stream().filter(b -> b.owner().equals(owner)).count();
        return mine >= perPlayer ? Verdict.OWN_LIMIT : Verdict.OK;
    }

    public static Box of(Collection<Box> existing, UUID owner) {
        return existing.stream().filter(b -> b.owner().equals(owner)).findFirst().orElse(null);
    }

    /**
     * The front looks back at the placer: their yaw (0 = facing south, 90 = west ...) rounded to a side and turned
     * around, 0..3 = south, west, north, east.
     */
    public static int facing(float placerYaw) {
        int towards = Math.floorMod(Math.round(placerYaw / 90f), 4);    // the side the placer looks at
        return (towards + 2) % 4;
    }

    /**
     * A letter as it will be kept: no control or formatting characters (newlines stay, at most {@code maxLines}), no
     * trailing blanks, at most {@code max} code points (emoji aren't cut in half). Null when nothing is left.
     */
    public static String letter(String raw, int max, int maxLines) {
        if (raw == null) return null;
        StringBuilder out = new StringBuilder();
        int lines = 1, count = 0;
        for (int i = 0; i < raw.length() && count < max; ) {
            int cp = raw.codePointAt(i);
            i += Character.charCount(cp);
            if (cp == '\r') continue;
            if (cp == '\n') {
                if (lines >= maxLines) cp = ' ';
                else lines++;
            } else if (cp == '\t') {
                cp = ' ';
            } else if (Character.isISOControl(cp) || cp == 0x00A7                    // § colour codes
                    || Character.getType(cp) == Character.FORMAT && cp != 0x200D) {  // keep the emoji joiner
                continue;
            }
            out.appendCodePoint(cp);
            count++;
        }
        String s = out.toString().replaceAll("[ \\t]+\\n", "\n").replaceAll("\\n{3,}", "\n\n").strip();
        return s.isEmpty() ? null : s;
    }

    /**
     * The letter as written-book pages: the heading (sender, date) first, then the text, broken at spaces where it can
     * be, so no page runs past {@link #PAGE_CHARS}.
     */
    public static List<String> pages(String heading, String text) {
        List<String> pages = new ArrayList<>();
        String all = heading + "\n\n" + (text == null ? "" : text);
        int i = 0;
        while (i < all.length()) {
            int end = Math.min(all.length(), i + PAGE_CHARS);
            if (end < all.length()) {
                int cut = Math.max(all.lastIndexOf(' ', end), all.lastIndexOf('\n', end));
                if (cut > i + PAGE_CHARS / 2) end = cut + 1;
                else if (Character.isLowSurrogate(all.charAt(end))) end--;      // never split a surrogate pair
            }
            String page = all.substring(i, end).strip();
            if (!page.isEmpty()) pages.add(page);
            i = end;
        }
        return pages;
    }

    /** "alt (3 items + a letter), bob (a letter)": senders in the order they first wrote, their mail added up. */
    public static String summary(List<Delivery> unseen) {
        Map<String, int[]> per = new LinkedHashMap<>();            // [items, letters]
        for (Delivery d : unseen) {
            int[] t = per.computeIfAbsent(d.sender(), k -> new int[2]);
            t[0] += d.items();
            if (d.letter()) t[1]++;
        }
        List<String> parts = new ArrayList<>();
        per.forEach((who, t) -> parts.add(who + " (" + what(t[0], t[1]) + ")"));
        return String.join(", ", parts);
    }

    /** "3 items + a letter", "an item", "2 letters". */
    public static String what(int items, int letters) {
        List<String> p = new ArrayList<>();
        if (items > 0) p.add(items == 1 ? "an item" : items + " items");
        if (letters > 0) p.add(letters == 1 ? "a letter" : letters + " letters");
        return p.isEmpty() ? "nothing" : String.join(" + ", p);
    }

    /** Mail is sent from close by: the sender within {@code reach} blocks of the box's centre. */
    public static boolean near(Box b, String world, double x, double y, double z, double reach) {
        if (!b.world().equals(world)) return false;
        double dx = x - (b.x() + 0.5), dy = y - (b.y() + 0.5), dz = z - (b.z() + 0.5);
        return dx * dx + dy * dy + dz * dz <= reach * reach;
    }
}
