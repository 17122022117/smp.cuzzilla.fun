package fun.cuzzilla.smp.polish;

import io.papermc.paper.event.player.PlayerItemFrameChangeEvent;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.hanging.HangingPlaceEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.MapMeta;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Invisible item frames (QoL batch 4 #20): sneak + right-click a framed item with shears hides the frame (only the
 * item shows); again shows it. One point of wear, the shear sound. A frame that loses its item turns visible again, so
 * no empty invisible frame is ever left on a wall. Breaking one is vanilla (frame + item drop).
 * <p>
 * /image pictures (owner: must not clash): shearing any tile hides or shows every frame of that picture together
 * (ImageMaps knows its maps). Nothing else about the picture changes: the maps, their renderers and animation pushes
 * are tied to the map ids, not to the frames' visibility.
 */
final class Frames implements Listener {
    static final double PICTURE_RANGE = 8;

    private final SmpPolish plugin;
    private volatile Map<String, Object> last = Map.of();

    Frames(SmpPolish plugin) {
        this.plugin = plugin;
        plugin.testHooks().state("frames-last", a -> last);
        plugin.testHooks().reset("frames", () -> last = Map.of());
    }

    private boolean on(org.bukkit.World w) {
        return plugin.settings().on("qol4-server.frames.enabled") && plugin.settings().play(w) && !plugin.museum().here(w);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onShear(PlayerInteractEntityEvent e) {
        if (!(e.getRightClicked() instanceof ItemFrame frame)) return;
        Player p = e.getPlayer();
        ItemStack hand = p.getInventory().getItem(e.getHand());
        if (hand.getType() != Material.SHEARS || !p.isSneaking() || !on(frame.getWorld())) return;
        if (p.getGameMode() == GameMode.ADVENTURE || p.getGameMode() == GameMode.SPECTATOR) return;
        e.setCancelled(true);                              // no rotating the item, no shears put in an empty frame
        if (frame.getItem().isEmpty()) {
            plugin.messenger().send(p, "frames-empty", Messenger.Channel.ACTIONBAR);
            return;
        }
        boolean hide = frame.isVisible();
        List<ItemFrame> set = picture(frame);
        for (ItemFrame f : set) if (!f.getItem().isEmpty()) f.setVisible(!hide);
        if (p.getGameMode() == GameMode.SURVIVAL) p.damageItemStack(e.getHand(), 1);
        frame.getWorld().playSound(frame.getLocation(), Sound.ENTITY_SHEEP_SHEAR, SoundCategory.PLAYERS, 0.8f, 1.2f);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("player", p.getName());
        m.put("hidden", hide);
        m.put("frames", set.size());
        m.put("picture", set.size() > 1 || mapId(frame) >= 0 && !plugin.images().pictureMaps(mapId(frame)).isEmpty());
        last = m;
        plugin.testHooks().log("SMPFRAME", m);
    }

    /** The frame itself, or every frame nearby showing a tile of the same /image picture. */
    private List<ItemFrame> picture(ItemFrame frame) {
        int id = mapId(frame);
        List<Integer> maps = id < 0 || plugin.images() == null ? List.of() : plugin.images().pictureMaps(id);
        if (maps.isEmpty()) return List.of(frame);
        List<ItemFrame> out = new ArrayList<>();
        for (var en : frame.getWorld().getNearbyEntities(frame.getLocation(), PICTURE_RANGE, PICTURE_RANGE, PICTURE_RANGE,
                en -> en instanceof ItemFrame)) {
            ItemFrame f = (ItemFrame) en;
            if (maps.contains(mapId(f))) out.add(f);
        }
        if (!out.contains(frame)) out.add(frame);
        return out;
    }

    static int mapId(ItemFrame f) {
        ItemStack it = f.getItem();
        return it.getType() == Material.FILLED_MAP && it.getItemMeta() instanceof MapMeta mm && mm.hasMapView()
                ? mm.getMapView().getId() : -1;
    }

    // an invisible frame that lost its item turns visible again (taken out by hand, knocked out by a hit or a projectile)
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onChange(PlayerItemFrameChangeEvent e) {
        if (e.getAction() == PlayerItemFrameChangeEvent.ItemFrameChangeAction.REMOVE) showIfEmpty(e.getItemFrame());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onHit(EntityDamageEvent e) {
        if (e.getEntity() instanceof ItemFrame f) showIfEmpty(f);
    }

    private void showIfEmpty(ItemFrame f) {
        if (f.isVisible()) return;
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (f.isValid() && !f.isVisible() && f.getItem().isEmpty()) {
                f.setVisible(true);
                plugin.testHooks().log("SMPFRAME", Map.of("event", "shown-empty"));
            }
        });
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onHang(HangingPlaceEvent e) {
        if (e.getEntity() instanceof ItemFrame && e.getPlayer() != null && on(e.getEntity().getWorld()))
            plugin.hints().offer(e.getPlayer(), "frames");
    }
}
