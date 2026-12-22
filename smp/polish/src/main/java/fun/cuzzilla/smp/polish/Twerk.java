package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.TwerkRules;
import org.bukkit.GameMode;
import org.bukkit.Particle;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerToggleSneakEvent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Twerking crops (owner, batch 2): each sneak-down next to growables (≤ twerk.max-per-second counted) has a
 * twerk.chance to give ONE random growable within twerk.radius one bone-meal step. Free bone meal, but slow.
 * Hint the first time a player sneaks next to something growable.
 */
final class Twerk implements Listener {
    private final SmpPolish plugin;
    private volatile TwerkRules rules;
    private volatile int rulesMax;
    private volatile Map<String, Object> last = Map.of();
    private int counted, grown;

    Twerk(SmpPolish plugin) {
        this.plugin = plugin;
        plugin.testHooks().state("twerk", a -> {
            Map<String, Object> m = new LinkedHashMap<>(last);
            m.put("counted", counted);
            m.put("grown", grown);
            return m;
        });
        plugin.testHooks().reset("twerk", () -> { counted = 0; grown = 0; last = Map.of(); rules = null; });
    }

    private TwerkRules rules() {
        int max = Math.max(1, plugin.settings().merged().getInt("twerk.max-per-second"));
        if (rules == null || rulesMax != max) { rules = new TwerkRules(max); rulesMax = max; }
        return rules;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onSneak(PlayerToggleSneakEvent e) {
        if (!e.isSneaking()) return;
        Player p = e.getPlayer();
        if (!plugin.settings().on("twerk.enabled") || !plugin.settings().play(p.getWorld()) || plugin.museum().here(p.getWorld())) return;
        if (p.getGameMode() == GameMode.SPECTATOR) return;
        int r = Math.max(1, plugin.settings().merged().getInt("twerk.radius"));
        Block c = p.getLocation().getBlock();
        List<Block> near = new ArrayList<>();
        for (int dx = -r; dx <= r; dx++)
            for (int dy = -1; dy <= 2; dy++)
                for (int dz = -r; dz <= r; dz++) {
                    Block b = c.getRelative(dx, dy, dz);
                    if (TwerkRules.growable(b.getType().getKey().getKey())) near.add(b);
                }
        if (near.isEmpty()) return;
        plugin.hints().offer(p, "twerk");
        if (!rules().count(p.getUniqueId(), plugin.clock().millis())) return;
        counted++;
        double chance = plugin.settings().merged().getDouble("twerk.chance");
        if (ThreadLocalRandom.current().nextDouble() >= chance) return;
        // try candidates in random order: a fully grown one can't take bone meal, then the next one gets it
        java.util.Collections.shuffle(near);
        for (Block b : near) {
            String before = b.getBlockData().getAsString();
            if (b.applyBoneMeal(BlockFace.UP)) {
                grown++;
                b.getWorld().spawnParticle(Particle.HAPPY_VILLAGER, b.getLocation().add(0.5, 0.5, 0.5), 6, 0.3, 0.3, 0.3);
                Map<String, Object> l = new LinkedHashMap<>();
                l.put("player", p.getName());
                l.put("x", b.getX()); l.put("y", b.getY()); l.put("z", b.getZ());
                l.put("before", before);
                l.put("after", b.getBlockData().getAsString());
                last = l;
                plugin.testHooks().log("SMPTWERK", l);
                return;
            }
        }
    }

    @EventHandler void onQuit(PlayerQuitEvent e) {
        if (rules != null) rules.forget(e.getPlayer().getUniqueId());
    }
}
