package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.DurabilityWarn;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerItemDamageEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;

/**
 * Durability warning (owner 2026-12-10, mod-style pack): a tool or armour piece says so on the action bar at ~10 % of its
 * uses left and again at 3 left (with a soft bell), so it can be repaired before it breaks. Every world: a warning is
 * never a gameplay change.
 */
final class DurabilityWarning implements Listener {
    private final SmpPolish plugin;

    DurabilityWarning(SmpPolish plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onDamage(PlayerItemDamageEvent e) {
        if (!plugin.settings().on("mods.durability-warning.enabled")) return;
        ItemStack it = e.getItem();
        if (!(it.getItemMeta() instanceof Damageable d)) return;
        int max = d.hasMaxDamage() ? d.getMaxDamage() : it.getType().getMaxDurability();
        int before = d.getDamage(), after = before + e.getDamage();
        int level = DurabilityWarn.crossed(max, before, after);
        if (level < 0 || after >= max) return;                            // breaking right now: vanilla says it
        Player p = e.getPlayer();
        int left = max - after;
        // the item's own name, unstyled (its name component carries vanilla's white/italic, not brand colours)
        Component name = it.getItemMeta().hasCustomName()
                ? Component.text(net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(it.getItemMeta().customName()))
                : Component.translatable(it.translationKey());
        plugin.messenger().send(p, "durability-low", Messenger.Channel.ACTIONBAR,
                Placeholder.component("item", name), Placeholder.unparsed("n", Integer.toString(left)));
        p.playSound(p, Sound.BLOCK_NOTE_BLOCK_BELL, level <= 3 ? 0.7f : 0.4f, level <= 3 ? 0.6f : 0.9f);
        plugin.testHooks().log("SMPDURABILITY", Map.of("player", p.getName(), "item", it.getType().getKey().getKey(), "left", left));
    }
}
