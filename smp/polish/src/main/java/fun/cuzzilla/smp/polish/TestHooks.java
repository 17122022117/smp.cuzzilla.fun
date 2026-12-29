package fun.cuzzilla.smp.polish;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Container;
import org.bukkit.block.ShulkerBox;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.util.BoundingBox;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;

import static com.mojang.brigadier.Command.SINGLE_SUCCESS;

/**
 * Test-only hooks for the e2e harness (client/test/qol_fixtures.py). They exist ONLY when the server runs with
 * SMP_POLISH_TEST=1 (never set in docker-compose.yml) and only the console can use them. Every answer is one log line:
 * {@code SMPTEST <id> <json>}, so the harness can match it to the request.
 *
 * <pre>
 * smppolish test echo  &lt;id&gt;
 * smppolish test clock &lt;id&gt; &lt;seconds&gt;                       move the feature clock forward
 * smppolish test ledger &lt;id&gt; &lt;world&gt; x1 y1 z1 x2 y2 z2        item totals: players + containers + ground + extras
 * smppolish test break &lt;id&gt; &lt;player&gt; x y z                   break a block as that player (Player#breakBlock)
 * smppolish test state &lt;id&gt; &lt;name&gt; [arg]                     feature state dump (providers registered by features)
 * smppolish test hints &lt;id&gt; &lt;player&gt;                         forget the player's shown hints; until they leave, none waits for its turn
 * smppolish test hints-spaced &lt;id&gt; &lt;player&gt;                  forget them, and they take turns as if the player had just joined
 * smppolish test block &lt;id&gt; &lt;world&gt; x y z                    block type + block data
 * smppolish test container &lt;id&gt; &lt;world&gt; x y z                container slots (type, amount, damage, components)
 * smppolish test inv   &lt;id&gt; &lt;player&gt;                         inventory slots (type, amount, damage, components)
 * smppolish test view  &lt;id&gt; &lt;player&gt;                         the open screen: title + each item's name and lore (plain)
 * smppolish test player &lt;id&gt; &lt;player&gt;                        position, food, exhaustion, xp, sneaking, open GUI
 * smppolish test world &lt;id&gt; &lt;world&gt;                          time of day, full time, players
 * smppolish test food  &lt;id&gt; &lt;player&gt; &lt;0-20&gt; [saturation]     set food, full health, saturation (0) + exhaustion 0
 * smppolish test count &lt;id&gt; &lt;world&gt; x1 y1 z1 x2 y2 z2 &lt;match&gt; count blocks: key, *suffix, prefix*, *
 * smppolish test reset &lt;id&gt; &lt;name&gt;                           a feature forgets its state (test isolation)
 * smppolish test tree  &lt;id&gt; &lt;player&gt;                         the command names the server sends that player
 * smppolish test tab   &lt;id&gt; &lt;player&gt;                         that client's tab list as sent (TabTap: header, footer, names, scores)
 * smppolish test suggest &lt;id&gt; &lt;player&gt; &lt;text&gt;                tab completions for text ("|" = trailing space)
 * smppolish test fish  &lt;id&gt; &lt;player&gt; &lt;n&gt; &lt;luck&gt;              n rolls through the non-open-water path
 * smppolish test msg   &lt;id&gt; &lt;player&gt; &lt;key&gt;                   send a message key (brand checker smoke test)
 * </pre>
 */
final class TestHooks implements org.bukkit.event.Listener {
    static final String ENV = "SMP_POLISH_TEST";
    private static final int MAX_LEDGER_VOLUME = 256 * 256 * 256;

    private final SmpPolish plugin;
    private final boolean active;
    private final Gson gson = new GsonBuilder().disableHtmlEscaping().serializeNulls().create();
    private final Map<String, Function<String, Object>> states = new ConcurrentHashMap<>();
    /** An item a feature holds outside the world, with where it belongs (the ledger counts it if that's in the box;
     *  world == null = not anywhere in the world, e.g. a vault: always counted, like the players' inventories). */
    record Held(String world, int x, int y, int z, ItemStack item) {}

    private final List<Supplier<List<Held>>> ledgerExtras = new ArrayList<>();
    private final Map<String, Runnable> resets = new ConcurrentHashMap<>();
    private final Map<String, java.util.Set<String>> lastTree = new ConcurrentHashMap<>();

