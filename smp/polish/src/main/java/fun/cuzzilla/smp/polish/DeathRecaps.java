package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.DeathRecap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Death recap (QoL batch 4 #16): who or what killed you, and a damage breakdown of the last 20 s, in chat right after
 * the grave line (Graves sends that 5 ticks after the respawn; this goes at 6). Memory only. The headline's hover shows
 * the timeline; the weapon's hover is the item itself. Not on the side servers (they have their own screens).
 */
final class DeathRecaps implements Listener {
    private final SmpPolish plugin;
    private final Map<UUID, List<DeathRecap.Hit>> hits = new HashMap<>();
    private final Map<UUID, ItemStack> lastWeapon = new HashMap<>();       // per victim: the weapon of the latest living hit
    private final Map<UUID, Runnable> pending = new HashMap<>();
    private volatile Map<String, Object> last = Map.of();

    DeathRecaps(SmpPolish plugin) {
        this.plugin = plugin;
        plugin.testHooks().state("death-recap", a -> last);
        plugin.testHooks().reset("death-recap", () -> { hits.clear(); lastWeapon.clear(); pending.clear(); last = Map.of(); });
    }

    private boolean on(Player p) {
        return plugin.settings().on("qol4-server.death-recap.enabled") && plugin.settings().play(p.getWorld())
                && !plugin.museum().here(p.getWorld()) && !plugin.sideServer();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onDamage(EntityDamageEvent e) {
        if (!(e.getEntity() instanceof Player p) || !on(p)) return;
        double amount = Math.min(e.getFinalDamage(), p.getHealth() + p.getAbsorptionAmount());
        if (amount <= 0) return;
        long now = plugin.clock().millis();
        Entity cause = e.getDamageSource().getCausingEntity();
        Entity direct = e.getDamageSource().getDirectEntity();
        String source;
        boolean living, self = false;
        ItemStack weapon = null;
        if (cause != null) {
            self = cause.getUniqueId().equals(p.getUniqueId());
            source = self ? "yourself" : cause.getName();
            living = cause instanceof LivingEntity;
            if (cause instanceof LivingEntity le && le.getEquipment() != null) {
                ItemStack h = le.getEquipment().getItemInMainHand();
                if ((h == null || h.isEmpty()) && direct instanceof Projectile) h = le.getEquipment().getItemInOffHand();
                if (h != null && !h.isEmpty()) weapon = h.clone();
            }
            if (!living) living = true;                      // a thing someone set off still counts as a killer
        } else {
            source = causeName(e);
            living = false;
        }
        List<DeathRecap.Hit> l = hits.computeIfAbsent(p.getUniqueId(), u -> new ArrayList<>());
        DeathRecap.trim(l, now);
        l.add(new DeathRecap.Hit(now, source, living, self, weapon == null ? null : itemName(weapon), amount));
        if (l.size() > 200) l.remove(0);
        if (living && !self) {
            if (weapon != null) lastWeapon.put(p.getUniqueId(), weapon);
            else lastWeapon.remove(p.getUniqueId());
        }
    }

    private static String causeName(EntityDamageEvent e) {
        String k = e.getDamageSource().getDamageType().getKey().getKey();
        return switch (k) {
            case "out_of_world" -> "the void";
            case "in_fire", "on_fire", "campfire" -> "fire";
            case "hot_floor" -> "magma";
            case "drown" -> "drowning";
            case "starve" -> "hunger";
            case "in_wall" -> "suffocation";
            case "generic_kill" -> "/kill";
            case "fly_into_wall" -> "a wall";
            case "sweet_berry_bush" -> "berry bush";
            case "freeze" -> "the cold";
            case "lightning_bolt" -> "lightning";
            case "fall", "lava", "cactus", "magic", "wither", "poison", "generic", "explosion" -> k;
            default -> k.replace('_', ' ').toLowerCase(Locale.ROOT);
        };
    }

    /** English name for the recap text: the custom name if it has one, else the item type ("Diamond Sword"). */
    static String itemName(ItemStack it) {
        if (it.hasData(io.papermc.paper.datacomponent.DataComponentTypes.CUSTOM_NAME)) {
            String n = PlainTextComponentSerializer.plainText().serialize(it.getData(io.papermc.paper.datacomponent.DataComponentTypes.CUSTOM_NAME));
            if (!n.isBlank()) return n.length() > 32 ? n.substring(0, 32) + "…" : n;
        }
        return words(it.getType().getKey().getKey());
    }

    /** "diamond_sword" → "Diamond Sword". */
    static String words(String key) {
        StringBuilder b = new StringBuilder();
        for (String w : key.split("_")) {
            if (w.isEmpty()) continue;
            if (!b.isEmpty()) b.append(' ');
            b.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
        }
        return b.toString();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onDeath(PlayerDeathEvent e) {
        Player p = e.getEntity();
        List<DeathRecap.Hit> l = hits.remove(p.getUniqueId());
        ItemStack weapon = lastWeapon.remove(p.getUniqueId());
        if (!on(p) || l == null || l.isEmpty()) return;
        DeathRecap.Recap r = DeathRecap.build(l, plugin.clock().millis());
        if (r.parts().isEmpty()) return;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("player", p.getName());
        m.put("how", r.how());
        m.put("killer", r.killer());
        m.put("weapon", r.weapon());
        m.put("parts", r.parts().stream().map(DeathRecap::part).toList());
        m.put("more", r.moreSources());
        m.put("timeline", r.timeline());
        last = m;
        plugin.testHooks().log("SMPRECAP", m);
        pending.put(p.getUniqueId(), () -> send(p, r, weapon));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onRespawn(PlayerRespawnEvent e) {
        Runnable r = pending.remove(e.getPlayer().getUniqueId());
        if (r != null) Bukkit.getScheduler().runTaskLater(plugin, () -> { if (e.getPlayer().isOnline()) r.run(); }, 6);
    }

    @EventHandler
    void onQuit(PlayerQuitEvent e) {
        UUID u = e.getPlayer().getUniqueId();
        hits.remove(u);
        lastWeapon.remove(u);
        // pending stays: a player who quits on the death screen still gets the recap when they respawn after joining
    }

    private void send(Player p, DeathRecap.Recap r, ItemStack weapon) {
        String key = "recap-" + r.how() + (r.weapon() != null && !r.how().equals("died") ? "-with" : "");
        Component weaponC = Component.text(r.weapon() == null ? "" : r.weapon(), Brand.GLOW);
        if (weapon != null && r.weapon() != null && r.weapon().equals(itemName(weapon))) weaponC = weaponC.hoverEvent(weapon.asHoverEvent());
        Component head = plugin.messenger().render(key, Messenger.Channel.CHAT,
                Placeholder.unparsed("killer", r.killer() == null ? "" : r.killer()), Placeholder.component("weapon", weaponC));
        if (head == null) return;
        Component tl = Component.text("last 20 s:", Brand.IRON);
        for (String s : r.timeline()) tl = tl.appendNewline().append(Component.text(s, Brand.TEXT));
        head = head.hoverEvent(HoverEvent.showText(tl));
        String parts = String.join(" · ", r.parts().stream().map(DeathRecap::part).toList())
                + (r.moreSources() > 0 ? " · +" + r.moreSources() + " more" : "");
        Component body = plugin.messenger().render("recap-parts", Messenger.Channel.CHAT, Placeholder.unparsed("parts", parts));
        deliver(p, key, head);
        if (body != null) deliver(p, "recap-parts", body);
        plugin.hints().offer(p, "death-recap");
    }

    private void deliver(Player p, String key, Component c) {
        p.sendMessage(c);
        if (plugin.testHooks().active()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("to", p.getName());
            m.put("key", key);
            m.put("channel", "CHAT");
            m.put("plain", PlainTextComponentSerializer.plainText().serialize(c));
            m.put("mm", MiniMessage.miniMessage().serialize(c));
            plugin.testHooks().log("SMPMSG", m);
        }
    }
}
