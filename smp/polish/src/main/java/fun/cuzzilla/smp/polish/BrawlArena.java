package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.brawl.Arenas;
import fun.cuzzilla.smp.polish.core.brawl.Arenas.Arena;
import fun.cuzzilla.smp.polish.core.brawl.Arenas.Point;
import fun.cuzzilla.smp.polish.core.brawl.Drops;
import fun.cuzzilla.smp.polish.core.brawl.Match;
import org.bukkit.GameRules;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.Skeleton;
import org.bukkit.entity.Slime;
import org.bukkit.entity.Villager;
import org.bukkit.entity.Zombie;
import org.bukkit.event.entity.EntityShootBowEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.EntityEquipment;
import fun.cuzzilla.smp.polish.core.brawl.Monsters;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/**
 * What is in Brawl's arenas and falls into them: items, monsters, the portals. Called by {@link Brawl}: {@link #prepare} before a
 * fight, {@link #live} when it starts and ends, {@link #tick} every tick, {@link #back} when a player lands on a spawn (the first
 * time and after every fall).
 */
final class BrawlArena implements Listener {
    /** Water in a ring of end portal frames ({@code y}: its surface block, {@code reach}: blocks around the middle): where it takes you. */
    private record Portal(int x, int y, int z, int reach, Point to) {}
    private static final List<Portal> PORTALS = List.of(new Portal(4023, 67, 37, 1, new Point(4043, 68, -30)),
            new Portal(5035, 70, -6, 3, new Point(5025, 68, 22)));

    private final SmpPolish plugin;
    private final Brawl brawl;
    private final Random rnd;
    private final Map<UUID, Integer> inPortal = new HashMap<>();
    private final BrawlTowers towers;
    private final BrawlRestore restore;
    private int nextDrop = -1;

    BrawlArena(SmpPolish plugin, Brawl brawl, Random rnd) {
        this.plugin = plugin;
        this.brawl = brawl;
        this.rnd = rnd;
        towers = new BrawlTowers(plugin);
        restore = new BrawlRestore(plugin);
        Bukkit.getPluginManager().registerEvents(towers, plugin);
        plugin.testHooks().state("brawl-arena", a -> Map.of("towers", towers.state(), "restore", restore.state(), "things", things()));
        plugin.testHooks().state("brawl-give", a -> {              // <player> <Drops name>: as if they had picked it up
            String[] w = a.trim().split("\\s+");
            Player p = Bukkit.getPlayerExact(w[0]);
            if (p != null) p.getInventory().addItem(dropItem(Drops.valueOf(w[1])));
            return Map.of();
        });
    }

    /** Everything that isn't a player, a frame or a picture: nothing of it may be left after a round. */
    private Map<String, Integer> things() {
        Map<String, Integer> n = new java.util.TreeMap<>();
        for (Entity e : brawl.world().getEntities()) if (!(e instanceof Player) && !(e instanceof org.bukkit.entity.Hanging)) n.merge(e.getType().name(), 1, Integer::sum);
        return n;
    }

    private static boolean is(Arena a, String id) {
        return a != null && a.id().equals(id);
    }

    private BrawlGear gear() {
        return brawl.gear;
    }

    /** The fight starts, or is over ({@code a} null: none was ready yet). */
    void live(Arena a, boolean on) {
        nextDrop = on ? Drops.wait(rnd) : -1;
        towers.live(on && is(a, "towers"));
        if (!on && a != null) {
            sweep(a);
            restore.start(brawl.world(), a);
        }
    }

    void tick() {
        if (brawl.match().phase() != Match.Phase.FIGHT) return;
        for (Player p : Bukkit.getOnlinePlayers()) if (brawl.fighting(p)) portal(p, p.getLocation());
        towers.tick();
        if (nextDrop >= 0 && nextDrop-- == 0) {
            drop(Arenas.ALL.get(brawl.match().arena()));
            nextDrop = Drops.wait(rnd);
        }
    }

    /** Left the server. */
    void gone(Player p) {
        inPortal.remove(p.getUniqueId());
    }

    /** Somebody is on their spawn, dressed. */
    void back(Player p) {
    }

    private void portal(Player p, Location l) {
        for (Portal t : PORTALS) {
            boolean in = Math.abs(l.getBlockX() - t.x) <= t.reach && Math.abs(l.getBlockZ() - t.z) <= t.reach && l.getY() < t.y + 1 && l.getY() > t.y - 4
                    && l.getBlock().getType() == Material.WATER;
            if (!in) continue;
            if (inPortal.merge(p.getUniqueId(), 1, Integer::sum) >= 12) {     // measured: 0.6 s
                inPortal.remove(p.getUniqueId());
                p.teleport(brawl.at(t.to, l.getYaw()));
                p.setFallDistance(0);
            }
            return;
        }
        inPortal.remove(p.getUniqueId());
    }


