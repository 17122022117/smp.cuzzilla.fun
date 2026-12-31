package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.Duel;
import fun.cuzzilla.smp.polish.core.DuelPit;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import io.papermc.paper.scoreboard.numbers.NumberFormat;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Lightable;
import org.bukkit.block.data.type.Light;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Pose;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.scoreboard.DisplaySlot;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.util.Vector;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 1v1 duels on the KitPvP arena (docs/KITPVP-PLAN.md § Duels): right-click a player in the spawn, pick the kit both get, they
 * right-click back, best of 3 in a pit of its own. One duel at a time; the others watch from the rim. Switch: {@code kitpvp.duels.enabled}.
 * <p>
 * The pit hangs under the arena's bedrock, straight below the spawn: the chunks are the ones every player there has already, and
 * nobody in the arena can see it. It is built at each start (the map is never saved) and its nine chunks stay loaded.
 * <p>
 * Whoever goes down (or up to the rim) leaves everything they have here ({@link Saved}) and gets exactly that back. Nobody dies
 * in the pit: the deadly blow is cancelled and ends the round, so there is no respawn and nothing to drop. Leaving the server
 * throws all of it away, like always on this server: every join starts with the compass. Rules of a round: core/Duel.
 */
final class KitDuels implements Listener {
    private static final int FLOOR_Y = -42;
    private static final double SPOT = 7;

    /** Everything a player had when they went down, and where they stood. */
    private record Saved(ItemStack[] items, int slot, Collection<PotionEffect> effects, double health, double absorption, int food,
                         float saturation, boolean glowing, Location at) {
    }

    private record Ask(UUID from, String kit, long until) {
    }

    /** Closer than this (blocks, middle to middle) two players stand inside each other. */
    private static final double SAME_SPOT = 0.9;

    private final SmpPolish plugin;
    private final KitPvp arena;
    private final NamespacedKey watchKey, backKey, eyesKey;
    private final Map<UUID, Saved> saved = new HashMap<>();             // the two and everybody on the rim
    private final Map<UUID, Ask> asks = new HashMap<>();                // by who was asked: the newest one counts
    private final Map<UUID, Long> giveUp = new HashMap<>();
    private final Map<UUID, UUID> wanted = new LinkedHashMap<>();       // who asked whom while the pit was taken: told when it's free
    private final Map<UUID, UUID> eyes = new HashMap<>();                // watcher -> the fighter whose view they have
    private final Map<UUID, String> board = new HashMap<>();            // watcher -> what their sidebar says now
    private final List<Location> cages = new ArrayList<>();
    private Location middle;                                            // the floor block in the middle; null = no pit
    private Duel duel;
    private String kit;
    private long closing;                                               // over: everyone goes back up at this time
    private BukkitTask task;

    KitDuels(SmpPolish plugin, KitPvp arena) {
        this.plugin = plugin;
        this.arena = arena;
        watchKey = new NamespacedKey(plugin, "duel-watch");
        backKey = new NamespacedKey(plugin, "duel-back");
        eyesKey = new NamespacedKey(plugin, "duel-eyes");
        plugin.testHooks().state("duel", a -> {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("pit", middle == null ? "" : middle.getBlockX() + " " + middle.getBlockY() + " " + middle.getBlockZ());
            out.put("running", duel != null);
            out.put("saved", saved.keySet().stream().map(KitDuels::name).sorted().toList());
            out.put("asks", asks.size());
            Map<String, String> through = new LinkedHashMap<>();
            eyes.forEach((w, f) -> through.put(name(w), name(f)));
            out.put("eyes", through);
            Map<String, String> boards = new LinkedHashMap<>();
            board.forEach((w, s) -> boards.put(name(w), s));
            out.put("boards", boards);
            if (duel != null) {
                out.put("phase", duel.phase().name());
                out.put("round", duel.round());
                out.put("kit", kit);
                out.put("wins", Map.of(name(duel.a), duel.wins(duel.a), name(duel.b), duel.wins(duel.b)));
                out.put("winner", duel.winner() == null ? "" : name(duel.winner()));
            }
            return out;
        });
    }

    boolean on() {
        return arena.active() && plugin.settings().on("kitpvp.duels.enabled");
    }

    private long seconds(String key) {
        return Math.round(plugin.settings().merged().getDouble("kitpvp.duels." + key) * 1000);
    }

    private long now() {
        return plugin.clock().millis();
    }

    private static String name(UUID id) {
        Player p = Bukkit.getPlayer(id);
        return p == null ? String.valueOf(Bukkit.getOfflinePlayer(id).getName()) : p.getName();
    }

