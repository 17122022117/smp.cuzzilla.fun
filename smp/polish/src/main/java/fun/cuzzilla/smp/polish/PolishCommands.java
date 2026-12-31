package fun.cuzzilla.smp.polish;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.tree.LiteralCommandNode;
import fun.cuzzilla.smp.polish.core.FlairRules;
import fun.cuzzilla.smp.polish.core.Fmt;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static com.mojang.brigadier.Command.SINGLE_SUCCESS;

/** /flair, /stats, /warp (every player; /warp lives in Warps) and /smppolish (console/admin only, invisible to players). */
final class PolishCommands {
    private final SmpPolish plugin;
    private final Map<UUID, Long> lastFlair = new ConcurrentHashMap<>();

    PolishCommands(SmpPolish plugin) {
        this.plugin = plugin;
    }

    void register(Commands r) {
        r.register(flair(), "Set your chat flair: /flair <text> or /flair clear");
        r.register(new HelpCommand(plugin).node(), "smp.cuzzilla.fun help: /help [features | combat]");
        r.register(stats(), "Deaths and playtime: /stats [player]");
        r.register(plugin.friends().node(), "Friends: /friend <player>");
        r.register(plugin.trade().node(), "Trade items with someone: /trade <player>");
        r.register(plugin.builds().node(), "Plot server only: save your build as a schematic");
        r.register(plugin.plots().node(), "Plot server only: /plot home, claim, visit, add, remove, clear");
        for (var n : plugin.plots().editNodes()) r.register(n, "Plot server only: WorldEdit on your plot");
        r.register(plugin.vault().node(), "Your vault: 9 slots kept forever, even when you die");
        if (plugin.shopUx() != null) r.register(plugin.shopUx().directory.node(), "Chest shops: what's for sale, nearest first, and your own shops");
        r.register(plugin.season0().node(), "Season 0 museum server only: /go [place] jumps to the old spawn or a landmark");
        r.register(plugin.kitpvp().kitNode(), "KitPvP arena only: pick a kit");
        r.register(plugin.kitpvp().spawnNode(), "KitPvP arena only: back to spawn (resets your kit)");
        r.register(plugin.kitpvp().adminNode(), "KitPvP arena admin: setspawn | radius <blocks>");
        r.register(plugin.brawl().node("again"), "Brawl only: same colour, same fighter, once more");
        r.register(plugin.brawl().node("play"), "Brawl only: in line for the next fight");
        r.register(plugin.brawl().node("leave"), "Brawl only: back to the lobby, or out of the fight");
        r.register(plugin.images().node(), "Hang a picture: /image <url> [auto | <w> <h>] (needs maps + item frames)");
        r.register(plugin.warps().node(), "Secret warps: /warp set [label] · /warp <code> · /warp list · /warp delete <code>");
        r.register(plugin.guns().adminNode(), "Guns admin (ops): give | set | dump | reload");
        r.register(plugin.deathmatch().adminNode(), "Deathmatch admin (ops): spawn add | round end");
        r.register(plugin.racing().adminNode(), "Racing admin (ops): lobby [player]");
        r.register(admin(), "smp.cuzzilla.fun polish admin (console)");
    }

    private static void say(CommandSender to, String text) {
        to.sendMessage(Brand.tag().append(Component.text(" " + text, Brand.IRON)));
    }

    // ------------------------------------------------------------------ /flair
    private LiteralCommandNode<CommandSourceStack> flair() {
        return Commands.literal("flair")
                .requires(s -> s.getSender().hasPermission("smppolish.flair") && s.getExecutor() instanceof Player)
                .executes(c -> {
                    Player p = (Player) c.getSource().getExecutor();
                    String f = plugin.store().flairs.get(p.getUniqueId());
                    say(p, f == null ? "No flair yet. /flair <text> to set one." : "Your flair: ✦" + f + "✦  (/flair clear to remove)");
                    return SINGLE_SUCCESS;
                })
                .then(Commands.argument("text", StringArgumentType.greedyString())
                        .executes(this::setFlair))
                .build();
    }

