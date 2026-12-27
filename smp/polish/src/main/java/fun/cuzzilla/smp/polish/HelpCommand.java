package fun.cuzzilla.smp.polish;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.tree.LiteralCommandNode;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import static com.mojang.brigadier.Command.SINGLE_SUCCESS;

/**
 * /help in the smp.cuzzilla.fun look (owner 2026-12-10: "more themed to fit the server"): the same content as before
 * (smp/config/help.yml: the index's command list and preamble, the Features and Combat texts) but laid out like vanilla's
 * plain /help list, in the brand palette (Messenger keys help-*), with clickable topics, instead of Bukkit's yellow and
 * gold "----- Help: Index (1/1) -----" pages. Short command lines come from config.yml help.descriptions. Replaces
 * Bukkit's /help for everyone (bukkit:help stays for the console).
 */
final class HelpCommand {
    private final SmpPolish plugin;

    HelpCommand(SmpPolish plugin) {
        this.plugin = plugin;
    }

    private YamlConfiguration helpYml() {
        File f = new File(Bukkit.getWorldContainer(), "help.yml");
        return YamlConfiguration.loadConfiguration(f);
    }

    LiteralCommandNode<CommandSourceStack> node() {
        return Commands.literal("help")
                .executes(c -> { index(c.getSource().getSender()); return SINGLE_SUCCESS; })
                .then(Commands.argument("topic", StringArgumentType.greedyString())
                        .suggests((c, b) -> {
                            CommandSender who = c.getSource().getSender();
                            topics(helpYml()).forEach((t, sec) -> { if (visible(who, sec)) b.suggest(t.toLowerCase(Locale.ROOT)); });
                            return b.buildFuture();
                        })
                        .executes(c -> { topic(c.getSource().getSender(), StringArgumentType.getString(c, "topic")); return SINGLE_SUCCESS; }))
                .build();
    }

    private static Map<String, ConfigurationSection> topics(YamlConfiguration y) {
        Map<String, ConfigurationSection> out = new java.util.LinkedHashMap<>();
        ConfigurationSection g = y.getConfigurationSection("general-topics");
        if (g != null) for (String k : g.getKeys(false)) if (g.isConfigurationSection(k)) out.put(k, g.getConfigurationSection(k));
        return out;
    }

    /** A page marked {@code only: test-plot} (how /gamemode works there) is for players on the test plot (and the
     *  console); elsewhere it isn't listed, suggested or opened. */
    private boolean visible(CommandSender to, ConfigurationSection topic) {
        if (!"test-plot".equals(topic.getString("only", ""))) return true;
        return !(to instanceof org.bukkit.entity.Player p) || plugin.settings().testPlot(p.getWorld());
    }

    private void line(CommandSender to, String key, String run, net.kyori.adventure.text.minimessage.tag.resolver.TagResolver... v) {
        Component c = plugin.messenger().render(key, Messenger.Channel.ACTIONBAR, v);   // no [SMP] tag: a plain list like vanilla's
        if (c == null) return;
        if (run != null) c = c.clickEvent(ClickEvent.runCommand(run)).hoverEvent(HoverEvent.showText(Component.text(run, Brand.GLOW)));
        to.sendMessage(c);
        plugin.testHooks().log("SMPHELP", Map.of("key", key, "plain",
                net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(c)));
    }

    void index(CommandSender to) {
        YamlConfiguration y = helpYml();
        ConfigurationSection idx = y.getConfigurationSection("index-topics.Default");
        Map<String, ConfigurationSection> topics = topics(y);
        line(to, "help-header", null);
        String pre = idx == null ? "" : idx.getString("preamble", "");
        if (!pre.isBlank()) line(to, "help-preamble", null, Placeholder.unparsed("line", pre));
        // no index (a side server's help.yml without one): every topic, so /help is never just a header
        List<String> entries = idx == null ? List.copyOf(topics.keySet()) : idx.getStringList("commands");
        ConfigurationSection desc = plugin.settings().merged().getConfigurationSection("help.descriptions");
        for (String e : entries) {
            ConfigurationSection t = topics.get(e);
            if (t != null && !visible(to, t)) continue;
            if (t != null) {
                String cmd = "/help " + e.toLowerCase(Locale.ROOT);
                line(to, "help-line", cmd, Placeholder.unparsed("cmd", cmd), Placeholder.unparsed("text", t.getString("shortText", "")));
                continue;
            }
            String text = desc != null && desc.isString(e) ? desc.getString(e) : "";
            if (text.isEmpty()) {
                var ht = Bukkit.getHelpMap().getHelpTopic(e);
                text = ht == null ? "" : ht.getShortText();
            }
            line(to, "help-line", null, Placeholder.unparsed("cmd", e), Placeholder.unparsed("text", text));
        }
    }

