package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.LightLevels;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Levelled;
import org.bukkit.block.data.Waterlogged;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

/**
 * Dynamic lights (owner 2026-12-10, mod-style pack): a held torch/lantern/glowstone/lava bucket… (either hand), a
 * burning player or a dropped light item lights up the area around it as it moves. Server-side and fake: the air (or
 * water) block at the source gets a client-only {@code light} block, sent with sendBlockChange to the players within
 * {@code range} blocks; when the source moves on, those players get the real block back. The world never changes, so
 * nothing can break, be placed or be farmed with it. Updates only when the source moves to another block or changes
 * brightness (each change makes clients relight a few sections). Season worlds + the test plot (Settings.play).
 * <p>
 * Shader packs with handheld lighting (Complementary, Miniature: the heldBlockLightValue uniform) light the holder's
 * own torch themselves, only for the holder. The client says so (smp-guard /input "handlight", via the gateway), and
 * then the holder doesn't get our fake light too (no doubled glow); everyone else still does.
 */
final class DynamicLights implements Listener {
    /** One source's fake light: where, how bright, and who was told. */
    private record Fake(Block block, int level, Set<UUID> viewers) {}

    private final SmpPolish plugin;
    private final Map<UUID, Fake> fakes = new HashMap<>();             // source entity → its fake light

