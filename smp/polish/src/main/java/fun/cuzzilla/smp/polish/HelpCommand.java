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
                            for (String t : topics(helpYml()).keySet()) b.suggest(t.toLowerCase(Locale.ROOT));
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
        YamlConfiguration y = helpYml();
        for (Map.Entry<String, ConfigurationSection> e : topics(y).entrySet()) {
            if (!e.getKey().equalsIgnoreCase(name.trim())) continue;
            line(to, "help-topic-header", null, Placeholder.unparsed("topic", e.getKey().toLowerCase(Locale.ROOT)),
                    Placeholder.unparsed("short", e.getValue().getString("shortText", "")));
            for (String l : e.getValue().getString("fullText", "").split("\n")) {
                if (l.isBlank()) continue;
                List<String> parts = split(l.trim());
                // "/help building: ..." lines run their command when clicked (the features index)
                String run = l.trim().startsWith("/help ") ? parts.get(0).replaceAll(":$", "") : null;
                line(to, "help-topic-line", run, Placeholder.unparsed("head", parts.get(0)), Placeholder.unparsed("rest", parts.get(1)));
            }
            line(to, "help-back", "/help");
            return;
        }
        String cmd = name.trim().startsWith("/") ? name.trim() : "/" + name.trim();
        ConfigurationSection desc = plugin.settings().merged().getConfigurationSection("help.descriptions");
        if (desc != null && desc.isString(cmd)) {
            line(to, "help-line", null, Placeholder.unparsed("cmd", cmd), Placeholder.unparsed("text", desc.getString(cmd)));
            return;
        }
        line(to, "help-unknown", "/help");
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