    // ------------------------------------------------------------------ the pit
    /** Built once at start, before anyone is in: about 4,000 blocks, no physics, chunks that are loaded for the spawn anyway. */
    void build(Location spawn) {
        if (!on() || spawn == null) return;
        World w = spawn.getWorld();
        int cx = spawn.getBlockX(), cz = spawn.getBlockZ();
        if (FLOOR_Y < w.getMinHeight()) {
            plugin.getLogger().warning("kitpvp duels: no room under this world, duels are off");
            return;
        }
        long t0 = System.nanoTime();
        int r = DuelPit.REACH;
        for (int x = cx - r >> 4; x <= cx + r >> 4; x++) for (int z = cz - r >> 4; z <= cz + r >> 4; z++) w.addPluginChunkTicket(x, z, plugin);
        Map<DuelPit.Block, BlockData> look = looks();
        // our own from before is not in the way: this map is never saved, but one `save-all` by hand writes the pit into it
        java.util.Set<Material> ours = java.util.EnumSet.noneOf(Material.class);
        for (BlockData b : look.values()) ours.add(b.getMaterial());
        for (int dx = -r; dx <= r; dx++) for (int dz = -r; dz <= r; dz++) for (int dy = 0; dy <= DuelPit.HEIGHT; dy++) {
            org.bukkit.block.Block there = w.getBlockAt(cx + dx, FLOOR_Y + dy, cz + dz);
            if (DuelPit.solid(DuelPit.at(dx, dy, dz)) && !there.isEmpty() && !ours.contains(there.getType())) {
                plugin.getLogger().warning("kitpvp duels: something is in the way under the spawn (" + (cx + dx) + " " + (FLOOR_Y + dy) + " " + (cz + dz)
                        + "), nothing built, duels are off");
                return;
            }
        }
        int n = 0;
        for (int dx = -r; dx <= r; dx++) for (int dz = -r; dz <= r; dz++) for (int dy = 0; dy <= DuelPit.HEIGHT; dy++) {
            BlockData b = look.get(DuelPit.at(dx, dy, dz));
            org.bukkit.block.Block there = w.getBlockAt(cx + dx, FLOOR_Y + dy, cz + dz);
            if (b == null) {
                if (ours.contains(there.getType())) there.setType(Material.AIR, false);      // a saved cage, or a pit from before the spawn moved
                continue;
            }
            there.setBlockData(b, false);
            n++;
        }
        middle = new Location(w, cx, FLOOR_Y, cz);
        plugin.getLogger().info("kitpvp duels: pit of " + n + " blocks under the spawn in " + (System.nanoTime() - t0) / 1_000_000 + " ms");
    }

    /** The spawn platform's own materials, so it looks like a part of the map. */
    private static Map<DuelPit.Block, BlockData> looks() {
        Lightable lamp = (Lightable) Material.REDSTONE_LAMP.createBlockData();
        lamp.setLit(true);
        Light light = (Light) Material.LIGHT.createBlockData();
        light.setLevel(15);
        Map<DuelPit.Block, BlockData> m = new java.util.EnumMap<>(DuelPit.Block.class);
        m.put(DuelPit.Block.FLOOR, Material.SMOOTH_STONE.createBlockData());
        m.put(DuelPit.Block.RING, Material.BLUE_TERRACOTTA.createBlockData());
        m.put(DuelPit.Block.MARK, Material.GOLD_BLOCK.createBlockData());
        m.put(DuelPit.Block.WALL, Material.STONE_BRICKS.createBlockData());
        m.put(DuelPit.Block.LAMP, lamp);
        m.put(DuelPit.Block.RIM_FLOOR, Material.PURPLE_WOOL.createBlockData());
        m.put(DuelPit.Block.HALL, Material.STONE_BRICKS.createBlockData());
        m.put(DuelPit.Block.ROOF, Material.BLUE_TERRACOTTA.createBlockData());
        m.put(DuelPit.Block.BARRIER, Material.BARRIER.createBlockData());
        m.put(DuelPit.Block.LIGHT, light);
        return m;
    }

    boolean inHall(Location l) {
        return middle != null && l.getWorld().equals(middle.getWorld())
                && DuelPit.inHall(l.getX() - middle.getX() - 0.5, l.getY() - middle.getY(), l.getZ() - middle.getZ() - 0.5);
    }

    private boolean inPit(Location l) {
        return inHall(l) && DuelPit.inPit(l.getX() - middle.getX() - 0.5, l.getY() - middle.getY(), l.getZ() - middle.getZ() - 0.5);
    }

    /** Where the two start: opposite each other, face to face. */
    private Location spot(UUID id) {
        boolean first = duel.a.equals(id);
        return middle.clone().add(0.5 + (first ? -SPOT : SPOT), 1, 0.5).setDirection(new Vector(first ? 1 : -1, 0, 0));
    }

    private Location rim() {
        double a = Math.PI / 2 + (saved.size() - 2) * 0.35;                  // side by side, not inside each other
        double r = DuelPit.PIT + 2.2;
        Location l = middle.clone().add(0.5 + Math.cos(a) * r, DuelPit.RIM_HEIGHT + 1, 0.5 + Math.sin(a) * r);
        l.setDirection(middle.clone().add(0.5, 1, 0.5).toVector().subtract(l.toVector()));
        return l;
    }

