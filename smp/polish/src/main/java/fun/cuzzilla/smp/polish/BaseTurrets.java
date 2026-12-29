package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.BaseBook;
import fun.cuzzilla.smp.polish.core.BaseBook.Base;
import fun.cuzzilla.smp.polish.core.BaseBook.Kind;
import fun.cuzzilla.smp.polish.core.BaseBook.Owed;
import fun.cuzzilla.smp.polish.core.ShopItems;
import fun.cuzzilla.smp.polish.core.ShopItems.Stack;
import fun.cuzzilla.smp.polish.core.TurretRules;
import fun.cuzzilla.smp.polish.core.TurretRules.Target;
import fun.cuzzilla.smp.polish.core.TurretRules.Who;
import fun.cuzzilla.smp.polish.core.Turrets;
import fun.cuzzilla.smp.polish.core.Turrets.One;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.Bukkit;
import org.bukkit.FluidCollisionMode;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockDamageEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

/**
 * Base turrets (docs/BASE-TURRETS.md): up to four guns in one's own base that shoot monsters, raiders and, if their owner wants it,
 * strangers after a warning. Whom, when and how hard is core/TurretRules'; where they stand and how many rounds are in them is
 * core/Turrets', kept in bases.yml; blocks, items and rounds move through core/BaseBook like the base block.
 * <p>
 * The block is a barrier wearing a model; the head is a second item display that turns. The shot names nobody, so there is no kill
 * credit, and nothing drops from what only turrets fought. Rounds fired are counted here and written every few seconds and before
 * anything else happens to a turret: a crash gives back the last few, it never takes any.
 * <p>
 * A turret sleeps while no player is near. Awake it looks twice a second, one line of sight per look, each in its own tick of ten,
 * and the whole server never looks along more than a fixed number of lines in one tick.
 */
final class BaseTurrets implements Listener, Bases.Events {
    static final Material BLOCK = Material.BARRIER;
    /** Where the head turns, above the block's floor. */
    static final double PIVOT = 0.66;
    private static final int LOOK = 10;                       // ticks between two looks of one turret
    private static final NamespacedKey HEAD = new NamespacedKey("smp", "turret-head"), SHOT = new NamespacedKey("smp", "turret-shot");

    /** One that stands, as long as the server runs. */
    private static final class Live {
        final UUID owner;
        final One at;
        final int slot;
        ItemDisplay head;
        NamespacedKey look;
        float yaw, pitch;
        /** Rounds fired that aren't written yet. */
        int spent;
        double hurt;
        boolean broken, awake;
        /** Who it aims at; how many looks found nobody in sight; when it last had somebody. */
        LivingEntity target;
        Who who = Who.NOBODY;
        int tries;
        /** How fast they run across its line, blocks a second, and where they were at which tick to know it. */
        double across, lastX, lastZ;
        int lastTick;
        LivingEntity last;
        long seen, fired, blink;
        /** Raiders who hit it, and until when it shoots back at them. */
        final Map<UUID, Long> foes = new HashMap<>();
        Live(UUID owner, One at) {
            this.owner = owner;
            this.at = at;
            slot = Math.floorMod(at.key().hashCode(), LOOK);
        }
    }

    private final SmpPolish plugin;
    private final Bases bases;
    private final Map<String, Live> live = new LinkedHashMap<>();
    private final TurretRules.Watch watch = new TurretRules.Watch();
    /** Who is in whose base, and since when they have been away from any shop there. */
    private final Map<UUID, UUID> in = new HashMap<>();
    private final Map<UUID, Long> calm = new HashMap<>();
    private final Map<UUID, Long> placedAt = new HashMap<>(), told = new HashMap<>(), emptyTold = new HashMap<>();
    /** When somebody was last told why their shot did nothing, by the line that said so. */
    private final Map<UUID, Map<String, Long>> cant = new HashMap<>();
    /** Raiders who heard about the turrets, per base. */
    private final Map<UUID, Set<UUID>> warned = new HashMap<>(), backTold = new HashMap<>();
    private TurretRules.Config cfg;
    private boolean on, shooting;
    private int rays, maxRays;
    private double health, pen, spread, awakeBlocks;
    private long[] cost = new long[3];                        // ns, ticks, the longest

