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
import java.util.Map;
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
        TagResolver values = TagResolver.resolver(Messenger.BRAND, Placeholder.component("player", Component.text("PLAYER")),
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

    @Test void aDriftMapsOwnRulesCountAlsoWhenOnlyTheBundledConfigHasThem() throws Exception {
        // as on a server: its own file on top, the bundled one as its defaults
        var c = new YamlConfiguration();
        c.setDefaults(config());
        var road = new fun.cuzzilla.smp.polish.core.race.DriftScore.Rules(8, 0.25, 25, new fun.cuzzilla.smp.polish.core.race.DriftScore.Grass(0.1, 0.1, 2));
        assertEquals(road, DriftRuns.rules(c, "long_mile", false));
        assertEquals(road, DriftRuns.rules(c, "bayline", false));
        for (String old : new String[]{"dockyard", "old_town", "cedar_pass", "no_such_map"}) assertEquals(":x8.0", DriftRuns.rules(c, old, false).key(), old + " keeps its boards");
        assertEquals(":x5.0", DriftRuns.rules(c, "the_lot", true).key());
        c.set("race.drift-points.maps.long_mile.combo-most", 4);
        assertEquals(":x4.0:s0.25:a25.0:g0.1/0.1/2.0", DriftRuns.rules(c, "long_mile", false).key(), "one number changed, the others stay");
    }

    @Test void onlyTheTwoHighwaysPayByAFactorOfTheirOwn() throws Exception {
        var c = new YamlConfiguration();
        c.setDefaults(config());
        assertEquals(0.35, DriftRuns.pay(c, "long_mile").times());
        assertEquals("x0.45", DriftRuns.pay(c, "bayline").key(), "another factor is another board");
        for (String old : new String[]{"dockyard", "old_town", "cedar_pass", "the_lot", "no_such_map"}) {
            assertEquals(1, DriftRuns.pay(c, old).times(), old + ": to the point as before");
            assertEquals("", DriftRuns.pay(c, old).key(), old + " keeps its boards");
        }
        c.set("race.drift-points.maps.bayline.pay", 0);
        assertEquals(1, DriftRuns.pay(c, "bayline").times(), "nothing sensible there: no factor");
    }

    @Test void aCarIsLeftOutOfADriftMapByTheConfigAlone() throws Exception {
        var c = new YamlConfiguration();
        c.setDefaults(config());
        assertEquals(java.util.List.of("cagouille"), DriftRuns.without(c, "long_mile"));
        assertEquals(java.util.List.of("cagouille", "hippo", "diplomat_estate"), DriftRuns.without(c, "bayline"));
        for (String old : new String[]{"dockyard", "old_town", "cedar_pass", "the_lot"}) assertEquals(java.util.List.of(), DriftRuns.without(c, old));
        String before = DriftRuns.rules(c, "bayline", false).key() + DriftRuns.pay(c, "bayline").key();
        c.set("race.drift-points.maps.bayline.without", java.util.List.of("cagouille", "hippo", "diplomat_estate", "crocodile"));
        assertEquals(java.util.List.of("cagouille", "hippo", "diplomat_estate", "crocodile"), DriftRuns.without(c, "bayline"), "the server's own file");
        assertEquals(before, DriftRuns.rules(c, "bayline", false).key() + DriftRuns.pay(c, "bayline").key(), "no board starts over for it");
        c.set("race.drift-points.maps.bayline.without", java.util.List.of());
        assertEquals(java.util.List.of(), DriftRuns.without(c, "bayline"), "and all of them back");
    }

    /** A name nobody has would silently keep nothing closed. Bayline opens again once HighwayTest passes with it (docs/DRIFT-PLAN.md § Drift maps). */
    @Test void aClosedTrackIsOneOfOurs() throws Exception {
        assertEquals(java.util.List.of("bayline"), config().getStringList("race.tracks-off"));
        for (String id : config().getStringList("race.tracks-off")) assertTrue(java.nio.file.Files.isRegularFile(java.nio.file.Path.of("../../race/tracks/" + id + ".yml")), id);
    }

    @Test void theDriftPointsLinesAreAllThere() throws Exception {
        var s = config().getConfigurationSection("race.drift-points.lines");
        var l = new java.util.TreeMap<Long, String>();
        for (String k : s.getKeys(false)) l.put(Long.parseLong(k), s.getString(k));
        assertEquals(java.util.List.of(0L, 1000L, 3000L, 7000L, 15000L, 25000L, 38000L, 50000L, 70000L, 100000L, 200000L, 300000L, 400000L, 500000L, 600000L), java.util.List.copyOf(l.keySet()));
        assertEquals("SMP.CUZZILLA.FUN - DRIFT", l.get(0L));
        for (var e : l.entrySet()) if (e.getKey() > 0) assertTrue(e.getValue().codePoints().allMatch(c -> c == ' ' || c >= 0x600 && c < 0x700), "Arabic letters only, not their ready-made shapes: " + e);
        var c = config().getConfigurationSection("race.drift-points.colours");
        assertEquals(Set.of("0", "100000"), c.getKeys(false));
        for (String k : c.getKeys(false)) assertTrue(c.getString(k).matches("#[0-9a-f]{6}"), k);
        assertEquals(fun.cuzzilla.smp.polish.core.race.DriftScore.SCALE, config().getDouble("race.drift-points.scale"));
        assertEquals(8, config().getDouble("race.drift-points.combo-most.roads"));
        assertEquals(5, config().getDouble("race.drift-points.combo-most.the-lot"));
        assertEquals(java.util.Set.of("long_mile", "bayline"), config().getConfigurationSection("race.drift-points.maps").getKeys(false), "every other map keeps the roads' rules");
        assertEquals(4, config().getDouble("race.drift-points.one-side.full"));
        assertEquals(15, config().getDouble("race.drift-points.one-side.fade"));
        assertEquals(fun.cuzzilla.smp.polish.core.race.DriftTime.FACTOR, config().getDouble("race.drift-points.time.factor"));
        assertEquals(fun.cuzzilla.smp.polish.core.race.DriftTime.EXTRA, config().getDouble("race.drift-points.time.extra"));
        for (long p : config().getLongList("race.drift-points.private-lines")) assertTrue(l.containsKey(p), "a public line stands in for " + p);
    }

    @Test void milestoneStepsHaveDedicatedLinesAndKnownFirsts() throws Exception {
        var c = config();
        for (long d : c.getLongList("milestones.deaths")) assertTrue(c.isList("lines.deaths-" + d), "deaths-" + d);
        for (long h : c.getLongList("milestones.playtime-hours")) assertTrue(c.isList("lines.playtime-" + h), "playtime-" + h);
        for (String id : c.getConfigurationSection("firsts").getKeys(false)) assertTrue(c.isList("lines.first-" + id), "first-" + id);
        assertTrue(c.isList("lines.first-death"));
        assertEquals(Set.of("tab", "placeholderapi", "luckperms", "icanhasbukkit", "squaremap"), Set.copyOf(c.getStringList("hide-commands")));
        // the client's only links (docs/BRANDING.md): our own map, Season 0 (last year's world, its own server) + its map,
        // the kitpvp arena (its own server), the fps deathmatch (guns test range, its own server), racing and the plots (their own servers), stats, the screenshot gallery, the repo (schematics are a screen in the game, no link)
        var links = c.getMapList("server-links");
        assertEquals(11, links.size());
        assertEquals("https://play.smp.cuzzilla.fun:8443/map/", links.get(0).get("url"));
        assertEquals("https://play.smp.cuzzilla.fun:8443/season0/", links.get(1).get("url"));
        assertEquals("https://play.smp.cuzzilla.fun:8443/season0-map/", links.get(2).get("url"));
        assertEquals("https://play.smp.cuzzilla.fun:8443/kitpvp/", links.get(3).get("url"));
        assertEquals("https://play.smp.cuzzilla.fun:8443/fps/", links.get(4).get("url"));
        assertEquals("https://play.smp.cuzzilla.fun:8443/race/", links.get(5).get("url"));
        assertEquals("racing", links.get(5).get("label"));
        assertEquals("race", links.get(5).get("live"), "racing's link waits for RACE_LIVE (core.race.Live)");
        assertEquals(3, links.stream().filter(l -> l.containsKey("live")).count(), "only racing's, the plots' and Brawl's");
        assertEquals("https://play.smp.cuzzilla.fun:8443/brawl/", links.get(7).get("url"));
        assertEquals("brawl", links.get(7).get("live"), "Brawl's link waits for BRAWL_LIVE");
        assertEquals("https://play.smp.cuzzilla.fun:8443/plots/", links.get(6).get("url"));
        assertEquals("plots", links.get(6).get("live"), "the plots' link waits for PLOTS_LIVE");
        assertEquals("https://play.smp.cuzzilla.fun:8443/stats", links.get(8).get("url"));
        assertEquals("https://play.smp.cuzzilla.fun:8443/gallery", links.get(9).get("url"));
        assertEquals("https://github.com/17122022117/smp.cuzzilla.fun", links.get(10).get("url"));
        assertTrue(links.stream().noneMatch(l -> l.toString().contains("schematic")), "no website page for them any more");
        assertFalse(c.getString("lines.hint-schematics", "").contains("site"), "the hint names the screen, not the site");
    }

    /** From a side server (deathmatch, arena, season 0) the pause menu's Server Links lead back to the smp (skeptic sd). */
    @Test void sideServersLinkBackToTheSmp() throws Exception {
        var side = config().getMapList("side-server-links");
        assertEquals(1, side.size());
        assertEquals("https://play.smp.cuzzilla.fun:8443/", side.get(0).get("url"));
        assertTrue(String.valueOf(side.get(0).get("label")).startsWith("smp.cuzzilla.fun"), "the full name, never bare cuzzilla.fun");
    }

    /** The Server Links page draws every link as a card: one short line each, a picture that is in the repo, a server Velocity knows. */
    @Test void everyLinkHasACard() throws Exception {
        var c = config();
        var links = new java.util.ArrayList<java.util.Map<?, ?>>(c.getMapList("server-links"));
        links.addAll(c.getMapList("side-server-links"));
        for (var l : links) {
            String of = l.get("label") + ": ";
            assertTrue(l.get("card") instanceof java.util.Map<?, ?>, of + "no card");
            var card = (java.util.Map<?, ?>) l.get("card");
            String line = String.valueOf(card.get("line")), picture = String.valueOf(card.get("picture"));
            assertTrue(!line.isBlank() && line.length() <= 36, of + line);
            assertTrue(line.equals(line.toLowerCase(java.util.Locale.ROOT)) || line.contains("(F2)"), of + "our voice: " + line);
            assertTrue(picture.matches("smp-(race|links)/[a-z0-9_]+"), of + picture);
            var file = picture.startsWith("smp-race/") ? java.nio.file.Path.of("../../race/tracks", picture.substring(9) + ".card.png")
                    : java.nio.file.Path.of("../../client/links", picture.substring(10) + ".png");
            assertTrue(java.nio.file.Files.isRegularFile(file), of + "no picture " + file);
            var img = javax.imageio.ImageIO.read(file.toFile());
            assertEquals("640x360", img.getWidth() + "x" + img.getHeight(), of + file);
            assertTrue(java.nio.file.Files.size(file) <= 160_000, of + "small files: " + java.nio.file.Files.size(file));
            if (card.get("server") != null) assertTrue(c.getStringList("tab.network.order").contains(String.valueOf(card.get("server"))), of + card.get("server"));
        }
        assertFalse(c.getString("link-cards.here").isBlank());
        assertFalse(c.getString("link-cards.count").isBlank());
    }

    /** Every kit and streak reward names real 26.x items, enchantments and effects (a typo would silently drop it). */
    @Test void kitpvpKitsAreRealItems() throws Exception {
        var k = config().getConfigurationSection("kitpvp");
        assertNotNull(k);
        assertFalse(k.getBoolean("server"), "arena mode only in kitpvp/polish.yml");
        var kits = k.getConfigurationSection("kits");
        assertTrue(kits.getKeys(false).size() >= 4);
        java.util.List<fun.cuzzilla.smp.polish.core.KitSpec.Item> items = new java.util.ArrayList<>();
        java.util.List<fun.cuzzilla.smp.polish.core.KitSpec.Effect> effects = new java.util.ArrayList<>();
        for (String id : kits.getKeys(false)) {
            var kit = kits.getConfigurationSection(id);
            assertNotNull(org.bukkit.Material.matchMaterial(kit.getString("icon")), id + " icon");
            assertEquals(4, kit.getStringList("armor").size(), id + ": a full armour set");
            items.addAll(fun.cuzzilla.smp.polish.core.KitSpec.items(kit.getStringList("armor")));
            items.addAll(fun.cuzzilla.smp.polish.core.KitSpec.items(kit.getStringList("items")));
            effects.addAll(fun.cuzzilla.smp.polish.core.KitSpec.effects(kit.getStringList("effects")));
        }
        var rw = k.getConfigurationSection("streaks.rewards");
        for (String n : rw.getKeys(false)) {
            items.addAll(fun.cuzzilla.smp.polish.core.KitSpec.items(rw.getStringList(n + ".items")));
            effects.addAll(fun.cuzzilla.smp.polish.core.KitSpec.effects(rw.getStringList(n + ".effects")));
        }
        var enchants = Set.of("sharpness", "power", "infinity", "feather_falling", "unbreaking", "knockback", "protection", "punch",
                "wind_burst", "density");
        for (var it : items) {
            var m = org.bukkit.Material.matchMaterial(it.material());
            assertNotNull(m, it.material());
            for (String e : it.enchants().keySet()) assertTrue(enchants.contains(e), "unknown/unchecked enchantment " + e);
        }
        // owner 2026-12-22: the mace kit's mace bounces you back up after a smash and hits harder from height
        assertEquals(java.util.Map.of("wind_burst", 1, "density", 3),
                fun.cuzzilla.smp.polish.core.KitSpec.item(kits.getStringList("mace.items").get(0)).enchants());
        var known = Set.of("speed", "slowness", "strength", "regeneration", "resistance", "jump_boost");
        for (var e : effects) assertTrue(known.contains(e.type()), "unknown/unchecked effect " + e.type());
    }

    /** What a duel says in the action bar is read in a fight or while clicking: it has to be whole on every screen. */
    @Test void duelLinesFitTheActionBar() throws Exception {
        var c = config();
        assertFalse(c.getBoolean("kitpvp.duels.enabled"), "off until the owner says yes; on in kitpvp/polish.yml");
        assertEquals(1, c.getInt("kitpvp.duels.best-of") % 2, "an odd number of rounds");
        for (String k : new String[]{"duel-asked", "duel-waiting", "duel-gone", "duel-too-close", "duel-busy", "duel-free", "duel-free-touch", "duel-free-pad", "duel-watching", "duel-watching-touch", "duel-watching-pad", "duel-watching-rim", "duel-eyes", "duel-eyes-touch", "duel-eyes-pad", "duel-eyes-item", "duel-hurry", "duel-score", "duel-again", "duel-again-touch",
                "duel-again-pad", "duel-give-up", "duel-kit-locked", "duel-watch-item", "duel-back-item", "duel-menu-arena"}) {
            String s = c.getString("messages." + k);
            assertNotNull(s, k);
            for (String[] v : new String[][]{{"other", "WWWWWWWWWWWWWWWW"}, {"a", "WWWWWWWWWWWWWWWW"}, {"b", "WWWWWWWWWWWWWWWW"}, {"kit", "warrior"},
                    {"n", "30"}, {"x", "2"}, {"y", "2"}}) s = s.replace("<" + v[0] + ">", v[1]);
            assertTrue(Hints.fits(s.replaceAll("<[^>]+>", "")), k + " is too wide: " + s);
        }
    }

    /** 1.8 combat: every table item is real, the owner's numbers are what they picked, effects parse. */
    @Test void legacyCombatConfig() throws Exception {
        var c = config().getConfigurationSection("legacy-combat");
        assertNotNull(c);
        assertTrue(c.getBoolean("enabled"));
        var t = c.getConfigurationSection("damage");
        for (String k : t.getKeys(false))
            assertNotNull(org.bukkit.Material.getMaterial(k.toUpperCase(java.util.Locale.ROOT)), "unknown item " + k);
        for (String k : c.getStringList("keep-speed"))
            assertNotNull(org.bukkit.Material.getMaterial(k.toUpperCase(java.util.Locale.ROOT)), "unknown item " + k);
        for (String k : c.getStringList("projectiles.thrown"))
            assertNotNull(org.bukkit.Material.getMaterial(k.toUpperCase(java.util.Locale.ROOT)), "unknown item " + k);
        assertEquals(7, t.getDouble("iron_sword"));
        assertEquals(8, t.getDouble("diamond_sword"));
        assertEquals(1.25, c.getDouble("sharpness-per-level"));
        assertEquals(40, c.getDouble("attack-speed"));
        assertEquals(4000, c.getInt("regen.interval-ms"));
        assertEquals(0.86, c.getDouble("armour.cap"));
        assertEquals(0, c.getInt("ender-pearl-cooldown-ticks"));
        var known = Set.of("regeneration", "resistance", "fire_resistance", "absorption");
        for (String line : c.getStringList("notch-apple")) {
            String[] p = line.split(" ");
            assertEquals(3, p.length, line);
            assertTrue(known.contains(p[0]), line);
            Integer.parseInt(p[1]);
            Integer.parseInt(p[2]);
        }
        for (String k : java.util.List.of("friction", "horizontal", "vertical", "vertical-limit", "extra-horizontal", "extra-vertical"))
            assertTrue(c.getDouble("knockback." + k) > 0, k);
        for (String k : java.util.List.of("sword-block", "knockback", "regen", "armour", "rod", "bow-boost", "projectiles"))
            assertTrue(c.getBoolean(k + ".enabled"), k);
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
            if (tpl.isEmpty() && key.matches("hint-.*-(touch|pad)")) continue;         // (not on that device: Hints)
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

    /** Milestone / season-first / daily lines: the same rule (review DOC-22); only Discord's blurple [D] is allowed. */
    @Test void broadcastLinesUseOnlyBrandColours() throws Exception {
        var lines = config().getConfigurationSection("lines");
        assertNotNull(lines);
        var tag = java.util.regex.Pattern.compile("</?([#a-zA-Z_0-9:-]+)");
        var forbidden = new java.util.HashSet<>(net.kyori.adventure.text.format.NamedTextColor.NAMES.keys());
        for (String key : lines.getKeys(false)) {
            for (String tpl : lines.getStringList(key)) {
                var m = tag.matcher(tpl);
                while (m.find()) {
                    String name = m.group(1).split(":")[0].toLowerCase(java.util.Locale.ROOT);
                    assertFalse(name.startsWith("#"), key + ": raw hex colour " + m.group());
                    assertFalse(forbidden.contains(name), key + ": non-brand colour tag " + m.group());
                }
                Component c = MiniMessage.miniMessage().deserialize(tpl, TagResolver.resolver(Messenger.BRAND, anyValue()));
                String plain = PlainTextComponentSerializer.plainText().serialize(c);
                assertFalse(plain.contains("<") || plain.contains(">"), key + " leaves a raw tag: " + plain);
            }
        }
        String chat = config().getString("discord.chat-line");
        var m = tag.matcher(chat);
        while (m.find()) {
            String name = m.group(1).split(":")[0].toLowerCase(java.util.Locale.ROOT);
            assertTrue(!name.startsWith("#") || name.equals("#5865f2"), "discord.chat-line: " + m.group());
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

    /** The Gunsmith's Bench is its own block (2026-12-21): its hints exist, the old fletching-table bench lasts only
     *  until the season starts, and no player-facing line still sends anyone to a fletching table. */
    @Test void gunBenchIsItsOwnBlock() throws Exception {
        var c = config();
        for (String k : new String[] {"hint-gunsmith", "hint-gun-bench", "hint-gun-bench-moved", "gun-worn"})
            assertTrue(c.getString("messages." + k, "").contains("Gunsmith's Bench"), k);
        assertTrue(c.getBoolean("guns.gunsmith.fletching-until-season"));
        for (String k : c.getConfigurationSection("messages").getKeys(false))
            if (!k.equals("hint-gun-bench-moved"))
                assertFalse(c.getString("messages." + k, "").contains("fletching"), k);
    }

    // walkthrough 2026-12-22: the action bar never wraps, and half of the one-time hints were wider than a 16:9 screen's
    // GUI (427 px): cut at both ends, once, for 3 s. Hints sends those to chat; here: that this is a decision per line
    // and not an accident. A new hint is either short enough for the bar or reads well as a chat line.
    @Test void hintsTooWideForTheActionBarAreKnown() throws Exception {
        YamlConfiguration c = config();
        java.util.Set<String> wide = new java.util.TreeSet<>();
        for (String k : c.getConfigurationSection("messages").getKeys(false)) {
            if (!k.startsWith("hint-")) continue;
            String plain = c.getString("messages." + k).replaceAll("<[^>]+>", "");
            if (!Hints.fits(plain)) wide.add(k);
        }
        assertEquals(java.util.Set.of(), wide.stream().filter(k -> !WIDE_HINTS.contains(k)).collect(java.util.stream.Collectors.toSet()),
                "wider than the action bar (410 px): shorten it, or add it to WIDE_HINTS if it reads well in chat");
        assertEquals(java.util.Set.of(), WIDE_HINTS.stream().filter(k -> !wide.contains(k)).collect(java.util.stream.Collectors.toSet()),
                "fits the action bar now: take it off WIDE_HINTS");
    }

    /** Every line the code puts on the action bar by name fits it, with usual values (it never wraps: both ends are lost). */
    @Test void everyActionBarLineFits() throws Exception {
        YamlConfiguration c = config();
        Map<String, String> wide = new java.util.TreeMap<>();
        java.util.Set<String> keys = new java.util.TreeSet<>();
        try (var files = java.nio.file.Files.walk(java.nio.file.Path.of("src/main/java"))) {
            for (var f : files.filter(x -> x.toString().endsWith(".java")).toList()) {
                String src = java.nio.file.Files.readString(f);
                var m = java.util.regex.Pattern.compile("(?:send|render)\\((?:[^;\"]*,\\s*)?((?:[^;]*?\\?\\s*)?\"[a-z0-9-]+\"(?:\\s*:\\s*\"[a-z0-9-]+\")*),\\s*Messenger\\.Channel\\.ACTIONBAR").matcher(src);
                while (m.find()) names(m.group(1), keys);
                // the features' own short names for the same thing
                if (java.util.regex.Pattern.compile("void (?:say|bar)\\(Player p, String key, TagResolver\\.\\.\\. v\\) \\{\\s*plugin\\.messenger\\(\\)\\.send\\(p, key, Messenger\\.Channel\\.ACTIONBAR").matcher(src).find()) {
                    m = java.util.regex.Pattern.compile("\\b(?:say|bar)\\(\\w+, ((?:[^;]*?\\?\\s*)?\"[a-z0-9-]+\"(?:\\s*:\\s*\"[a-z0-9-]+\")*)").matcher(src);
                    while (m.find()) names(m.group(1), keys);
                }
            }
        }
        keys.removeIf(k -> k.startsWith("help-") || k.startsWith("card-") || !c.isString("messages." + k));     // (chat, a card)
        assertTrue(keys.size() > 60 && keys.contains("car-limit") && keys.contains("fps-end-next"), "the scan found the lines: " + keys.size() + " " + keys);
        for (String k : keys) {
            String plain = c.getString("messages." + k).replaceAll("<(owner|name|who|killer|player|by)>", "SomebodyLong").replaceAll("<(s|n|x|y|z|cx|cz|used|time|ch|m|minutes|count|max)>", "99")
                    .replaceAll("</?(glow|iron|text|ember|blood|doom|tier-[a-z]+)>", "").replaceAll("<[a-z_-]+>", "something");
            if (!Hints.fits(plain)) wide.put(k, fun.cuzzilla.smp.polish.core.FontWidth.px(plain) + " px: " + plain);
        }
        assertEquals(Map.of(), wide, "wider than the action bar (410 px)");
    }

    private static void names(String code, java.util.Set<String> into) {
        var m = java.util.regex.Pattern.compile("\"([a-z0-9-]+)\"").matcher(code);
        while (m.find()) into.add(m.group(1));
    }

    /** A hint that names a key says it for a phone and a controller too (an empty text: not on that device). */
    @Test void hintsThatNameAKeyKnowTheDevice() throws Exception {
        YamlConfiguration c = config();
        for (String k : c.getConfigurationSection("messages").getKeys(false)) {
            if (!k.startsWith("hint-") || k.endsWith("-touch") || k.endsWith("-pad")) continue;
            String plain = c.getString("messages." + k).replaceAll("<[^>]+>", "");
            if (!java.util.regex.Pattern.compile("\\b[A-Z]\\b|\\bF\\d|Space|Shift").matcher(plain).find()) continue;
            for (String d : new String[]{"-touch", "-pad"}) assertTrue(c.isString("messages." + k + d), k + " names a key, it needs " + k + d + ": " + plain);
        }
    }

    /** The arena's map is free to use with credit: every welcome there names its maker. */
    @Test void theArenaMapsMakerIsCreditedOnEveryJoin() throws Exception {
        for (String k : new String[]{"kitpvp-welcome", "kitpvp-welcome-short"}) assertTrue(config().getString("messages." + k, "").contains("<credit>"), k);
    }

    /** The how-it-works cards: a title, exactly three short lines (they fit one row of the card on a phone), a button where
     *  the code asks for one, and a phone and controller version wherever a line names a key. */
    @Test void everyCardIsWholeAndShort() throws Exception {
        YamlConfiguration c = config();
        java.util.Set<String> ids = new java.util.TreeSet<>();
        try (var files = java.nio.file.Files.walk(java.nio.file.Path.of("src/main/java"))) {
            for (var f : files.filter(x -> x.toString().endsWith(".java")).toList()) {
                String src = java.nio.file.Files.readString(f);
                if (f.endsWith("HowTo.java")) continue;                  // (its class comment shows an example)
                var m = java.util.regex.Pattern.compile("HowTo\\.card\\(\"([a-z0-9-]+)\"").matcher(src);
                while (m.find()) ids.add(m.group(1));
            }
        }
        assertTrue(ids.containsAll(Set.of("chunk-loader", "car")), "the scan found the cards: " + ids);
        for (String id : ids) {
            assertNotNull(c.getString("messages.card-" + id + "-title"), id + " has no title");
            assertNull(c.getString("messages.card-" + id + "-4"), id + ": a fourth line needs a second card or a simpler rule");
            for (int i = 1; i <= 3; i++) {
                String key = "messages.card-" + id + "-" + i, line = c.getString(key);
                assertNotNull(line, key);
                for (String k : new String[]{key, key + "-touch", key + "-pad"}) {
                    String t = c.getString(k);
                    if (t == null) continue;
                    String plain = t.replaceAll("<(n|days|time|count|side)>", "99").replaceAll("<[^>]+>", "");
                    assertTrue(plain.length() <= 60, k + " is " + plain.length() + " characters: " + plain);
                    assertTrue(fun.cuzzilla.smp.polish.core.FontWidth.px(plain) <= HowTo.WIDTH, k + " takes two rows: " + plain);
                }
                if (KEYS.matcher(line.replaceAll("<[^>]+>", "")).find())
                    for (String d : new String[]{"-touch", "-pad"}) assertNotNull(c.getString(key + d), key + " names a key: it needs " + d);
            }
        }
    }

    /** A keyboard key or a mouse button named in a line. */
    private static final java.util.regex.Pattern KEYS = java.util.regex.Pattern.compile("right-click|left-click|scroll|\\bF\\d+\\b|\\b[A-Z]\\b(?!')|\\b(Space|Shift|Ctrl|Tab)\\b");

    /** The base menu's main page fits a small window and a phone without scrolling: single lines, two buttons side by side. */
    @Test void baseMenuNeedsNoScrolling() throws Exception {
        YamlConfiguration c = config();
        java.util.function.ToIntFunction<String> px = k -> fun.cuzzilla.smp.polish.core.FontWidth.px(java.util.Objects.requireNonNull(c.getString("messages." + k), k)
                .replace("<side>", "193").replace("<cost>", "4× netherite ingot").replace("<count>", "99").replace("<state>", "none yet").replace("<time>", "4 d 23 h").replaceAll("<[^>]+>", ""));
        for (String k : new String[]{"what", "raids", "raids-jammed", "raids-now", "raids-rest", "next", "next-break", "next-now", "title", "title-max"})
            assertTrue(px.applyAsInt("base-menu-" + k) <= 290, k + " takes two lines");
        for (String k : new String[]{"border", "grow", "strangers", "how", "down", "alarm", "turrets"})
            assertTrue(px.applyAsInt("base-menu-" + k) <= BaseMenu.HALF - 8, k + " doesn't fit its button");
        // the alarm's page, reached from there
        for (String k : new String[]{"title", "title-off", "title-none", "what", "what-off", "what-walled", "says-always", "says-away", "says-off", "none", "none-next", "friend", "friend-in"})
            assertTrue(px.applyAsInt("alarm-menu-" + k) <= 290, "alarm " + k + " takes two lines");
        for (String k : new String[]{"turn-on", "turn-off", "dm-always", "dm-away", "dm-off", "test", "me-on", "me-off"})
            assertTrue(px.applyAsInt("alarm-menu-" + k) <= BaseMenu.HALF - 8, "alarm " + k + " doesn't fit its button");
        // the turrets' pages
        for (String k : new String[]{"title", "title-off", "title-none", "title-one", "what", "what-all", "what-off", "raids", "shops", "none", "none-next", "rounds", "empty", "broken", "walled"})
            assertTrue(px.applyAsInt("turret-menu-" + k) <= 290, "turret " + k + " takes two lines");
        for (String k : new String[]{"turn-on", "turn-off", "strangers-on", "strangers-off", "load", "unload", "all"})
            assertTrue(px.applyAsInt("turret-menu-" + k) <= BaseMenu.HALF - 8, "turret " + k + " doesn't fit its button");
        assertTrue(fun.cuzzilla.smp.polish.core.FontWidth.px("99 blocks north-east · 256 rounds") <= BaseMenu.HALF + 40, "the longest name of one");
    }

    /** The base's action-bar lines, with the longest values they get, fit the bar (it never wraps). */
    @Test void baseLinesFitTheActionBar() throws Exception {
        YamlConfiguration c = config();
        for (String k : new String[]{"base-world", "base-have", "base-wait", "base-spawn", "base-overlap", "base-friend-overlap", "base-bed",
                "base-fits", "base-main-hand", "base-busy", "base-failed", "base-biggest", "base-price", "base-down", "base-down-room",
                "base-down-raid", "base-use-menu", "base-creative", "base-theirs", "base-not-yours", "base-sentback",
                "base-land", "base-lived", "base-ruin", "base-charge-where", "base-charge-own", "base-charge-friend", "base-charge-on",
                "base-charge-nobody", "base-charge-jammed", "base-charge-again", "base-charge-resting", "base-charge-sure", "base-raid-not",
                "base-raid-build", "base-raid-full", "base-wall-wait", "base-wall-block", "base-past", "base-past-no", "base-out",
                "base-out-done", "base-way", "base-jam-running", "base-jam-break", "base-jam-raid", "base-jam-friend",
                "alarm-down", "alarm-main-hand", "alarm-no-base", "alarm-outside", "alarm-friends-base", "alarm-have", "alarm-closed", "alarm-use-menu",
                "alarm-test-sending", "alarm-test-wait", "alarm-walled", "alarm-near", "alarm-breaking",
                "turret-loaded", "turret-full", "turret-no-rounds", "turret-none-in", "turret-unloaded", "turret-gone", "turret-down", "turret-main-hand", "turret-no-base", "turret-outside",
                "turret-friends-base", "turret-most", "turret-walled", "turret-closed", "turret-use-menu", "turret-warning", "turret-shooting", "turret-stopped", "turret-from-outside",
                "turret-hurt", "base-down-room-more"}) {
            String s = c.getString("messages." + k);
            assertNotNull(s, k);
            for (String[] v : new String[][]{{"x", "-12345"}, {"y", "-64"}, {"z", "-12345"}, {"spawn", "150"}, {"time", "59 min"}, {"side", "193"},
                    {"cost", "4× netherite ingot"}, {"owner", "WWWWWWWWWWWWWWWW"}, {"name", "WWWWWWWWWWWWWWWW"},
                    {"seconds", "48"}, {"way", k.startsWith("turret") ? "97 blocks ↘" : "500 blocks ↘ · 380 down"}, {"count", "256"}, {"rounds", "256"},
                    {"max", "256"}, {"bar", "▮▮▮▮▮▮▮▮▮▮"}, {"percent", "100"}}) s = s.replace("<" + v[0] + ">", v[1]);
            assertTrue(Hints.fits(s.replaceAll("<[^>]+>", "")), k);
        }
    }

    /** A TV's action-bar lines (its other lines are shown on its page and on the TV itself). */
    @Test void tvLinesFitTheActionBar() throws Exception {
        YamlConfiguration c = config();
        for (String k : new String[]{"tv-world", "tv-main-hand", "tv-limit", "tv-chunk", "tv-raid", "tv-busy", "tv-failed", "tv-height", "tv-border",
                "tv-blocked", "tv-placed-dark", "tv-biggest", "tv-price", "tv-bigger", "tv-room", "tv-down", "tv-broken"}) {
            String s = c.getString("messages." + k);
            assertNotNull(s, k);
            for (String[] v : new String[][]{{"x", "-12345"}, {"y", "-64"}, {"z", "-12345"}, {"max", "10"}, {"w", "16"}, {"h", "9"},
                    {"cost", "13× screen panels, 16× plastic, 4× diamond"}, {"what", "polished deepslate"}, {"name", "WWWWWWWWWWWWWWWW"}}) s = s.replace("<" + v[0] + ">", v[1]);
            assertTrue(Hints.fits(s.replaceAll("<[^>]+>", "")), k);
        }
    }

    /** The TV ships switched off, and its five sizes are the ones that were decided. */
    @Test void tvsAreOffUntilTheOwnerSaysSo() throws Exception {
        YamlConfiguration c = config();
        assertFalse(c.getBoolean("tvs.enabled", true));
        assertEquals(java.util.List.of("3x2", "5x3", "7x4", "9x5", "16x9"),
                c.getMapList("tvs.tiers").stream().map(m -> m.get("w") + "x" + m.get("h")).toList());
        for (var m : c.getMapList("tvs.tiers")) if (m.get("cost") instanceof java.util.Map<?, ?> cost)
            for (Object k : cost.keySet()) if (!String.valueOf(k).startsWith("tv:")) assertNotNull(org.bukkit.Material.getMaterial(String.valueOf(k)), String.valueOf(k));
    }

    private static final java.util.Set<String> WIDE_HINTS = java.util.Set.of(
            "hint-trash",                    // QoL batch 4 (worker B)
            "hint-base-refused", "hint-base-raid", "hint-base-defend",
            "hint-armored-elytra", "hint-armored-elytra-how", "hint-car-built", "hint-car-tyres",
            "hint-car-workshop", "hint-crops", "hint-elevator",
            "hint-fps-deploy", "hint-gun-bench",
            "hint-friends-how", "hint-friends-how-touch", "hint-friends-how-pad", "hint-thermal-touch", "hint-thermal-pad",
            "hint-gun-bench-moved", "hint-gunsmith", "hint-kitpvp-streaks", "hint-lucky-recipe",
            "hint-mailbox-crafted", "hint-radio", "hint-schematics", "hint-signal-drop",
            "hint-test-plot", "hint-thermal");

    /** While driving on a track the boss bar is all there is (core DriveHud), and it never wraps: a line that is too wide
     *  loses both ends. 320 px is the narrowest GUI vanilla makes (every phone and every GUI scale has at least that). */
    @Test
    void everyRacingBossBarFitsTheNarrowestScreen() throws Exception {
        java.util.Map<String, String> worst = java.util.Map.ofEntries(
                java.util.Map.entry("track", "Quarry Dash Loop"), java.util.Map.entry("car", "Diplomat Estate"),
                java.util.Map.entry("n", "10"), java.util.Map.entry("laps", "10"), java.util.Map.entry("max", "8"),
                java.util.Map.entry("ready", "8"), java.util.Map.entry("s", "30"), java.util.Map.entry("place", "P8"),
                java.util.Map.entry("best", "10:34.055"), java.util.Map.entry("t", "10:34.055"),
                java.util.Map.entry("clock", "10:34.5 · invalid"), java.util.Map.entry("gaps", "  ·  ▲ +99.9  ▼ +99.9"),
                java.util.Map.entry("m", "2230"), java.util.Map.entry("time", "10:35"), java.util.Map.entry("lap", "<lap>"));
        var messages = config().getConfigurationSection("messages");
        java.util.function.UnaryOperator<String> plain = line -> line.replaceAll("</?(text|iron|glow|blood|ember|doom)>", "");
        java.util.List<String> laps = java.util.List.of("10:34.5 · invalid  -10.55", plain.apply(messages.getString("race-hud-ready")),
                plain.apply(messages.getString("race-hud-flying")));
        java.util.List<String> wide = new java.util.ArrayList<>();
        int seen = 0;
        for (String key : messages.getKeys(false)) {
            if (!key.startsWith("race-bar-")) continue;
            seen++;
            for (String lap : laps) {
                String line = messages.getString(key);
                if (key.startsWith("race-bar-drift") || key.equals("race-bar-practice")) line = line.replace("<n>", "1,234,567");   // points
                for (var e : worst.entrySet()) line = line.replace("<" + e.getKey() + ">", e.getKey().equals("lap") ? lap : e.getValue());
                String shown = plain.apply(line);
                assertFalse(shown.contains("<"), key + " has a placeholder this test doesn't know: " + shown);
                if (px(shown) > 312) wide.add(key + " " + px(shown) + " px: " + shown);
            }
        }
        assertTrue(seen >= 10, "the racing boss bars are there: " + seen);
        assertTrue(wide.isEmpty(), "too wide for a 320 px GUI: " + wide);
    }

    /** A phone has no R and no Shift, a controller neither: every racing line that names one has the words for both, and they fit where they are shown. */
    @Test void racingLinesThatNameAKeyHaveTheirPhoneAndControllerWords() throws Exception {
        var messages = config().getConfigurationSection("messages");
        var key = java.util.regex.Pattern.compile("\\b(R|Shift)\\b");
        java.util.List<String> bad = new java.util.ArrayList<>();
        int seen = 0;
        for (String k : messages.getKeys(false)) {
            if (!k.startsWith("race-") && !k.startsWith("hint-race-")) continue;
            String line = messages.getString(k);
            if (!key.matcher(line).find()) continue;
            seen++;
            if (k.endsWith("-touch") || k.endsWith("-pad")) { bad.add(k + " names a key"); continue; }
            for (String other : new String[]{"-touch", "-pad"}) {
                String to = messages.getString(k + other);
                if (to == null) { bad.add(k + other + " is missing"); continue; }
                String shown = to.replaceAll("<place>", "P8").replaceAll("<[^>]+>", "");
                if ((k.startsWith("race-seated-") || k.equals("race-grid-slot") || k.equals("race-missed")) && !Hints.fits(shown)) bad.add(k + other + " is too wide: " + shown);
            }
        }
        assertTrue(seen >= 15, "the lines are there: " + seen);
        assertEquals(java.util.List.of(), bad);
    }

    /** Vanilla's default font: pixels a character advances (most are 6). */
    private static int px(String text) {
        int w = 0;
        for (int cp : text.codePoints().toArray()) {
            if ("i!.,:;'|".indexOf(cp) >= 0) w += 2;
            else if (cp == 'l' || cp == '`') w += 3;
            else if (" tI[]".indexOf(cp) >= 0) w += 4;
            else if ("fk<>()*{}\"".indexOf(cp) >= 0) w += 5;
            else if (cp < 0x100) w += 6;
            else w += 9;                                   // unifont symbols (the envelope) are wider
        }
        return w;
    }

    // skeptic round 2026-12-21: "mail for <owner> · put items in, then Send" ran out of the parcel window to the right
    // (a chest window's title has 160 px), in near-white on the light grey panel: the one instruction was unreadable.
    @Test void mailboxWindowTitlesFitAndCanBeRead() throws Exception {
        var m = config().getConfigurationSection("messages");
        for (String key : new String[] {"mailbox-title-own", "mailbox-title-to"}) {
            Component c = MiniMessage.miniMessage().deserialize(m.getString(key),
                    TagResolver.resolver(Messenger.BRAND, Placeholder.unparsed("owner", "WWWWWWWWWWWWWWWW"))).colorIfAbsent(Brand.TEXT);
            String plain = PlainTextComponentSerializer.plainText().serialize(c);
            assertTrue(px(plain) <= 160, key + " is " + px(plain) + " px wide with a 16-letter name: " + plain);
            java.util.ArrayDeque<net.kyori.adventure.text.format.TextColor> colours = new java.util.ArrayDeque<>();
            net.kyori.adventure.text.flattener.ComponentFlattener.basic().flatten(c, new net.kyori.adventure.text.flattener.FlattenerListener() {
                @Override public void pushStyle(net.kyori.adventure.text.format.Style st) {
                    colours.push(st.color() != null ? st.color() : colours.isEmpty() ? Brand.TEXT : colours.peek());
                }
                @Override public void popStyle(net.kyori.adventure.text.format.Style st) { colours.pop(); }
                @Override public void component(String text) {
                    if (!text.isBlank()) assertEquals(Brand.DOOM, colours.peek(),
                            key + ": '" + text + "' is not in the dark brand colour (light text can't be read on a window)");
                }
            });
        }
    }

    // skeptic round 2026-12-22: the same on the vault, a grave, a trade and the arena's kit menu: the name part of the
    // title ("vault", the grave owner's name, the trade partner's name) was near-white (or light green) on the light
    // grey window. Every window title is dark and fits now.
    @Test void everyOtherWindowTitleFitsAndCanBeRead() throws Exception {
        var m = config().getConfigurationSection("messages");
        for (String key : new String[] {"vault-title", "grave-title", "trade-title", "kitpvp-menu-title",
                // chest shops (worker B): every shop window
                "shops-ux-browse-title", "shops-ux-owner-title", "shops-ux-dir-title", "shops-ux-dir-mine-title",
                "shops-ux-pick-sell-title", "shops-ux-pick-want-title", "shops-ux-pick-pay-title", "shops-ux-pick-pay-buy-title"}) {
            assertNotNull(m.getString(key), key);
            Component c = MiniMessage.miniMessage().deserialize(m.getString(key), TagResolver.resolver(Messenger.BRAND,
                    Placeholder.unparsed("owner", "WWWWWWWWWWWWWWWW"), Placeholder.unparsed("name", "WWWWWWWWWWWWWWWW"),
                    Placeholder.unparsed("kind", "sell shop"))).colorIfAbsent(Brand.TEXT);
            String plain = PlainTextComponentSerializer.plainText().serialize(c);
            assertTrue(px(plain) <= 160, key + " is " + px(plain) + " px wide with a 16-letter name: " + plain);
            java.util.ArrayDeque<net.kyori.adventure.text.format.TextColor> colours = new java.util.ArrayDeque<>();
            net.kyori.adventure.text.flattener.ComponentFlattener.basic().flatten(c, new net.kyori.adventure.text.flattener.FlattenerListener() {
                @Override public void pushStyle(net.kyori.adventure.text.format.Style st) {
                    colours.push(st.color() != null ? st.color() : colours.isEmpty() ? Brand.TEXT : colours.peek());
                }
                @Override public void popStyle(net.kyori.adventure.text.format.Style st) { colours.pop(); }
                @Override public void component(String text) {
                    if (!text.isBlank()) assertEquals(Brand.DOOM, colours.peek(),
                            key + ": '" + text + "' is not in the dark brand colour (light text can't be read on a window)");
                }
            });
        }
    }

    /** Chest shops (worker B): every message key the shop screens use exists (a missing one shows its raw key). */
    @Test void everyShopMessageKeyExists() throws Exception {
        var m = config().getConfigurationSection("messages");
        java.util.Set<String> used = new java.util.TreeSet<>();
        for (String f : new String[] {"ShopUx", "ShopNotes", "ShopDirectory", "ShopDisplays"}) {
            String src = java.nio.file.Files.readString(java.nio.file.Path.of("src/main/java/fun/cuzzilla/smp/polish/" + f + ".java"));
            var mt = java.util.regex.Pattern.compile("\"((?:shops-ux|hint)-[a-z0-9-]*[a-z0-9])\"").matcher(src);
            while (mt.find()) used.add(mt.group(1));
        }
        for (String k : new String[] {"sell", "buy", "showcase"}) { used.add("shops-ux-kind-" + k); used.add("shops-ux-kind-" + k + "-tip"); }
        for (String k : new String[] {"soldout", "soldout-buy", "tillfull"}) used.add("shops-ux-note-" + k);
        for (String k : new String[] {"shops", "shops-crafted", "shops-look", "shops-sold"}) used.add("hint-" + k);
        for (String k : new String[] {"pick-sell", "pick-want", "pick-pay", "pick-pay-buy"}) { used.add("shops-ux-" + k); used.add("shops-ux-" + k + "-title"); }
        used.removeIf(k -> k.endsWith("-kind") || k.endsWith("-note"));
        assertTrue(used.size() > 60, "the scan found the keys: " + used.size());
        for (String k : used) assertNotNull(m.getString(k), "missing message: " + k);
    }
}
