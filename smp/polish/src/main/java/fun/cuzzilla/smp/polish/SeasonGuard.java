package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.RedstoneMeter;
import fun.cuzzilla.smp.polish.core.TextLimits;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Animals;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Villager;
import org.bukkit.entity.Wither;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockDispenseEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockRedstoneEvent;
import org.bukkit.event.block.SignChangeEvent;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityBreedEvent;
import org.bukkit.event.entity.EntitySpawnEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerEditBookEvent;
import org.bukkit.event.vehicle.VehicleCreateEvent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Anti-lag / anti-nuisance in the season worlds (owner, batch 2: lag abuse, not player-vs-player griefing; no claims).
 * Loose on purpose: normal farms and builds never notice it. Each refusal/pause tells the player nearby (brand voice)
 * and the owner (log + Discord DM via the bot, rate-limited per kind and chunk).
 * <ul>
 *   <li>farm limits: breeding/eggs refused when the chunk already has {@code animals-per-chunk} animals
 *       ({@code villagers-per-chunk} for villagers)</li>
 *   <li>per-chunk entity caps (dropped items, xp, boats, minecarts, armor stands, falling blocks, primed TNT...)</li>
 *   <li>redstone throttle for runaway machines only (same meter as the test plot, far looser limits)</li>
 *   <li>one living wither per player</li>
 *   <li>chat + command rate limits; sign and book size caps</li>
 * </ul>
 */
final class SeasonGuard implements Listener {
    record ChunkId(UUID world, long key) {}

    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

    private final SmpPolish plugin;
    private RedstoneMeter<ChunkId> meter;
    private final Map<UUID, UUID> witherBuilder = new HashMap<>();      // wither → builder
    private final Map<Long, UUID> skullPlacer = new HashMap<>();       // block key → last skull placer
    private final Map<Long, Long> skullTime = new HashMap<>();
    private final Map<UUID, ArrayDequeLong> chat = new ConcurrentHashMap<>(), commands = new ConcurrentHashMap<>();
    private final Map<String, Long> lastNote = new HashMap<>();
    private final Map<UUID, Long> lastNotice = new ConcurrentHashMap<>();

    /** A tiny thread-safe sliding window of timestamps. */
    static final class ArrayDequeLong {
        private final java.util.ArrayDeque<Long> d = new java.util.ArrayDeque<>();

        synchronized boolean allow(long now, int max, long windowMs) {
            while (!d.isEmpty() && now - d.peekFirst() >= windowMs) d.pollFirst();
            if (d.size() >= max) return false;
            d.addLast(now);
            return true;
        }
    }

    SeasonGuard(SmpPolish plugin) {
        this.plugin = plugin;
        reload();
        Bukkit.getScheduler().runTaskTimer(plugin, this::secondTick, 20, 20);
        plugin.testHooks().state("guard", a -> {      // optional "<world> <cx> <cz>": that chunk's last redstone score
            String[] p = a == null ? new String[0] : a.strip().split("\\s+");
            World w = p.length == 3 ? Bukkit.getWorld(p[0]) : null;
            int score = w == null ? -1 : meter.lastScore(id(w, Integer.parseInt(p[1]), Integer.parseInt(p[2])));
            return Map.of("tracked", meter.tracked(), "withers", witherBuilder.size(), "score", score);
        });
        plugin.testHooks().reset("guard", () -> {
            reload();
            witherBuilder.clear();
            chat.clear();
            commands.clear();
            lastNote.clear();
            lastNotice.clear();
        });
    }

    /** Re-read limits (called on construction and `smppolish reload`). */
    void reload() {
        ConfigurationSection r = cfg().getConfigurationSection("redstone");
        meter = new RedstoneMeter<>(new RedstoneMeter.Limits(r.getInt("score-per-second"), r.getInt("burst"),
                r.getInt("sustain-seconds"), r.getInt("pause-seconds"), r.getInt("max-pause-seconds"), r.getInt("forgive-seconds")));
    }

    private ConfigurationSection cfg() {
        return plugin.settings().merged().getConfigurationSection("season-guard");
    }

    private boolean on(World w) {
        return w != null && plugin.settings().on("season-guard.enabled") && plugin.settings().qol(w);
    }

    RedstoneMeter<ChunkId> meter() {
        return meter;
    }

    static ChunkId id(World w, int cx, int cz) {
        return new ChunkId(w.getUID(), Chunk.getChunkKey(cx, cz));
    }

