package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.SpawnSpot;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.inventory.PlayerInventory;

/**
 * Light level overlay (owner 2026-12-10, mod-style pack): while you hold a torch or lantern, every spot within 10 blocks
 * where a monster could spawn gets a small particle only you see: red = any time (dark), yellow = only at night (open
 * sky). Placing torches makes the red go away. Every 10 ticks, at most 300 marks. Season worlds + the test plot (Settings.play).
 */
final class LightOverlay {
    private static final Set<Material> HOLD = Set.of(Material.TORCH, Material.SOUL_TORCH, Material.LANTERN, Material.SOUL_LANTERN,
            Material.REDSTONE_TORCH, Material.COPPER_TORCH);
    private static final Particle.DustOptions RED = new Particle.DustOptions(Color.fromRGB(0xE0, 0x30, 0x30), 0.9f);
    private static final Particle.DustOptions YELLOW = new Particle.DustOptions(Color.fromRGB(0xE8, 0xC8, 0x30), 0.9f);
    private final SmpPolish plugin;
    private final Map<UUID, int[]> last = new HashMap<>();

    LightOverlay(SmpPolish plugin) {
        this.plugin = plugin;
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 20, 10);
        plugin.testHooks().state("light-overlay", a -> {
            Map<String, Object> m = new HashMap<>();
            for (Map.Entry<UUID, int[]> e : last.entrySet()) {
                Player p = Bukkit.getPlayer(e.getKey());
                if (p != null) m.put(p.getName(), Map.of("red", e.getValue()[0], "yellow", e.getValue()[1]));
            }
            return m;
        });
        plugin.testHooks().reset("light-overlay", last::clear);
    }

    static boolean holding(PlayerInventory inv) {
        return HOLD.contains(inv.getItemInMainHand().getType()) || HOLD.contains(inv.getItemInOffHand().getType());
    }

    private void tick() {
        if (!plugin.settings().on("mods.light-overlay.enabled")) return;
        int r = plugin.settings().merged().getInt("mods.light-overlay.radius");
        int max = plugin.settings().merged().getInt("mods.light-overlay.max");
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.getGameMode() == GameMode.SPECTATOR || !plugin.settings().play(p.getWorld()) || !holding(p.getInventory())) {
                last.remove(p.getUniqueId());
                continue;
            }
            int[] n = show(p, r, max);
            last.put(p.getUniqueId(), n);
            if (n[0] > 0) plugin.hints().offer(p, "light-overlay");
        }
    }

    private int[] show(Player p, int r, int max) {
        World w = p.getWorld();
        int px = p.getLocation().getBlockX(), py = p.getLocation().getBlockY(), pz = p.getLocation().getBlockZ();
        int red = 0, yellow = 0;
        for (int dy = -4; dy <= 4; dy++)
            for (int dx = -r; dx <= r; dx++)
                for (int dz = -r; dz <= r; dz++) {
                    if (red + yellow >= max) return new int[] {red, yellow};
                    int x = px + dx, y = py + dy, z = pz + dz;
                    if (y <= w.getMinHeight() || y + 2 >= w.getMaxHeight() || !w.isChunkLoaded(x >> 4, z >> 4)) continue;
                    Block below = w.getBlockAt(x, y - 1, z);
                    if (!spawnable(below)) continue;                                 // cheap first filter
                    Block feet = w.getBlockAt(x, y, z), head = feet.getRelative(BlockFace.UP);
                    SpawnSpot.Mark m = SpawnSpot.mark(below.getBlockData().isFaceSturdy(BlockFace.UP, org.bukkit.block.BlockSupport.FULL),
                            free(feet), free(head), feet.getLightFromBlocks(), feet.getLightFromSky());
                    if (m == SpawnSpot.Mark.NONE) continue;
                    p.spawnParticle(Particle.DUST, x + 0.5, y + 0.08, z + 0.5, 1, 0, 0, 0, 0, m == SpawnSpot.Mark.ALWAYS ? RED : YELLOW);
                    if (m == SpawnSpot.Mark.ALWAYS) red++; else yellow++;
                }
        return new int[] {red, yellow};
    }

    private static boolean free(Block b) {
        // rails (and the rest of the "no spawning inside" tag) are passable, but no mob spawns in them (review MODS-13)
        return b.isPassable() && !b.isLiquid() && b.getType() != Material.POWDER_SNOW
                && !org.bukkit.Tag.PREVENT_MOB_SPAWNING_INSIDE.isTagged(b.getType());
    }

    /** A full block, a top slab or an upside-down stair: mobs stand on all three (glass and leaves: no). */
    private static boolean spawnable(Block b) {
        if (b.getType().isOccluding()) return true;
        return b.getBlockData() instanceof org.bukkit.block.data.type.Slab s ? s.getType() == org.bukkit.block.data.type.Slab.Type.TOP
                : b.getBlockData() instanceof org.bukkit.block.data.type.Stairs st && st.getHalf() == org.bukkit.block.data.Bisected.Half.TOP;
    }
}