    private int setFlair(CommandContext<CommandSourceStack> c) {
        Player p = (Player) c.getSource().getExecutor();
        String text = StringArgumentType.getString(c, "text");
        long now = System.currentTimeMillis();
        long wait = lastFlair.getOrDefault(p.getUniqueId(), 0L) + plugin.settings().flairCooldownSeconds() * 1000L - now;
        if (wait > 0) {
            say(p, "Slow down, try again in " + (wait / 1000 + 1) + "s.");
            return 0;
        }
        if (text.strip().equalsIgnoreCase("clear")) {
            plugin.store().flairs.remove(p.getUniqueId());
            plugin.store().save();
            say(p, "Flair removed.");
            return SINGLE_SUCCESS;
        }
        FlairRules.Result r = plugin.settings().flair().validate(text);
        if (!r.ok()) {
            say(p, r.error());
            return 0;
        }
        plugin.store().flairs.put(p.getUniqueId(), r.value());
        plugin.store().save();
        lastFlair.put(p.getUniqueId(), now);
        plugin.getLogger().info(p.getName() + " set flair: " + r.value());
        p.sendMessage(Component.text("Looks like: ", Brand.IRON).append(plugin.chat().line(p, Component.text("hello"))));
        return SINGLE_SUCCESS;
    }

    // ------------------------------------------------------------------ /stats
    private LiteralCommandNode<CommandSourceStack> stats() {
        return Commands.literal("stats")
                .requires(s -> s.getSender().hasPermission("smppolish.stats"))
                .executes(c -> {
                    if (!(c.getSource().getExecutor() instanceof Player p)) {
                        say(c.getSource().getSender(), "Usage: stats <player>");
                        return 0;
                    }
                    return showStats(c.getSource().getSender(), p);
                })
                .then(Commands.argument("player", StringArgumentType.word())
                        .suggests((c, b) -> {
                            Bukkit.getOnlinePlayers().forEach(p -> b.suggest(p.getName()));
                            return b.buildFuture();
                        })
                        .executes(c -> {
                            String name = StringArgumentType.getString(c, "player");
                            OfflinePlayer t = Bukkit.getPlayerExact(name);
                            if (t == null) t = Bukkit.getOfflinePlayerIfCached(name);
                            if (t == null || !(t.isOnline() || t.hasPlayedBefore())) {
                                say(c.getSource().getSender(), "Nobody called " + name + " has played here.");
                                return 0;
                            }
                            return showStats(c.getSource().getSender(), t);
                        }))
                .build();
    }

    private int showStats(CommandSender to, OfflinePlayer t) {
        Stats.Snap s = Stats.read(t);
        String flair = plugin.store().flairs.get(t.getUniqueId());
        int day = plugin.settings().season().day(Instant.ofEpochMilli(s.firstPlayed()));
        Component name = t instanceof Player p ? plugin.chat().name(p) : Component.text(String.valueOf(t.getName()), Brand.TEXT);
        Component line = Brand.tag().append(Component.space());
        if (flair != null) line = line.append(Component.text("✦" + flair + "✦ ", Brand.EMBER));
        to.sendMessage(line.append(name)
                .append(Component.text("  ☠ " + s.deaths(), Brand.BLOOD))
                .append(Component.text("  ⏱ " + Fmt.playtime(s.playTicks()), Brand.GLOW))
                .append(Component.text(day > 0 ? "  · joined day " + day : "", Brand.IRON))
                .append(Component.text(shopSales(t), Brand.EMBER)));
        return SINGLE_SUCCESS;
    }

    /** Chest shops: "  ⛁ 12 shop sales" when they sold anything. */
    private String shopSales(OfflinePlayer t) {
        long n = plugin.shopUx() == null ? 0 : plugin.shopUx().notes.sales(t.getUniqueId());
        return n <= 0 ? "" : "  ⛁ " + n + (n == 1 ? " shop sale" : " shop sales");
    }

