package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.HorseMath;
import java.util.HashMap;
import java.util.Map;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.AbstractHorse;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Llama;
import org.bukkit.entity.Player;

/**
 * Horse stats (owner 2026-12-10, mod-style pack): looking at a horse, donkey, mule, llama, camel or skeleton/zombie
 * horse within 8 blocks shows its speed (blocks/s), jump height (blocks), health and owner on the action bar, so good
 * ones can be picked and bred. Checked every 10 ticks per player; nothing while a menu is open.
 */
final class HorseStats {
    private final SmpPolish plugin;
    private final Map<String, String> last = new HashMap<>();          // player name → last stats shown (tests)
    private final Map<String, Long> sentAt = new HashMap<>();          // player name → when the readout was last sent

    HorseStats(SmpPolish plugin) {
        this.plugin = plugin;
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 20, 10);
        plugin.testHooks().state("horse-stats", a -> Map.copyOf(last));
        plugin.testHooks().reset("horse-stats", () -> { last.clear(); sentAt.clear(); });
    }

    private void tick() {
        if (!plugin.settings().on("mods.horse-stats.enabled")) return;
        int range = plugin.settings().merged().getInt("mods.horse-stats.range");
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.getGameMode() == GameMode.SPECTATOR || !plugin.settings().play(p.getWorld())) continue;
            if (p.getOpenInventory().getTopInventory().getType() != org.bukkit.event.inventory.InventoryType.CRAFTING) continue;
            Entity t = p.getTargetEntity(range, false);
            if (!(t instanceof AbstractHorse h) || p.getVehicle() == h) continue;
            show(p, h);
        }
    }

    private static double attr(AbstractHorse h, Attribute a) {
        AttributeInstance i = h.getAttribute(a);
        return i == null ? 0 : i.getValue();
    }

    private void show(Player p, AbstractHorse h) {
        String speed = HorseMath.one(HorseMath.blocksPerSecond(attr(h, Attribute.MOVEMENT_SPEED)));
        String jump = HorseMath.one(HorseMath.jumpHeight(attr(h, Attribute.JUMP_STRENGTH)));
        String hearts = HorseMath.one(attr(h, Attribute.MAX_HEALTH) / 2.0);
        String extra = h instanceof Llama l ? " · carries " + (3 * l.getStrength()) + " stacks"
                : h.isTamed() && h.getOwner() != null && h.getOwner().getName() != null ? " · " + h.getOwner().getName() + "'s"
                : h.isTamed() ? "" : " · wild";
        // only on a change or every 2 s (the action bar holds ~3 s), and never over a fresh one-time hint (review MODS-11)
        String now = speed + "|" + jump + "|" + hearts + "|" + extra;
        long t = plugin.clock().millis();
        if (plugin.hints().holdsActionBar(p)) return;
        if (now.equals(last.get(p.getName())) && t - sentAt.getOrDefault(p.getName(), 0L) < 2000) return;
        sentAt.put(p.getName(), t);
        plugin.messenger().send(p, "horse-stats", Messenger.Channel.ACTIONBAR,
                Placeholder.unparsed("speed", speed), Placeholder.unparsed("jump", jump),
                Placeholder.unparsed("hearts", hearts), Placeholder.unparsed("extra", extra));
        last.put(p.getName(), now);
    }
}