    // ------------------------------------------------------------------ telling people
    /** Player-facing line (action bar), at most one per 2 s per player. */
    private void tell(Player p, String key, net.kyori.adventure.text.minimessage.tag.resolver.TagResolver... v) {
        if (p == null) return;
        long now = System.currentTimeMillis();
        Long last = lastNotice.get(p.getUniqueId());
        if (last != null && now - last < 2000) return;
        lastNotice.put(p.getUniqueId(), now);
        plugin.messenger().send(p, key, Messenger.Channel.ACTIONBAR, v);
    }

    /** Owner note: server log + Discord DM, once per kind and chunk per note-cooldown. Main thread only. */
    void note(String kind, World w, int x, int z, String text) {
        String k = kind + ":" + (w == null ? "-" : w.getName() + ":" + (x >> 4) + ":" + (z >> 4));
        long now = plugin.clock().millis();
        Long last = lastNote.get(k);
        if (last != null && now - last < cfg().getLong("note-cooldown-seconds") * 1000L) return;
        lastNote.put(k, now);
        String where = w == null ? "" : " at " + w.getName() + " " + x + " " + z;
        String line = text + where;
        plugin.getLogger().info("season guard: " + line);
        plugin.relay().admin(line);
        plugin.testHooks().log("SMPGUARD", Map.of("kind", kind, "text", line));
    }

    private static Player nearest(Location at, double radius) {
        Player best = null;
        double bestD = radius * radius;
        for (Player p : at.getWorld().getPlayers()) {
            double d = p.getLocation().distanceSquared(at);
            if (d <= bestD) {
                bestD = d;
                best = p;
            }
        }
        return best;
    }

    // ------------------------------------------------------------------ farm limits
    private static boolean isVillager(Entity e) {
        return e instanceof Villager;
    }

    private int countIn(Chunk c, boolean villagers) {
        int n = 0;
        for (Entity e : c.getEntities()) if (villagers ? isVillager(e) : e instanceof Animals) n += plugin.animals(e);
        return n;
    }