    DynamicLights(SmpPolish plugin) {
        this.plugin = plugin;
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 40, 2);
        plugin.testHooks().state("dynamic-lights", a -> {
            List<Map<String, Object>> l = new ArrayList<>();
            for (Map.Entry<UUID, Fake> e : fakes.entrySet()) {
                Entity src = Bukkit.getEntity(e.getKey());
                List<String> who = new ArrayList<>();
                for (UUID v : e.getValue().viewers()) { Player p = Bukkit.getPlayer(v); if (p != null) who.add(p.getName()); }
                Block b = e.getValue().block();
                l.add(Map.of("handLight", src instanceof Player hp && plugin.handLight().contains(hp.getName()), "source", src instanceof Player p ? p.getName() : src == null ? "?" : src.getType().getKey().getKey(),
                        "x", b.getX(), "y", b.getY(), "z", b.getZ(), "level", e.getValue().level(), "viewers", who));
            }
            return Map.of("lights", l);
        });
        // `state handlight <name|none>`: as if that player's shader pack lit their own hand (the gateway's report)
        plugin.testHooks().state("handlight", a -> {                  // `?`: just read what the gateway reported
            if (!a.trim().equals("?")) plugin.handLight(a.isBlank() || a.trim().equals("none") ? Set.of() : Set.of(a.trim()));
            return Map.of("handlight", plugin.handLight());
        });
        plugin.testHooks().reset("dynamic-lights", () -> { for (UUID u : Set.copyOf(fakes.keySet())) clear(u); });
    }

    private boolean on() { return plugin.settings().on("mods.dynamic-lights.enabled"); }
    private static final int MAX_ITEMS_PER_PLAYER = 16;
    /** Never past the player tracking range (48): a light someone can't see the player behind gave them away (MODS-10). */
    private int range() { return Math.min(TRACKING_RANGE, plugin.settings().merged().getInt("mods.dynamic-lights.range")); }
    static final int TRACKING_RANGE = 48;

    private void tick() {
        if (!on()) {
            if (!fakes.isEmpty()) for (UUID u : Set.copyOf(fakes.keySet())) clear(u);
            return;
        }
        Map<UUID, Entity> sources = new HashMap<>();
        Map<UUID, Integer> levels = new HashMap<>();
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (!plugin.settings().play(p.getWorld())) continue;
            if (p.getGameMode() != GameMode.SPECTATOR) {
                int lvl = LightLevels.max(LightLevels.of(p.getInventory().getItemInMainHand().getType().getKey().getKey()),
                        LightLevels.of(p.getInventory().getItemInOffHand().getType().getKey().getKey()));
                if (p.getFireTicks() > 0 && !p.isInWater()) lvl = 15;
                if (lvl > 0) { sources.put(p.getUniqueId(), p); levels.put(p.getUniqueId(), lvl); }
            }
            if (plugin.settings().on("mods.dynamic-lights.dropped-items")) {
                int items = 0;                      // a cap per player (review MODS-8: a dumped stack of torches)
                for (Item it : p.getWorld().getNearbyEntitiesByType(Item.class, p.getLocation(), 32)) {
                    int lvl = LightLevels.of(it.getItemStack().getType().getKey().getKey());
                    if (lvl <= 0 || sources.containsKey(it.getUniqueId())) continue;
                    if (++items > MAX_ITEMS_PER_PLAYER) break;
                    sources.put(it.getUniqueId(), it);
                    levels.put(it.getUniqueId(), lvl);
                }
            }
        }
        Map<UUID, Location> beams = new HashMap<>();                    // car headlights: two spots ahead of the car
        if (plugin.cars() != null) plugin.cars().headlights(beams::put);
        for (UUID u : Set.copyOf(fakes.keySet())) if (!sources.containsKey(u) && !beams.containsKey(u)) clear(u);
        for (Map.Entry<UUID, Entity> e : sources.entrySet()) update(e.getKey(), spot(e.getValue()), e.getValue(), levels.get(e.getKey()));
        for (Map.Entry<UUID, Location> e : beams.entrySet()) update(e.getKey(), beam(e.getValue()), null, HEADLIGHT);
    }

    static final int HEADLIGHT = 14;

    /** A headlight's spot: that block, or the one above it (low ground ahead). */
    private static Block beam(Location at) {
        Block b = at.getBlock();
        if (fits(b)) return b;
        Block up = b.getRelative(BlockFace.UP);
        return fits(up) ? up : null;
    }

    /** Where a source's light goes: its head block (players) / its own block (items), else the block above. */
    private static Block spot(Entity src) {
        Location l = src instanceof Player p ? p.getEyeLocation() : src.getLocation().add(0, 0.25, 0);
        Block b = l.getBlock();
        if (fits(b)) return b;
        Block up = b.getRelative(BlockFace.UP);
        return fits(up) ? up : null;
    }

    private static boolean fits(Block b) {
        Material m = b.getType();
        return m == Material.AIR || m == Material.CAVE_AIR
                || (m == Material.WATER && b.getBlockData() instanceof Levelled lv && lv.getLevel() == 0);
    }

    private void update(UUID id, Block b, Entity src, int level) {
        Fake old = fakes.get(id);
        if (b == null || b.getLightFromBlocks() >= level) {           // nowhere to put it, or already that bright
            if (old != null) clear(id);
            return;
        }
        int r2 = range() * range();
        Set<UUID> viewers = new HashSet<>();
        // a holder whose shader pack lights their own hand already (Complementary, Miniature) doesn't get ours too
        boolean ownHand = src instanceof Player sp && plugin.handLight().contains(sp.getName());
        for (Player v : b.getWorld().getPlayers())
            if (v.getLocation().distanceSquared(b.getLocation()) <= r2 && !(ownHand && v == src)) viewers.add(v.getUniqueId());
        if (old != null && old.block().equals(b) && old.level() == level) {
            for (UUID v : viewers) if (!old.viewers().contains(v)) send(v, b, level);   // walked into range
            for (UUID v : Set.copyOf(old.viewers())) if (!viewers.contains(v)) restore(v, old.block());   // left / own pack
            old.viewers().retainAll(viewers);
            old.viewers().addAll(viewers);
            return;
        }
        if (old != null) restore(old);
        for (UUID v : viewers) send(v, b, level);
        fakes.put(id, new Fake(b, level, viewers));
    }

    private static void send(UUID viewer, Block b, int level) {
        Player p = Bukkit.getPlayer(viewer);
        if (p == null) return;
        BlockData light = Material.LIGHT.createBlockData(d -> {
            ((Levelled) d).setLevel(level);
            if (b.getType() == Material.WATER) ((Waterlogged) d).setWaterlogged(true);
        });
        p.sendBlockChange(b.getLocation(), light);
    }

    private static void restore(UUID viewer, Block b) {
        Player p = Bukkit.getPlayer(viewer);
        if (p != null && p.getWorld().equals(b.getWorld())) p.sendBlockChange(b.getLocation(), b.getBlockData());
    }

    private static void restore(Fake f) {
        World w = f.block().getWorld();
        for (UUID v : f.viewers()) {
            Player p = Bukkit.getPlayer(v);
            if (p != null && p.getWorld().equals(w)) p.sendBlockChange(f.block().getLocation(), f.block().getBlockData());
        }
    }

    private void clear(UUID id) {
        Fake f = fakes.remove(id);
        if (f != null) restore(f);
    }

    @EventHandler
    void onQuit(PlayerQuitEvent e) {
        clear(e.getPlayer().getUniqueId());
        for (Fake f : fakes.values()) f.viewers().remove(e.getPlayer().getUniqueId());
    }
}
