package fun.cuzzilla.smp.polish;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.tree.LiteralCommandNode;
import fun.cuzzilla.smp.polish.core.FriendBook;
import fun.cuzzilla.smp.polish.core.FriendBook.Ask;
import fun.cuzzilla.smp.polish.core.FriendBook.News;
import fun.cuzzilla.smp.polish.core.FriendBook.Pair;
import fun.cuzzilla.smp.polish.core.FriendBook.Result;
import fun.cuzzilla.smp.polish.core.FriendBook.Switch;
import fun.cuzzilla.smp.polish.core.FriendPings;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import java.io.File;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.logging.Level;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.OfflinePlayer;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;

import static com.mojang.brigadier.Command.SINGLE_SUCCESS;

/**
 * Friends (docs/FRIENDS-BASES-PLAN.md § 1-2): asking (sneak + right-click with empty hands, {@code /friend name}, the
 * Friends page through {@link FriendNet}), answering, ending, the switches, the join pings and friends.yml. The rules are
 * core/FriendBook's; no damage between friends is {@link FriendFire}'s, positions and the page {@link FriendNet}'s.
 * <p>
 * Other features ask {@link #areFriends} / {@link #friendsOf} (UUIDs, so offline owners work) and hear of every start and
 * end through {@link #onChange}. Only the smp keeps friends: the arenas, racing and the museum have an empty book.
 */
final class Friends implements Listener {
    /** A friendship started ({@code friends}) or ended. Main thread, after the book changed. */
    interface Changed {
        void changed(UUID a, UUID b, boolean friends);
    }

    /** Requests a player may send, and switches they may flip, per minute (each one is a line on someone's screen). */
    static final int ASKS_PER_MINUTE = 5, SWITCHES_PER_MINUTE = 10;
    private static final long MINUTE_MS = 60_000;
    private static final int LINES_AT_LOGIN = 4;
    /** The same request is announced again only this long after the last time. */
    private static final long TOLD_MS = 10 * MINUTE_MS;

    private final SmpPolish plugin;
    private final File file;
    private final FriendBook book = new FriendBook();
    private final FriendPings pings = new FriendPings();
    /** The last name seen for everyone in the book: friends.yml holds UUIDs, names can change. */
    private final Map<UUID, String> names = new HashMap<>();
    private final Map<Ask, Long> told = new HashMap<>();
    private final List<Changed> listeners = new ArrayList<>();
    private final Map<UUID, ArrayDeque<Long>> asks = new HashMap<>(), flips = new HashMap<>();
    /** (the page shows what an action did: FriendNet) */
    BiConsumer<Player, String> onReply = (p, text) -> { };
    private boolean broken, dirty;