    private boolean farmFull(Entity baby, Location at) {
        boolean v = isVillager(baby);
        if (!v && !(baby instanceof Animals)) return false;
        int cap = cfg().getInt(v ? "villagers-per-chunk" : "animals-per-chunk");
        return cap > 0 && countIn(at.getChunk(), v) >= cap;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onBreed(EntityBreedEvent e) {
        if (!on(e.getEntity().getWorld()) || !farmFull(e.getEntity(), e.getEntity().getLocation())) return;
        e.setCancelled(true);
        Location l = e.getEntity().getLocation();
        Player p = e.getBreeder() instanceof Player b ? b : nearest(l, 16);
        tell(p, "guard-farm-full", Placeholder.unparsed("cap", Integer.toString(cfg().getInt(isVillager(e.getEntity())
                ? "villagers-per-chunk" : "animals-per-chunk"))));
        note("farm", l.getWorld(), l.getBlockX(), l.getBlockZ(), "breeding refused: chunk full ("
                + e.getEntity().getType().getKey().getKey() + ")" + (p == null ? "" : " near " + p.getName()));
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onCreature(CreatureSpawnEvent e) {
        Entity ent = e.getEntity();
        if (!on(ent.getWorld())) return;
        switch (e.getSpawnReason()) {
            case EGG, DISPENSE_EGG, SPAWNER_EGG, BREEDING -> {
                if (farmFull(ent, e.getLocation())) {
                    e.setCancelled(true);
                    tell(nearest(e.getLocation(), 16), "guard-farm-full", Placeholder.unparsed("cap",
                            Integer.toString(cfg().getInt(isVillager(ent) ? "villagers-per-chunk" : "animals-per-chunk"))));
                }
            }
            case BUILD_WITHER -> wither(e);
            default -> { }
        }
    }

    // ------------------------------------------------------------------ one wither per player
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onSkull(BlockPlaceEvent e) {
        Material m = e.getBlockPlaced().getType();
        if (m != Material.WITHER_SKELETON_SKULL && m != Material.WITHER_SKELETON_WALL_SKULL) return;
        if (!on(e.getBlock().getWorld())) return;
        long k = e.getBlock().getBlockKey();
        skullPlacer.put(k, e.getPlayer().getUniqueId());
        skullTime.put(k, plugin.clock().millis());
    }

    private UUID builderNear(Location at) {
        long now = plugin.clock().millis();
        UUID best = null;
        long bestT = Long.MIN_VALUE;
        for (var en : skullPlacer.entrySet()) {
            Block b = Block_at(at.getWorld(), en.getKey());
            long t = skullTime.getOrDefault(en.getKey(), 0L);
            if (b.getLocation().distanceSquared(at) <= 16 && now - t < 30_000 && t > bestT) {
                bestT = t;
                best = en.getValue();
            }
        }
        return best;
    }

    @SuppressWarnings("deprecation")
    private static Block Block_at(World w, long key) {
        return w.getBlockAtKey(key);
    }

    private void wither(CreatureSpawnEvent e) {
        witherBuilder.keySet().removeIf(id -> {
            Entity w = Bukkit.getEntity(id);
            return w == null || !w.isValid() || w.isDead();
        });
        UUID builder = builderNear(e.getLocation());
        int max = cfg().getInt("withers-per-player");
        if (builder == null) {
            // skull from a dispenser (or placed long ago): the nearest player is the builder; nobody near = area cap
            Player near = null;
            double best = 16 * 16;
            for (Player pl : e.getLocation().getWorld().getPlayers()) {
                double d = pl.getLocation().distanceSquared(e.getLocation());
                if (d <= best) { best = d; near = pl; }
            }
            if (near != null) builder = near.getUniqueId();
            else {
                long around = e.getLocation().getWorld().getNearbyEntitiesByType(org.bukkit.entity.Wither.class,
                        e.getLocation(), 64).size();
                if (max > 0 && around >= max) {
                    e.setCancelled(true);
                    note("wither", e.getLocation().getWorld(), e.getLocation().getBlockX(), e.getLocation().getBlockZ(),
                            "wither with no builder nearby refused (one is already alive here)");
                }
                return;
            }
        }
        long alive = witherBuilder.values().stream().filter(builder::equals).count();
        Player p = Bukkit.getPlayer(builder);
        if (max > 0 && alive >= max) {
            e.setCancelled(true);
            tell(p, "guard-wither");
            note("wither", e.getLocation().getWorld(), e.getLocation().getBlockX(), e.getLocation().getBlockZ(),
                    "second wither refused" + (p == null ? "" : " for " + p.getName()));
            return;
        }
        witherBuilder.put(e.getEntity().getUniqueId(), builder);
    }

    // ------------------------------------------------------------------ entity caps
    private boolean overCap(Entity spawning, Location at) {
        String g = TestGuard.group(spawning);
        ConfigurationSection caps = cfg().getConfigurationSection("entity-caps");
        if (g == null || caps == null || !caps.contains(g)) return false;
        int cap = caps.getInt(g);
        if (cap <= 0) return false;      // 0 = no cap here (the season world bans nothing)
        int n = 0;
        for (Entity other : at.getChunk().getEntities())
            if (other != spawning && g.equals(TestGuard.group(other)) && ++n >= cap) return true;
        return false;
    }

    private void capped(Entity ent, Location at) {
        String g = TestGuard.group(ent);
        tell(nearest(at, 16), "guard-chunk-full", Placeholder.unparsed("what", g.replace('_', ' ')));
        note("cap-" + g, at.getWorld(), at.getBlockX(), at.getBlockZ(), "entity cap hit: " + g);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onSpawn(EntitySpawnEvent e) {
        if (!on(e.getEntity().getWorld()) || e.getEntity() instanceof Wither) return;
        if (overCap(e.getEntity(), e.getLocation())) {
            e.setCancelled(true);
            capped(e.getEntity(), e.getLocation());
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onVehicle(VehicleCreateEvent e) {
        if (!on(e.getVehicle().getWorld())) return;
        if (overCap(e.getVehicle(), e.getVehicle().getLocation())) {
            e.setCancelled(true);
            capped(e.getVehicle(), e.getVehicle().getLocation());
        }
    }

    // ------------------------------------------------------------------ redstone (runaway machines only)
    private boolean meter(Block b, int points) {
        if (!on(b.getWorld())) return false;
        ChunkId c = id(b.getWorld(), b.getX() >> 4, b.getZ() >> 4);
        if (meter.paused(c, nowSec())) return true;
        meter.add(c, points);
        return false;
    }

    private long nowSec() {
        return plugin.clock().millis() / 1000;
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    void onRedstone(BlockRedstoneEvent e) {
        if (meter(e.getBlock(), 1)) e.setNewCurrent(e.getOldCurrent());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onPistonOut(BlockPistonExtendEvent e) {
        if (meter(e.getBlock(), 4 + e.getBlocks().size())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onPistonIn(BlockPistonRetractEvent e) {
        if (meter(e.getBlock(), 4 + e.getBlocks().size())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onDispense(BlockDispenseEvent e) {
        if (meter(e.getBlock(), 3)) e.setCancelled(true);
    }

    private void secondTick() {
        for (var t : meter.second(nowSec())) {
            World w = Bukkit.getWorld(t.chunk().world());
            if (w == null) continue;
            int cx = (int) t.chunk().key(), cz = (int) (t.chunk().key() >> 32);
            int x = (cx << 4) + 8, z = (cz << 4) + 8;
            for (Player p : w.getPlayers()) {
                Location l = p.getLocation();
                double dx = l.getX() - x, dz = l.getZ() - z;
                if (dx * dx + dz * dz <= 64 * 64)
                    plugin.messenger().send(p, "guard-redstone", Messenger.Channel.CHAT,
                            Placeholder.unparsed("x", Integer.toString(x)), Placeholder.unparsed("z", Integer.toString(z)),
                            Placeholder.unparsed("seconds", Integer.toString(t.seconds())));
            }
            note("redstone", w, x, z, "redstone paused " + t.seconds() + " s (" + t.score() + " points/s)");
        }
        // forget old skull placements
        long now = plugin.clock().millis();
        Iterator<Map.Entry<Long, Long>> it = skullTime.entrySet().iterator();
        while (it.hasNext()) {
            var en = it.next();
            if (now - en.getValue() > 60_000) {
                skullPlacer.remove(en.getKey());
                it.remove();
            }
        }
    }

    // ------------------------------------------------------------------ chat, commands, signs, books
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    void onChat(AsyncChatEvent e) {
        Player p = e.getPlayer();
        if (!plugin.settings().on("season-guard.enabled")) return;
        ConfigurationSection c = cfg().getConfigurationSection("chat");
        if (!chat.computeIfAbsent(p.getUniqueId(), u -> new ArrayDequeLong())
                .allow(System.currentTimeMillis(), c.getInt("messages"), c.getLong("per-seconds") * 1000L)) {
            e.setCancelled(true);
            tell(p, "guard-chat");
            plugin.testHooks().log("SMPGUARD", Map.of("kind", "chat", "player", p.getName()));
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    void onCommand(PlayerCommandPreprocessEvent e) {
        Player p = e.getPlayer();
        if (!plugin.settings().on("season-guard.enabled") || p.hasPermission("smppolish.admin")) return;
        ConfigurationSection c = cfg().getConfigurationSection("commands");
        if (!commands.computeIfAbsent(p.getUniqueId(), u -> new ArrayDequeLong())
                .allow(System.currentTimeMillis(), c.getInt("commands"), c.getLong("per-seconds") * 1000L)) {
            e.setCancelled(true);
            tell(p, "guard-chat");
            plugin.testHooks().log("SMPGUARD", Map.of("kind", "command", "player", p.getName()));
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    void onSign(SignChangeEvent e) {
        if (!plugin.settings().on("season-guard.enabled")) return;
        List<String> lines = new ArrayList<>();
        for (Component l : e.lines()) lines.add(l == null ? "" : PLAIN.serialize(l));
        if (!TextLimits.signOk(lines, cfg().getInt("sign-max-chars"))) {
            e.setCancelled(true);
            tell(e.getPlayer(), "guard-text");
            Location l = e.getBlock().getLocation();
            note("sign", l.getWorld(), l.getBlockX(), l.getBlockZ(), "oversized sign refused from " + e.getPlayer().getName());
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    void onBook(PlayerEditBookEvent e) {
        if (!plugin.settings().on("season-guard.enabled")) return;
        ConfigurationSection c = cfg().getConfigurationSection("book");
        List<String> pages = new ArrayList<>();
        for (Component p : e.getNewBookMeta().pages()) pages.add(PLAIN.serialize(p));
        if (!TextLimits.bookOk(pages, c.getInt("max-pages"), c.getInt("max-chars-per-page"), c.getInt("max-chars"))) {
            e.setCancelled(true);
            tell(e.getPlayer(), "guard-text");
            Location l = e.getPlayer().getLocation();
            note("book", l.getWorld(), l.getBlockX(), l.getBlockZ(), "oversized book refused from " + e.getPlayer().getName()
                    + " (" + pages.size() + " pages)");
        }
    }
}
