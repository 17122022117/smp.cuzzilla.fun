package fun.cuzzilla.smp.polish;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.HashMap;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.FireworkEffect;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.EnderCrystal;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Firework;
import org.bukkit.entity.LightningStrike;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.entity.Trident;
import org.bukkit.entity.WindCharge;
import org.bukkit.entity.Wolf;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityCombustEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPotionEffectEvent;
import org.bukkit.event.player.PlayerVelocityEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.FireworkMeta;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;

/**
 * Test mode only (TestHooks): one player hits another in every way the game knows, through the game's own code (the real
 * attack, a real arrow, a real blast), and what reached the victim is written down at MONITOR.
 * {@code state friend-hit <how> <by> <victim> [x]}, {@code state friend-took <victim>} (and forgets it).
 */
final class FriendBot implements Listener {
    private final SmpPolish plugin;
    private final Map<UUID, Map<String, Double>> took = new HashMap<>();

    FriendBot(SmpPolish plugin) {
        this.plugin = plugin;
        Bukkit.getPluginManager().registerEvents(this, plugin);
        plugin.testHooks().state("friend-hit", a -> {
            String[] v = a.trim().split("\\s+");
            Player by = Bukkit.getPlayerExact(v[1]);
            LivingEntity to = victim(v[2]);
            if (!(to instanceof Player)) watched.add(to.getUniqueId());
            to.setNoDamageTicks(0);
            to.setFireTicks(0);                                   // (the last hit's fire is not this one's)
            took.remove(to.getUniqueId());
            Vector still = to.getVelocity();
            hit(v[0], by, to, v.length > 3 ? Integer.parseInt(v[3]) : 0);
            // (an animal's push by a grenade or a car has no event: it is set on it in this very call)
            if (!(to instanceof Player) && to.getVelocity().subtract(still).length() > 0.05) note(to, "velocity", to.getVelocity().subtract(still).length());
            return Map.of("ok", true);
        });
        plugin.testHooks().state("friends-sneak", a -> {
            String[] v = a.trim().split("\\s+");
            Bukkit.getPlayerExact(v[0]).setSneaking(v[1].equals("on"));
            return Map.of("ok", true);
        });
        plugin.testHooks().state("friend-took", a -> {
            LivingEntity p = victim(a.trim());
            Map<String, Double> m = took.remove(p.getUniqueId());
            Map<String, Object> out = new LinkedHashMap<>(m == null ? Map.of() : new TreeMap<>(m));
            out.put("shield-down", p instanceof Player pl && pl.hasCooldown(Material.SHIELD) ? 1 : 0);
            return out;
        });
        // `state pet-wolf <owner> <next to whom> [go]`: a wolf of theirs; "go": after them a quarter second later. `state pet-target <wolf>`: whom it is after now
        plugin.testHooks().state("pet-wolf", a -> {
            String[] v = a.trim().split("\\s+");
            LivingEntity by = victim(v[0]), to = victim(v[1]);
            if (!(to instanceof Player)) watched.add(to.getUniqueId());
            Wolf wolf = to.getWorld().spawn(to.getLocation().add(0.8, 0, 0), Wolf.class, x -> x.setOwner((Player) by));
            // (not at once: a new wolf first goes for whom its owner hit last, however long ago, and drops that one again)
            if (v.length > 2) Bukkit.getScheduler().runTaskLater(plugin, () -> wolf.setTarget(to), 5);
            return Map.of("id", wolf.getUniqueId().toString());
        });
        plugin.testHooks().state("pet-target", a -> {
            LivingEntity t = ((Wolf) victim(a.trim())).getTarget();
            return Map.of("target", t == null ? "" : t instanceof Player p ? p.getName() : t.getUniqueId().toString());
        });
        // `state car-hit <how> <by> <car> [their car]`: what somebody can do to a car (bases: an outsider to one that stands there)
        plugin.testHooks().state("car-hit", a -> {
            String[] v = a.trim().split("\\s+");
            Player by = Bukkit.getPlayerExact(v[1]);
            CarNet.Body c = car(Integer.parseInt(v[2]));
            Location at = new Location(c.world, c.at.px, c.at.py + 0.5, c.at.pz + 2.5);
            switch (v[0]) {
                case "punch" -> {
                    by.getInventory().setItemInMainHand(new ItemStack(Material.IRON_SWORD));
                    Bukkit.getScheduler().runTaskLater(plugin, () -> plugin.cars().punched(c, by), 15);     // (the swing charged, the sword counted)
                }
                case "frag" -> plugin.grenades().blast(by, at, 5, 6, 0.5);
                case "tnt" -> c.world.spawn(at, TNTPrimed.class, t -> {
                    t.setSource(by);
                    t.setFuseTicks(1);
                });
                case "creeper" -> c.world.spawn(at, org.bukkit.entity.Creeper.class).explode();
                case "crash" -> {
                    CarNet.Body mine = car(Integer.parseInt(v[3]));
                    Player was = mine.riders[0];
                    mine.riders[0] = by;
                    try {
                        plugin.cars().crash(mine, c, 25 * c.spec.mass, 25);
                    } finally {
                        mine.riders[0] = was;
                    }
                }
                case "wall" -> plugin.cars().impact(c, 25, new Vector(1, 0, 0));
                case "trunk" -> plugin.cars().menus().trunk(by, plugin.cars().live().stream().filter(l -> l.b == c).findFirst().orElseThrow());
                default -> throw new IllegalArgumentException(v[0]);
            }
            return Map.of("ok", true);
        });
    }