    BaseTurrets(SmpPolish plugin, Bases bases) {
        this.plugin = plugin;
        this.bases = bases;
        bases.listen(this);
        settings();
        plugin.howTo().add(HowTo.card("turret", p -> bases.items().turret(0)));
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 1, 1);
        Bukkit.getScheduler().runTaskTimer(plugin, this::second, 20, 20);
        hooks();
    }

    private double num(String k, double def) { return plugin.settings().merged().getDouble("bases.turret." + k, def); }

    private void settings() {
        on = bases.turretsOn() && plugin.guns() != null;
        cfg = new TurretRules.Config(num("range", 16), num("back-range", 48), (long) (num("back-seconds", 10) * 1000), num("back-lead", 0.15), (long) (num("warn-seconds", 5) * 1000), (long) (num("again-seconds", 60) * 1000), (long) (num("shop-seconds", 60) * 1000),
                num("stop-health", 6), num("damage", 1), num("monster-damage", 5), (long) (num("shot-seconds", 0.5) * 1000));
        maxRays = (int) num("max-rays", 20);
        health = num("health", 80);
        pen = num("pen", 0.2);
        spread = num("spread", 1.2);
        awakeBlocks = num("awake-blocks", 48);
    }

    private Turrets of(UUID owner) { return bases.book().get(owner).turrets(); }
    private int rounds(Live l) {
        One o = of(l.owner).at(l.at.key());
        return o == null ? 0 : Math.max(0, o.rounds() - l.spent);
    }
    int capacity() { return (int) num("rounds", 256); }

    // ------------------------------------------------------------------ which stand
    /** The list from the record, whenever that may have changed. */
    void sync() {
        Set<String> now = new HashSet<>();
        bases.book().all().forEach((u, r) -> {
            for (One t : r.turrets().all()) {
                now.add(t.key());
                Live l = live.get(t.key());
                if (l == null || !l.owner.equals(u)) live.put(t.key(), new Live(u, t));
            }
        });
        live.values().removeIf(l -> {
            if (now.contains(l.at.key())) return false;
            unhead(l);
            return true;
        });
    }

    private void unhead(Live l) {
        if (l.head != null) l.head.remove();
        l.head = null;
        l.look = null;
    }

    /** Called when its block is put up (again): its head too, as it should look now. */
    void stand(String key) {
        sync();
        Live l = live.get(key);
        if (l != null) head(l);
    }

    private World world(Live l) {
        World w = Bukkit.getWorld(l.at.world());
        return w != null && w.isChunkLoaded(l.at.x() >> 4, l.at.z() >> 4) ? w : null;
    }

    private void head(Live l) {
        World w = world(l);
        if (w == null) return;
        if (l.head == null || !l.head.isValid()) {
            Location at = new Location(w, l.at.x() + 0.5, l.at.y() + PIVOT, l.at.z() + 0.5, l.yaw, l.pitch);
            for (ItemDisplay d : w.getNearbyEntitiesByType(ItemDisplay.class, at, 0.3)) if (d.getPersistentDataContainer().has(HEAD)) d.remove();
            l.look = null;
            l.head = w.spawn(at, ItemDisplay.class, d -> {
                d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
                d.setBillboard(Display.Billboard.FIXED);
                d.setTeleportDuration(3);
                d.setPersistent(false);
                d.getPersistentDataContainer().set(HEAD, PersistentDataType.STRING, l.at.key());
            });
        }
        look(l, state(l));
    }

    /** What its head shows when it isn't shooting: its lamp says how it is. */
    private NamespacedKey state(Live l) {
        if (l.broken) return BaseItems.TURRET_BROKEN;
        if (!on || !of(l.owner).on()) return BaseItems.TURRET_OFF;
        if (rounds(l) == 0) return BaseItems.TURRET_EMPTY;
        return l.target != null ? BaseItems.TURRET_WARN : BaseItems.TURRET_HEAD;
    }

    /** One per look, made once: a shot changes the look twice, and making the item was a seventh of a shooting turret's time (measured on the slow test PC). */
    private final Map<NamespacedKey, ItemStack> looks = new HashMap<>();

    private void look(Live l, NamespacedKey model) {
        if (l.head == null || model.equals(l.look)) return;
        l.head.setItemStack(looks.computeIfAbsent(model, k -> {                               // (the head keeps a copy)
            ItemStack s = new ItemStack(BLOCK);
            s.editMeta(m -> {
                m.setItemModel(k);
                m.displayName(net.kyori.adventure.text.Component.text("Base Turret"));       // (the name plate of whoever looks at it takes the first display it finds)
            });
            return s;
        }));
        l.look = model;
    }

    private void aim(Live l, float yaw, float pitch, float most) {
        float y = TurretRules.turn(l.yaw, yaw, most), p = TurretRules.turn(l.pitch, pitch, most);
        if (Math.abs(y - l.yaw) < 0.5 && Math.abs(p - l.pitch) < 0.5) return;
        l.yaw = y;
        l.pitch = p;
        if (l.head != null) l.head.setRotation(y, p);
    }

    /** The turret this block is, or null. */
    One at(Block b) {
        if (b == null || b.getType() != BLOCK) return null;
        Live l = live.get(Bases.key(b));
        return l == null ? null : l.at;
    }

    UUID owner(One t) { return ownerOf(t.key()); }

    UUID ownerOf(String key) {
        Live l = live.get(key);
        return l == null ? null : l.owner;
    }

    // ------------------------------------------------------------------ the clock
    @Override public void entered(Player p, UUID owner, Base b) {
        in.put(p.getUniqueId(), owner);
        calm.put(p.getUniqueId(), bases.now());
        if (p.getUniqueId().equals(owner) && on && of(owner).all().isEmpty() && bases.now() - b.since() >= (long) (num("hint-after-minutes", 60) * 60_000))
            plugin.hints().offer(p, "base-turret");
    }

    @Override public void left(Player p, UUID owner, Base b) {
        in.remove(p.getUniqueId());
        calm.remove(p.getUniqueId());
    }

    /** Once a second: settings, who is awake, how long people have been away from shops, rounds to be written. */
    private void second() {
        long t0 = System.nanoTime();
        settings();
        sync();
        long now = bases.now();
        double far = awakeBlocks * awakeBlocks;
        for (Live l : live.values()) {
            World w = world(l);
            boolean was = l.awake;
            l.awake = false;
            if (w == null) { l.target = null; continue; }
            if (l.head == null || !l.head.isValid()) head(l);
            l.foes.values().removeIf(t -> t < now);
            if (!on) { rest(l); continue; }
            if (!l.foes.isEmpty()) l.awake = true;
            if (!l.awake) for (Player p : w.getPlayers()) {
                Location at = p.getLocation();
                double dx = at.getX() - l.at.x(), dy = at.getY() - l.at.y(), dz = at.getZ() - l.at.z();
                if (p.getGameMode() != GameMode.SPECTATOR && dx * dx + dy * dy + dz * dz <= far) { l.awake = true; break; }
            }
            if (was && !l.awake) rest(l);
        }
        for (var e : in.entrySet()) {
            if (of(e.getValue()).all().isEmpty()) continue;
            Player p = Bukkit.getPlayer(e.getKey());
            Base b = bases.baseOf(e.getValue());
            if (p != null && b != null && bases.alarm().atShop(b, p.getLocation())) calm.put(e.getKey(), now);
        }
        watch.forget(now, cfg);
        if (now / 1000 % Math.max(1, (long) num("save-seconds", 10)) == 0) writeAll();
        cost[0] += System.nanoTime() - t0;
    }

    private void tick() {
        rays = 0;
        if (!on || live.isEmpty()) return;
        long t0 = System.nanoTime(), now = bases.now();
        int tick = Bukkit.getCurrentTick();
        for (Live l : live.values()) {
            if (!l.awake) continue;
            if (Math.floorMod(tick, LOOK) == l.slot) {
                try {
                    turn(l, now);
                } catch (RuntimeException e) {                           // (one turret must never stop the others)
                    l.target = null;
                    plugin.getLogger().log(java.util.logging.Level.WARNING, "a turret at " + l.at.key(), e);
                }
            } else if (l.target != null && tick % 2 == 0) follow(l);
            if (l.fired != 0 && now - l.fired >= 140) { l.fired = 0; look(l, state(l)); }
        }
        count(t0);
    }

    private void count(long t0) {
        long t = System.nanoTime() - t0;
        cost[0] += t;
        cost[1]++;
        cost[2] = Math.max(cost[2], t);
    }

    /** Nobody to shoot at: back to looking straight ahead; empty or broken, the barrel hangs. */
    private void rest(Live l) {
        l.target = null;
        l.who = Who.NOBODY;
        look(l, state(l));
        boolean hangs = l.broken || !on || !of(l.owner).on() || rounds(l) == 0;
        aim(l, l.yaw, hangs ? 28 : 0, 360);
    }

    private static Location eye(Live l, World w) { return new Location(w, l.at.x() + 0.5, l.at.y() + PIVOT, l.at.z() + 0.5); }

    /** Where on somebody it aims: their chest. */
    private static Vector chest(LivingEntity v) { return v.getLocation().toVector().add(new Vector(0, v.getHeight() * 0.6, 0)); }

    private void follow(Live l) {
        if (l.target.isDead() || !l.target.isValid() || l.head == null || !l.target.getWorld().equals(l.head.getWorld())) return;
        Vector d = chest(l.target).subtract(eye(l, l.head.getWorld()).toVector());
        running(l, d);
        float[] a = TurretRules.aim(d.getX(), d.getY(), d.getZ());
        aim(l, a[0], a[1], 40);
    }

    /** Measured every other tick, over about half a second: running to and fro counts like running on. */
    private static void running(Live l, Vector to) {
        Location at = l.target.getLocation();
        int tick = Bukkit.getCurrentTick(), n = tick - l.lastTick;
        if (l.last != l.target) l.across = 0;
        else if (n > 0) l.across += (TurretRules.across(to.getX(), to.getZ(), at.getX() - l.lastX, at.getZ() - l.lastZ) * 20 / n - l.across) * Math.min(1, n / 8.0);
        l.last = l.target;
        l.lastX = at.getX();
        l.lastZ = at.getZ();
        l.lastTick = tick;
    }

    /** One look, and one shot if there is somebody to shoot at. */
    private void turn(Live l, long now) {
        World w = world(l);
        Base b = bases.baseOf(l.owner);
        if (w == null || b == null) return;
        if (l.head == null || !l.head.isValid()) head(l);
        if (l.broken) {
            if (ThreadLocalRandom.current().nextInt(3) == 0) w.spawnParticle(Particle.SMOKE, eye(l, w), 3, 0.1, 0.1, 0.1, 0.01);
            rest(l);
            return;
        }
        if (!of(l.owner).on()) { rest(l); return; }
        if (rounds(l) == 0) { rest(l); empty(l, now); return; }
        List<Target<LivingEntity>> all = candidates(l, w, b, now);
        if (all.isEmpty()) {
            l.tries = 0;
            if (l.target != null && now - l.seen > 1500) rest(l);
            return;
        }
        // whoever it already has first; otherwise one after the other, so somebody behind a wall doesn't hide the next one
        Target<LivingEntity> t = null;
        for (Target<LivingEntity> x : all) if (x.it() == l.target) t = x;
        if (t == null || l.tries > 0 || all.get(0).who().compareTo(t.who()) > 0) t = all.get(l.tries % all.size());
        Vector from = eye(l, w).toVector(), d = chest(t.it()).subtract(from);
        for (int i = 1; ; i++) {
            if (rays >= maxRays) return;                                 // (its turn comes again)
            if (clear(l, w, from, d, t.it(), all)) break;
            l.tries++;
            if (i >= Math.min(3, all.size())) {                          // (three of a crowd at each look)
                if (l.target != null && now - l.seen > 1500) rest(l);
                return;
            }
            t = all.get(l.tries % all.size());
            d = chest(t.it()).subtract(from);
        }
        l.tries = 0;
        l.seen = now;
        if (l.target != t.it()) w.playSound(eye(l, w), Sound.BLOCK_PISTON_EXTEND, SoundCategory.BLOCKS, 0.35f, 2f);
        l.target = t.it();
        l.who = t.who();
        look(l, state(l));
        float[] a = TurretRules.aim(d.getX(), d.getY(), d.getZ());
        boolean turned = Math.abs(TurretRules.turn(l.yaw, a[0], 360) - l.yaw) < 50;
        aim(l, a[0], a[1], 60);
        if (t.it() instanceof Player p) {
            if (t.who() == Who.STRANGER) {
                long left = watch.warn(l.owner, p.getUniqueId(), now, cfg);
                warn(l, p, b, left, now);
                if (left > 0) return;
            } else if (t.dist() <= cfg.range() && warned.computeIfAbsent(l.owner, k -> new HashSet<>()).add(p.getUniqueId())) {
                bases.chat(p, "turret-raider");
                bases.log("turret-raider", p, Map.of());
            }
        }
        if (turned) shoot(l, w, t, from, d, now);
    }

    private List<Target<LivingEntity>> candidates(Live l, World w, Base b, long now) {
        List<Target<LivingEntity>> all = new ArrayList<>();
        Location eye = eye(l, w);
        var area = bases.area(b);
        double r = cfg.range();
        for (LivingEntity e : w.getNearbyLivingEntities(eye, r, r, r)) {
            Location at = e.getLocation();
            boolean land = area.contains(w.getName(), at.getBlockX(), at.getBlockZ());
            Who who;
            if (e instanceof Player p) {
                if (l.foes.containsKey(p.getUniqueId())) continue;       // (below, from further away too)
                who = person(l, p, b, land, false, now);
            } else who = TurretRules.who(creature(e, land));
            if (who != Who.NOBODY) all.add(new Target<>(e, who, chest(e).distance(eye.toVector())));
        }
        l.foes.values().removeIf(t -> t < now);
        for (UUID u : l.foes.keySet()) {
            Player p = Bukkit.getPlayer(u);
            if (p == null || !p.getWorld().equals(w)) continue;
            Location at = p.getLocation();
            Who who = person(l, p, b, area.contains(w.getName(), at.getBlockX(), at.getBlockZ()), true, now);
            if (who != Who.NOBODY) all.add(new Target<>(p, who, chest(p).distance(eye.toVector()), who == Who.RAIDER));
        }
        return TurretRules.order(all, cfg);
    }

    /** {@code foe}: they shot at it, so an open car or a horse is no excuse. (In a closed car nobody can hurt it: {@link #hurt}.) */
    private Who person(Live l, Player p, Base b, boolean land, boolean foe, long now) {
        UUID u = p.getUniqueId();
        boolean car = foe ? inside(p) : p.isInsideVehicle(), ours = bases.ours(u, l.owner), raider = bases.raids().raider(l.owner, u);
        boolean ask = land && !ours && !raider;                           // (shops only matter for strangers)
        return TurretRules.who(new TurretRules.Person(plays(p), land, ours, raider, car,
                bases.raids().leaving(p), ask && bases.alarm().atShop(b, p.getLocation()), ask && bases.alarm().hasShop(b), now - calm.getOrDefault(u, now)), of(l.owner).strangers(), cfg);
    }

    /** In a closed car: no round gets to them. */
    private boolean inside(Player p) { return plugin.cars() != null && plugin.cars().shielded(p); }

    /** Playing, alive and visible to the others: no spectators, nobody in creative, no admin who hides. */
    private static boolean plays(Player p) {
        if (p.getGameMode() != GameMode.SURVIVAL && p.getGameMode() != GameMode.ADVENTURE || p.isDead() || p.isInvulnerable()) return false;
        return !hides(p);
    }

    /** An admin who hides: from everybody, from anybody who is online (in whichever world), or with the sign vanish plugins share. */
    private static boolean hides(Player p) {
        if (!p.isVisibleByDefault()) return true;
        for (Player o : Bukkit.getOnlinePlayers()) if (o != p && !o.canSee(p)) return true;
        return p.getMetadata("vanished").stream().anyMatch(org.bukkit.metadata.MetadataValue::asBoolean);
    }

    private static TurretRules.Creature creature(LivingEntity e, boolean land) {
        boolean neutral = e instanceof org.bukkit.entity.Enderman || e instanceof org.bukkit.entity.Piglin || e instanceof org.bukkit.entity.PigZombie;
        boolean boss = e instanceof org.bukkit.entity.Boss || e instanceof org.bukkit.entity.Warden || e instanceof org.bukkit.entity.ElderGuardian;
        boolean kept = e.customName() != null || e.isInvulnerable() || !e.hasAI() || e.isInsideVehicle() || !e.getPassengers().isEmpty()
                || e instanceof org.bukkit.entity.Mob m && m.isLeashed() || e instanceof org.bukkit.entity.ZombieVillager z && z.isConverting();
        return new TurretRules.Creature(e instanceof org.bukkit.entity.Enemy, neutral, boss, kept, land, !e.isDead());
    }

    /** Nothing in between: no block, no car, nobody it wouldn't shoot at. (Whoever stands behind the target isn't in between: a round never goes on.) */
    private boolean clear(Live l, World w, Vector from, Vector to, LivingEntity target, List<Target<LivingEntity>> all) {
        double far = to.length();
        if (far < 1e-3) return false;
        Vector dir = to.clone().multiply(1 / far);
        double out = TurretRules.leaves(PIVOT, dir.getX(), dir.getY(), dir.getZ()) + 0.01;
        Location start = from.clone().add(dir.clone().multiply(out)).toLocation(w);
        rays++;
        if (far > out && w.rayTraceBlocks(start, dir, far - out, FluidCollisionMode.NEVER, true) != null) return false;
        if (plugin.cars() != null && plugin.cars().bullet(target instanceof Player p ? p : null, start, dir, Math.max(0, far - out)) != null) return false;
        double near = Math.max(0.1, far - target.getWidth() / 2);
        BoundingBox line = BoundingBox.of(from, from.clone().add(to)).expand(0.6);
        for (Entity e : w.getNearbyEntities(line)) {
            if (e == target || e == target.getVehicle() || !(e instanceof LivingEntity v) || v.isDead() || v instanceof org.bukkit.entity.ArmorStand) continue;
            if (all.stream().anyMatch(x -> x.it() == v)) continue;       // (a crowd of zombies isn't each other's cover)
            if (v instanceof Player p && (p.getGameMode() == GameMode.SPECTATOR || hides(p))) continue;      // (holding its fire for nobody would show them)
            RayTraceResult hit = v.getBoundingBox().expand(0.35).rayTrace(from, dir, near);     // (wider than they are: a stray round mustn't look like a hit)
            if (hit != null) return false;
        }
        return true;
    }

    // ------------------------------------------------------------------ telling them
    /** The stranger it aims at: what it is, what to do, which way out is the shortest. No sound or colour needed to get it. */
    private void warn(Live l, Player p, Base b, long left, long now) {
        World w = p.getWorld();
        if (left > 0) {
            float pitch = 1.2f + 0.8f * (1 - left / (float) Math.max(1, cfg.warnMs()));
            w.playSound(eye(l, w), Sound.BLOCK_NOTE_BLOCK_BIT, SoundCategory.BLOCKS, 1f, pitch);
        }
        Long t = told.get(p.getUniqueId());
        if (t != null && now - t < 450) return;                          // (four of them aim: one line)
        told.put(p.getUniqueId(), now);
        Location at = p.getLocation();
        String way = out(bases.area(b), at.getX(), at.getZ(), at.getYaw());
        bases.bar(p, left > 0 ? "turret-warning" : p.getHealth() <= cfg.stopHealth() ? "turret-stopped" : "turret-shooting", Bases.ph("seconds", (left + 999) / 1000), Bases.ph("way", way));
        if (left == cfg.warnMs()) {
            plugin.guns().from(p, eye(l, w));                            // the red arc on the screen: over there
            bases.log("turret-warns", p, Map.of("owner", bases.book().get(l.owner).name()));
        }
    }

    private static final String[] ARROWS = {"↑", "↗", "→", "↘", "↓", "↙", "←", "↖"};

    /** "12 blocks →": the nearest border, seen from where they look. */
    static String out(fun.cuzzilla.smp.polish.core.BaseRules.Area a, double x, double z, float yaw) {
        double w = x - (a.x() - a.r()), e = a.x() + a.r() + 1 - x, n = z - (a.z() - a.r()), s = a.z() + a.r() + 1 - z, m = Math.min(Math.min(w, e), Math.min(n, s));
        double to = m == s ? 0 : m == w ? 90 : m == n ? 180 : -90;
        return Math.max(1, Math.round(m)) + " blocks " + ARROWS[(int) Math.floorMod(Math.round((to - yaw) / 45), 8L)];
    }

    /** Its owner's side hears that it is empty when they are there, at most every ten minutes. */
    private void empty(Live l, long now) {
        Long t = emptyTold.get(l.owner);
        if (t != null && now - t < 600_000) return;
        Player o = Bukkit.getPlayer(l.owner);
        if (o == null || !l.owner.equals(in.get(l.owner))) return;
        emptyTold.put(l.owner, now);
        bases.chat(o, "turret-empty", Bases.ph("x", l.at.x()), Bases.ph("y", l.at.y()), Bases.ph("z", l.at.z()));
    }

    // ------------------------------------------------------------------ the shot
    private void shoot(Live l, World w, Target<LivingEntity> t, Vector from, Vector to, long now) {
        LivingEntity v = t.it();
        double dmg = plugin.guns().soften(v, TurretRules.damage(t.who(), cfg), pen);
        dmg = TurretRules.allowed(t.who(), dmg, v.getHealth(), cfg);
        if (dmg <= 0.05) return;
        if (v instanceof Player p && !watch.hit(p.getUniqueId(), now, cfg)) return;           // (another one just did)
        l.spent++;
        float[] a = TurretRules.aim(to.getX(), to.getY(), to.getZ());
        double[] d = fun.cuzzilla.smp.polish.core.GunMath.direction(a[0], a[1], TurretRules.spread(spread, t.dist(), l.last == v ? l.across : 0, cfg), ThreadLocalRandom.current().nextLong(), 0);
        Vector dir = new Vector(d[0], d[1], d[2]);
        double far = to.length();
        boolean hit = v.getBoundingBox().rayTrace(from, dir, far + 2) != null;
        Vector end = from.clone().add(dir.clone().multiply(far));        // (a miss flies past them and no further: whoever is behind isn't aimed at)
        look(l, BaseItems.TURRET_FIRE);
        l.fired = now;
        plugin.guns().turretShot(l.head, end, Math.max(awakeBlocks, far + 8));
        bases.log("turret-shot", v instanceof Player p ? p : null, Map.of("at", l.at.key(), "who", t.who().name(), "type", v.getType().name(), "hit", hit, "damage", dmg, "dist", t.dist(), "across", l.across));
        if (!hit) return;
        if (!(v instanceof Player)) v.getPersistentDataContainer().set(SHOT, PersistentDataType.BYTE, (byte) 1);
        List<ItemStack> theirs = v instanceof Player ? List.of() : picked(v);
        shooting = true;
        dropped = theirs;
        try {
            if (v instanceof Player p && v.getHealth() + v.getAbsorptionAmount() <= dmg) p.setKiller(null);      // (nobody gets the kill)
            plugin.guns().turretHit(v, dmg);
        } finally {
            shooting = false;
        }
        if (v instanceof Player p && !p.isDead()) plugin.guns().from(p, eye(l, w));
    }

    private List<ItemStack> dropped = List.of();

    /** What this creature picked up from the ground: somebody's, whoever killed it. */
    private static List<ItemStack> picked(LivingEntity v) {
        var q = v.getEquipment();
        List<ItemStack> l = new ArrayList<>();
        if (q == null) return l;
        for (EquipmentSlot s : new EquipmentSlot[]{EquipmentSlot.HAND, EquipmentSlot.OFF_HAND, EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET})
            if (q.getDropChance(s) >= 1 && !q.getItem(s).isEmpty()) l.add(q.getItem(s).clone());
        return l;
    }

    /** No shove: a hit from nobody would push them in a random direction (raiders were pushed past the turret they were breaking). */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    void onShove(io.papermc.paper.event.entity.EntityKnockbackEvent e) {
        if (shooting) e.setCancelled(true);
    }

    /** What only turrets fought leaves nothing and no XP, however it died in the end; what it had picked up from the ground stays. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    void onKill(EntityDeathEvent e) {
        LivingEntity v = e.getEntity();
        if (v instanceof Player || !v.getPersistentDataContainer().has(SHOT) || v.getKiller() != null) return;
        List<ItemStack> theirs = shooting ? dropped : picked(v);
        e.getDrops().clear();
        e.getDrops().addAll(theirs);
        e.setDroppedExp(0);
        bases.log("turret-killed", null, Map.of("type", v.getType().name(), "kept", theirs.size()));
    }

    /** The line everybody reads names nobody and no place. */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    void onDeath(PlayerDeathEvent e) {
        if (!shooting) return;
        e.getEntity().setKiller(null);
        e.deathMessage(plugin.messenger().render("turret-death", Messenger.Channel.CHAT, Bases.ph("name", e.getEntity().getName())));
        bases.log("turret-death", e.getEntity(), Map.of());
    }

    // ------------------------------------------------------------------ in a raid
    /** Raiders can hurt this block now: a whole turret of a base that is being raided. */
    boolean target(UUID owner, Block b) {
        One t = at(b);
        Live l = t == null ? null : live.get(t.key());
        return l != null && l.owner.equals(owner) && !l.broken && on;
    }

    /** A raider's bullet, blast or hands. */
    void hurt(Player by, Block b, double amount, String how) {
        One t = at(b);
        Live l = t == null ? null : live.get(t.key());
        if (l == null || amount <= 0) return;
        World w = b.getWorld();
        w.spawnParticle(Particle.ELECTRIC_SPARK, eye(l, w), 6, 0.25, 0.2, 0.25, 0.05);
        w.playSound(eye(l, w), Sound.BLOCK_COPPER_HIT, SoundCategory.BLOCKS, 0.8f, 0.7f);
        if (l.broken || !on || !bases.raids().mayRaid(by, l.owner)) return;
        // it never shoots at anybody outside the land, so nobody breaks it from there either
        Base b0 = bases.baseOf(l.owner);
        Location from = by.getLocation();
        if (b0 == null) return;
        if (!bases.area(b0).contains(from.getWorld().getName(), from.getBlockX(), from.getBlockZ())) {
            if (cant(by, "turret-from-outside")) {                          // where "inside" begins, right then
                bases.border().show(by, bases.area(b0), false, 10);
                bases.log("turret-edge", by, Map.of());
            }
            return;
        }
        // and whom it can't shoot back at can't hurt it: from too far away, or from inside a closed car
        double dist = from.getWorld().equals(w) ? chest(by).distance(eye(l, w).toVector()) : Double.MAX_VALUE;
        if (!TurretRules.inReach(dist, cfg)) { cant(by, "turret-too-far"); return; }
        if (inside(by)) { cant(by, "turret-from-car"); return; }
        bases.raids().act(by, l.owner);
        l.hurt += amount;
        if (l.hurt < health && of(l.owner).on() && rounds(l) > 0) {
            l.foes.put(by.getUniqueId(), bases.now() + cfg.backMs());
            l.awake = true;
            if (dist > cfg.range() && backTold.computeIfAbsent(l.owner, k -> new HashSet<>()).add(by.getUniqueId())) {
                bases.chat(by, "turret-back");
                bases.log("turret-back", by, Map.of("dist", dist));
            }
        }
        double left = Math.max(0, 1 - l.hurt / health);
        bases.log("turret-hurt", by, Map.of("how", how, "amount", amount, "left", left));
        if (left > 0) {
            int n = (int) Math.ceil(left * 10);
            bases.bar(by, "turret-hurt", Bases.ph("bar", "▮".repeat(n) + "▯".repeat(10 - n)), Bases.ph("percent", (int) Math.ceil(left * 100)));
            return;
        }
        l.broken = true;
        rest(l);
        w.playSound(eye(l, w), Sound.ENTITY_GENERIC_EXPLODE, SoundCategory.BLOCKS, 0.7f, 1.5f);
        w.spawnParticle(Particle.LARGE_SMOKE, eye(l, w), 20, 0.3, 0.3, 0.3, 0.02);
        w.spawnParticle(Particle.EXPLOSION, eye(l, w), 1);
        String name = bases.book().get(l.owner).name();
        int whole = (int) live.values().stream().filter(x -> x.owner.equals(l.owner) && !x.broken).count();
        String rest = whole == 0 ? "that was the last one" : whole + " left";
        bases.log("turret-broken", by, Map.of("owner", name, "whole", whole));
        for (Player p : Bukkit.getOnlinePlayers()) {
            UUID u = p.getUniqueId();
            if (u.equals(l.owner)) bases.chat(p, "turret-broken", Bases.ph("left", rest));
            else if (bases.ours(u, l.owner)) bases.chat(p, "turret-broken-friend", Bases.ph("name", name), Bases.ph("left", rest));
            else if (bases.raids().raider(l.owner, u)) bases.chat(p, "turret-broken-raider", Bases.ph("left", rest));
        }
    }

    /** Why their shot did nothing, at most every eight seconds; in chat: a raid writes over the line above the hotbar every second. */
    private boolean cant(Player by, String why) {
        Map<String, Long> m = cant.computeIfAbsent(by.getUniqueId(), k -> new HashMap<>());
        Long t = m.get(why);
        if (t != null && bases.now() - t <= 8000) return false;
        m.put(why, bases.now());
        bases.chat(by, why, Bases.ph("blocks", (int) Math.max(cfg.range(), cfg.back())));
        bases.log("turret-cant", by, Map.of("why", why));
        return true;
    }

    /** Held with the mine button, for this many seconds in all. */
    double byHand() { return health / Math.max(0.25, num("mine-seconds", 6)) / 4; }

    /** A blast: every turret its light reaches. */
    void blast(Player by, Location at, double r, java.util.function.DoubleUnaryOperator damage) {
        if (!on || live.isEmpty()) return;
        for (Live l : List.copyOf(live.values())) {
            World w = world(l);
            if (w == null || !w.equals(at.getWorld())) continue;
            Location eye = eye(l, w);
            double d = eye.distance(at);
            if (d > r) continue;
            Block b = w.getBlockAt(l.at.x(), l.at.y(), l.at.z());
            RayTraceResult hit = d < 0.3 ? null : w.rayTraceBlocks(at, eye.toVector().subtract(at.toVector()), d, FluidCollisionMode.NEVER, true);
            if (hit == null || b.equals(hit.getHitBlock())) hurt(by, b, damage.applyAsDouble(d) * num("grenade-times", 2), "grenade");
        }
    }

    /** The raid is over: whole again, with the walls. */
    void mend(UUID owner) {
        warned.remove(owner);
        backTold.remove(owner);
        for (Live l : live.values()) if (l.owner.equals(owner)) {
            l.foes.clear();
            l.hurt = 0;
            if (!l.broken) continue;
            l.broken = false;
            rest(l);
        }
        write(owner);
    }

    // ------------------------------------------------------------------ rounds
    /** What was fired since the last time goes into the record. False: it couldn't, nothing may happen to them now. */
    boolean write(UUID owner) {
        Map<String, Integer> n = new HashMap<>();
        for (Live l : live.values()) if (l.owner.equals(owner) && l.spent > 0) n.put(l.at.key(), l.spent);
        if (n.isEmpty()) return true;
        if (!bases.book().change(owner, r -> r.withTurrets(minus(r.turrets(), n)))) return false;
        n.forEach((k, x) -> live.get(k).spent -= x);
        return true;
    }

    private static Turrets minus(Turrets t, Map<String, Integer> n) {
        for (var e : n.entrySet()) t = t.rounds(e.getKey(), r -> r - e.getValue());
        return t;
    }

    private void writeAll() {
        Set<UUID> who = new HashSet<>();
        for (Live l : live.values()) if (l.spent > 0) who.add(l.owner);
        if (who.isEmpty() || bases.busy(null)) return;
        for (UUID u : who) write(u);
    }

    private Stack one() { return ShopFiles.stack(plugin.guns().ammo("rifle", 1)); }

    /** As many rounds as they have and it holds. A friend's go by way of their own record: owed back to them until the turret has them. */
    int load(Player p, String key) {
        UUID me = p.getUniqueId();
        sync();
        Live l = live.get(key);
        if (l == null || !on || !bases.ours(me, l.owner)) { bases.bar(p, "turret-gone"); return 0; }
        if (bases.busy(p) || bases.book().held(l.owner) || !write(l.owner)) { bases.bar(p, "base-busy"); return 0; }
        Stack[] slots = bases.slots(p);
        boolean free = p.getGameMode() == GameMode.CREATIVE;
        int room = capacity() - rounds(l), n = free ? room : (int) Math.min(room, ShopItems.count(slots, one().kind()));
        if (n <= 0) { bases.bar(p, room <= 0 ? "turret-full" : "turret-no-rounds"); return 0; }
        Stack[] after = free ? slots : BaseBook.without(slots, one(), n, p.getInventory().getHeldItemSlot());
        if (after == null) { bases.bar(p, "turret-no-rounds"); return 0; }
        boolean ok;
        if (me.equals(l.owner)) ok = bases.commit(p, after, r -> r.withTurrets(r.turrets().rounds(key, x -> x + n)), "turret-load") == BaseBook.Result.OK;
        else {
            String id = UUID.randomUUID().toString();
            ok = bases.commit(p, after, r -> free ? r : r.withName(p.getName()).plus(new Owed(id, Kind.ROUNDS, n, null, true)), "turret-load") == BaseBook.Result.OK;
            if (ok) {
                bases.crash("rounds");
                Map<UUID, java.util.function.UnaryOperator<BaseBook.Rec>> both = new LinkedHashMap<>();
                both.put(me, r -> r.minus(id));
                both.put(l.owner, r -> r.withTurrets(r.turrets().rounds(key, x -> x + n)));
                ok = bases.book().change(both);                          // (no: they come back to the friend by themselves)
            }
        }
        if (!ok) { bases.bar(p, "base-failed"); return 0; }
        emptyTold.remove(l.owner);
        rest(l);
        p.playSound(p.getLocation(), Sound.ITEM_CROSSBOW_LOADING_END, SoundCategory.PLAYERS, 0.8f, 0.9f);
        bases.bar(p, "turret-loaded", Bases.ph("count", n), Bases.ph("rounds", rounds(l)), Bases.ph("max", capacity()));
        return n;
    }

    /** Its owner takes rounds out, as many as there is room for. */
    int unload(Player p, String key) {
        UUID me = p.getUniqueId();
        sync();
        Live l = live.get(key);
        if (l == null || !l.owner.equals(me)) { bases.bar(p, "turret-gone"); return 0; }
        if (bases.busy(p) || !write(me)) { bases.bar(p, "base-busy"); return 0; }
        Stack[] after = ShopItems.copy(bases.slots(p));
        int all = rounds(l), n = all - (int) ShopItems.put(after, one(), all);
        if (n <= 0) { bases.bar(p, all == 0 ? "turret-none-in" : "base-down-room"); return 0; }
        if (bases.commit(p, after, r -> r.withTurrets(r.turrets().rounds(key, x -> x - n)), "turret-unload") != BaseBook.Result.OK) { bases.bar(p, "base-failed"); return 0; }
        rest(l);
        bases.bar(p, "turret-unloaded", Bases.ph("count", n));
        return n;
    }

    // ------------------------------------------------------------------ putting one up and taking it down
    private String refusal(Player p, Block b) {
        UUID me = p.getUniqueId();
        BaseBook.Rec r = bases.book().get(me);
        Bases.Found f = bases.at(b);
        if (!bases.on(b.getWorld())) return "base-world";
        if (!on) return "turret-closed";
        if (f != null && !f.owner().equals(me)) return "turret-friends-base";
        if (r.base() == null) return "turret-no-base";
        if (f == null) return "turret-outside";
        if (r.turrets().all().size() >= most()) return "turret-most";
        if (!BaseAlarm.open(b)) return "turret-walled";
        if (bases.raids().running(me)) return "base-jam-raid";
        return bases.walls().restoring(me) || bases.busy(p) ? "base-busy" : null;
    }

    int most() { return (int) num("count", 4); }

    /** As with the base block: the event only says where, and the item is taken in the same step that puts it up. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onPlace(BlockPlaceEvent e) {
        if (!BaseItems.isTurret(e.getItemInHand())) return;
        e.setCancelled(true);
        Player p = e.getPlayer();
        if (e.getHand() != EquipmentSlot.HAND) { bases.bar(p, "turret-main-hand"); return; }
        Block b = e.getBlockPlaced();
        Bukkit.getScheduler().runTask(plugin, () -> place(p, b));
    }

    private void place(Player p, Block b) {
        ItemStack held = p.getInventory().getItemInMainHand();
        UUID me = p.getUniqueId();
        if (!p.isOnline() || p.isDead() || !BaseItems.isTurret(held) || !b.isReplaceable()) return;
        String no = refusal(p, b);
        if (no != null) {
            bases.bar(p, no, Bases.ph("count", most()));
            p.playSound(p.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, SoundCategory.PLAYERS, 0.5f, 0.6f);
            bases.log("turret-refused", p, Map.of("why", no));
            return;
        }
        int in = BaseItems.roundsIn(held);
        Stack[] slots = bases.slots(p);
        Stack[] after = p.getGameMode() == GameMode.CREATIVE ? slots : BaseBook.without(slots, ShopFiles.stack(held.asOne()), 1, p.getInventory().getHeldItemSlot());
        One t = new One(b.getWorld().getName(), b.getX(), b.getY(), b.getZ(), in);
        if (after == null || bases.commit(p, after, r -> r.withTurrets(r.turrets().plus(t)), "turret-place") != BaseBook.Result.OK) {
            bases.bar(p, "base-failed");
            return;
        }
        sync();
        Live l = live.get(t.key());
        l.yaw = Math.round(p.getYaw() / 90f) * 90f;                      // (away from whoever puts it up)
        bases.stand(me);
        rest(l);
        placedAt.put(me, bases.now());
        b.getWorld().playSound(b.getLocation().add(0.5, 0.5, 0.5), Sound.BLOCK_ANVIL_PLACE, SoundCategory.BLOCKS, 0.4f, 1.6f);
        bases.chat(p, in > 0 ? "turret-placed" : "turret-placed-empty", Bases.ph("rounds", in));
        plugin.howTo().offer(p, "turret");
    }

    /** Its owner takes it down: into their inventory, with the rounds that are in it. */
    boolean takeDown(Player p, String key) {
        UUID me = p.getUniqueId();
        sync();
        Live l = live.get(key);
        if (l == null || !l.owner.equals(me)) { bases.bar(p, "turret-gone"); return false; }
        String no = bases.raids().running(me) ? "base-jam-raid" : bases.walls().restoring(me) || bases.busy(p) || !write(me) ? "base-busy" : null;
        Stack[] after = no != null ? null : BaseBook.with(bases.slots(p), ShopFiles.stack(bases.items().turret(rounds(l))));
        if (no == null && after == null) no = "base-down-room";
        if (no != null) { bases.bar(p, no); return false; }
        if (bases.commit(p, after, r -> r.withTurrets(r.turrets().minus(key)), "turret-down") != BaseBook.Result.OK) { bases.bar(p, "base-failed"); return false; }
        sync();
        bases.clear(l.at);
        bases.bar(p, "turret-down");
        p.playSound(p.getLocation(), Sound.BLOCK_ANVIL_PLACE, SoundCategory.PLAYERS, 0.3f, 1.9f);
        return true;
    }

    /** Only somebody in creative could. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    void onBreak(BlockBreakEvent e) {
        if (at(e.getBlock()) == null) return;
        e.setCancelled(true);
        bases.bar(e.getPlayer(), "turret-use-menu");
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onMine(BlockDamageEvent e) {
        One t = at(e.getBlock());
        Player p = e.getPlayer();
        if (t == null || !bases.ours(p.getUniqueId(), owner(t))) return;
        long now = System.currentTimeMillis();
        Long x = told.put(p.getUniqueId(), now);
        if (x == null || now - x > 2000) bases.bar(p, "turret-use-menu");
    }

    @EventHandler(priority = EventPriority.HIGH)
    void onUse(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        One t = at(e.getClickedBlock());
        if (t == null) return;
        Player p = e.getPlayer();
        UUID me = p.getUniqueId(), owner = owner(t);
        if (p.isSneaking() && e.getItem() != null && e.getItem().getType().isBlock()) return;    // building against it
        boolean ours = bases.ours(me, owner);
        if (!ours && bases.items().isCharge(e.getItem())) return;           // (the charge works on any block)
        e.setCancelled(true);
        if (e.getHand() != EquipmentSlot.HAND) return;
        Long placed = placedAt.get(me);                                     // (the click that put it up repeats while held)
        if (placed != null && bases.now() - placed < 1500) return;
        if (!ours) { bases.guard().tell(p, bases.at(e.getClickedBlock())); return; }
        if (e.getItem() != null && "rifle".equals(plugin.guns().ammoOf(e.getItem()))) {
            placedAt.put(me, bases.now() - 1000);
            load(p, t.key());
        } else bases.menu().turret(p, t.key());
    }

    @EventHandler
    void onQuit(PlayerQuitEvent e) {
        UUID u = e.getPlayer().getUniqueId();
        placedAt.remove(u);
        told.remove(u);
        cant.remove(u);
        for (Live l : live.values()) if (l.target == e.getPlayer()) rest(l);
    }

    // ------------------------------------------------------------------ its menu's buttons
    void turnOn(Player p, boolean yes) { set(p, t -> t.withOn(yes)); }
    void strangers(Player p, boolean yes) { set(p, t -> t.withStrangers(yes)); }

    private void set(Player p, java.util.function.UnaryOperator<Turrets> to) {
        UUID me = p.getUniqueId();
        if (!bases.book().change(me, r -> r.withTurrets(to.apply(r.turrets())))) { bases.bar(p, "base-failed"); return; }
        for (Live l : live.values()) if (l.owner.equals(me)) rest(l);
    }

    int roundsAt(String key) {
        Live l = live.get(key);
        return l == null ? 0 : rounds(l);
    }

    boolean brokenAt(String key) {
        Live l = live.get(key);
        return l != null && l.broken;
    }

    /** The word behind it in a list: how it is. */
    String word(One t) {
        return brokenAt(t.key()) ? "broken" : !open(t) ? "walled in" : roundsAt(t.key()) == 0 ? "empty" : roundsAt(t.key()) + " rounds";
    }

    /** It has room to see: at least one side of it is open. */
    boolean open(One t) {
        World w = Bukkit.getWorld(t.world());
        return w == null || !w.isChunkLoaded(t.x() >> 4, t.z() >> 4) || BaseAlarm.open(w.getBlockAt(t.x(), t.y(), t.z()));
    }

    /** "12 NE", "base block": which one it is, seen from the base block; short, it stands on half a button with "256 rounds". */
    String where(One t) {
        Base b = bases.baseOf(owner(t));
        return b == null ? "" : TurretRules.where(t.x() - b.x(), t.z() - b.z());
    }

    void shutdown() {
        for (UUID u : Set.copyOf(live.values().stream().map(l -> l.owner).toList())) write(u);
        live.values().forEach(this::unhead);
    }

    // ------------------------------------------------------------------ test hooks
    Map<String, Object> state(UUID owner) {
        Turrets t = of(owner);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("on", t.on());
        m.put("strangers", t.strangers());
        List<Map<String, Object>> l = new ArrayList<>();
        for (One o : t.all()) {
            Live x = live.get(o.key());
            Map<String, Object> n = new LinkedHashMap<>();
            n.put("at", List.of(o.x(), o.y(), o.z()));
            n.put("rounds", x == null ? o.rounds() : rounds(x));
            n.put("written", o.rounds());
            n.put("broken", x != null && x.broken);
            n.put("awake", x != null && x.awake);
            n.put("target", x == null || x.target == null ? "" : x.target.getName());
            n.put("yaw", x == null ? 0 : x.yaw);
            n.put("pitch", x == null ? 0 : x.pitch);
            n.put("look", x == null || x.look == null ? "" : x.look.getKey());
            n.put("heads", x == null || world(x) == null ? 0 : world(x).getNearbyEntitiesByType(ItemDisplay.class, eye(x, world(x)), 0.3).stream()
                    .filter(d -> d.getPersistentDataContainer().has(HEAD)).count());
            l.add(n);
        }
        m.put("all", l);
        return m;
    }

    void reset() {
        sync();
        for (Live l : live.values()) { l.spent = 0; l.hurt = 0; l.broken = false; l.target = null; }
        watch.clear();
        warned.clear();
        placedAt.clear();
        told.clear();
        emptyTold.clear();
        cant.clear();
        backTold.clear();
    }

    private void hooks() {
        TestHooks t = plugin.testHooks();
        t.state("turret-item", a -> {                                    // `<player> <rounds>`
            String[] v = a.trim().split("\\s+");
            Bukkit.getPlayerExact(v[0]).getInventory().addItem(bases.items().turret(Integer.parseInt(v[1])));
            return Map.of("ok", true);
        });
        t.state("turret-rounds", a -> {                                  // `<player> <n>`: rifle rounds
            String[] v = a.trim().split("\\s+");
            for (int n = Integer.parseInt(v[1]); n > 0; n -= 64) Bukkit.getPlayerExact(v[0]).getInventory().addItem(plugin.guns().ammo("rifle", Math.min(64, n)));
            return Map.of("ok", true);
        });
        t.state("turret-do", a -> {                                      // `<player> load|unload|down|on|off|strangers|monsters [<world:x:y:z>]`: the menu's buttons
            String[] v = a.trim().split("\\s+");
            Player p = Bukkit.getPlayerExact(v[0]);
            return Map.of("did", switch (v[1]) {
                case "load" -> load(p, v[2]);
                case "unload" -> unload(p, v[2]);
                case "down" -> takeDown(p, v[2]) ? 1 : 0;
                case "on", "off" -> { turnOn(p, v[1].equals("on")); yield 1; }
                default -> { strangers(p, v[1].equals("strangers")); yield 1; }
            });
        });
        t.state("turret-admin", a -> {                                   // `<player> default|each|flag|off`: an admin hides, the ways there are for it
            String[] v = a.trim().split("\\s+");
            Player p = Bukkit.getPlayerExact(v[0]);
            p.setVisibleByDefault(!v[1].equals("default"));
            for (Player o : Bukkit.getOnlinePlayers()) if (o != p) { if (v[1].equals("each")) o.hidePlayer(plugin, p); else o.showPlayer(plugin, p); }
            if (v[1].equals("flag")) p.setMetadata("vanished", new org.bukkit.metadata.FixedMetadataValue(plugin, true)); else p.removeMetadata("vanished", plugin);
            return Map.of("ok", true);
        });
        t.state("turret-hurt", a -> {                                    // `<raider> <x> <y> <z> <damage>`
            String[] v = a.trim().split("\\s+");
            Player p = Bukkit.getPlayerExact(v[0]);
            hurt(p, p.getWorld().getBlockAt(Integer.parseInt(v[1]), Integer.parseInt(v[2]), Integer.parseInt(v[3])), Double.parseDouble(v[4]), "test");
            return Map.of("ok", true);
        });
        t.state("turret-cost", a -> {                                    // µs per tick since the last call, the longest, how many are awake
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("average-us", cost[1] == 0 ? 0 : cost[0] / 1000.0 / cost[1]);
            m.put("longest-us", cost[2] / 1000.0);
            m.put("ticks", cost[1]);
            m.put("awake", live.values().stream().filter(l -> l.awake).count());
            m.put("aiming", live.values().stream().filter(l -> l.target != null).count());
            m.put("all", live.size());
            cost = new long[3];
            return m;
        });
        t.state("turret-many", a -> {                                    // `<base of> <x y z>...`: turrets with rounds straight into the record (measuring)
            String[] v = a.trim().split("\\s+");
            UUID u = Bukkit.getOfflinePlayer(v[0]).getUniqueId();
            for (int i = 1; i + 2 < v.length; i += 3) {
                One o = new One(bases.baseOf(u).world(), Integer.parseInt(v[i]), Integer.parseInt(v[i + 1]), Integer.parseInt(v[i + 2]), capacity());
                bases.book().change(u, r -> r.withTurrets(r.turrets().minus(o.key()).plus(o)));
            }
            sync();
            bases.stand(u);
            return Map.of("all", live.size());
        });
    }
}