    /** Every inventory click the server receives (test mode): tells "the click never arrived" from "it arrived". */
    @org.bukkit.event.EventHandler(priority = org.bukkit.event.EventPriority.MONITOR)
    void onAnyClick(org.bukkit.event.inventory.InventoryClickEvent e) {
        if (!active) return;
        log("SMPCLICK", Map.of("player", e.getWhoClicked().getName(), "raw", e.getRawSlot(), "click", e.getClick().name(),
                "action", e.getAction().name(), "cancelled", e.isCancelled(),
                "top", e.getView().getTopInventory().getType().name()));
    }

    /** Records the command names sent to each player (what '/' + Tab can show), for the `tree` hook. */
    @org.bukkit.event.EventHandler(priority = org.bukkit.event.EventPriority.MONITOR)
    void onCommandsSent(org.bukkit.event.player.PlayerCommandSendEvent e) {
        if (active) lastTree.put(e.getPlayer().getName(), new java.util.TreeSet<>(e.getCommands()));
    }

    private final TabTap tabTap;

    TestHooks(SmpPolish plugin, boolean active) {
        this.plugin = plugin;
        this.active = active;
        this.tabTap = active ? new TabTap(plugin) : null;
        if (active) plugin.getLogger().warning("TEST HOOKS ACTIVE (" + ENV + "=1). Never in production.");
        // `state together <ticks> <state> <args> ;; <state> <args>`: two hooks in the same tick, or so many apart (races)
        state("together", a -> {
            String[] v = a.split(" ", 2), two = v[1].split(" ;; ");
            log("SMPTOGETHER", Map.of("n", 1, "tick", Bukkit.getCurrentTick(), "answer", one(two[0])));
            Runnable second = () -> log("SMPTOGETHER", Map.of("n", 2, "tick", Bukkit.getCurrentTick(), "answer", one(two[1])));
            int gap = Integer.parseInt(v[0]);
            if (gap == 0) second.run(); else Bukkit.getScheduler().runTaskLater(plugin, second, gap);
            return Map.of("ok", true);
        });
    }

    static boolean fromEnv() {
        return "1".equals(System.getenv(ENV));
    }

    boolean active() {
        return active;
    }

    /** Test mode only: start reading every client's tab-list packets (TabTap). */
    void startTabTap() {
        if (tabTap != null) tabTap.start();
    }

    void log(String kind, Object data) {
        if (active) plugin.getLogger().info(kind + " " + gson.toJson(data));
    }

    /** A feature exposes its state to the harness: {@code smppolish test state <id> <name> [arg]}. */
    void state(String name, Function<String, Object> provider) {
        states.put(name, provider);
    }

    /** A feature's "forget everything" for test isolation: {@code smppolish test reset <id> <name>}. */
    void reset(String name, Runnable r) {
        resets.put(name, r);
    }

    /** Items a feature holds outside the world (e.g. graves), counted by the ledger. */
    void ledgerExtra(Supplier<List<Held>> items) {
        ledgerExtras.add(items);
    }