    // ------------------------------------------------------------------ who is where
    /** One of the two in the running duel. */
    boolean duelling(Player p) {
        return duel != null && duel.has(p.getUniqueId()) && saved.containsKey(p.getUniqueId());
    }

    /** Down here at all (duelling or on the rim): their kit, compass and /spawn wait. */
    boolean holds(Player p) {
        return saved.containsKey(p.getUniqueId());
    }

    private boolean free(Player p) {
        return p.isOnline() && !p.isDead() && !holds(p) && arena.inZone(p.getLocation());
    }

    // ------------------------------------------------------------------ asking
    /** A right-click on a player. True when it was about a duel (then the item in the hand does nothing). */
    boolean clicked(Player p, Player other) {
        if (!on() || middle == null || holds(p) || !arena.inZone(p.getLocation())) return false;
        TagResolver who = Placeholder.unparsed("other", other.getName());
        // everybody arrives on the same spot: standing inside somebody the click is for what they hold (the compass, a bow), never a duel
        if (Math.hypot(p.getX() - other.getX(), p.getZ() - other.getZ()) < SAME_SPOT) {
            Ask open = asks.get(p.getUniqueId());
            if (duel == null && open != null && open.from().equals(other.getUniqueId()) && open.until() > now()) tell(p, "duel-too-close", who);
            return false;
        }
        if (duel != null) {
            busy(p, other.getUniqueId(), who);
            return true;
        }
        if (!free(other)) return false;
        Ask mine = asks.get(p.getUniqueId());
        if (mine != null && mine.from().equals(other.getUniqueId()) && mine.until() > now()) {
            asks.remove(p.getUniqueId());
            start(other, p, mine.kit());
            return true;
        }
        Ask sent = asks.get(other.getUniqueId());
        if (sent != null && sent.from().equals(p.getUniqueId()) && sent.until() > now()) {
            tell(p, "duel-waiting", who);
            return true;
        }
        arena.openDuelMenu(p, other);
        return true;
    }

    /** A kit picked in the duel menu. */
    void ask(Player p, UUID to, String kitId) {
        Player other = Bukkit.getPlayer(to);
        if (!on() || middle == null || !free(p)) return;
        if (other == null || !free(other)) {
            tell(p, "duel-gone");
            return;
        }
        if (duel != null) {
            busy(p, to, Placeholder.unparsed("other", other.getName()));
            return;
        }
        Ask back = asks.get(p.getUniqueId());
        if (back != null && back.from().equals(to) && back.until() > now()) {      // they asked at the same moment: that's a yes
            asks.remove(p.getUniqueId());
            start(other, p, back.kit());
            return;
        }
        asks.values().removeIf(a -> a.from().equals(p.getUniqueId()));             // one question at a time
        asks.put(to, new Ask(p.getUniqueId(), kitId, now() + seconds("ask-seconds")));
        TagResolver k = Placeholder.unparsed("kit", arena.kitName(kitId)), n = Placeholder.unparsed("n", Integer.toString(bestOf()));
        tell(p, "duel-asked", Placeholder.unparsed("other", other.getName()), k, Placeholder.unparsed("n", Long.toString(seconds("ask-seconds") / 1000)));
        plugin.messenger().send(other, plugin.messenger().keyFor(other, "duel-ask"), Messenger.Channel.CHAT, Placeholder.unparsed("other", p.getName()), k, n);
        sound(other, Sound.BLOCK_NOTE_BLOCK_BELL, 1f);
        plugin.testHooks().log("SMPDUEL", Map.of("event", "ask", "from", p.getName(), "to", other.getName(), "kit", kitId));
    }

    /** Somebody else is down there: say so, and remember it for when the pit is free. */
    private void busy(Player p, UUID to, TagResolver who) {
        wanted.put(p.getUniqueId(), to);
        tell(p, "duel-busy", who);
    }

    private int bestOf() {
        return Math.max(1, plugin.settings().merged().getInt("kitpvp.duels.best-of"));
    }