    private final java.util.Set<UUID> watched = new java.util.HashSet<>();

    /** A player by name, anything else that lives by its uuid. */
    private static LivingEntity victim(String who) {
        return who.length() == 36 ? (LivingEntity) Bukkit.getEntity(UUID.fromString(who)) : Bukkit.getPlayerExact(who);
    }

    private void note(Entity p, String what, double n) {
        if (p instanceof Player || watched.contains(p.getUniqueId())) took.computeIfAbsent(p.getUniqueId(), u -> new HashMap<>()).merge(what, n, Double::sum);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onDamage(EntityDamageEvent e) { note(e.getEntity(), "damage", e.getFinalDamage()); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onPush(io.papermc.paper.event.entity.EntityKnockbackEvent e) {
        if (e.getKnockback().lengthSquared() > 1e-6) note(e.getEntity(), "push", e.getKnockback().length());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onVelocity(PlayerVelocityEvent e) {
        if (e.getVelocity().length() > 0.12) note(e.getPlayer(), "velocity", e.getVelocity().length());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onTempt(org.bukkit.event.entity.EntityTargetEvent e) {
        if (e.getReason() == org.bukkit.event.entity.EntityTargetEvent.TargetReason.TEMPT) note(e.getEntity(), "tempted", 1);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onShip(org.bukkit.event.vehicle.VehicleEnterEvent e) { note(e.getEntered(), "shipped", 1); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onBurn(EntityCombustEvent e) {                             // ("burn-fire": a fire block it stands in, not somebody's blow)
        boolean block = e instanceof org.bukkit.event.entity.EntityCombustByBlockEvent;
        org.bukkit.block.Block by = block ? ((org.bukkit.event.entity.EntityCombustByBlockEvent) e).getCombuster() : null;
        note(e.getEntity(), !block ? "burn" : "burn-" + (by == null ? "block" : by.getType().getKey().getKey()), e.getDuration());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onEffect(EntityPotionEffectEvent e) {
        if (e.getNewEffect() != null) note(e.getEntity(), "effect-" + e.getNewEffect().getType().getKey().getKey(), 1);
    }

    private static ItemStack item(Material m, Enchantment en, int level) {
        ItemStack it = new ItemStack(m);
        if (en != null) it.addUnsafeEnchantment(en, level);
        return it;
    }

    private <T extends Projectile> T shoot(Class<T> type, Player by, LivingEntity to) {
        Location mid = to.getLocation().add(0, 1, 0);
        Vector dir = mid.toVector().subtract(by.getEyeLocation().toVector()).normalize();
        Location from = mid.clone().subtract(dir.clone().multiply(1.5));
        return to.getWorld().spawn(from, type, p -> {
            p.setShooter(by);
            p.setVelocity(dir.clone().multiply(1.2));
        });
    }

    private static final List<PotionEffect> BAD = List.of(new PotionEffect(PotionEffectType.POISON, 100, 0),
            new PotionEffect(PotionEffectType.INSTANT_DAMAGE, 1, 0)),
            MIXED = List.of(new PotionEffect(PotionEffectType.SLOWNESS, 100, 3), new PotionEffect(PotionEffectType.RESISTANCE, 100, 2));

    private void hit(String how, Player by, LivingEntity to, int car) {
        World w = to.getWorld();
        Location at = to.getLocation(), near = at.clone().add(0.8, 0, 0);
        switch (how) {
            case "melee" -> {
                by.getInventory().setItemInMainHand(item(Material.IRON_SWORD, Enchantment.FIRE_ASPECT, 1));
                by.attack(to);
            }
            case "sweep" -> to.damage(2, DamageSource.builder(DamageType.PLAYER_ATTACK).withCausingEntity(by).withDirectEntity(by).build());
            case "axe-on-shield" -> {
                ((Player) to).getInventory().setItemInOffHand(new ItemStack(Material.SHIELD));
                ((Player) to).setCooldown(Material.SHIELD, 0);
                to.startUsingItem(EquipmentSlot.OFF_HAND);
                by.getInventory().setItemInMainHand(new ItemStack(Material.IRON_AXE));
                Bukkit.getScheduler().runTaskLater(plugin, () -> by.attack(to), 10);
            }
            case "mace" -> {
                ItemStack m = item(Material.MACE, Enchantment.WIND_BURST, 1);
                by.getInventory().setItemInMainHand(m);
                by.setFallDistance(3);
                by.attack(to);
            }
            case "mace-beside" -> {                                 // the smash lands on something else, right next to them
                by.getInventory().setItemInMainHand(item(Material.MACE, Enchantment.WIND_BURST, 1));
                by.setFallDistance(3);
                LivingEntity husk = w.spawn(near, org.bukkit.entity.Husk.class, h -> h.setAI(false));
                by.attack(husk);
                husk.remove();
            }
            case "arrow" -> shoot(Arrow.class, by, to).setFireTicks(200);
            case "trident" -> shoot(Trident.class, by, to);
            case "rod" -> {
                by.getInventory().setItemInMainHand(new ItemStack(Material.FISHING_ROD));   // (without one the hook is gone next tick)
                org.bukkit.entity.FishHook h = by.launchProjectile(org.bukkit.entity.FishHook.class);
                h.teleport(at.clone().add(-1.5, 1, 0));
                h.setVelocity(new Vector(1, 0, 0));
            }
            case "wind" -> shoot(WindCharge.class, by, to);
            case "wind-feet" -> w.spawn(near.clone().add(0, 1, 0), WindCharge.class, c -> {
                c.setShooter(by);
                c.setVelocity(new Vector(0, -1.2, 0));
            });
            case "firework" -> w.spawn(at.clone().add(0, 1, 0), Firework.class, f -> {
                FireworkMeta m = f.getFireworkMeta();
                m.addEffect(FireworkEffect.builder().withColor(Color.RED).build());
                f.setFireworkMeta(m);
                f.setShooter(by);
            }).detonate();
            case "splash", "splash-mixed" -> {
                ItemStack it = new ItemStack(Material.SPLASH_POTION);
                PotionMeta m = (PotionMeta) it.getItemMeta();
                (how.equals("splash") ? BAD : MIXED).forEach(e -> m.addCustomEffect(e, true));
                it.setItemMeta(m);
                shoot(org.bukkit.entity.SplashPotion.class, by, to).setItem(it);
            }
            case "cloud" -> w.spawn(at, AreaEffectCloud.class, c -> {
                c.setSource(by);
                c.setOwnerUniqueId(by.getUniqueId());
                c.setRadius(2);
                c.setWaitTime(0);
                c.setDuration(20);
                BAD.forEach(e -> c.addCustomEffect(e, true));
            });
            case "tnt" -> w.spawn(near, TNTPrimed.class, t -> {
                t.setSource(by);
                t.setFuseTicks(1);
            });
            case "tnt-nobody" -> w.spawn(near, TNTPrimed.class, t -> t.setFuseTicks(1));
            case "crystal" -> by.attack(w.spawn(near, EnderCrystal.class));
            case "crystal-arrow" -> {
                w.spawn(near, EnderCrystal.class);
                w.spawn(near.clone().add(0, 4, 0), Arrow.class, x -> {
                    x.setShooter(by);
                    x.setVelocity(new Vector(0, -1, 0));            // (at 2 a step begins inside the crystal and misses it)
                });
            }
            case "lightning" -> {
                LightningStrike l = w.strikeLightning(at);
                l.setCausingPlayer(by);
            }
            case "arrow-wolf" -> {                                  // an arrow says who its shooter's wolves go for, even where it does no harm
                shoot(Arrow.class, by, to);
                Wolf wolf = w.spawn(near, Wolf.class, x -> x.setOwner(by));
                Bukkit.getScheduler().runTaskLater(plugin, () -> {
                    if (to.equals(wolf.getTarget())) note(to, "targeted", 1);
                    wolf.remove();
                }, 40);
            }
            case "wolf" -> {
                Wolf wolf = w.spawn(near, Wolf.class, x -> x.setOwner(by));
                by.getInventory().setItemInMainHand(null);
                by.attack(to);                                      // (what sends a wolf after somebody)
                Bukkit.getScheduler().runTaskLater(plugin, () -> {
                    if (to.equals(wolf.getTarget())) note(to, "targeted", 1);
                    to.setNoDamageTicks(0);
                    wolf.attack(to);
                    wolf.remove();
                }, 40);
            }
            case "rocket", "frag" -> plugin.grenades().blast(by, near.add(0, 0.5, 0), 5, 6, 0.5);
            case "flash" -> plugin.grenades().flash(by, to.getEyeLocation().add(to.getEyeLocation().getDirection().multiply(2)),
                    plugin.settings().merged().getConfigurationSection("guns.grenades.flash"));
            case "ram" -> plugin.cars().ram(car(car), to, by, new Vector(14, 0, 0));
            case "crash" -> {                                       // by drives `car`; the victim sits in the other one
                CarNet.Body mine = car(car), theirs = null;
                for (SurvivalCars.Live l : plugin.cars().live()) if (l.b != mine) theirs = l.b;
                Player a = mine.riders[0], b = theirs.riders[0];
                mine.riders[0] = by;
                theirs.riders[0] = (Player) to;
                try {
                    plugin.cars().crash(mine, theirs, 25 * theirs.spec.mass, 25);
                } finally {
                    mine.riders[0] = a;
                    theirs.riders[0] = b;
                }
            }
            case "pierce" -> shoot(Arrow.class, by, to).setPierceLevel(3);
            case "punch" -> {
                by.getInventory().setItemInMainHand(null);
                by.attack(to);
            }
            case "watch" -> { }                                      // (only from now on: what gets to it is written down)
            case "boat" -> w.spawn(at, org.bukkit.entity.boat.OakBoat.class, b -> BaseSpots.by(b, by));
            case "lava" -> to.damage(2, DamageSource.builder(DamageType.LAVA).build());
            case "falling-block" -> to.damage(2, DamageSource.builder(DamageType.FALLING_ANVIL).build());
            default -> throw new IllegalArgumentException(how);
        }
    }

    private CarNet.Body car(int id) {
        for (SurvivalCars.Live l : plugin.cars().live()) if (l.e.id == id) return l.b;
        throw new IllegalArgumentException("no car " + id);
    }
}
