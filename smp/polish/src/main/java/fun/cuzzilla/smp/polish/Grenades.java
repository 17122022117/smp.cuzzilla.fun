package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.GrenadeMath;
import io.papermc.paper.datacomponent.DataComponentTypes;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.FluidCollisionMode;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.ElderGuardian;
import org.bukkit.entity.EnderDragon;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Warden;
import org.bukkit.entity.Wither;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.inventory.InventoryPickupItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;

/**
 * Grenades (owner 2026-12-14: yes, but they never break blocks). Right-click throws one: it flies and rolls as an item
 * nobody can pick up, then after its fuse:
 *  - frag: damage by distance ({@link GrenadeMath#frag}) to living things it can see, a shove, bosses x boss-multiplier;
 *  - flash: a white-out + ringing on the screens of players who can see it, stronger facing it and closer
 *    ({@link GrenadeMath#flash}; client: SmpGunFx, protocol 6 FLASH), a short Blindness for vanilla clients;
 *  - smoke: a thick cloud for a while.
 * Config {@code guns.grenades}. Where guns are on; the deathmatch hands out one frag + one flash per life.
 */
final class Grenades implements Listener {
    static final List<String> KINDS = List.of("frag", "flash", "smoke");
    private final SmpPolish plugin;
    private final NamespacedKey kindKey, liveKey;

    Grenades(SmpPolish plugin) {
        this.plugin = plugin;
        this.kindKey = new NamespacedKey(plugin, "grenade");
        this.liveKey = new NamespacedKey(plugin, "grenade-live");
        plugin.testHooks().state("grenade-give", a -> {          // `state grenade-give <player> <kind> [n]`
            String[] v = a.trim().split("\\s+");
            Player p = Bukkit.getPlayerExact(v[0]);
            ItemStack it = v.length > 1 ? item(v[1], v.length > 2 ? Integer.parseInt(v[2]) : 1) : null;
            if (p != null && it != null) p.getInventory().addItem(it);
            return Map.of("given", p != null && it != null);
        });
        // `state grenade-use <player>`: a right-click in the air with what they hold, as their client sends it, through
        // every listener (the e2e can't prove that a click which threw nothing arrived at all: a driver's refused throw)
        plugin.testHooks().state("grenade-use", a -> {
            Player p = Bukkit.getPlayerExact(a.trim());
            if (p == null) return Map.of("ok", false);
            ItemStack held = p.getInventory().getItemInMainHand();
            Bukkit.getPluginManager().callEvent(new PlayerInteractEvent(p, Action.RIGHT_CLICK_AIR, held, null,
                    org.bukkit.block.BlockFace.SELF, EquipmentSlot.HAND));
            return Map.of("ok", true, "grenade", isGrenade(held));
        });
    }

    private ConfigurationSection cfg(String kind) {
        var c = plugin.settings().merged();
        ConfigurationSection own = c.getConfigurationSection("guns.grenades." + kind);
        if (own != null && !own.getKeys(false).isEmpty()) return own;
        return c.getDefaults() == null ? own : c.getDefaults().getConfigurationSection("guns.grenades." + kind);
    }

    ItemStack item(String kind, int n) {
        ConfigurationSection c = cfg(kind);
        if (!KINDS.contains(kind) || c == null) return null;
        ItemStack it = new ItemStack(Material.FIREWORK_STAR, Math.max(1, Math.min(8, n)));
        it.setData(DataComponentTypes.ITEM_MODEL, new NamespacedKey("smp", "grenade_" + kind));
        it.setData(DataComponentTypes.MAX_STACK_SIZE, 8);
        it.editMeta(m -> {
            m.itemName(Component.text(c.getString("name", kind)));
            m.lore(List.of(Component.text(c.getString("lore", ""), NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false),
                    Component.text("right-click to throw", NamedTextColor.DARK_GRAY).decoration(TextDecoration.ITALIC, false)));
            m.getPersistentDataContainer().set(kindKey, PersistentDataType.STRING, kind);
        });
        return it;
    }

