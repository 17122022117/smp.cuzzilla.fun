package fun.cuzzilla.smp.polish;

import io.papermc.paper.event.entity.EntityKnockbackEvent;
import io.papermc.paper.event.entity.EntityPushedByEntityAttackEvent;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LightningStrike;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.entity.Tameable;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.AreaEffectCloudApplyEvent;
import org.bukkit.event.entity.EntityCombustByEntityEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityTargetEvent;
import org.bukkit.event.entity.PotionSplashEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectTypeCategory;

/**
 * No friendly fire (docs/FRIENDS-BASES-PLAN.md § 2): what a friend did can't hurt you, push you, burn you or poison you:
 * melee and sweeps, projectiles, guns, grenades, wind charges, cars, TNT, crystals, beds and anchors, their tamed animals.
 * The push goes with the damage (a friend must not be able to throw you off a cliff); your own wind charge and TNT still
 * launch you. A trap nobody can be named for (lava, falling blocks, redstone-lit TNT) hurts as ever.
 * <p>
 * Everything is cancelled at LOWEST, before combat tags, cars, seats or trades see a fight in it. The places where our
 * own code hurts or pushes past the events ask {@link #shielded} themselves: Guns, Grenades, SurvivalCars, CarNet.
 */
final class FriendFire implements Listener {
    private final SmpPolish plugin;
    private final Friends friends;
    private final Map<String, Integer> blocked = new LinkedHashMap<>();

    /** A bed or an anchor someone used this tick: its blast has no entity, but it goes off inside that very click. */
    private UUID lastClick;
    private int clickTick = -1;
    /** A mace smash that landed this tick: Wind Burst's own blast, right after it, names nobody. */
    private UUID smasher;
    private Location smashAt;
    private int smashTick = -1;

    FriendFire(SmpPolish plugin, Friends friends) {
        this.plugin = plugin;
        this.friends = friends;
        plugin.testHooks().state("friend-fire", a -> new LinkedHashMap<>(blocked));
        plugin.testHooks().reset("friend-fire", blocked::clear);
    }

    /** Is {@code victim} safe from what {@code by} does? (UUID: a wolf's owner can be offline.) */
    boolean shielded(Entity victim, UUID by) {
        return victim instanceof Player v && by != null && friends.shielded(v.getUniqueId(), by) && friends.on(v.getWorld());
    }

    /** ... counted, and the one doing it is told once why nothing happened. */
    boolean stops(Entity victim, UUID by, String how) {
        if (!shielded(victim, by)) return false;
        blocked.merge(how, 1, Integer::sum);
        Player p = Bukkit.getPlayer(by);
        if (p != null) plugin.hints().offer(p, "friend-fire");
        return true;
    }

    /** Who is behind this entity: the player, the shooter, whoever lit the TNT, the tamer. */
    static UUID behind(Entity e) {
        for (int i = 0; i < 5 && e != null; i++) {                       // (TNT lit by an arrow shot by ...)
            if (e instanceof Player) return e.getUniqueId();
            Entity next;
            if (e instanceof Projectile pr) {
                if (!(pr.getShooter() instanceof Entity s)) return pr.getOwnerUniqueId();
                next = s;
            } else if (e instanceof TNTPrimed t) {
                next = t.getSource();
            } else if (e instanceof AreaEffectCloud c) {
                return c.getOwnerUniqueId();
            } else if (e instanceof LightningStrike l) {                  // Channeling
                next = l.getCausingPlayer();
            } else if (e instanceof Tameable t) {
                return t.isTamed() ? t.getOwnerUniqueId() : null;
            } else {
                return null;
            }
            e = next;
        }
        return null;
    }

    private UUID attacker(EntityDamageEvent e) {
        var src = e.getDamageSource();
        UUID u = behind(src.getCausingEntity());
        if (u == null) u = behind(src.getDirectEntity());
        if (u == null && e instanceof EntityDamageByEntityEvent by) u = behind(by.getDamager());
        if (u == null && e.getCause() == EntityDamageEvent.DamageCause.BLOCK_EXPLOSION) u = clicker();
        return u;
    }