    void topic(CommandSender to, String name) {
        String[] w = name.trim().toLowerCase(Locale.ROOT).split("\\s+");
        if (w[0].equals("cards") || w[0].equals("card")) {                 // the how-it-works cards, to read again
            if (w.length > 1 && to instanceof org.bukkit.entity.Player p && plugin.howTo().open(p, w[1], null)) return;
            cards(to);
            return;
        }
        YamlConfiguration y = helpYml();
        Map<String, ConfigurationSection> topics = topics(y);
        topics.values().removeIf(t -> !visible(to, t));
        for (Map.Entry<String, ConfigurationSection> e : topics.entrySet()) {
            if (!e.getKey().equalsIgnoreCase(name.trim())) continue;
            page(to, e.getKey(), e.getValue(), List.of());
            return;
        }
        String cmd = name.trim().startsWith("/") ? name.trim() : "/" + name.trim();
        ConfigurationSection desc = plugin.settings().merged().getConfigurationSection("help.descriptions");
        if (desc != null && desc.isString(cmd)) {
            line(to, "help-line", null, Placeholder.unparsed("cmd", cmd), Placeholder.unparsed("text", desc.getString(cmd)));
            return;
        }
        // not a page name ("/help gun", "/help mailbox", "/help radio"): the nearest page, or the lines about that word
        Map<String, List<String>> pages = new java.util.LinkedHashMap<>();
        topics.forEach((k, v) -> pages.put(k, lines(v, plugin.live())));
        // the public defaults first, then the private overrides: getKeys() of a merged section leaves the defaults out
        Map<String, String> aliases = new java.util.HashMap<>();
        var merged = plugin.settings().merged();
        for (ConfigurationSection al : new ConfigurationSection[] {
                merged.getDefaults() == null ? null : merged.getDefaults().getConfigurationSection("help.aliases"),
                merged.getConfigurationSection("help.aliases")}) {
            if (al != null) for (String k : al.getKeys(false)) aliases.put(k.toLowerCase(Locale.ROOT), String.valueOf(al.get(k)));
        }
        if (INDEX_WORDS.contains(name.trim().toLowerCase(Locale.ROOT))) {
            index(to);
            return;
        }
        var hit = fun.cuzzilla.smp.polish.core.HelpLookup.find(pages, aliases, "Features", name);
        if (hit != null) {
            page(to, hit.page(), topics.get(hit.page()), hit.lines());
            return;
        }
        line(to, "help-unknown", "/help features");
    }

    private void cards(CommandSender to) {
        line(to, "help-topic-header", null, Placeholder.unparsed("topic", "cards"), Placeholder.unparsed("short", "how things work, one card each (click)"));
        for (HowTo.Card c : plugin.howTo().all()) {
            Component title = plugin.messenger().render("card-" + c.id + "-title", Messenger.Channel.ACTIONBAR);
            line(to, "help-topic-line", "/help card " + c.id, Placeholder.component("head", title == null ? Component.text(c.id) : title),
                    Placeholder.unparsed("rest", ""));
        }
        line(to, "help-back", "/help");
    }

    /** "/help help", "/help list": they want the list. */
    private static final java.util.Set<String> INDEX_WORDS = java.util.Set.of("help", "list", "index", "commands", "command", "all", "?", "1");

    /** A page's lines; parts of a server that isn't open yet ([[race:...]], [[plots:...]]) only once it is (core.race.Live). */
    private static List<String> lines(ConfigurationSection topic, java.util.Set<String> live) {
        List<String> out = new ArrayList<>();
        for (String l : topic.getString("fullText", "").split("\n")) {
            l = fun.cuzzilla.smp.polish.core.race.Live.text(l, live);
            if (!l.isBlank()) out.add(l.trim());
        }
        return out;
    }

    /** A page; with {@code only}, just those lines of it and a pointer to the rest (a word search). */
    private void page(CommandSender to, String name, ConfigurationSection topic, List<String> only) {
        String lower = name.toLowerCase(Locale.ROOT);
        line(to, "help-topic-header", null, Placeholder.unparsed("topic", lower),
                Placeholder.unparsed("short", topic.getString("shortText", "")));
        for (String l : only.isEmpty() ? lines(topic, plugin.live()) : only) {
            List<String> parts = split(l);
            // "/help building: ..." lines run their command when clicked (the features index)
            String run = l.startsWith("/help ") ? parts.get(0).replaceAll(":$", "") : null;
            line(to, "help-topic-line", run, Placeholder.unparsed("head", parts.get(0)), Placeholder.unparsed("rest", parts.get(1)));
        }
        if (only.isEmpty()) line(to, "help-back", "/help");
        else line(to, "help-more", "/help " + lower, Placeholder.unparsed("cmd", "/help " + lower));
    }

    /** "graves keep your things: 10 min only yours" -> head before the first ": " (white), the rest after (grey). */
    static List<String> split(String l) {
        int i = l.indexOf(": ");
        List<String> out = new ArrayList<>();
        if (i > 0 && i < 48) {
            out.add(l.substring(0, i + 1));
            out.add(" " + l.substring(i + 2));
        } else {
            out.add(l);
            out.add("");
        }
        return out;
    }
}