    /** What a grenade is called (config `guns.grenades.<kind>.name`): the kill feed. */
    String name(String kind) {
        ConfigurationSection c = cfg(kind);
        return c == null ? kind : c.getString("name", kind);
    }

    String kindOf(ItemStack it) {
        if (it == null || it.getType() != Material.FIREWORK_STAR || !it.hasItemMeta()) return null;
        return it.getItemMeta().getPersistentDataContainer().get(kindKey, PersistentDataType.STRING);
    }

    boolean isGrenade(ItemStack it) {
        return kindOf(it) != null;
    }

    // ------------------------------------------------------------------ throwing

    @EventHandler(priority = EventPriority.HIGH)
    void onThrow(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        String kind = kindOf(e.getItem());
        if (kind == null) return;
        e.setCancelled(true);
        if (e.getHand() != EquipmentSlot.HAND || !plugin.guns().on()) return;
        Player p = e.getPlayer();
        if (!plugin.guns().mayShoot.test(p) || p.hasCooldown(e.getItem())) return;
        p.setCooldown(e.getItem(), 15);
        if (p.getGameMode() != GameMode.CREATIVE) e.getItem().setAmount(e.getItem().getAmount() - 1);
        throwOne(p, kind);
    }

    void throwOne(Player p, String kind) {
        ConfigurationSection c = cfg(kind);
        Location eye = p.getEyeLocation();
        Vector dir = eye.getDirection();
        ItemStack look = item(kind, 1);
        look.editMeta(m -> m.getPersistentDataContainer().set(liveKey, PersistentDataType.BYTE, (byte) 1));
        Item g = p.getWorld().dropItem(eye.clone().add(dir.clone().multiply(0.4)), look, i -> {
            i.setVelocity(dir.clone().multiply(c.getDouble("throw", 1.1)).add(p.getVelocity().multiply(0.5)));
            i.setPickupDelay(Integer.MAX_VALUE);
            i.setCanPlayerPickup(false);
            i.setCanMobPickup(false);
            i.setUnlimitedLifetime(true);
            i.setInvulnerable(true);
            i.setThrower(p.getUniqueId());
        });
        p.getWorld().playSound(eye, Sound.BLOCK_TRIPWIRE_CLICK_OFF, SoundCategory.PLAYERS, 0.8f, 1.6f);   // the pin
        p.getWorld().playSound(eye, Sound.ENTITY_SNOWBALL_THROW, SoundCategory.PLAYERS, 0.7f, 0.6f);
        plugin.testHooks().log("SMPGRENADE", Map.of("event", "thrown", "player", p.getName(), "kind", kind));
        long fuse = Math.max(1, c.getLong("fuse-ms", 3000) / 50);
        // a live grenade is easy to lose on grass: a faint trail in flight, then a blinking marker light (CoD-style),
        // faster in the last second. Colour by kind: frag red, flash white, smoke grey.
        Particle.DustOptions mark = new Particle.DustOptions(switch (kind) {
            case "frag" -> Color.fromRGB(0xFF, 0x2A, 0x1E);
            case "flash" -> Color.WHITE;
            default -> Color.fromRGB(0xB0, 0xB0, 0xB0);
        }, 1.8f);
        Particle.DustOptions trail = new Particle.DustOptions(mark.getColor(), 0.7f);
        long[] age = {0, 0};                                   // runs, runs on the ground
        Bukkit.getScheduler().runTaskTimer(plugin, task -> {
            if (!g.isValid()) { task.cancel(); return; }
            long t = age[0]++;                                  // runs every 2 ticks
            if (!g.isOnGround()) {
                g.getWorld().spawnParticle(Particle.DUST, g.getLocation().add(0, 0.3, 0), 1, 0, 0, 0, 0, trail, true);   // forced: shows on Minimal particles
                return;
            }
            if (age[1]++ == 0) {
                plugin.testHooks().log("SMPGRENADE", Map.of("event", "landed", "player", p.getName(), "kind", kind));
            }
            boolean last = fuse - 2 * t < 20;                   // the last second blinks twice as fast
            if ((last ? t % 2 : t / 3 % 2) == 0) {
                g.getWorld().spawnParticle(Particle.DUST, g.getLocation().add(0, 0.95, 0), 1, 0, 0, 0, 0, mark, true);   // just above the can (ground model 0.6 tall + bob)
            }
        }, 1, 2);
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (!g.isValid()) return;
            Location at = g.getLocation().add(0, 0.2, 0);
            g.remove();
            switch (kind) {
                case "frag" -> frag(p, at, c);
                case "flash" -> flash(p, at, c);
                default -> smoke(at, c);
            }
        }, fuse);
    }

    /** Hoppers would swallow a live grenade. */
    @EventHandler(ignoreCancelled = true)
    void onHopper(InventoryPickupItemEvent e) {
        ItemStack it = e.getItem().getItemStack();
        if (it.hasItemMeta() && it.getItemMeta().getPersistentDataContainer().has(liveKey)) e.setCancelled(true);
    }

    private static boolean sees(Location from, LivingEntity v) {
        for (Location to : new Location[] {v.getEyeLocation(), v.getLocation().add(0, v.getHeight() * 0.5, 0)}) {
            Vector d = to.toVector().subtract(from.toVector());
            double len = d.length();
            if (len < 0.01) return true;
            if (from.getWorld().rayTraceBlocks(from, d.multiply(1 / len), len, FluidCollisionMode.NEVER, true) == null) return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ going off

    private void frag(Player thrower, Location at, ConfigurationSection c) {
        int hit = blast(thrower, at, c.getDouble("radius", 7), c.getDouble("damage", 26), c.getDouble("full-damage", 0.5));
        plugin.testHooks().log("SMPGRENADE", Map.of("event", "frag", "player", thrower.getName(), "hit", hit));
    }

    /** An explosion that hurts what it can see and never touches a block: frags, and launcher rounds (Guns). `full`:
     *  the part of the radius with all of the damage. */
    int blast(Player thrower, Location at, double r, double max, double full) {
        World w = at.getWorld();
        w.spawnParticle(Particle.EXPLOSION_EMITTER, at, 1);
        w.spawnParticle(Particle.LARGE_SMOKE, at, 30, 1, 0.6, 1, 0.05);
        w.playSound(at, Sound.ENTITY_GENERIC_EXPLODE, SoundCategory.PLAYERS, 3f, 0.9f);   // no block is ever touched
        int hit = 0;
        for (Entity e : w.getNearbyEntities(at, r, r, r)) {
            if (!(e instanceof LivingEntity v) || v.isDead() || !sees(at, v)) continue;
            if (v instanceof Player vp && (vp.getGameMode() == GameMode.SPECTATOR || vp.getGameMode() == GameMode.CREATIVE)) continue;
            if (v instanceof Player vp && plugin.guns().offMap.test(vp)) continue;   // the thrower too, once they died
            if (v instanceof Player vp && vp != thrower && !plugin.guns().mayHit.test(thrower, vp)) continue;
            if (v instanceof Player vp && plugin.cars() != null && plugin.cars().shielded(vp)) continue;   // the car takes it
            if (plugin.friendFire().stops(v, thrower.getUniqueId(), "grenade")) continue;       // (nor the push)
            if (plugin.bases() != null && plugin.bases().guard().refused(thrower, v)) continue;   // an animal in somebody's base
            double dist = v.getLocation().add(0, v.getHeight() * 0.5, 0).distance(at);
            double dmg = GrenadeMath.frag(max, dist, r, full);
            if (dmg <= 0) continue;
            boolean boss = v instanceof Wither || v instanceof EnderDragon || v instanceof Warden || v instanceof ElderGuardian;
            if (boss) dmg *= plugin.guns().bossMultiplier();
            v.damage(dmg, DamageSource.builder(DamageType.PLAYER_EXPLOSION).withCausingEntity(thrower).withDirectEntity(thrower)
                    .withDamageLocation(at).build());
            Vector push = v.getLocation().toVector().subtract(at.toVector()).setY(0.4);
            if (push.lengthSquared() > 1e-4) v.setVelocity(v.getVelocity().add(push.normalize().multiply(0.5 * dmg / max)));
            hit++;
        }
        if (plugin.bases() != null) plugin.bases().turrets().blast(thrower, at, r, dist -> GrenadeMath.frag(max, dist, r, full));
        if (plugin.cars() != null) plugin.cars().blast(at, r, thrower, (dist, radius) -> GrenadeMath.frag(max, dist, radius, full));
        return hit;
    }

    void flash(Player thrower, Location at, ConfigurationSection c) {
        World w = at.getWorld();
        double r = c.getDouble("radius", 18);
        w.spawnParticle(Particle.FLASH, at, 2, 0, 0, 0, 0, org.bukkit.Color.WHITE);
        w.spawnParticle(Particle.FIREWORK, at, 25, 0.3, 0.3, 0.3, 0.15);
        w.playSound(at, Sound.ENTITY_FIREWORK_ROCKET_BLAST, SoundCategory.PLAYERS, 3f, 0.7f);
        w.playSound(at, Sound.ENTITY_FIREWORK_ROCKET_LARGE_BLAST, SoundCategory.PLAYERS, 3f, 1.4f);
        int hit = 0;
        for (Player v : w.getPlayers()) {
            if (v.getGameMode() == GameMode.SPECTATOR || v.getLocation().distanceSquared(at) > r * r || !sees(at, v)) continue;
            if (plugin.guns().offMap.test(v)) continue;          // picking a gun after dying: no white-out on the menu
            if (v != thrower && !plugin.guns().mayHit.test(thrower, v)) continue;
            if (plugin.friendFire().stops(v, thrower.getUniqueId(), "flash")) continue;
            Vector to = at.toVector().subtract(v.getEyeLocation().toVector());
            double dist = to.length();
            double facing = dist < 0.01 ? 1 : v.getEyeLocation().getDirection().dot(to.multiply(1 / dist));
            double s = GrenadeMath.flash(facing, dist, r);
            if (s < 0.05) continue;
            plugin.guns().sendFlash(v, (float) s);
            int ticks = (int) Math.round(c.getLong("blind-ms", 3500) / 50.0 * s);
            if (ticks > 10) v.addPotionEffect(new PotionEffect(PotionEffectType.BLINDNESS, ticks / 2, 0, false, false, false));
            hit++;
        }
        plugin.testHooks().log("SMPGRENADE", Map.of("event", "flash", "player", thrower.getName(), "hit", hit));
    }

    private void smoke(Location at, ConfigurationSection c) {
        World w = at.getWorld();
        double r = c.getDouble("radius", 4);
        int bursts = (int) (c.getLong("duration-ms", 12000) / 250);
        w.playSound(at, Sound.BLOCK_FIRE_EXTINGUISH, SoundCategory.PLAYERS, 1.5f, 0.6f);
        int[] left = {bursts};
        Bukkit.getScheduler().runTaskTimer(plugin, task -> {
            if (--left[0] < 0) { task.cancel(); return; }
            double grow = Math.min(1, (bursts - left[0]) / 8.0);   // it billows out over the first two seconds
            w.spawnParticle(Particle.CAMPFIRE_COSY_SMOKE, at.clone().add(0, 0.6, 0), 5, r * grow * 0.6, 0.8, r * grow * 0.6, 0.008);
            if (left[0] % 4 == 0) w.playSound(at, Sound.BLOCK_FIRE_EXTINGUISH, SoundCategory.PLAYERS, 0.25f, 0.5f);
        }, 0, 5);
        plugin.testHooks().log("SMPGRENADE", Map.of("event", "smoke"));
    }
}