    // ------------------------------------------------------------------ the duel
    private void start(Player a, Player b, String kitId) {
        if (duel != null || !free(a) || !free(b)) {
            tell(b, "duel-gone");
            return;
        }
        long t = now();
        asks.forEach((to, ask) -> {                                                 // questions still open: not dropped without a word
            Player from = Bukkit.getPlayer(ask.from()), other = Bukkit.getPlayer(to);
            if (ask.until() > t && from != null && other != null && !from.equals(a) && !from.equals(b))
                busy(from, to, Placeholder.unparsed("other", other.getName()));
        });
        asks.clear();
        kit = kitId;
        closing = 0;
        duel = new Duel(a.getUniqueId(), b.getUniqueId(), new Duel.Rules(bestOf(), seconds("ready-seconds"), seconds("round-seconds"), seconds("break-seconds")), now());
        for (Player p : List.of(a, b)) store(p);
        round();
        for (Player o : Bukkit.getOnlinePlayers()) {
            if (duel.has(o.getUniqueId())) continue;
            plugin.messenger().send(o, "duel-start", Messenger.Channel.CHAT, Placeholder.unparsed("a", a.getName()), Placeholder.unparsed("b", b.getName()),
                    Placeholder.unparsed("kit", arena.kitName(kitId)));
            offerWatch(o);
        }
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 1, 1);
        plugin.testHooks().log("SMPDUEL", Map.of("event", "start", "a", a.getName(), "b", b.getName(), "kit", kitId));
    }

    private void store(Player p) {
        p.closeInventory();
        arena.cancelSpawnTimer(p);
        ItemStack[] items = p.getInventory().getContents();                  // armour and off hand included
        for (int i = 0; i < items.length; i++) items[i] = items[i] == null || isWatch(items[i]) ? null : items[i].clone();
        saved.put(p.getUniqueId(), new Saved(items, p.getInventory().getHeldItemSlot(), List.copyOf(p.getActivePotionEffects()), p.getHealth(),
                p.getAbsorptionAmount(), p.getFoodLevel(), p.getSaturation(), p.isGlowing(), p.getLocation()));
        p.setGlowing(false);
    }

    private void giveBack(Player p) {
        Saved s = saved.remove(p.getUniqueId());
        giveUp.remove(p.getUniqueId());
        if (s == null) return;
        boardOff(p);
        if (eyes.remove(p.getUniqueId()) != null) p.setGameMode(GameMode.ADVENTURE);
        p.closeInventory();
        p.setPose(Pose.STANDING, false);
        clean(p);
        p.getInventory().setContents(s.items());
        p.getInventory().setHeldItemSlot(s.slot());
        for (PotionEffect e : s.effects()) p.addPotionEffect(e);
        p.setHealth(Math.min(s.health(), maxHealth(p)));
        p.setAbsorptionAmount(s.absorption());
        p.setFoodLevel(s.food());
        p.setSaturation(s.saturation());
        p.setGlowing(s.glowing());
        p.teleport(s.at());
    }

    private static double maxHealth(Player p) {
        var max = p.getAttribute(Attribute.MAX_HEALTH);
        return max == null ? 20 : max.getValue();
    }

    private static void clean(Player p) {
        p.getInventory().clear();
        p.setItemOnCursor(null);
        for (PotionEffect e : p.getActivePotionEffects()) p.removePotionEffect(e.getType());
        p.setAbsorptionAmount(0);
        p.setHealth(maxHealth(p));
        p.setFoodLevel(20);
        p.setSaturation(0f);
        p.setFireTicks(0);
        p.setFreezeTicks(0);
        p.setArrowsInBody(0);
        p.setFallDistance(0);
        p.setNoDamageTicks(0);
        p.clearActiveItem();
    }

    /** Both back to their side with a fresh kit, held there by blocks nobody sees until it starts (no rubber-banding). */
    private void round() {
        sweep();
        openCages();
        for (UUID id : List.of(duel.a, duel.b)) {
            Player p = Bukkit.getPlayer(id);
            if (p == null) continue;
            p.setPose(Pose.STANDING, false);
            clean(p);
            arena.dress(p, kit);
            Location at = spot(id);
            p.teleport(at);
            p.setVelocity(new Vector());
            for (int[] s : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) for (int y = 0; y < 3; y++) cage(at.clone().add(s[0], y, s[1]));
            cage(at.clone().add(0, 2, 0));
        }
    }

    private void cage(Location l) {
        if (!l.getBlock().getType().isAir() && l.getBlock().getType() != Material.LIGHT) return;
        l.getBlock().setType(Material.BARRIER, false);
        cages.add(l);
    }

    private void openCages() {
        for (Location l : cages) {
            DuelPit.Block was = DuelPit.at(l.getBlockX() - middle.getBlockX(), l.getBlockY() - middle.getBlockY(), l.getBlockZ() - middle.getBlockZ());
            l.getBlock().setBlockData(was == DuelPit.Block.LIGHT ? looks().get(was) : Material.AIR.createBlockData(), false);
        }
        cages.clear();
    }

    /** Arrows, wind charges and hooks of the last round. */
    private void sweep() {
        Location c = middle.clone().add(0.5, DuelPit.HEIGHT / 2.0, 0.5);
        for (Entity e : c.getWorld().getNearbyEntities(c, DuelPit.REACH + 1, DuelPit.HEIGHT / 2.0 + 1, DuelPit.REACH + 1))
            if (!(e instanceof Player)) e.remove();
    }

    private int beat, boardBeat;

    private void tick() {
        if (duel == null) return;
        if (++boardBeat % 4 == 0) for (UUID id : saved.keySet()) if (!duel.has(id) && Bukkit.getPlayer(id) instanceof Player p) board(p);
        if (closing > 0) {
            if (now() >= closing) end();
            return;
        }
        Player a = Bukkit.getPlayer(duel.a), b = Bukkit.getPlayer(duel.b);
        if (a == null || b == null) return;                                  // (quit() has settled it)
        Duel.Step step = duel.tick(now(), a.getHealth() + a.getAbsorptionAmount(), b.getHealth() + b.getAbsorptionAmount());
        switch (step) {
            case COUNT -> all(p -> {
                title(p, Component.text(duel.count(), Brand.GLOW), text("duel-round", Placeholder.unparsed("n", Integer.toString(duel.round()))), 0, 1100, 0);
                sound(p, Sound.BLOCK_NOTE_BLOCK_HAT, 1f);
            });
            case GO -> {
                openCages();
                all(p -> {
                    title(p, text("duel-go"), Component.empty(), 0, 600, 300);
                    sound(p, Sound.BLOCK_NOTE_BLOCK_PLING, 1.6f);
                });
            }
            case HURRY -> all(p -> tell(p, "duel-hurry"));
            case ROUND_OVER -> all(p -> {
                UUID w = duel.lastWinner();
                boolean mine = duel.has(p.getUniqueId());
                Component big = w == null ? text("duel-round-draw") : mine ? text(p.getUniqueId().equals(w) ? "duel-round-won" : "duel-round-lost")
                        : text("duel-round-to", Placeholder.unparsed("other", name(w)));
                title(p, big, score(p), 100, 2000, 300);
            });
            case NEXT_ROUND -> round();
            case FINISHED -> finish();
            default -> {
                if (duel.fighting() && ++beat % 40 == 0) all(p -> { if (!plugin.hints().holdsActionBar(p)) p.sendActionBar(score(p)); });
            }
        }
        if (step != Duel.Step.NONE && step != Duel.Step.COUNT)
            plugin.testHooks().log("SMPDUEL", Map.of("event", step.name(), "round", duel.round(), "a", duel.wins(duel.a), "b", duel.wins(duel.b)));
    }

    /** "you 1 · 0 them" for the two, names for who watches. */
    private Component score(Player p) {
        UUID me = p.getUniqueId();
        if (!duel.has(me)) return text("duel-score", Placeholder.unparsed("a", name(duel.a)), Placeholder.unparsed("x", "" + duel.wins(duel.a)),
                Placeholder.unparsed("y", "" + duel.wins(duel.b)), Placeholder.unparsed("b", name(duel.b)));
        UUID you = duel.other(me);
        return text("duel-score", Placeholder.unparsed("a", "you"), Placeholder.unparsed("x", "" + duel.wins(me)),
                Placeholder.unparsed("y", "" + duel.wins(you)), Placeholder.unparsed("b", name(you)));
    }

    /** The result: told, counted, and everyone goes back up after a moment. */
    private void finish() {
        UUID w = duel.winner();
        openCages();
        if (duel.counts()) arena.duelCounted(w, duel.other(w));
        String a = name(duel.a), b = name(duel.b);
        all(p -> {
            title(p, w == null ? text("duel-draw") : p.getUniqueId().equals(w) ? text("duel-won") : duel.has(p.getUniqueId()) ? text("duel-lost")
                    : text("duel-winner", Placeholder.unparsed("other", name(w))), score(p), 100, 3000, 400);
            if (p.getUniqueId().equals(w)) sound(p, Sound.UI_TOAST_CHALLENGE_COMPLETE, 1f);
        });
        if (w != null) {
            UUID l = duel.other(w);
            for (Player o : Bukkit.getOnlinePlayers()) plugin.messenger().send(o, !duel.forfeited() ? "duel-result" : duel.counts() ? "duel-result-left" : "duel-result-early", Messenger.Channel.CHAT,
                    Placeholder.unparsed("winner", name(w)), Placeholder.unparsed("loser", name(l)), Placeholder.unparsed("x", "" + duel.wins(w)),
                    Placeholder.unparsed("y", "" + duel.wins(l)), Placeholder.unparsed("kit", arena.kitName(kit)));
        } else for (Player o : Bukkit.getOnlinePlayers()) plugin.messenger().send(o, duel.forfeited() ? "duel-result-off" : "duel-result-draw", Messenger.Channel.CHAT,
                Placeholder.unparsed("a", a), Placeholder.unparsed("b", b));
        closing = now() + seconds("end-seconds");
        plugin.testHooks().log("SMPDUEL", Map.of("event", "result", "winner", w == null ? "" : name(w), "left", duel.forfeited(), "counts", duel.counts()));
    }

    private void end() {
        Duel was = duel;
        for (UUID id : List.copyOf(saved.keySet())) {
            Player p = Bukkit.getPlayer(id);
            if (p == null) saved.remove(id);
            else giveBack(p);
        }
        openCages();
        sweep();
        duel = null;
        closing = 0;
        if (task != null) task.cancel();
        task = null;
        for (Player o : Bukkit.getOnlinePlayers()) takeWatch(o);
        for (UUID id : List.of(was.a, was.b)) {
            Player p = Bukkit.getPlayer(id);
            if (p != null && Bukkit.getPlayer(was.other(id)) != null)
                plugin.messenger().send(p, plugin.messenger().keyFor(p, "duel-again"), Messenger.Channel.ACTIONBAR, Placeholder.unparsed("other", name(was.other(id))));
        }
        wanted.forEach((from, to) -> {
            Player p = Bukkit.getPlayer(from), other = Bukkit.getPlayer(to);
            if (p != null && other != null && free(p) && free(other))
                plugin.messenger().send(p, plugin.messenger().keyFor(p, "duel-free"), Messenger.Channel.ACTIONBAR, Placeholder.unparsed("other", other.getName()));
        });
        wanted.clear();
        plugin.testHooks().log("SMPDUEL", Map.of("event", "end"));
    }

    // ------------------------------------------------------------------ watching
    private ItemStack item(Material m, String key, NamespacedKey mark) {
        ItemStack it = new ItemStack(m);
        ItemMeta meta = it.getItemMeta();
        meta.displayName(text(key).decoration(TextDecoration.ITALIC, false));
        meta.getPersistentDataContainer().set(mark, PersistentDataType.BYTE, (byte) 1);
        it.setItemMeta(meta);
        return it;
    }

    private boolean marked(ItemStack it, NamespacedKey key) {
        return it != null && it.hasItemMeta() && it.getItemMeta().getPersistentDataContainer().has(key, PersistentDataType.BYTE);
    }

    private boolean isWatch(ItemStack it) {
        return marked(it, watchKey);
    }

    /** One of ours: it stays where it is (no moving, no dropping, no other hand). */
    boolean ours(ItemStack it) {
        return marked(it, watchKey) || marked(it, backKey) || eyesOf(it) != 0;
    }

    /** While a duel runs, whoever is in the spawn without a kit has "watch" in the last slot. */
    void offerWatch(Player p) {
        if (duel != null && closing == 0 && !holds(p) && !arena.hasKit(p)) p.getInventory().setItem(8, item(Material.ENDER_EYE, "duel-watch-item", watchKey));
    }

    private void takeWatch(Player p) {
        for (int i = 0; i < 9; i++) if (isWatch(p.getInventory().getItem(i))) p.getInventory().setItem(i, null);
    }

    /** The item in the hand was used. True when it was one of ours. */
    boolean used(Player p, ItemStack it) {
        if (marked(it, backKey)) {
            if (holds(p) && !duelling(p)) giveBack(p);
            offerWatch(p);
            return true;
        }
        int which = eyesOf(it);
        if (which != 0) {
            if (holds(p) && !duelling(p) && duel != null && closing == 0) through(p, which == 1 ? duel.a : duel.b);
            return true;
        }
        if (!isWatch(it)) return false;
        if (duel == null || closing > 0 || !free(p)) {
            takeWatch(p);
            return true;
        }
        store(p);
        clean(p);
        p.getInventory().setItem(8, item(Material.OAK_DOOR, "duel-back-item", backKey));
        if (eyesOn()) for (int i = 0; i < 2; i++) p.getInventory().setItem(i, eyesItem(i + 1));
        p.getInventory().setHeldItemSlot(0);
        p.teleport(rim());
        tell(p, eyesOn() ? plugin.messenger().keyFor(p, "duel-watching") : "duel-watching-rim");
        board(p);
        plugin.testHooks().log("SMPDUEL", Map.of("event", "watch", "player", p.getName()));
        return true;
    }

    // ------------------------------------------------------------------ through a fighter's eyes
    private boolean eyesOn() {
        return plugin.settings().on("kitpvp.duels.eyes");
    }

    private ItemStack eyesItem(int which) {
        ItemStack it = new ItemStack(Material.ENDER_EYE);
        ItemMeta meta = it.getItemMeta();
        meta.displayName(text("duel-eyes-item", Placeholder.unparsed("other", name(which == 1 ? duel.a : duel.b))).decoration(TextDecoration.ITALIC, false));
        meta.getPersistentDataContainer().set(eyesKey, PersistentDataType.INTEGER, which);
        it.setItemMeta(meta);
        return it;
    }

    /** 1 = the first fighter's eyes, 2 = the second one's, 0 = no such item. */
    private int eyesOf(ItemStack it) {
        if (it == null || !it.hasItemMeta()) return 0;
        Integer n = it.getItemMeta().getPersistentDataContainer().get(eyesKey, PersistentDataType.INTEGER);
        return n == null ? 0 : n;
    }

    /** Vanilla's own spectating: the watcher's camera sits on the fighter, sneak ends it. Nobody sees the watcher meanwhile. */
    private void through(Player p, UUID fighter) {
        Player f = Bukkit.getPlayer(fighter);
        if (f == null || eyes.containsKey(p.getUniqueId())) return;
        eyes.put(p.getUniqueId(), fighter);
        p.setGameMode(GameMode.SPECTATOR);
        p.setSpectatorTarget(f);
        if (!f.equals(p.getSpectatorTarget())) {
            toRim(p);
            return;
        }
        tell(p, plugin.messenger().keyFor(p, "duel-eyes"), Placeholder.unparsed("other", f.getName()));
        plugin.testHooks().log("SMPDUEL", Map.of("event", "eyes", "player", p.getName(), "of", f.getName()));
    }

    /** Out of somebody's eyes, back to where one can only stand and look. */
    private void toRim(Player p) {
        if (eyes.remove(p.getUniqueId()) == null) return;
        p.setGameMode(GameMode.ADVENTURE);                                   // (lets go of the camera too)
        p.teleport(rim());
    }

    /** Sneak, or the fighter is gone. A tick later: the server is still in the middle of moving the camera. */
    @EventHandler
    void onEyesClosed(com.destroystokyo.paper.event.player.PlayerStopSpectatingEntityEvent e) {
        Player p = e.getPlayer();
        if (eyes.containsKey(p.getUniqueId())) Bukkit.getScheduler().runTask(plugin, () -> {
            if (p.isOnline() && holds(p)) toRim(p);
        });
    }

    /** A spectator's own menu (number keys) can jump to any player: not from here. */
    @EventHandler(ignoreCancelled = true)
    void onSpectatorJump(org.bukkit.event.player.PlayerTeleportEvent e) {
        if (e.getCause() != org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.SPECTATE || !eyes.containsKey(e.getPlayer().getUniqueId())) return;
        if (!inHall(e.getTo())) e.setCancelled(true);
    }

    // ------------------------------------------------------------------ the watchers' sidebar
    /** Instead of their own numbers: both names with their hearts, and the score. Sent only when something changed. */
    private void board(Player p) {
        if (duel == null || !plugin.settings().on("kitpvp.sidebar")) return;
        Scoreboard sb = p.getScoreboard();
        if (sb == Bukkit.getScoreboardManager().getMainScoreboard()) return;
        String[] rows = {hearts(duel.a), hearts(duel.b), duel.wins(duel.a) + " : " + duel.wins(duel.b)};
        String all = String.join(" | ", rows);
        if (all.equals(board.put(p.getUniqueId(), all))) return;
        Objective o = sb.getObjective("duel");
        if (o == null) {
            o = sb.registerNewObjective("duel", org.bukkit.scoreboard.Criteria.DUMMY, Component.text("duel", Brand.GLOW));
            row(o, "a", 3, Component.text(name(duel.a), Brand.TEXT));
            row(o, "b", 2, Component.text(name(duel.b), Brand.TEXT));
            row(o, "s", 1, Component.text("rounds", Brand.TEXT));
            o.setDisplaySlot(DisplaySlot.SIDEBAR);
        }
        o.getScore("a").numberFormat(NumberFormat.fixed(Component.text(rows[0], Brand.BLOOD)));
        o.getScore("b").numberFormat(NumberFormat.fixed(Component.text(rows[1], Brand.BLOOD)));
        o.getScore("s").numberFormat(NumberFormat.fixed(Component.text(rows[2], Brand.GLOW)));
    }

    private static void row(Objective o, String entry, int place, Component label) {
        o.getScore(entry).setScore(place);
        o.getScore(entry).customName(label);
    }

    private String hearts(UUID id) {
        Player p = Bukkit.getPlayer(id);
        if (p == null || duel.isDown(id) || p.isDead()) return "down";
        return Duel.hearts(p.getHealth() + p.getAbsorptionAmount()) + " ❤";
    }

    private void boardOff(Player p) {
        if (board.remove(p.getUniqueId()) == null) return;
        Scoreboard sb = p.getScoreboard();
        Objective o = sb.getObjective("duel"), own = sb.getObjective("kitpvp");
        if (o != null) o.unregister();
        if (own != null) own.setDisplaySlot(DisplaySlot.SIDEBAR);
    }

    // ------------------------------------------------------------------ what KitPvp asks
    /** A hit or a push between two players down here: only between the two, only in a round. */
    boolean mayHit(Player by, Player victim) {
        return duelling(by) && duelling(victim) && duel.fighting() && !duel.isDown(victim.getUniqueId());
    }

    boolean mayShoot(Player p) {
        return duelling(p) && duel.fighting();
    }

    /** Any damage to somebody down here. Outside a round, on the rim, already down: none. */
    void damaged(EntityDamageEvent e, Player p) {
        if (!duelling(p) || !duel.fighting() || duel.isDown(p.getUniqueId())) e.setCancelled(true);
    }

    /** After everything that changes damage (Combat is at HIGH): the blow that would kill ends the round instead. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    void onDeadly(EntityDamageEvent e) {
        if (!(e.getEntity() instanceof Player p) || !duelling(p)) return;
        if (e instanceof org.bukkit.event.entity.EntityDamageByEntityEvent by && thrower(by.getDamager()) instanceof Player o && !o.equals(p))
            duel.hurt(p.getUniqueId(), Math.min(e.getFinalDamage(), p.getHealth()));
        if (e.getFinalDamage() < p.getHealth()) return;
        e.setCancelled(true);
        knockedOut(p);
    }

    private void knockedOut(Player p) {
        if (!duel.down(p.getUniqueId())) return;
        p.setPose(Pose.SLEEPING, true);                                      // down on the floor for the others, until the next round
        p.clearActiveItem();
        World w = p.getWorld();
        w.spawnParticle(Particle.POOF, p.getLocation().add(0, 0.5, 0), 20, 0.3, 0.3, 0.3, 0.02);
        w.playSound(p.getLocation(), Sound.ENTITY_PLAYER_DEATH, SoundCategory.PLAYERS, 1f, 1f);
        plugin.testHooks().log("SMPDUEL", Map.of("event", "down", "player", p.getName()));
    }

    /** They really died down here (an op's /kill): the round is lost, and they come back into the pit. True when it was ours. */
    boolean died(Player p) {
        if (!holds(p)) return false;
        if (duelling(p)) duel.down(p.getUniqueId());
        return true;
    }

    /** Where to come back after such a death; null = not ours. */
    Location respawnAt(Player p) {
        if (!holds(p)) return null;
        if (duelling(p)) {
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (duelling(p) && duel.phase() != Duel.Phase.BREAK) arena.dress(p, kit);
            });
            return spot(p.getUniqueId());
        }
        Bukkit.getScheduler().runTask(plugin, () -> { if (p.isOnline()) giveBack(p); });
        return rim();
    }

    /** Knocked out: they lie still. Everyone down here stays in their part of the hall, whatever throws them. */
    void moved(org.bukkit.event.player.PlayerMoveEvent e, Player p) {
        if (eyes.containsKey(p.getUniqueId())) return;
        Location to = e.getTo(), from = e.getFrom();
        if (duelling(p) && duel.isDown(p.getUniqueId()) && duel.phase() != Duel.Phase.READY) {
            if (to.getX() != from.getX() || to.getZ() != from.getZ()) {
                Location stay = to.clone();
                stay.setX(from.getX());
                stay.setZ(from.getZ());
                e.setTo(stay);
            }
            return;
        }
        if (duelling(p) ? !inPit(to) : !inHall(to) || inPit(to)) e.setTo(duelling(p) ? spot(p.getUniqueId()) : rim());
    }

    /** A pearl or a chorus fruit must not lead out. */
    boolean mayTeleport(Player p, Location to) {
        return duelling(p) ? inPit(to) : inHall(to) && !inPit(to);
    }

    /** /spawn down here: from the rim straight back, from the pit it is giving up, so it has to be said twice. */
    void spawnCommand(Player p) {
        if (!duelling(p)) {
            giveBack(p);
            offerWatch(p);
            return;
        }
        if (closing > 0) return;
        Long asked = giveUp.put(p.getUniqueId(), now());
        if (asked == null || now() - asked > 8000) {
            tell(p, "duel-give-up");
            return;
        }
        duel.leave(p.getUniqueId());
        finish();
    }

    /** Gone. True when they were down here: then it isn't a death in the arena. */
    boolean quit(Player p) {
        UUID id = p.getUniqueId();
        asks.remove(id);
        asks.values().removeIf(a -> a.from().equals(id));
        giveUp.remove(id);
        if (!holds(p)) return false;
        board.remove(id);
        if (eyes.remove(id) != null) p.setGameMode(GameMode.ADVENTURE);
        p.setPose(Pose.STANDING, false);
        boolean one = duelling(p);
        saved.remove(id);
        if (one && closing == 0) {
            duel.leave(id);
            finish();
        }
        return true;
    }

    /** The server stops: everyone gets their things back, nobody wins. */
    void shutdown() {
        if (duel != null) end();
    }

    // ------------------------------------------------------------------ words and sounds
    private void all(java.util.function.Consumer<Player> what) {
        for (UUID id : List.copyOf(saved.keySet())) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) what.accept(p);
        }
    }

    private Component text(String key, TagResolver... values) {
        Component c = plugin.messenger().render(key, Messenger.Channel.ACTIONBAR, values);
        return c == null ? Component.empty() : c;
    }

    private void tell(Player p, String key, TagResolver... values) {
        plugin.messenger().send(p, key, Messenger.Channel.ACTIONBAR, values);
    }

    private static void title(Player p, Component big, Component small, long in, long stay, long out) {
        p.showTitle(Title.title(big, small, Title.Times.times(Duration.ofMillis(in), Duration.ofMillis(stay), Duration.ofMillis(out))));
    }

    private static void sound(Player p, Sound s, float pitch) {
        p.playSound(p.getLocation(), s, SoundCategory.PLAYERS, 0.7f, pitch);
    }

    /** Whoever hit: the player, or the one who shot or threw it. */
    static Player thrower(Entity e) {
        return e instanceof Player p ? p : e instanceof Projectile pr && pr.getShooter() instanceof Player p ? p : null;
    }
}
