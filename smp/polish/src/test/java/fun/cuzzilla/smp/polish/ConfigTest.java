package fun.cuzzilla.smp.polish;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** The bundled config: every announcement line is valid MiniMessage and every placeholder it uses gets filled. */
class ConfigTest {
    static YamlConfiguration config() throws Exception {
        try (var in = new InputStreamReader(ConfigTest.class.getResourceAsStream("/config.yml"), StandardCharsets.UTF_8)) {
            return YamlConfiguration.loadConfiguration(in);
        }
    }

    @Test void everyLineParsesStrictlyAndLeavesNoRawTags() throws Exception {
        var lines = config().getConfigurationSection("lines");
        assertNotNull(lines);
        TagResolver values = TagResolver.resolver(Placeholder.component("player", Component.text("PLAYER")),
                Placeholder.unparsed("n", "7"), Placeholder.unparsed("players", "A and B"), Placeholder.unparsed("time", "3h05m"));
        int n = 0;
        for (String key : lines.getKeys(false)) {
            for (String line : lines.getStringList(key)) {
                n++;
                // unknown or misspelt tags stay in the output as literal "<...>" text, so this catches typos
                String plain = PlainTextComponentSerializer.plainText().serialize(MiniMessage.miniMessage().deserialize(line, values));
                assertFalse(plain.contains("<") || plain.contains(">"), key + " leaves a raw tag: " + plain);
                if (key.startsWith("daily-")) assertTrue(plain.contains("A and B"), key + ": " + plain);
                else assertTrue(plain.contains("PLAYER"), key + ": " + plain);
            }
        }
        assertTrue(n >= 20, "expected the full default line set, got " + n);
    }

    @Test void milestoneStepsHaveDedicatedLinesAndKnownFirsts() throws Exception {
        var c = config();
        for (long d : c.getLongList("milestones.deaths")) assertTrue(c.isList("lines.deaths-" + d), "deaths-" + d);
        for (long h : c.getLongList("milestones.playtime-hours")) assertTrue(c.isList("lines.playtime-" + h), "playtime-" + h);
        for (String id : c.getConfigurationSection("firsts").getKeys(false)) assertTrue(c.isList("lines.first-" + id), "first-" + id);
        assertTrue(c.isList("lines.first-death"));
        assertEquals(Set.of("tab", "placeholderapi", "luckperms", "icanhasbukkit", "squaremap"), Set.copyOf(c.getStringList("hide-commands")));
        // the client's only links (docs/BRANDING.md): our own map, Season 0 (last year's world, its own server) + its map, stats, the repo
        var links = c.getMapList("server-links");
        assertEquals(5, links.size());
        assertEquals("https://play.smp.cuzzilla.fun:8443/map/", links.get(0).get("url"));
        assertEquals("https://play.smp.cuzzilla.fun:8443/season0/", links.get(1).get("url"));
        assertEquals("https://play.smp.cuzzilla.fun:8443/season0-map/", links.get(2).get("url"));
        assertEquals("https://play.smp.cuzzilla.fun:8443/stats", links.get(3).get("url"));
        assertEquals("https://github.com/17122022117/smp.cuzzilla.fun", links.get(4).get("url"));
    }

    @Test void testGuardBannedItemsAreRealItems() throws Exception {
        var g = config().getConfigurationSection("test-guard");
        assertNotNull(g);
        assertTrue(g.getStringList("worlds").contains("testworld"));
        assertFalse(g.getStringList("worlds").contains("world"), "the season world must never be guarded");
        for (String p : g.getStringList("banned-items")) {
            if (p.contains("*")) continue;
            assertNotNull(org.bukkit.Material.getMaterial(p.toUpperCase(java.util.Locale.ROOT)), "unknown item " + p);
        }
        for (String k : java.util.List.of("score-per-second", "burst", "sustain-seconds", "pause-seconds", "max-pause-seconds", "forgive-seconds"))
            assertTrue(g.getInt("redstone." + k) > 0, k);
    }

    /** QoL messages: strict MiniMessage, brand colour tags only (no hex, no named colours, no gradients). */
    @Test void messagesUseOnlyBrandColours() throws Exception {
        var msgs = config().getConfigurationSection("messages");
        assertNotNull(msgs);
        var forbidden = new java.util.HashSet<>(net.kyori.adventure.text.format.NamedTextColor.NAMES.keys());
        forbidden.addAll(Set.of("color", "colour", "c", "gradient", "rainbow", "transition", "shadow"));
        var tag = java.util.regex.Pattern.compile("</?([#a-zA-Z_0-9:-]+)");
        for (String key : msgs.getKeys(false)) {
            String tpl = msgs.getString(key);
            assertNotNull(tpl, key);
            var m = tag.matcher(tpl);
            while (m.find()) {
                String name = m.group(1).split(":")[0].toLowerCase(java.util.Locale.ROOT);
                assertFalse(name.startsWith("#"), key + ": raw hex colour " + m.group());
                assertFalse(forbidden.contains(name), key + ": non-brand colour tag " + m.group());
            }
            // every tag must resolve: brand tags + whatever placeholders the key declares in its <value> slots
            Component c = MiniMessage.miniMessage().deserialize(tpl, TagResolver.resolver(Messenger.BRAND, anyValue()));
            String plain = PlainTextComponentSerializer.plainText().serialize(c);
            assertFalse(plain.contains("<") || plain.contains(">"), key + " leaves a raw tag: " + plain);
            assertFalse(plain.isBlank(), key);
        }
    }

    /** Resolves any unknown tag as a value placeholder, so templates can be checked without knowing their values. */
    private static TagResolver anyValue() {
        return new TagResolver() {
            @Override public net.kyori.adventure.text.minimessage.tag.Tag resolve(String name,
                    net.kyori.adventure.text.minimessage.tag.resolver.ArgumentQueue a, net.kyori.adventure.text.minimessage.Context ctx) {
                return net.kyori.adventure.text.minimessage.tag.Tag.selfClosingInserting(Component.text("V"));
            }
            @Override public boolean has(String name) {
                return !Set.of("b", "bold", "i", "italic", "em", "u", "underlined", "st", "strikethrough", "obf", "obfuscated",
                        "reset", "newline", "br", "hover", "click", "key", "lang", "tr", "translate", "insert", "font")
                        .contains(name) && !Messenger.BRAND.has(name);
            }
        };
    }

    @Test void hintsSectionDefaults() throws Exception {
        assertTrue(config().getBoolean("hints.enabled"));
        assertTrue(config().getStringList("hints.off").isEmpty());
    }
}
