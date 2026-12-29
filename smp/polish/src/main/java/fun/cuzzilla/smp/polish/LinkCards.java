package fun.cuzzilla.smp.polish;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.bukkit.entity.Player;

/**
 * What our client needs to draw the Server Links page as picture cards (its SmpLinks): the packet itself carries only a name and an
 * address. The line and the picture come from the link's {@code card:} in the config, "3 playing" from the counts smp-return sends every
 * few seconds anyway (TabLines). A client that never asks (or doesn't know it) has vanilla's list, as before.
 */
final class LinkCards {
    /**
     * smp:qol, both ways. Client → server: nothing after the type (it joined, or the page opens). Server → client: short n, n × (UTF url, UTF
     * title or "", UTF line, UTF picture (a path under /game/ without .png) or "", UTF badge or "").
     */
    static final int MSG = 23;
    static final int F_LINKS = 1 << 20;

    private record Card(String url, String title, String line, String picture, String server, String count) {
    }

    private final SmpPolish plugin;
    private final List<Card> cards = new ArrayList<>();
    /** Tests: answers like a server that knows nothing about any link. */
    private boolean bare;

    LinkCards(SmpPolish plugin) {
        this.plugin = plugin;
        plugin.qolNet().addFeatures(p -> F_LINKS);
        plugin.qolNet().on(MSG, 0, (p, in) -> send(p));
        plugin.testHooks().state("link-cards", a -> {
            if (!a.isBlank()) bare = a.trim().equals("bare");
            List<Map<String, Object>> out = new ArrayList<>();
            for (Card c : cards) out.add(Map.of("url", c.url, "title", c.title, "line", c.line, "picture", c.picture, "server", c.server, "badge", badge(c)));
            return Map.of("cards", out);
        });
    }

    /** A link that went into the pause menu, from its config entry. */
    void add(String url, Map<?, ?> entry) {
        Map<?, ?> c = entry.get("card") instanceof Map<?, ?> m ? m : Map.of();
        cards.add(new Card(url, text(c, "title"), text(c, "line"), text(c, "picture"), text(c, "server"), text(c, "count")));
    }

    private static String text(Map<?, ?> m, String key) {
        Object v = m.get(key);
        return v == null ? "" : String.valueOf(v);
    }

    /** "you are here", or who is on that server now; nothing when nobody is, or the counts are old. */
    private String badge(Card c) {
        if (c.server.isEmpty()) return "";
        var m = plugin.settings().merged();
        if (c.server.equals(plugin.tabLines().server())) return m.getString("link-cards.here");
        int n = plugin.tabLines().count(c.server);
        return n <= 0 ? "" : n + " " + (c.count.isEmpty() ? m.getString("link-cards.count") : c.count);
    }

    private void send(Player p) {
        List<Card> all = bare ? List.of() : cards;
        plugin.qolNet().send(p, o -> {
            o.writeByte(MSG);
            o.writeShort(all.size());
            for (Card c : all) {
                o.writeUTF(c.url);
                o.writeUTF(c.title);
                o.writeUTF(c.line);
                o.writeUTF(c.picture);
                o.writeUTF(badge(c));
            }
        });
    }
}