    Friends(SmpPolish plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "friends.yml");
        SafeYaml.Loaded l = SafeYaml.load(file, plugin.getLogger());
        if (l.broken()) {
            broken = true;
            plugin.relay().admin("friends: " + l.note());
        } else {
            fromYaml(l.yaml(), book, names);
        }
        // at most one write a second, however fast someone clicks
        Bukkit.getScheduler().runTaskTimer(plugin, this::saveIfDirty, 20, 20);
        Bukkit.getMessenger().registerIncomingPluginChannel(plugin, TabLines.CHANNEL, (ch, via, data) -> {
            Map<UUID, String> where = FriendPings.decode(data);
            if (where != null) whereabouts(where);
        });
        TestHooks t = plugin.testHooks();
        t.state("friends", a -> {
            long now = now();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("pairs", book.pairs().stream().map(p -> List.of(name(p.a()), name(p.b()))).toList());
            m.put("requests", book.requests().entrySet().stream().filter(e -> now - e.getValue() < FriendBook.REQUEST_MS)
                    .map(e -> List.of(name(e.getKey().from()), name(e.getKey().to()))).toList());
            m.put("refused", book.refusals().keySet().stream().map(r -> List.of(name(r.from()), name(r.to()))).toList());
            for (Switch s : Switch.values()) m.put(s.name().toLowerCase(java.util.Locale.ROOT), book.switched(s).stream().map(this::name).toList());
            m.put("saved", !dirty);
            return m;
        });
        t.state("friends-make", a -> {                          // `state friends-make <a> <b>`: friends, no questions
            String[] v = a.trim().split("\\s+");
            UUID x = Bukkit.getOfflinePlayer(v[0]).getUniqueId(), y = Bukkit.getOfflinePlayer(v[1]).getUniqueId();
            names.put(x, v[0]);
            names.put(y, v[1]);
            book.putFriends(x, y);
            fire(x, y, true);
            return Map.of("friends", areFriends(x, y));
        });
        t.state("friends-click", a -> {                         // `state friends-click <who> <on whom>`: the entity click
            String[] v = a.trim().split("\\s+");
            var ev = new PlayerInteractEntityEvent(Bukkit.getPlayerExact(v[0]), Bukkit.getPlayerExact(v[1]), EquipmentSlot.HAND);
            Bukkit.getPluginManager().callEvent(ev);
            return Map.of("cancelled", ev.isCancelled());
        });
        t.reset("friends", () -> {
            List<Pair> was = book.pairs();
            book.clear();
            asks.clear();
            told.clear();
            flips.clear();
            was.forEach(p -> fire(p.a(), p.b(), false));
        });
    }

    // ------------------------------------------------------------------ for other features

    boolean areFriends(UUID a, UUID b) { return book.areFriends(a, b); }

    Set<UUID> friendsOf(UUID a) { return book.friendsOf(a); }

    /** The friendship stands or ended less than 10 s ago, and they didn't both switch friendly fire on. */
    boolean shielded(UUID victim, UUID by) { return book.shielded(victim, by, now()); }

    void onChange(Changed c) { listeners.add(c); }

    /** Where friends count: the season worlds and the test plot of the smp. */
    boolean on(org.bukkit.World w) {
        return plugin.settings().on("friends.enabled") && plugin.settings().play(w) && !plugin.sideServer()
                && (plugin.museum() == null || !plugin.museum().here(w));
    }

    FriendBook book() { return book; }
    long now() { return plugin.clock().millis(); }

    /** The current name: online, else the last one they joined with. */
    String name(UUID u) {
        Player p = Bukkit.getPlayer(u);
        if (p != null) return p.getName();
        String n = names.get(u);
        return n != null ? n : "someone";
    }

    /** The label of the side server this player is on (the tab list's words), or null. */
    String elsewhere(UUID u) {
        return serverLabel(pings.whereIs(u, now()));
    }

    private String serverLabel(String server) {
        if (server == null || server.equals("race") && !plugin.raceLive()) return null;   // (racing is unnamed until it opens)
        var c = plugin.settings().merged();
        if (c.getStringList("tab.network.hidden").contains(server)) return null;
        String l = c.getString("tab.network.labels." + server);
        return l != null ? l : server;
    }

    // ------------------------------------------------------------------ messages

    private static TagResolver[] values(Object... kv) {
        TagResolver[] r = new TagResolver[kv.length / 2];
        for (int i = 0; i + 1 < kv.length; i += 2)
            r[i / 2] = kv[i + 1] instanceof TagResolver t ? t : Placeholder.unparsed((String) kv[i], String.valueOf(kv[i + 1]));
        return r;
    }

    private void say(Player p, String key, Object... kv) {
        plugin.messenger().send(p, key, Messenger.Channel.CHAT, values(kv));
    }

    /** An answer to something this player just did: in chat, and on the Friends page if it's open. */
    private void reply(Player p, String key, Object... kv) {
        say(p, key, kv);
        var c = plugin.messenger().render(key, Messenger.Channel.ACTIONBAR, values(kv));
        if (c != null) onReply.accept(p, PlainTextComponentSerializer.plainText().serialize(c).replaceFirst("^▚ ", ""));
    }

    private void requestLine(Player to, UUID from) {
        String n = name(from);
        told.put(new Ask(from, to.getUniqueId()), now());
        say(to, "friend-request", "name", n);
    }

    private static void sound(Player p, float volume, float pitch) {
        p.playSound(p.getLocation(), Sound.BLOCK_NOTE_BLOCK_CHIME, SoundCategory.PLAYERS, volume, pitch);
    }

    // ------------------------------------------------------------------ /friend
    LiteralCommandNode<CommandSourceStack> node() {
        return Commands.literal("friend")
                .requires(s -> s.getSender().hasPermission("smppolish.friend") && s.getExecutor() instanceof Player)
                .executes(c -> { list((Player) c.getSource().getExecutor()); return SINGLE_SUCCESS; })
                .then(sub("accept", this::accept, p -> book.incoming(p.getUniqueId(), now()).keySet()))
                .then(sub("deny", this::deny, p -> book.incoming(p.getUniqueId(), now()).keySet()))
                .then(sub("cancel", this::withdraw, p -> book.outgoing(p.getUniqueId(), now()).keySet()))
                .then(sub("remove", this::end, p -> book.friendsOf(p.getUniqueId())))
                .then(Commands.argument("player", StringArgumentType.word())
                        .suggests((c, b) -> {
                            for (Player p : Bukkit.getOnlinePlayers()) if (!p.equals(c.getSource().getExecutor())) b.suggest(p.getName());
                            return b.buildFuture();
                        })
                        .executes(c -> {
                            ask((Player) c.getSource().getExecutor(), StringArgumentType.getString(c, "player"));
                            return SINGLE_SUCCESS;
                        }))
                .build();
    }

    private com.mojang.brigadier.builder.LiteralArgumentBuilder<CommandSourceStack> sub(String word, BiConsumer<Player, UUID> act,
                                                                                        java.util.function.Function<Player, Set<UUID>> who) {
        return Commands.literal(word).then(Commands.argument("player", StringArgumentType.word())
                .suggests((c, b) -> {
                    if (c.getSource().getExecutor() instanceof Player p) for (UUID u : who.apply(p)) b.suggest(name(u));
                    return b.buildFuture();
                })
                .executes(c -> {
                    Player p = (Player) c.getSource().getExecutor();
                    String n = StringArgumentType.getString(c, "player");
                    UUID u = find(n);
                    if (u == null) reply(p, "friend-unknown", "name", n);
                    else act.accept(p, u);
                    return SINGLE_SUCCESS;
                }));
    }

    private void list(Player p) {
        if (!usable(p)) return;
        List<String> l = book.friendsOf(p.getUniqueId()).stream().map(this::name).sorted(String.CASE_INSENSITIVE_ORDER).toList();
        if (l.isEmpty()) say(p, "friend-usage");
        else say(p, "friend-list", "count", l.size(), "names", String.join(", ", l.subList(0, Math.min(30, l.size()))) + (l.size() > 30 ? "…" : ""));
        int open = book.incoming(p.getUniqueId(), now()).size();
        if (open > 0) say(p, "friend-open", "count", open, "s", open == 1 ? "" : "s");
    }

    /** Someone who has been here: online, in the book, or in the server's own name cache (no disk, no web). */
    private UUID find(String name) {
        Player p = Bukkit.getPlayerExact(name);
        if (p != null) return p.getUniqueId();
        for (var e : names.entrySet()) if (e.getValue().equalsIgnoreCase(name)) return e.getKey();
        OfflinePlayer o = Bukkit.getOfflinePlayerIfCached(name);
        if (o == null) return null;
        if (o.getName() != null) names.put(o.getUniqueId(), o.getName());
        return o.getUniqueId();
    }

    // ------------------------------------------------------------------ what a player can do (each checked here)

    private boolean usable(Player p) {
        if (broken) { reply(p, "friend-broken"); return false; }       // (nothing would be kept)
        if (!on(p.getWorld())) { reply(p, "friend-off"); return false; }
        return true;
    }

    /** False when this player did it too often in the last minute. */
    private boolean mayStill(Map<UUID, ArrayDeque<Long>> of, Player p, int perMinute) {
        long now = now();
        ArrayDeque<Long> q = of.computeIfAbsent(p.getUniqueId(), u -> new ArrayDeque<>());
        while (!q.isEmpty() && now - q.peekFirst() >= MINUTE_MS) q.pollFirst();
        if (q.size() >= perMinute) { reply(p, "friend-slow"); return false; }
        q.addLast(now);
        return true;
    }

    void ask(Player from, String name) {
        if (!usable(from)) return;
        if (name.length() > 16 || !name.matches("[A-Za-z0-9_]+")) { reply(from, "friend-unknown", "name", "that"); return; }
        UUID to = find(name);
        if (to == null) reply(from, "friend-unknown", "name", name);
        else ask(from, to);
    }

    void ask(Player from, UUID to) {
        if (!usable(from) || !mayStill(asks, from, ASKS_PER_MINUTE)) return;
        UUID me = from.getUniqueId();
        long now = now();
        Result r = book.ask(me, to, now);
        String n = name(to);
        switch (r) {
            case SELF -> reply(from, "friend-self");
            case ALREADY -> reply(from, "friend-already", "name", n);
            case PENDING -> reply(from, "friend-pending", "name", n);
            case FULL -> reply(from, "friend-full", "count", FriendBook.MAX_OUT);
            case REFUSED -> reply(from, "friend-refused", "name", n, "time", hours(book.refusedFor(me, to, now)));
            case FRIENDS -> made(from, to);
            default -> {
                changed(me, to);
                reply(from, "friend-asked", "name", n);
                Player other = Bukkit.getPlayer(to);
                Long before = told.get(new Ask(me, to));          // asking, taking it back and asking again is no doorbell
                if (other != null && (before == null || now - before >= TOLD_MS)) {
                    requestLine(other, me);
                    sound(other, 0.4f, 1.2f);
                    plugin.hints().offerChat(other, "friends", "hint-friends");
                }
            }
        }
        log("ask", me, to, r);
    }

    static String hours(long ms) {
        long min = Math.max(1, (ms + 59_999) / 60_000);
        return min >= 60 ? (min + 59) / 60 + " h" : min + " min";
    }

    void accept(Player p, UUID from) {
        if (!usable(p)) return;
        Result r = book.accept(p.getUniqueId(), from, now());
        if (r == Result.FRIENDS) made(p, from);
        else reply(p, r == Result.ALREADY ? "friend-already" : "friend-none", "name", name(from));
        log("accept", p.getUniqueId(), from, r);
    }

    void deny(Player p, UUID from) {
        if (!usable(p)) return;
        Result r = book.deny(p.getUniqueId(), from, now());
        reply(p, r == Result.DENIED ? "friend-deny" : "friend-none", "name", name(from));
        if (r == Result.DENIED) {
            changed(p.getUniqueId(), from);
            Player other = Bukkit.getPlayer(from);
            if (other != null) say(other, "friend-denied", "name", p.getName());
        }
        log("deny", p.getUniqueId(), from, r);
    }

    void withdraw(Player p, UUID to) {
        if (!usable(p)) return;
        Result r = book.withdraw(p.getUniqueId(), to, now());
        reply(p, r == Result.WITHDRAWN ? "friend-withdrawn" : "friend-none-out", "name", name(to));
        if (r == Result.WITHDRAWN) changed(p.getUniqueId(), to);
        log("withdraw", p.getUniqueId(), to, r);
    }

    void end(Player p, UUID other) {
        if (!usable(p)) return;
        UUID me = p.getUniqueId();
        Result r = book.end(me, other, now());
        if (r != Result.ENDED) {
            reply(p, "friend-not", "name", name(other));
        } else {
            changed(me, other);
            fire(me, other, false);
            boolean later = book.shielded(me, other, now());             // (not when both had friendly fire on already)
            String key = later ? "friend-ended" : "friend-ended-now";
            reply(p, key, "name", name(other), "seconds", FriendBook.GRACE_MS / 1000);
            Player o = Bukkit.getPlayer(other);
            if (o != null) say(o, key, "name", p.getName(), "seconds", FriendBook.GRACE_MS / 1000);
            else book.tell(other, me, News.ENDED);
        }
        log("end", me, other, r);
    }

    private void made(Player p, UUID other) {
        UUID me = p.getUniqueId();
        changed(me, other);
        fire(me, other, true);
        reply(p, "friend-made", "name", name(other));
        sound(p, 0.4f, 1.6f);
        plugin.hints().offerChat(p, "friends", "hint-friends");
        Player o = Bukkit.getPlayer(other);
        if (o != null) {
            say(o, "friend-made", "name", p.getName());
            sound(o, 0.4f, 1.6f);
            plugin.hints().offerChat(o, "friends", "hint-friends");
        } else {
            book.tell(other, me, News.FRIENDS);
        }
    }

    void flip(Player p, Switch s, boolean on) {
        if (!usable(p)) return;
        UUID me = p.getUniqueId();
        if (book.on(s, me) == on || !mayStill(flips, p, SWITCHES_PER_MINUTE)) return;
        Set<UUID> both = book.set(s, me, on, now());
        changed(me, me);
        reply(p, "friend-" + s.name().toLowerCase(java.util.Locale.ROOT) + (on ? "-on" : "-off"));
        for (UUID f : both) {                                             // friendly fire between these two just changed
            changed(f, f);
            Player o = Bukkit.getPlayer(f);
            String key = on ? "friend-fire-both" : "friend-fire-safe";
            say(p, key, "name", name(f), "seconds", FriendBook.GRACE_MS / 1000);
            if (o != null) say(o, key, "name", p.getName(), "seconds", FriendBook.GRACE_MS / 1000);
        }
        log("switch-" + s + "-" + on, me, me, Result.NONE);
    }

    private void changed(UUID a, UUID b) {
        dirty = true;
        if (plugin.friendNet() != null) plugin.friendNet().refresh(a, b);
    }

    private void fire(UUID a, UUID b, boolean friends) {
        changed(a, b);
        for (Changed c : listeners) {
            try {
                c.changed(a, b, friends);
            } catch (RuntimeException e) {                               // one feature's bug must not stop the next
                plugin.getLogger().log(Level.WARNING, "friends listener", e);
            }
        }
    }

    private void log(String what, UUID a, UUID b, Result r) {
        plugin.testHooks().log("SMPFRIEND", Map.of("event", what, "who", name(a), "other", name(b), "result", r.name()));
    }

    // ------------------------------------------------------------------ sneak + right-click a player, both hands empty
    /** Both hands: with a shield or a sword in the off hand this very click raises it, in the middle of a fight. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onClick(PlayerInteractEntityEvent e) {
        Player p = e.getPlayer();
        if (e.getHand() != EquipmentSlot.HAND || !(e.getRightClicked() instanceof Player other) || !p.isSneaking()) return;
        if (!p.getInventory().getItemInMainHand().isEmpty() || !p.getInventory().getItemInOffHand().isEmpty()) return;
        if (!on(p.getWorld()) || p.getGameMode() == GameMode.SPECTATOR || p.isInsideVehicle()) return;
        e.setCancelled(true);
        ask(p, other.getUniqueId());
    }

    // ------------------------------------------------------------------ coming and going
    @EventHandler(priority = EventPriority.MONITOR)
    void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        UUID me = p.getUniqueId();
        if (book.everyone().contains(me) && !p.getName().equals(names.put(me, p.getName()))) dirty = true;
        boolean news = pings.arrived(me, "smp", now());
        if (news && on(p.getWorld())) ping(me, "friend-joined");
        Bukkit.getScheduler().runTaskLater(plugin, () -> {               // the client is still loading its world at first
            if (!p.isOnline() || !on(p.getWorld())) return;
            Map<UUID, News> missed = book.takeNews(me);
            if (!missed.isEmpty()) dirty = true;
            missed.forEach((other, what) -> {
                if (what == News.FRIENDS && areFriends(me, other)) say(p, "friend-made", "name", name(other));
                if (what == News.ENDED && !areFriends(me, other)) say(p, "friend-ended-away", "name", name(other));
            });
            if (!news) return;                                            // (a relog: they just saw these)
            List<UUID> open = book.incoming(me, now()).entrySet().stream()
                    .sorted(Map.Entry.<UUID, Long>comparingByValue(Comparator.reverseOrder())).map(Map.Entry::getKey).toList();
            for (UUID from : open.subList(0, Math.min(LINES_AT_LOGIN, open.size()))) requestLine(p, from);
            int more = open.size() - LINES_AT_LOGIN;
            if (more > 0) say(p, "friend-open", "count", open.size(), "s", "s");
            if (!open.isEmpty()) plugin.hints().offerChat(p, "friends", "hint-friends");
        }, 60);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onQuit(PlayerQuitEvent e) {
        UUID me = e.getPlayer().getUniqueId();
        pings.left(me, "smp", now());
        told.values().removeIf(t -> now() - t >= TOLD_MS);
        asks.values().removeIf(q -> q.isEmpty() || now() - q.peekLast() >= MINUTE_MS);   // (not theirs at once: a relog
        flips.values().removeIf(q -> q.isEmpty() || now() - q.peekLast() >= MINUTE_MS);  //  would reset the limit)
    }

    /** smp-return's list of who is on which side server, a moment after anyone moved and every 5 s. */
    private void whereabouts(Map<UUID, String> where) {
        for (FriendPings.Arrival a : pings.update(where, now())) {
            String label = serverLabel(a.server());
            if (label != null) ping(a.who(), "friend-joined-server", "where", label);
        }
    }

    /** One line and a soft sound to every friend of theirs on the smp who wants it. */
    private void ping(UUID who, String key, Object... kv) {
        if (!plugin.settings().on("friends.enabled")) return;
        Object[] all = java.util.Arrays.copyOf(kv, kv.length + 2);
        all[kv.length] = "name";
        all[kv.length + 1] = name(who);
        Player them = Bukkit.getPlayer(who);
        for (UUID f : book.friendsOf(who)) {
            Player o = Bukkit.getPlayer(f);
            if (o == null || book.on(Switch.QUIET, f) || !on(o.getWorld()) || them != null && !o.canSee(them)) continue;
            say(o, key, all);
            sound(o, 0.35f, 1.9f);
        }
    }

    // ------------------------------------------------------------------ friends.yml
    static void fromYaml(YamlConfiguration y, FriendBook book, Map<UUID, String> names) {
        ConfigurationSection n = y.getConfigurationSection("names");
        if (n != null) for (String k : n.getKeys(false)) uuid(k, u -> names.put(u, n.getString(k)));
        for (String s : y.getStringList("friends")) two(s, (a, b, t) -> book.putFriends(a, b));
        for (String s : y.getStringList("requests")) two(s, (a, b, t) -> book.putRequest(new Ask(a, b), t));
        for (String s : y.getStringList("refused")) two(s, (a, b, t) -> book.putRefusal(new Ask(a, b), t));
        for (String s : y.getStringList("shield-until")) two(s, (a, b, t) -> book.putGrace(new Pair(a, b), t));
        for (String s : y.getStringList("news-friends")) two(s, (a, b, t) -> book.tell(a, b, News.FRIENDS));
        for (String s : y.getStringList("news-ended")) two(s, (a, b, t) -> book.tell(a, b, News.ENDED));
        for (Switch w : Switch.values())
            for (String s : y.getStringList("switch-" + w.name().toLowerCase(java.util.Locale.ROOT))) uuid(s, u -> book.putSwitch(w, u));
    }

    static YamlConfiguration toYaml(FriendBook book, Map<UUID, String> names) {
        YamlConfiguration y = new YamlConfiguration();
        y.set("friends", book.pairs().stream().map(p -> p.a() + " " + p.b()).sorted().toList());
        y.set("requests", book.requests().entrySet().stream().sorted(Map.Entry.comparingByValue())
                .map(e -> e.getKey().from() + " " + e.getKey().to() + " " + e.getValue()).toList());
        y.set("refused", book.refusals().entrySet().stream().map(e -> e.getKey().from() + " " + e.getKey().to() + " " + e.getValue()).sorted().toList());
        y.set("shield-until", book.graces().entrySet().stream().map(e -> e.getKey().a() + " " + e.getKey().b() + " " + e.getValue()).sorted().toList());
        List<String> made = new ArrayList<>(), ended = new ArrayList<>();
        book.news().forEach((who, m) -> m.forEach((about, what) -> (what == News.FRIENDS ? made : ended).add(who + " " + about)));
        y.set("news-friends", made);
        y.set("news-ended", ended);
        for (Switch w : Switch.values())
            y.set("switch-" + w.name().toLowerCase(java.util.Locale.ROOT), book.switched(w).stream().map(UUID::toString).sorted().toList());
        for (UUID u : book.everyone()) if (names.get(u) != null) y.set("names." + u, names.get(u));
        return y;
    }

    private interface Line {
        void take(UUID a, UUID b, long t);
    }

    /** "uuid uuid [millis]"; anything else is skipped (one bad line must not lose the rest). */
    private static void two(String s, Line to) {
        String[] v = s.split(" ");
        try {
            to.take(UUID.fromString(v[0]), UUID.fromString(v[1]), v.length > 2 ? Long.parseLong(v[2]) : 0);
        } catch (IllegalArgumentException | ArrayIndexOutOfBoundsException ignored) {
            // skipped
        }
    }

    private static void uuid(String s, java.util.function.Consumer<UUID> to) {
        try {
            to.accept(UUID.fromString(s));
        } catch (IllegalArgumentException ignored) {
            // skipped
        }
    }

    private void saveIfDirty() {
        if (!dirty || broken) return;
        dirty = false;
        book.prune(now());
        for (UUID u : book.everyone()) {
            Player p = Bukkit.getPlayer(u);
            if (p != null) names.put(u, p.getName());
        }
        try {
            SafeYaml.save(toYaml(book, names), file);
        } catch (IOException ex) {
            dirty = true;                                                 // tried again in a second
            plugin.getLogger().log(Level.SEVERE, "could not save " + file, ex);
        }
    }

    void shutdown() {
        saveIfDirty();
    }
}