    // ------------------------------------------------------------------ command tree (only built when active)
    LiteralArgumentBuilder<CommandSourceStack> node() {
        return Commands.literal("test")
                .requires(s -> active && s.getSender() instanceof ConsoleCommandSender)
                .then(Commands.literal("echo").then(id().executes(c -> answer(c, Map.of()))))
                .then(Commands.literal("clock").then(id().then(Commands.argument("seconds", LongArgumentType.longArg(0))
                        .executes(c -> {
                            plugin.clock().advance(Duration.ofSeconds(LongArgumentType.getLong(c, "seconds")));
                            return answer(c, Map.of("offsetMs", plugin.clock().offsetMillis()));
                        }))))
                .then(Commands.literal("ledger").then(id().then(Commands.argument("world", StringArgumentType.word())
                        .then(xyz("1", xyz("2", null, this::ledger), null)))))
                .then(Commands.literal("break").then(id().then(Commands.argument("player", StringArgumentType.word())
                        .then(xyz("", null, c -> {
                            Player p = Bukkit.getPlayerExact(StringArgumentType.getString(c, "player"));
                            if (p == null) return answer(c, Map.of("error", "no such player"));
                            Block b = p.getWorld().getBlockAt(i(c, "x"), i(c, "y"), i(c, "z"));
                            String before = b.getType().getKey().getKey();
                            boolean ok = p.breakBlock(b);
                            return answer(c, Map.of("broke", ok, "before", before, "after", b.getType().getKey().getKey()));
                        })))))
                .then(Commands.literal("state").then(id().then(Commands.argument("name", StringArgumentType.word())
                        .executes(c -> state(c, null))
                        .then(Commands.argument("arg", StringArgumentType.greedyString())
                                .executes(c -> state(c, StringArgumentType.getString(c, "arg")))))))
                .then(Commands.literal("hints").then(id().then(Commands.argument("player", StringArgumentType.word())
                        .executes(c -> {
                            // offline too (before a join: the deathmatch welcome is decided on the join itself)
                            String n = StringArgumentType.getString(c, "player");
                            Player on = Bukkit.getPlayerExact(n);
                            org.bukkit.OfflinePlayer p = on != null ? on : Bukkit.getOfflinePlayerIfCached(n);
                            if (p == null) return answer(c, Map.of("error", "no such player"));
                            plugin.hints().reset(p.getUniqueId(), false);
                            return answer(c, Map.of("reset", true));
                        }))))
                .then(Commands.literal("hints-spaced").then(id().then(Commands.argument("player", StringArgumentType.word())
                        .executes(c -> {
                            Player p = Bukkit.getPlayerExact(StringArgumentType.getString(c, "player"));
                            if (p == null) return answer(c, Map.of("error", "no such player"));
                            plugin.hints().reset(p.getUniqueId(), true);
                            return answer(c, Map.of("reset", true));
                        }))))
                .then(Commands.literal("block").then(id().then(Commands.argument("world", StringArgumentType.word())
                        .then(xyz("", null, c -> {
                            World w = Bukkit.getWorld(StringArgumentType.getString(c, "world"));
                            if (w == null) return answer(c, Map.of("error", "no such world"));
                            Block b = w.getBlockAt(i(c, "x"), i(c, "y"), i(c, "z"));
                            return answer(c, Map.of("type", b.getType().getKey().getKey(), "data", b.getBlockData().getAsString()));
                        })))))
                .then(Commands.literal("container").then(id().then(Commands.argument("world", StringArgumentType.word())
                        .then(xyz("", null, c -> {
                            World w = Bukkit.getWorld(StringArgumentType.getString(c, "world"));
                            if (w == null) return answer(c, Map.of("error", "no such world"));
                            if (!(w.getBlockAt(i(c, "x"), i(c, "y"), i(c, "z")).getState(false) instanceof Container ct))
                                return answer(c, Map.of("error", "not a container"));
                            Map<String, Object> slots = new TreeMap<>();
                            ItemStack[] all = ct.getInventory().getContents();
                            for (int n = 0; n < all.length; n++) if (all[n] != null && !all[n].getType().isAir()) slots.put(String.valueOf(n), item(all[n]));
                            return answer(c, Map.of("size", all.length, "slots", slots, "viewers", ct.getInventory().getViewers().size()));
                        })))))
                .then(Commands.literal("inv").then(id().then(Commands.argument("player", StringArgumentType.word())
                        .executes(c -> {
                            Player p = Bukkit.getPlayerExact(StringArgumentType.getString(c, "player"));
                            if (p == null) return answer(c, Map.of("error", "no such player"));
                            Map<String, Object> slots = new TreeMap<>();
                            ItemStack[] all = p.getInventory().getContents();
                            for (int n = 0; n < all.length; n++) if (all[n] != null && !all[n].getType().isAir()) slots.put(String.valueOf(n), item(all[n]));
                            Map<String, Object> out = new LinkedHashMap<>();
                            out.put("slots", slots);
                            out.put("cursor", p.getItemOnCursor().getType().isAir() ? null : item(p.getItemOnCursor()));
                            out.put("open", p.getOpenInventory().getTopInventory().getType().name());
                            out.put("held", p.getInventory().getHeldItemSlot());
                            return answer(c, out);
                        }))))
                .then(Commands.literal("view").then(id().then(Commands.argument("player", StringArgumentType.word())
                        .executes(c -> {
                            // what the player reads in the screen they have open: the window title and every item's
                            // name + lore as plain text (the new-player walkthrough records the exact words)
                            Player p = Bukkit.getPlayerExact(StringArgumentType.getString(c, "player"));
                            if (p == null) return answer(c, Map.of("error", "no such player"));
                            var plain = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText();
                            var view = p.getOpenInventory();
                            Map<String, Object> slots = new TreeMap<>(java.util.Comparator.comparingInt(Integer::parseInt));
                            var top = view.getTopInventory();
                            for (int n = 0; n < top.getSize(); n++) {
                                ItemStack it = top.getItem(n);
                                if (it == null || it.getType().isAir()) continue;
                                Map<String, Object> m = new LinkedHashMap<>();
                                m.put("type", it.getType().getKey().getKey());
                                m.put("amount", it.getAmount());
                                m.put("name", plain.serialize(it.effectiveName()));
                                List<String> lore = new ArrayList<>();
                                if (it.lore() != null) for (var l : it.lore()) lore.add(plain.serialize(l));
                                m.put("lore", lore);
                                slots.put(String.valueOf(n), m);
                            }
                            Map<String, Object> out = new LinkedHashMap<>();
                            out.put("type", top.getType().name());
                            out.put("title", plain.serialize(view.title()));
                            out.put("titleMm", net.kyori.adventure.text.minimessage.MiniMessage.miniMessage().serialize(view.title()));
                            out.put("slots", slots);
                            return answer(c, out);
                        }))))
                .then(Commands.literal("player").then(id().then(Commands.argument("player", StringArgumentType.word())
                        .executes(c -> {
                            Player p = Bukkit.getPlayerExact(StringArgumentType.getString(c, "player"));
                            if (p == null) return answer(c, Map.of("error", "no such player"));
                            var l = p.getLocation();
                            Map<String, Object> out = new LinkedHashMap<>();
                            out.put("world", l.getWorld().getName());
                            out.put("x", l.getX()); out.put("y", l.getY()); out.put("z", l.getZ());
                            out.put("yaw", l.getYaw()); out.put("pitch", l.getPitch());
                            out.put("food", p.getFoodLevel()); out.put("saturation", p.getSaturation());
                            out.put("exhaustion", p.getExhaustion()); out.put("health", p.getHealth());
                            out.put("level", p.getLevel()); out.put("exp", p.getExp()); out.put("totalExp", p.getTotalExperience());
                            out.put("sneaking", p.isSneaking()); out.put("gamemode", p.getGameMode().name());
                            out.put("dead", p.isDead()); out.put("sleepingIgnored", p.isSleepingIgnored());
                            out.put("vehicle", p.isInsideVehicle() ? p.getVehicle().getType().getKey().getKey() : null);
                            out.put("open", p.getOpenInventory().getTopInventory().getType().name());
                            out.put("openTitle", net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
                                    .serialize(p.getOpenInventory().title()));
                            out.put("listName", net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
                                    .serialize(p.playerListName()));
                            return answer(c, out);
                        }))))
                .then(Commands.literal("world").then(id().then(Commands.argument("world", StringArgumentType.word())
                        .executes(c -> {
                            World w = Bukkit.getWorld(StringArgumentType.getString(c, "world"));
                            if (w == null) return answer(c, Map.of("error", "no such world"));
                            return answer(c, Map.of("time", w.getTime(), "fullTime", w.getFullTime(),
                                    "players", w.getPlayers().size()));
                        }))))
                .then(Commands.literal("food").then(id().then(Commands.argument("player", StringArgumentType.word())
                        .then(Commands.argument("level", IntegerArgumentType.integer(0, 20)).executes(c -> food(c, 0))
                        .then(Commands.argument("saturation", IntegerArgumentType.integer(0, 20))
                                .executes(c -> food(c, IntegerArgumentType.getInteger(c, "saturation"))))))))
                .then(Commands.literal("count").then(id().then(Commands.argument("world", StringArgumentType.word())
                        .then(xyz("1", xyz("2", Commands.argument("match", StringArgumentType.greedyString()).executes(c -> {
                            World w = Bukkit.getWorld(StringArgumentType.getString(c, "world"));
                            if (w == null) return answer(c, Map.of("error", "no such world"));
                            String match = StringArgumentType.getString(c, "match");
                            int x1 = Math.min(i(c, "x1"), i(c, "x2")), x2 = Math.max(i(c, "x1"), i(c, "x2"));
                            int y1 = Math.min(i(c, "y1"), i(c, "y2")), y2 = Math.max(i(c, "y1"), i(c, "y2"));
                            int z1 = Math.min(i(c, "z1"), i(c, "z2")), z2 = Math.max(i(c, "z1"), i(c, "z2"));
                            Map<String, Integer> counts = new TreeMap<>();
                            for (int x = x1; x <= x2; x++) for (int y = y1; y <= y2; y++) for (int z = z1; z <= z2; z++) {
                                String k = w.getBlockAt(x, y, z).getType().getKey().getKey();
                                // match: a key, "*suffix", "prefix*" or "*" for everything but air
                                boolean hit = match.equals("*") ? !k.endsWith("air")
                                        : match.startsWith("*") ? k.endsWith(match.substring(1))
                                        : match.endsWith("*") ? k.startsWith(match.substring(0, match.length() - 1)) : k.equals(match);
                                if (hit) counts.merge(k, 1, Integer::sum);
                            }
                            return answer(c, Map.of("counts", counts, "total", counts.values().stream().mapToInt(Integer::intValue).sum()));
                        }), null), null)))))
                .then(Commands.literal("reset").then(id().then(Commands.argument("name", StringArgumentType.word())
                        .executes(c -> {
                            Runnable r = resets.get(StringArgumentType.getString(c, "name"));
                            if (r == null) return answer(c, Map.of("error", "no reset " + StringArgumentType.getString(c, "name")));
                            r.run();
                            return answer(c, Map.of("reset", true));
                        }))))
                .then(Commands.literal("tab").then(id().then(Commands.argument("player", StringArgumentType.word())
                        .executes(c -> {
                            Player p = Bukkit.getPlayerExact(StringArgumentType.getString(c, "player"));
                            if (p == null) return answer(c, Map.of("error", "no such player"));
                            return answer(c, tabTap.dump(p));
                        }))))
                .then(Commands.literal("tree").then(id().then(Commands.argument("player", StringArgumentType.word())
                        .executes(c -> {
                            Player p = Bukkit.getPlayerExact(StringArgumentType.getString(c, "player"));
                            if (p == null) return answer(c, Map.of("error", "no such player"));
                            lastTree.remove(p.getName());
                            p.updateCommands(); // fires PlayerCommandSendEvent (on a later tick) with what the client gets
                            String id = StringArgumentType.getString(c, "id");
                            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                                var t = lastTree.get(p.getName());
                                plugin.getLogger().info("SMPTEST " + id + " " + gson.toJson(
                                        t == null ? Map.of("error", "no command tree captured") : Map.of("commands", t)));
                            }, 10);
                            return SINGLE_SUCCESS;
                        }))))
                .then(Commands.literal("suggest").then(id().then(Commands.argument("player", StringArgumentType.word())
                        .then(Commands.argument("text", StringArgumentType.greedyString()).executes(c -> {
                            Player p = Bukkit.getPlayerExact(StringArgumentType.getString(c, "player"));
                            if (p == null) return answer(c, Map.of("error", "no such player"));
                            // "|" stands for a trailing space (console input is trimmed)
                            String text = StringArgumentType.getString(c, "text").replace("|", " ");
                            var src = p.getServer().getCommandMap();
                            List<String> sugg = src.tabComplete(p, text);
                            return answer(c, Map.of("suggestions", sugg == null ? List.of() : sugg));
                        })))))
                .then(Commands.literal("fish").then(id().then(Commands.argument("player", StringArgumentType.word())
                        .then(Commands.argument("n", IntegerArgumentType.integer(1, 100_000))
                                .then(Commands.argument("luck", IntegerArgumentType.integer(0, 100)).executes(c -> {
                                    Player p = Bukkit.getPlayerExact(StringArgumentType.getString(c, "player"));
                                    if (p == null) return answer(c, Map.of("error", "no such player"));
                                    return answer(c, plugin.fishing().simulate(p, IntegerArgumentType.getInteger(c, "n"),
                                            IntegerArgumentType.getInteger(c, "luck")));
                                }))))))
                .then(Commands.literal("reopen").then(id().then(Commands.argument("player", StringArgumentType.word())
                        .executes(c -> {
                            // what Paper does when a menu is opened again for someone already looking at it (a second
                            // right-click, a command): close the current view (InventoryCloseEvent, OPEN_NEW), then open
                            // the very same Inventory again. A menu must keep writing back through this.
                            Player p = Bukkit.getPlayerExact(StringArgumentType.getString(c, "player"));
                            if (p == null) return answer(c, Map.of("error", "no such player"));
                            org.bukkit.inventory.Inventory top = p.getOpenInventory().getTopInventory();
                            if (top.getHolder(false) == null) return answer(c, Map.of("error", "no custom screen open"));
                            p.openInventory(top);
                            return answer(c, Map.of("reopened", top.getType().name(), "viewers", top.getViewers().size()));
                        }))))
                .then(Commands.literal("msg").then(id().then(Commands.argument("player", StringArgumentType.word())
                        .then(Commands.argument("key", StringArgumentType.word()).executes(c -> {
                            Player p = Bukkit.getPlayerExact(StringArgumentType.getString(c, "player"));
                            if (p == null) return answer(c, Map.of("error", "no such player"));
                            boolean ok = plugin.messenger().send(p, StringArgumentType.getString(c, "key"), Messenger.Channel.CHAT);
                            return answer(c, Map.of("sent", ok));
                        })))));
    }

    private static com.mojang.brigadier.builder.RequiredArgumentBuilder<CommandSourceStack, String> id() {
        return Commands.argument("id", StringArgumentType.word());
    }

    /** x&lt;s&gt; y&lt;s&gt; z&lt;s&gt; integer arguments; after z either chain {@code tail} or run {@code exec}. */
    private static ArgumentBuilder<CommandSourceStack, ?> xyz(String s, ArgumentBuilder<CommandSourceStack, ?> tail,
                                                             Command<CommandSourceStack> exec) {
        var z = Commands.argument("z" + s, IntegerArgumentType.integer());
        if (tail != null) z.then(tail);
        if (exec != null) z.executes(exec);
        return Commands.argument("x" + s, IntegerArgumentType.integer())
                .then(Commands.argument("y" + s, IntegerArgumentType.integer()).then(z));
    }

    private static int i(CommandContext<CommandSourceStack> c, String name) {
        return IntegerArgumentType.getInteger(c, name);
    }

    private int answer(CommandContext<CommandSourceStack> c, Object data) {
        plugin.getLogger().info("SMPTEST " + StringArgumentType.getString(c, "id") + " " + gson.toJson(data));
        return SINGLE_SUCCESS;
    }

    private int food(CommandContext<CommandSourceStack> c, int saturation) {
        Player p = Bukkit.getPlayerExact(StringArgumentType.getString(c, "player"));
        if (p == null) return answer(c, Map.of("error", "no such player"));
        // full health too: healing (natural regeneration) costs exhaustion and would skew hunger tests
        var maxHp = p.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH);
        if (maxHp != null) p.setHealth(maxHp.getValue());
        p.setFoodLevel(IntegerArgumentType.getInteger(c, "level"));
        p.setSaturation(saturation);
        p.setExhaustion(0f);
        return answer(c, Map.of("food", p.getFoodLevel()));
    }

    private Object one(String nameAndArgs) {
        String[] v = nameAndArgs.trim().split(" ", 2);
        return states.get(v[0]).apply(v.length > 1 ? v[1] : null);
    }

    private int state(CommandContext<CommandSourceStack> c, String arg) {
        String name = StringArgumentType.getString(c, "name");
        Function<String, Object> p = states.get(name);
        if (p == null) return answer(c, Map.of("error", "no state provider " + name, "known", new TreeMap<>(states).keySet()));
        return answer(c, p.apply(arg));
    }

    // ------------------------------------------------------------------ ledger: the dupe detector
    private int ledger(CommandContext<CommandSourceStack> c) {
        World w = Bukkit.getWorld(StringArgumentType.getString(c, "world"));
        if (w == null) return answer(c, Map.of("error", "no such world"));
        int x1 = Math.min(i(c, "x1"), i(c, "x2")), x2 = Math.max(i(c, "x1"), i(c, "x2"));
        int y1 = Math.min(i(c, "y1"), i(c, "y2")), y2 = Math.max(i(c, "y1"), i(c, "y2"));
        int z1 = Math.min(i(c, "z1"), i(c, "z2")), z2 = Math.max(i(c, "z1"), i(c, "z2"));
        long volume = (long) (x2 - x1 + 1) * (y2 - y1 + 1) * (z2 - z1 + 1);
        if (volume > MAX_LEDGER_VOLUME) return answer(c, Map.of("error", "region too big: " + volume));

        Map<String, Map<String, Long>> sources = new LinkedHashMap<>();
        Map<String, Long> players = new TreeMap<>();
        for (Player p : Bukkit.getOnlinePlayers()) {
            for (ItemStack it : p.getInventory().getContents()) count(players, it);
            count(players, p.getItemOnCursor());
            // crafting grid / open plugin GUIs are counted by their owners via ledgerExtra
        }
        sources.put("players", players);
        Map<String, Long> containers = new TreeMap<>();
        for (int x = x1; x <= x2; x++)
            for (int z = z1; z <= z2; z++)
                for (int y = y1; y <= y2; y++) {
                    BlockState s = w.getBlockAt(x, y, z).getState(false);
                    if (s instanceof Container ct) for (ItemStack it : ct.getInventory().getContents()) count(containers, it);
                }
        sources.put("containers", containers);
        Map<String, Long> ground = new TreeMap<>();
        BoundingBox box = new BoundingBox(x1, y1, z1, x2 + 1, y2 + 1, z2 + 1);
        for (Item e : w.getNearbyEntitiesByType(Item.class, box.getCenter().toLocation(w), box.getWidthX() / 2, box.getHeight() / 2, box.getWidthZ() / 2))
            if (box.contains(e.getLocation().toVector())) count(ground, e.getItemStack());
        sources.put("ground", ground);
        Map<String, Long> extras = new TreeMap<>();
        for (Supplier<List<Held>> s : ledgerExtras)
            for (Held h : s.get())
                if (h.world() == null || h.world().equals(w.getName()) && h.x() >= x1 && h.x() <= x2 && h.y() >= y1 && h.y() <= y2 && h.z() >= z1 && h.z() <= z2)
                    count(extras, h.item());
        sources.put("extras", extras);

        Map<String, Long> total = new TreeMap<>();
        sources.values().forEach(m -> m.forEach((k, v) -> total.merge(k, v, Long::sum)));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", total);
        out.put("sources", sources);
        return answer(c, out);
    }

    /** One item as the harness sees it: type, amount, damage and its full data components (to catch NBT changes). */
    static Map<String, Object> item(ItemStack it) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", it.getType().getKey().getKey());
        m.put("amount", it.getAmount());
        if (it.getItemMeta() instanceof org.bukkit.inventory.meta.Damageable d) m.put("damage", d.getDamage());
        m.put("components", it.getItemMeta() == null ? "" : it.getItemMeta().getAsComponentString());
        return m;
    }

    /** Counts an item and, recursively, what it carries (shulker boxes, bundles), so nested dupes show up too. */
    static void count(Map<String, Long> into, ItemStack it) {
        if (it == null || it.getType().isAir() || it.getAmount() <= 0) return;
        into.merge(it.getType().getKey().getKey().toLowerCase(Locale.ROOT), (long) it.getAmount(), Long::sum);
        if (!it.hasItemMeta()) return;
        var meta = it.getItemMeta();
        if (meta instanceof BlockStateMeta bsm && bsm.hasBlockState() && bsm.getBlockState() instanceof ShulkerBox sb)
            for (int n = 0; n < it.getAmount(); n++) for (ItemStack inner : sb.getInventory().getContents()) count(into, inner);
        if (meta instanceof BundleMeta bm)
            for (int n = 0; n < it.getAmount(); n++) for (ItemStack inner : bm.getItems()) count(into, inner);
    }
}