    /** The arena is about to be used: loaded, and as it was. */
    void prepare(Arena a) {
        for (int x = a.minX() >> 4; x <= a.maxX() >> 4; x++) for (int z = -4; z <= 3; z++) brawl.world().addPluginChunkTicket(x, z, plugin);
        brawl.world().setGameRule(GameRules.BLOCK_DROPS, false);
        brawl.world().setGameRule(GameRules.MOB_DROPS, false);
        sweep(a);
        restore.start(brawl.world(), a);
        if (is(a, "towers")) towers.prepare(brawl.world());
        if (is(a, "village")) for (Monsters.Villager v : Monsters.VILLAGE) villager(v);
    }

    private void villager(Monsters.Villager v) {
        Location at = new Location(brawl.world(), v.x(), v.y(), v.z(), rnd.nextFloat() * 360, 0);
        brawl.world().spawn(at, Villager.class, CreatureSpawnEvent.SpawnReason.CUSTOM, l -> {
            Villager.Profession job = org.bukkit.Registry.VILLAGER_PROFESSION.get(org.bukkit.NamespacedKey.minecraft(v.profession()));
            if (job != null) l.setProfession(job);
            l.setVillagerType(Villager.Type.PLAINS);
            l.setVillagerExperience(1);                   // without any they forget their trade
            l.setAdult();
            l.setCanPickupItems(false);
            l.setRemoveWhenFarAway(false);
        });
    }

    /** Nothing can be stored in the arenas, and nobody gets a trading window in the face in the middle of a fight. */
    @EventHandler(ignoreCancelled = true)
    void onOpen(InventoryOpenEvent e) {
        if (!(e.getPlayer() instanceof Player p) || !brawl.fighting(p)) return;
        if (e.getInventory().getType() == InventoryType.MERCHANT || e.getInventory().getType() == InventoryType.WORKBENCH || e.getInventory().getHolder(false) instanceof org.bukkit.block.BlockState) e.setCancelled(true);
    }

    /** Items, arrows and monsters of the last round. */
    private void sweep(Arena a) {
        for (Entity e : brawl.world().getEntities()) {
            if (a.owns(e.getLocation().getX()) && (e instanceof Item || e instanceof Mob || e instanceof Projectile)) e.remove();
        }
        if (brawl.match().phase() == Match.Phase.LOBBY) brawl.world().removePluginChunkTickets(plugin);
    }

    private void drop(Arena a) {
        Drops d = Drops.roll(rnd);
        Drops.Spot s = Drops.spot(a.middle(), rnd);
        brawl.world().dropItem(new Location(brawl.world(), s.x(), s.y(), s.z()), dropItem(d), it -> {
            it.setVelocity(new Vector());
            it.setPickupDelay(0);
            it.setTicksLived(6000 - Drops.LIFE);
            it.setCanMobPickup(false);
        });
    }

    ItemStack dropItem(Drops d) {
        String name = gear().text("items", d.mob() != null ? "ball" : d.id());
        ItemStack it = switch (d) {
            case BALL_CREEPER -> new ItemStack(Material.CREEPER_SPAWN_EGG);
            case BALL_SLIME -> new ItemStack(Material.SLIME_SPAWN_EGG);
            case BALL_ZOMBIE -> new ItemStack(Material.ZOMBIE_SPAWN_EGG);
            case BALL_SKELETON -> new ItemStack(Material.SKELETON_SPAWN_EGG);
            case BALL_WITCH -> new ItemStack(Material.WITCH_SPAWN_EGG);
            case GOLDEN_APPLE -> new ItemStack(Material.GOLDEN_APPLE);
            case ENCHANTED_APPLE -> new ItemStack(Material.ENCHANTED_GOLDEN_APPLE);
            case HAMMER -> new ItemStack(Material.DIAMOND_SWORD);
            case INVISIBILITY -> BrawlGear.potion(Material.POTION, new PotionEffect(PotionEffectType.INVISIBILITY, 200, 0), 0x7f8392, name);
            case SPEED -> BrawlGear.potion(Material.POTION, new PotionEffect(PotionEffectType.SPEED, 300, 1), 0x7cafc6, name);
            case HEALING -> BrawlGear.potion(Material.POTION, new PotionEffect(PotionEffectType.INSTANT_HEALTH, 1, 1), 0xf82423, name);
            case STRENGTH -> BrawlGear.potion(Material.POTION, new PotionEffect(PotionEffectType.STRENGTH, 400, 1), 0x932423, name);
            case FIRE_RESISTANCE -> BrawlGear.potion(Material.POTION, new PotionEffect(PotionEffectType.FIRE_RESISTANCE, 3600, 0), 0xe49a3a, name);
            case BOMB -> BrawlGear.potion(Material.SPLASH_POTION, new PotionEffect(PotionEffectType.INSTANT_DAMAGE, 1, 6), 0x430a09, name);
        };
        BrawlGear.name(it, name);
        if (d == Drops.HAMMER) it.editMeta(m -> m.addEnchant(Enchantment.KNOCKBACK, 8, true));
        it.editPersistentDataContainer(c -> {
            c.set(gear().dropKey, PersistentDataType.STRING, d.name());
            if (d == Drops.HAMMER) c.set(gear().usesKey, PersistentDataType.INTEGER, Drops.HAMMER_HITS);
        });
        return it;
    }

