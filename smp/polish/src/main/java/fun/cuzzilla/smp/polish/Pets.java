package fun.cuzzilla.smp.polish;

import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Tameable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.AreaEffectCloudApplyEvent;
import org.bukkit.event.entity.EntityCombustByEntityEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.PotionSplashEvent;
import org.bukkit.potion.PotionEffect;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Pet protection (QoL batch 4 #17): a tamed animal's own owner can't hurt it by accident: melee, sweeps, arrows and
 * other projectiles, guns and grenades, TNT they lit, harmful potions they threw, fire they set. A sneak-attack still
 * hurts (deliberate). Anyone else's damage stays vanilla. The owner line in the look-at panel is LookInfo's.
 */
final class Pets implements Listener {
    private final SmpPolish plugin;
    private volatile Map<String, Object> last = Map.of();
    private volatile int blocked;

    Pets(SmpPolish plugin) {
        this.plugin = plugin;
        plugin.testHooks().state("pets", a -> Map.of("blocked", blocked, "last", last));
        plugin.testHooks().reset("pets", () -> { blocked = 0; last = Map.of(); });
    }

    /** The owner hurting their own pet without sneaking: that hit is refused. */
    private boolean shielded(Entity victim, Entity cause) {
        if (!(victim instanceof Tameable t) || !t.isTamed() || t.getOwnerUniqueId() == null) return false;
        if (!(cause instanceof Player owner) || !owner.getUniqueId().equals(t.getOwnerUniqueId()) || owner.isSneaking()) return false;
        return plugin.settings().on("qol4-server.pets.enabled") && plugin.settings().play(victim.getWorld())
                && !plugin.museum().here(victim.getWorld());
    }

    private void blocked(Player owner, Entity pet, String how) {
        blocked++;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("owner", owner.getName());
        m.put("pet", pet.getType().getKey().getKey());
        m.put("how", how);
        last = m;
        plugin.testHooks().log("SMPPET", m);
        plugin.hints().offer(owner, "pets");
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onDamage(EntityDamageByEntityEvent e) {
        Entity cause = e.getDamageSource().getCausingEntity();
        if (cause == null) cause = e.getDamager();
        if (!shielded(e.getEntity(), cause)) return;
        e.setCancelled(true);
        blocked((Player) cause, e.getEntity(), e.getCause().name());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onCombust(EntityCombustByEntityEvent e) {
        Entity cause = e.getCombuster();
        if (cause instanceof org.bukkit.entity.Projectile pr && pr.getShooter() instanceof Entity s) cause = s;
        if (shielded(e.getEntity(), cause)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onSplash(PotionSplashEvent e) {
        if (!(e.getPotion().getShooter() instanceof Player p) || !harmful(e.getPotion().getEffects())) return;
        for (LivingEntity v : e.getAffectedEntities())
            if (shielded(v, p)) { e.setIntensity(v, 0); blocked(p, v, "POTION"); }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onCloud(AreaEffectCloudApplyEvent e) {
        if (!(e.getEntity().getSource() instanceof Player p)) return;
        var effects = new java.util.ArrayList<>(e.getEntity().getCustomEffects());
        if (e.getEntity().getBasePotionType() != null) effects.addAll(e.getEntity().getBasePotionType().getPotionEffects());
        if (!harmful(effects)) return;
        e.getAffectedEntities().removeIf(v -> shielded(v, p));
    }

    private static boolean harmful(java.util.Collection<PotionEffect> effects) {
        for (PotionEffect pe : effects)
            if (pe.getType().getCategory() == org.bukkit.potion.PotionEffectTypeCategory.HARMFUL) return true;
        return false;
    }
}