    /** Whose blast that must be, if it names nobody: a bed or an anchor just used, or a mace smash that landed next to it. */
    UUID nameless(Location at) {
        UUID by = clicker();
        if (by == null && smashTick == Bukkit.getCurrentTick() && smashAt.getWorld() == at.getWorld() && smashAt.distanceSquared(at) < 12 * 12) by = smasher;
        return by;
    }

    private UUID clicker() {
        return clickTick == Bukkit.getCurrentTick() ? lastClick : null;
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    void onDamage(EntityDamageEvent e) {
        if (!(e.getEntity() instanceof Player)) return;
        UUID by = attacker(e);
        if (!stops(e.getEntity(), by, e.getCause().name())) return;
        e.setCancelled(true);
        // a wolf already on them lets go
        if (e instanceof EntityDamageByEntityEvent b && b.getDamager() instanceof Mob m && e.getEntity().equals(m.getTarget())) m.setTarget(null);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    void onPush(EntityKnockbackEvent e) {
        if (!(e.getEntity() instanceof Player v)) return;
        UUID by = null;
        if (e instanceof EntityPushedByEntityAttackEvent p) by = behind(p.getPushedBy());
        if (by == null && e.getCause() == EntityKnockbackEvent.Cause.EXPLOSION) by = nameless(v.getLocation());
        if (stops(v, by, "push-" + e.getCause().name())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onSmash(EntityDamageByEntityEvent e) {
        if (e.getDamageSource().getDamageType() != DamageType.MACE_SMASH || !(e.getDamager() instanceof Player p)) return;
        smasher = p.getUniqueId();
        smashAt = p.getLocation();
        smashTick = Bukkit.getCurrentTick();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onUse(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || e.getClickedBlock() == null || e.useInteractedBlock() == Event.Result.DENY) return;
        Material m = e.getClickedBlock().getType();
        if (!Tag.BEDS.isTagged(m) && m != Material.RESPAWN_ANCHOR) return;
        lastClick = e.getPlayer().getUniqueId();
        clickTick = Bukkit.getCurrentTick();
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    void onBurn(EntityCombustByEntityEvent e) {
        if (stops(e.getEntity(), behind(e.getCombuster()), "burn")) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    void onSplash(PotionSplashEvent e) {
        UUID by = behind(e.getPotion());
        if (by == null || !harmful(e.getPotion().getEffects())) return;
        for (LivingEntity v : e.getAffectedEntities()) if (stops(v, by, "potion")) e.setIntensity(v, 0);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    void onCloud(AreaEffectCloudApplyEvent e) {
        UUID by = behind(e.getEntity());
        if (by == null) return;
        List<PotionEffect> effects = new ArrayList<>(e.getEntity().getCustomEffects());
        if (e.getEntity().getBasePotionType() != null) effects.addAll(e.getEntity().getBasePotionType().getPotionEffects());
        if (harmful(effects)) e.getAffectedEntities().removeIf(v -> stops(v, by, "cloud"));
    }

    /** Something bad and nothing good in it: a friend's Turtle Master (slowness + resistance) is meant as help. */
    private static boolean harmful(java.util.Collection<PotionEffect> effects) {
        boolean bad = false, good = false;
        for (PotionEffect pe : effects) {
            bad |= pe.getType().getCategory() == PotionEffectTypeCategory.HARMFUL;
            good |= pe.getType().getCategory() == PotionEffectTypeCategory.BENEFICIAL;
        }
        return bad && !good;
    }

    /** Tamed animals don't go for their owner's friends in the first place. */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    void onTarget(EntityTargetEvent e) {
        if (e.getEntity() instanceof Tameable && shielded(e.getTarget(), behind(e.getEntity()))) e.setCancelled(true);
    }
}