    /** A mob from its ball, with what it had in 1.4.7 ({@link Monsters}). */
    void release(Player p, Drops d, ItemStack it, Location where) {
        if (where == null) return;                    // needs ground, like the egg it is
        String kind = d.mob().equals("zombie") && Monsters.villagerZombie(rnd) ? "zombie_villager" : d.mob();
        var type = org.bukkit.entity.EntityType.valueOf(kind.toUpperCase(java.util.Locale.ROOT));
        Entity made = brawl.world().spawnEntity(where.add(0.5, 0, 0.5), type, CreatureSpawnEvent.SpawnReason.CUSTOM);
        if (made instanceof Mob m) asThen(m);
        it.subtract();
        p.swingMainHand();
    }

    private void asThen(Mob m) {
        m.setCanPickupItems(false);
        set(m, Attribute.FOLLOW_RANGE, Monsters.SIGHT);
        set(m, Attribute.SPAWN_REINFORCEMENTS, 0);
        set(m, Attribute.KNOCKBACK_RESISTANCE, 0);
        if (m instanceof Zombie z) z.setAdult();
        if (m instanceof Slime s) {
            s.setSize(Monsters.slime(rnd));
            s.setHealth((double) s.getSize() * s.getSize());
        }
        EntityEquipment q = m.getEquipment();
        if (!(m instanceof Zombie) && !(m instanceof Skeleton)) return;
        q.clear();
        String held = m instanceof Skeleton ? "bow" : Monsters.weapon(rnd);
        if (held != null) q.setItemInMainHand(new ItemStack(Material.matchMaterial(held)));
        for (String piece : Monsters.armour(rnd)) {
            ItemStack a = new ItemStack(Material.matchMaterial(piece));
            q.setItem(a.getType().getEquipmentSlot(), a);
        }
    }

    private static void set(LivingEntity m, Attribute a, double v) {
        AttributeInstance i = m.getAttribute(a);
        if (i == null) return;
        for (var x : List.copyOf(i.getModifiers())) i.removeModifier(x);
        i.setBaseValue(v);
    }

    /** Skeletons shot worse then. */
    @EventHandler(ignoreCancelled = true)
    void onMobShoot(EntityShootBowEvent e) {
        if (!(e.getEntity() instanceof Skeleton) || !brawl.hits().original()) return;
        Vector v = e.getProjectile().getVelocity();
        double n = Monsters.skeletonNoise() * v.length();
        e.getProjectile().setVelocity(v.add(new Vector(rnd.nextGaussian() * n, rnd.nextGaussian() * n, rnd.nextGaussian() * n)));
    }

    /** What an apple or a drink does in 1.4.7. Regeneration ran twice as fast then: today's next level is the same (measured). */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    void onConsume(PlayerItemConsumeEvent e) {
        String kind = e.getItem().getPersistentDataContainer().get(gear().dropKey, PersistentDataType.STRING);
        if (kind == null || !brawl.hits().original()) return;
        Player p = e.getPlayer();
        List<PotionEffect> gives = new ArrayList<>();
        switch (Drops.valueOf(kind)) {
            case GOLDEN_APPLE -> gives.add(new PotionEffect(PotionEffectType.REGENERATION, 100, 1));
            case ENCHANTED_APPLE -> {
                gives.add(new PotionEffect(PotionEffectType.REGENERATION, 600, 4));
                gives.add(new PotionEffect(PotionEffectType.RESISTANCE, 6000, 0));
                gives.add(new PotionEffect(PotionEffectType.FIRE_RESISTANCE, 6000, 0));
            }
            case HEALING -> { }
            default -> {
                return;
            }
        }
        e.setCancelled(true);
        ItemStack left = p.getInventory().getItem(e.getHand());
        if (gives.isEmpty() && left.getAmount() == 1) p.getInventory().setItem(e.getHand(), new ItemStack(Material.GLASS_BOTTLE));
        else left.subtract();
        if (gives.isEmpty()) brawl.hits().heal(p, 12);
        else {
            p.setFoodLevel(Math.min(20, p.getFoodLevel() + 4));
            p.setSaturation(Math.min(p.getFoodLevel(), p.getSaturation() + 9.6f));
        }
        p.addPotionEffects(gives);
        p.getWorld().playSound(p.getLocation(), org.bukkit.Sound.ENTITY_PLAYER_BURP, 0.5f, 1);
    }
}
