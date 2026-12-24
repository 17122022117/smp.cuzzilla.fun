package fun.cuzzilla.smp.polish;

import org.bukkit.entity.Player;

/**
 * QoL batch 4 (docs/QOL4-PLAN.md § 21, § 9): tweaks that live entirely in our client, switched on per player over
 * smp:qol (a FEATURES bit), so the config can turn them off and the museum never has them.
 * <ul>
 *   <li>faster ladders: climbing up and down a ladder is about 1.5x vanilla's speed while not sneaking (sneaking holds
 *       you like vanilla). Still far inside the server's movement checks (vanilla's "moved too quickly" is about
 *       10 blocks per packet; a fast climb is under 0.25).</li>
 *   <li>pickup feed: "+12 Cobblestone" at the right edge for what you pick up (SMP Settings → HUD turns it off).</li>
 *   <li>mouse tweaks: scrolling over a stack and shift-dragging, made of plain vanilla clicks, so the server checks every
 *       move like any other click.</li>
 * </ul>
 */
final class ClientTweaks {
    private final SmpPolish plugin;

    ClientTweaks(SmpPolish plugin) {
        this.plugin = plugin;
        plugin.qolNet().addFeatures(p -> (on(p, "ladders") ? QolNet.F_LADDER : 0) | (on(p, "mouse-tweaks") ? QolNet.F_MOUSE : 0)
                | (on(p, "pickup-feed") ? QolNet.F_FEED : 0));
        plugin.getServer().getPluginManager().registerEvents(new org.bukkit.event.Listener() {
            @org.bukkit.event.EventHandler(priority = org.bukkit.event.EventPriority.MONITOR, ignoreCancelled = true)
            void onPickup(org.bukkit.event.entity.EntityPickupItemEvent e) {   // #11's one-time hint, on a first pickup
                if (e.getEntity() instanceof Player p && on(p, "pickup-feed")) plugin.hints().offer(p, "pickup-feed");
            }
        }, plugin);
    }

    private boolean on(Player p, String feature) {
        return plugin.settings().on("qol4-client." + feature + ".enabled") && plugin.settings().play(p.getWorld())
                && (plugin.museum() == null || !plugin.museum().here(p.getWorld()));
    }
}
