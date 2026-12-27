package fun.cuzzilla.smp.polish;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.Tag;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Player;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Every player-facing QoL message goes through here, by key from config.yml {@code messages:} (private file may
 * override). Templates use brand colour tags ({@code <glow> <iron> <ember> <blood> <doom> <text>}), never raw colours,
 * so everything stays on the smp.cuzzilla.fun palette. Values are inserted by the caller (unparsed for player text).
 * With the test hooks on, each send is logged as {@code SMPMSG {...}} for the e2e brand checker.
 */
final class Messenger {
    enum Channel { CHAT, ACTIONBAR }

    /** Brand colour tags available in every message template. */
    static final TagResolver BRAND = TagResolver.resolver(
            colour("glow", Brand.GLOW), colour("iron", Brand.IRON), colour("ember", Brand.EMBER),
            colour("blood", Brand.BLOOD), colour("doom", Brand.DOOM), colour("text", Brand.TEXT),
            // lucky block rarity labels only (owner 2026-12-21, CS2-like; docs/BRANDING.md)
            colour("tier-trap", Brand.BLOOD), colour("tier-common", Brand.TIER_COMMON), colour("tier-uncommon", Brand.TIER_UNCOMMON),
            colour("tier-rare", Brand.TIER_RARE), colour("tier-epic", Brand.TIER_EPIC), colour("tier-jackpot", Brand.TIER_JACKPOT));

    private static TagResolver colour(String name, TextColor c) {
        return TagResolver.resolver(name, Tag.styling(c));
    }

    private final SmpPolish plugin;

    Messenger(SmpPolish plugin) {
        this.plugin = plugin;
    }

    /** Renders a message template; null when the key doesn't exist (logged loudly: a missing line is a bug). */
    Component render(String key, Channel ch, TagResolver... values) {
        String tpl = plugin.settings().messages().get(key);
        if (tpl == null) {
            plugin.getLogger().warning("missing message key: " + key);
            return null;
        }
        Component body = MiniMessage.miniMessage().deserialize(tpl, TagResolver.resolver(BRAND, TagResolver.resolver(values)))
                .colorIfAbsent(Brand.TEXT);
        return ch == Channel.CHAT ? Brand.tag().append(Component.space()).append(body) : body;
    }

    /**
     * The words for what this player plays with: {@code <key>-touch} on a phone, {@code <key>-pad} on a controller, when
     * that text exists. The plain key names keyboard and mouse, and is also what a player gets whose device isn't known:
     * it comes with the voice positions, so not in the first seconds after joining and not on a server without voice.
     */
    String keyFor(Player p, String key) {
        String mode = plugin.inputs().mode(p);
        return mode != null && plugin.settings().messages().containsKey(key + "-" + mode) ? key + "-" + mode : key;
    }

    boolean send(Player to, String key, Channel ch, TagResolver... values) {
        Component out = render(key, ch, values);
        if (out == null) {
            plugin.testHooks().log("SMPMSG", Map.of("to", to.getName(), "key", key, "channel", ch.name(), "missing", true));
            return false;
        }
        if (ch == Channel.CHAT) to.sendMessage(out);
        else to.sendActionBar(out);
        if (plugin.testHooks().active()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("to", to.getName());
            m.put("key", key);
            m.put("channel", ch.name());
            m.put("plain", PlainTextComponentSerializer.plainText().serialize(out));
            m.put("mm", MiniMessage.miniMessage().serialize(out));
            plugin.testHooks().log("SMPMSG", m);
        }
        return true;
    }
}