    // ------------------------------------------------------------------ /smppolish (console)
    private LiteralCommandNode<CommandSourceStack> admin() {
        var root = Commands.literal("smppolish");
        // test hooks exist only with SMP_POLISH_TEST=1 (never in production); console only, see TestHooks
        if (plugin.testHooks().active()) root.then(plugin.testHooks().node());
        return root
                .requires(s -> s.getSender().hasPermission("smppolish.admin"))
                .then(plugin.images().adminNode())
                // chest shops: status | freeze [reason [lease]] | thaw [reason] | audit | recover (backup hooks use freeze/thaw)
                .then(plugin.shopsCore().adminNode())
                // the season finale: when, and a private preview for an op standing in the world
                .then(Commands.literal("finale")
                        .then(Commands.literal("status").executes(c -> { say(c.getSource().getSender(), plugin.finale().status()); return SINGLE_SUCCESS; }))
                        .then(Commands.literal("preview").then(Commands.argument("minutes", com.mojang.brigadier.arguments.DoubleArgumentType.doubleArg(0.1, 1500))
                                .executes(c -> {
                                    if (!(c.getSource().getSender() instanceof Player p)) { say(c.getSource().getSender(), "in game only."); return 0; }
                                    double m = com.mojang.brigadier.arguments.DoubleArgumentType.getDouble(c, "minutes");
                                    plugin.finale().preview(p, m);
                                    say(p, "previewing the finale on you only, as if the season ended in " + m + " min (your screen and voice too)."
                                            + " In its last minute you are pulled to spawn and held there, like everyone will be.");
                                    return SINGLE_SUCCESS;
                                }))))
                // Signal Drops: when is the next one / land one now / call it off
                .then(Commands.literal("drop")
                        .then(Commands.literal("status").executes(c -> { say(c.getSource().getSender(), plugin.drops().status()); return SINGLE_SUCCESS; }))
                        .then(Commands.literal("now").executes(c -> { say(c.getSource().getSender(), plugin.drops().now(c.getSource().getSender())); return SINGLE_SUCCESS; }))
                        .then(Commands.literal("cancel").executes(c -> { plugin.drops().cancel(); say(c.getSource().getSender(), "cancelled; a new slot is drawn."); return SINGLE_SUCCESS; })))
                // chunk loaders: list them (owner, place) / take one away (its chunk stops loading; the block stays)
                .then(Commands.literal("loaders").executes(c -> {
                    var l = plugin.loaders().list();
                    say(c.getSource().getSender(), l.isEmpty() ? "no chunk loaders." : l.size() + " chunk loader(s):");
                    for (var x : l) say(c.getSource().getSender(), x.key() + "  " + x.ownerName() + "  chunk " + x.chunkX() + " " + x.chunkZ());
                    return SINGLE_SUCCESS;
                }).then(Commands.literal("remove").then(Commands.argument("key", StringArgumentType.greedyString()).executes(c -> {
                    String key = StringArgumentType.getString(c, "key").strip();
                    say(c.getSource().getSender(), plugin.loaders().remove(key) ? "released " + key + "." : "no loader at " + key + ".");
                    return SINGLE_SUCCESS;
                }))))
                // lucky blocks: the honest odds, every player's tally, the last results
                .then(Commands.literal("lucky").executes(c -> {
                    for (String line : plugin.lucky().report()) say(c.getSource().getSender(), line);
                    return SINGLE_SUCCESS;
                }))
                // cars: the registry / give a car's item back to its owner (docs/CARS-PLAN.md § No dupes)
                .then(Commands.literal("cars").executes(c -> {
                    for (String line : plugin.cars().report()) say(c.getSource().getSender(), line);
                    return SINGLE_SUCCESS;
                }).then(Commands.literal("restore").then(Commands.argument("id", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1)).executes(c -> {
                    say(c.getSource().getSender(), plugin.cars().restore(com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "id")));
                    return SINGLE_SUCCESS;
                }))))
                // mailboxes: list them / forget one (its mail stays its owner's; the block stays)
                .then(Commands.literal("tvs").executes(c -> { say(c.getSource().getSender(), plugin.tvs().standing().size() + " TVs stand" + (plugin.tvs().net().stopped() ? ", all switched off." : ".")); return SINGLE_SUCCESS; })
                        .then(Commands.literal("off").executes(c -> { plugin.tvs().net().stop(true); say(c.getSource().getSender(), "every TV is dark until /smppolish tvs on."); return SINGLE_SUCCESS; }))
                        .then(Commands.literal("on").executes(c -> { plugin.tvs().net().stop(false); say(c.getSource().getSender(), "TVs work again."); return SINGLE_SUCCESS; })))
                .then(Commands.literal("mailboxes").executes(c -> {
                    var l = plugin.mailboxes().list();
                    say(c.getSource().getSender(), l.isEmpty() ? "no mailboxes." : l.size() + " mailbox(es):");
                    for (var x : l) say(c.getSource().getSender(), x.key() + "  " + x.ownerName());
                    return SINGLE_SUCCESS;
                }).then(Commands.literal("remove").then(Commands.argument("key", StringArgumentType.greedyString()).executes(c -> {
                    String key = StringArgumentType.getString(c, "key").strip();
                    say(c.getSource().getSender(), plugin.mailboxes().remove(key) ? "forgot " + key + " (mail kept)." : "no mailbox at " + key + ".");
                    return SINGLE_SUCCESS;
                }))))
                // dynamic view distance: the cap, why, every player's given/asked
                .then(Commands.literal("view").executes(c -> {
                    ViewDistance v = ViewDistance.get();
                    for (String line : v == null ? List.of("dynamic view distance: not started.") : v.report()) say(c.getSource().getSender(), line);
                    return SINGLE_SUCCESS;
                }))
                .then(Commands.literal("reload").executes(c -> {
                    plugin.reload();
                    say(c.getSource().getSender(), "reloaded.");
                    return SINGLE_SUCCESS;
                }))
                .then(Commands.literal("flair").then(Commands.literal("clear")
                        .then(Commands.argument("player", StringArgumentType.word()).executes(c -> {
                            String name = StringArgumentType.getString(c, "player");
                            OfflinePlayer t = Bukkit.getOfflinePlayerIfCached(name);
                            boolean removed = t != null && plugin.store().flairs.remove(t.getUniqueId()) != null;
                            if (removed) plugin.store().save();
                            say(c.getSource().getSender(), removed ? "cleared " + name + "'s flair." : name + " has no flair.");
                            return SINGLE_SUCCESS;
                        }))))
                // the Discord bot (RCON) relays #general here: smppolish discord "<name>" <message>
                .then(Commands.literal("discord")
                        .then(Commands.argument("name", StringArgumentType.string())
                                .then(Commands.argument("message", StringArgumentType.greedyString()).executes(c -> {
                                    String name = StringArgumentType.getString(c, "name").strip();
                                    String msg = StringArgumentType.getString(c, "message").strip();
                                    if (name.isEmpty() || msg.isEmpty() || name.length() > 32 || msg.length() > 256) {
                                        say(c.getSource().getSender(), "refused: empty or too long.");
                                        return 0;
                                    }
                                    plugin.relay().showFromDiscord(name, msg);
                                    return SINGLE_SUCCESS;
                                }))))
                // the bot relays every other game server's chat: smppolish fromserver <tag> "<name>" <message>
                .then(Commands.literal("fromserver")
                        .then(Commands.argument("where", StringArgumentType.word())
                                .then(Commands.argument("name", StringArgumentType.string())
                                        .then(Commands.argument("message", StringArgumentType.greedyString()).executes(c -> {
                                            String where = StringArgumentType.getString(c, "where");
                                            String name = StringArgumentType.getString(c, "name").strip();
                                            String msg = StringArgumentType.getString(c, "message").strip();
                                            if (!DiscordRelay.SERVER_TAG.matcher(where).matches() || name.isEmpty() || msg.isEmpty()
                                                    || name.length() > 32 || msg.length() > 256) {
                                                say(c.getSource().getSender(), "refused: unknown server, empty or too long.");
                                                return 0;
                                            }
                                            plugin.relay().showFromServer(where, name, msg);
                                            return SINGLE_SUCCESS;
                                        })))))
                // the same with an [item] card (QoL batch 4 #15): smppolish fromserveritem <tag> "<name>" <code> <message>
                .then(Commands.literal("fromserveritem")
                        .then(Commands.argument("where", StringArgumentType.word())
                                .then(Commands.argument("name", StringArgumentType.string())
                                        .then(Commands.argument("item", StringArgumentType.word())
                                                .then(Commands.argument("message", StringArgumentType.greedyString()).executes(c -> {
                                                    String where = StringArgumentType.getString(c, "where");
                                                    String name = StringArgumentType.getString(c, "name").strip();
                                                    String msg = StringArgumentType.getString(c, "message").strip();
                                                    if (!DiscordRelay.SERVER_TAG.matcher(where).matches() || name.isEmpty() || msg.isEmpty()
                                                            || name.length() > 32 || msg.length() > 256) {
                                                        say(c.getSource().getSender(), "refused: unknown server, empty or too long.");
                                                        return 0;
                                                    }
                                                    var card = fun.cuzzilla.smp.polish.core.ItemCard.decode(StringArgumentType.getString(c, "item"));
                                                    plugin.relay().showFromServer(where, name, msg, card);   // a bad card: the plain line
                                                    return SINGLE_SUCCESS;
                                                }))))))
                .build();
    }
}
