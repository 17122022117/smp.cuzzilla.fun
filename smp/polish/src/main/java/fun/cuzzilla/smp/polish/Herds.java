package fun.cuzzilla.smp.polish;

import com.destroystokyo.paper.event.entity.EntityAddToWorldEvent;
import com.destroystokyo.paper.event.entity.EntityRemoveFromWorldEvent;
import fun.cuzzilla.smp.polish.core.HerdRules;
import fun.cuzzilla.smp.polish.core.PenFill;
import io.papermc.paper.event.entity.EntityDyeEvent;
import io.papermc.paper.event.player.PlayerNameEntityEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.GameEvent;
import org.bukkit.GameRules;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Openable;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.Animals;
import org.bukkit.entity.Chicken;
import org.bukkit.entity.Cow;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Pig;
import org.bukkit.entity.Player;
import org.bukkit.entity.Sheep;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockShearEntityEvent;
import org.bukkit.event.entity.AreaEffectCloudApplyEvent;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityBreedEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityEnterLoveModeEvent;
import org.bukkit.event.entity.EntityMountEvent;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.event.entity.EntitySpawnEvent;
import org.bukkit.event.entity.EntityTargetLivingEntityEvent;
import org.bukkit.event.entity.EntityTargetEvent;
import org.bukkit.event.entity.EntityTransformEvent;
import org.bukkit.event.entity.EntityUnleashEvent;
import org.bukkit.event.entity.PlayerLeashEntityEvent;
import org.bukkit.event.entity.PotionSplashEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.entity.SheepDyeWoolEvent;
import org.bukkit.event.entity.SheepRegrowWoolEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerShearEntityEvent;
import org.bukkit.event.vehicle.VehicleEnterEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.loot.LootContext;
import org.bukkit.loot.LootTable;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.logging.Level;

/**
 * Animal stacking (docs/DECISIONS.md § Animals that stand together): cows, pigs, sheep and chickens of one kind that stand
 * together in a pen are one entity with a "×12" tag.
 * <p>
 * One of them, the <b>front</b>, is a real animal and does everything vanilla does. The others are kept <b>whole</b> in the
 * front's own data, each as the bytes a chunk save would write (health, variant, ids, everything), so there is no second
 * file that could disagree with the world: front and others are saved, unloaded and lost together, in one write.
 * What only one animal would do or suffer happens to the front (killing it brings out the next one); before anything makes
 * it different from the others (shears, a name, a lead, love) the others step out as their own stack ({@link #peel});
 * what would have met every animal on the spot (lava, a fall, TNT) meets each of them, as real animals ({@link #apart}).
 * <p>
 * <b>After a crash</b> an animal that walked can be on disk twice: chunks are saved at different moments. Paper then deletes
 * the one that loads second when both carry the same uuid, and a stack would take everyone inside with it. So one uuid
 * always stands for the same animals: whenever somebody joins or steps out, the front goes on with a new one
 * ({@link #joinAll}, {@link #renew}; who it really is stays in {@link #SELF}). Both copies come in, and {@link #take} goes
 * through them animal by animal: each one stays once.
 */
final class Herds implements Listener {
    static final NamespacedKey KIND = new NamespacedKey("smp", "herd-kind");     // what they all are (kind())
    static final NamespacedKey REST = new NamespacedKey("smp", "herd");          // the others: a list of entity bytes
    static final NamespacedKey IDS = new NamespacedKey("smp", "herd-ids");       // ... their uuids (two longs each)
    static final NamespacedKey EGGS = new NamespacedKey("smp", "herd-eggs");     // ... chickens: ticks to the next egg
    static final NamespacedKey SELF = new NamespacedKey("smp", "herd-self");     // who a front is: its uuid is a new one (joinAll)
    private static final Set<NamespacedKey> STACK = Set.of(KIND, REST, IDS, EGGS), OURS = Set.of(KIND, REST, IDS, EGGS, SELF);
    private static final NamespacedKey TAG = new NamespacedKey("smp", "herd-tag");
    private static final int PASS_TICKS = 100;
    private static final long BUDGET_NANOS = 1_500_000;
    private static final int PER_SPOT = 8, CROWD = 24;         // vanilla crushes the 25th on one spot

    /** One of the others: its whole self, and the one number that keeps moving while it waits. */
    private record Kept(UUID id, byte[] data, int egg) {}

    private static final class Herd {
        final UUID front;
        final String kind;
        final List<Kept> rest;
        UUID tag;
        int egg, lived;                 // the front's egg timer + age at the last look
        long openSince = -1;            // since when it has been standing in the open

        Herd(LivingEntity front, String kind, List<Kept> rest) {
            this.front = front.getUniqueId();
            this.kind = kind;
            this.rest = rest;
            this.lived = front.getTicksLived();
            this.egg = front instanceof Chicken c ? c.getEggLayTime() : 0;
        }

        int size() { return rest.size() + 1; }
    }

    private final SmpPolish plugin;
    private final Map<UUID, Herd> herds = new HashMap<>();            // front -> its stack (loaded ones)
    private final Map<UUID, UUID> keptBy = new HashMap<>();           // one of the others -> the front that keeps it
    private final Map<UUID, UUID> aliases = new HashMap<>();          // who it is -> the entity, for those with a newer uuid
    private final Map<UUID, Long> bothered = new HashMap<>();         // animal -> when somebody last did something with it
    private final Map<UUID, Long> pennedSince = new HashMap<>();
    private final Map<BlockData, Integer> tops = new HashMap<>();
    private final Set<UUID> left = new HashSet<>();                   // fronts somebody stepped away from: due for a new uuid
    private final ArrayDeque<Runnable> jobs = new ArrayDeque<>();
    private boolean ownSpawn, ownRemove;
    private long merges, releases, duplicates, lost;

    Herds(SmpPolish plugin) {
        this.plugin = plugin;
        for (World w : Bukkit.getWorlds())
            for (Animals a : animals(w)) take(a);
        Bukkit.getScheduler().runTaskTimer(plugin, this::second, 20, 20);
        Bukkit.getScheduler().runTaskTimer(plugin, this::look, PASS_TICKS, PASS_TICKS);
        Bukkit.getScheduler().runTaskTimer(plugin, this::work, 1, 1);
        new HerdHooks(plugin, this);
    }

    // ------------------------------------------------------------------ what counts
    boolean enabled(World w) {
        return plugin.settings().on("animal-stacking.enabled") && plugin.settings().play(w) && !plugin.museum().here(w);
    }

    private int num(String key) {
        return plugin.settings().merged().getInt("animal-stacking." + key);
    }

    private double dec(String key) {
        return plugin.settings().merged().getDouble("animal-stacking." + key);
    }

    static Collection<Animals> animals(World w) {
        List<Animals> out = new ArrayList<>();
        for (Entity e : w.getEntitiesByClasses(Cow.class, Pig.class, Sheep.class, Chicken.class)) if (ours(e)) out.add((Animals) e);
        return out;
    }

    private static boolean ours(Entity e) {
        return e != null && switch (e.getType()) { case COW, PIG, SHEEP, CHICKEN -> true; default -> false; };
    }

    /** How many animals this entity is: the farm and chunk caps count with it. */
    int size(Entity e) {
        Herd h = herds.get(e.getUniqueId());
        return h == null ? 1 : h.size();
    }

    boolean stacked(Entity e) {
        return herds.containsKey(e.getUniqueId());
    }

    /** Animals with the same kind look and act the same: species, variant, wool colour, shorn or not. */
    static String kind(Animals a) {
        return switch (a) {
            case Cow c -> "cow/" + c.getVariant().getKey().getKey();
            case Pig p -> "pig/" + p.getVariant().getKey().getKey();
            case Chicken c -> "chicken/" + c.getVariant().getKey().getKey();
            case Sheep s -> "sheep/" + s.getColor() + (s.isSheared() ? "/shorn" : "");
            default -> "";
        };
    }

    /** Something about it makes it more than one of many: a name, a lead, a saddle, a rider, a calf, somebody's data on it. */
    private boolean special(Animals a) {
        if (a.customName() != null || a.isLeashed() || !a.isAdult() || a.getAge() != 0 || a.getAgeLock() || a.isLoveMode()) return true;
        if (a.isInsideVehicle() || !a.getScoreboardTags().isEmpty() || !a.isPersistent()) return true;
        if (a.isInvulnerable() || !a.hasAI() || a.isSilent() || a.isGlowing() || !a.hasGravity() || a.isInvisible()) return true;
        if (a instanceof Chicken c && c.isChickenJockey()) return true;
        for (Entity p : a.getPassengers()) if (!isTag(p)) return true;
        for (NamespacedKey k : a.getPersistentDataContainer().getKeys()) if (!OURS.contains(k)) return true;
        var eq = a.getEquipment();
        if (eq != null) for (var slot : org.bukkit.inventory.EquipmentSlot.values())
            if (a.canUseEquipmentSlot(slot) && !eq.getItem(slot).isEmpty()) return true;
        return Bukkit.getScoreboardManager().getMainScoreboard().getEntityTeam(a) != null;
    }

    /** Fit to join others right now: nothing special, nothing going on. */
    private boolean plain(Animals a) {
        return a.isValid() && a.getHealth() > 0 && !special(a) && a.getFireTicks() <= 0 && a.getActivePotionEffects().isEmpty();
    }

    /** Which animal this is: its first uuid, whatever entity it is now. */
    static UUID self(Entity e) {
        String s = e.getPersistentDataContainer().get(SELF, PersistentDataType.STRING);
        return s == null ? e.getUniqueId() : UUID.fromString(s);
    }

    private void known(Animals a) {
        UUID who = self(a);
        if (!who.equals(a.getUniqueId())) aliases.put(who, a.getUniqueId());
    }

    /** That animal is in the world: on its own feet (another entity than {@code but}) or in a stack. */
    private boolean here(UUID who, Entity but) {
        if (keptBy.containsKey(who)) return true;
        for (UUID u : new UUID[] {who, aliases.get(who)}) {
            Entity e = u == null ? null : Bukkit.getEntity(u);
            if (e != null && !e.equals(but) && e.isValid()) return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ the data on the front
    private void store(Animals front, Herd h) {
        PersistentDataContainer pdc = front.getPersistentDataContainer();
        if (h == null || h.rest.isEmpty()) {
            for (NamespacedKey k : STACK) pdc.remove(k);
            return;
        }
        long[] ids = new long[h.rest.size() * 2];
        List<byte[]> data = new ArrayList<>(h.rest.size());
        for (int i = 0; i < h.rest.size(); i++) {
            Kept k = h.rest.get(i);
            ids[2 * i] = k.id.getMostSignificantBits();
            ids[2 * i + 1] = k.id.getLeastSignificantBits();
            data.add(k.data);
        }
        pdc.set(KIND, PersistentDataType.STRING, h.kind);
        pdc.set(IDS, PersistentDataType.LONG_ARRAY, ids);
        pdc.set(REST, PersistentDataType.LIST.byteArrays(), data);
        storeEggs(pdc, h);
    }

    private static void storeEggs(PersistentDataContainer pdc, Herd h) {
        if (h.kind.startsWith("chicken/")) pdc.set(EGGS, PersistentDataType.INTEGER_ARRAY, h.rest.stream().mapToInt(Kept::egg).toArray());
    }

    private static List<Kept> read(Animals front) {
        PersistentDataContainer pdc = front.getPersistentDataContainer();
        long[] ids = pdc.get(IDS, PersistentDataType.LONG_ARRAY);
        List<byte[]> data = pdc.get(REST, PersistentDataType.LIST.byteArrays());
        if (ids == null || data == null) return List.of();
        int[] eggs = pdc.get(EGGS, PersistentDataType.INTEGER_ARRAY);
        List<Kept> out = new ArrayList<>();
        for (int i = 0; i < data.size() && 2 * i + 1 < ids.length; i++)
            out.add(new Kept(new UUID(ids[2 * i], ids[2 * i + 1]), data.get(i), eggs != null && i < eggs.length ? eggs[i] : 6000));
        return out;
    }

    private void remember(Animals front, Herd h) {
        Herd old = herds.put(front.getUniqueId(), h);
        if (old != null && old != h) h.tag = old.tag;
        for (Kept k : h.rest) keptBy.put(k.id, h.front);
    }

    private void forget(UUID front) {
        Herd h = herds.remove(front);
        if (h == null) return;
        for (Kept k : h.rest) keptBy.remove(k.id, front);
        untag(h);
    }

    /** An animal came into the world (its chunk loaded, it walked through a portal): whoever is already here stays, a copy goes. */
    private void take(Animals a) {
        if (herds.containsKey(a.getUniqueId())) return;
        UUID who = self(a);
        List<Kept> rest = read(a), good = new ArrayList<>();
        boolean twin = here(who, a);
        Set<UUID> seen = new HashSet<>(Set.of(who));
        for (Kept k : rest) {
            if (!seen.add(k.id) || here(k.id, a)) copy(k.id, a);
            else good.add(k);
        }
        if (!good.isEmpty()) {
            Herd h = new Herd(a, a.getPersistentDataContainer().getOrDefault(KIND, PersistentDataType.STRING, kind(a)), good);
            remember(a, h);
            if (good.size() != rest.size()) store(a, h);
        } else if (!rest.isEmpty()) store(a, null);
        if (!twin) {
            known(a);
            return;
        }
        copy(who, a);
        Bukkit.getScheduler().runTask(plugin, () -> {          // (not in the middle of a chunk coming in)
            if (!a.isValid()) return;
            peel(a);
            if (!stacked(a)) vanish(a);
        });
    }

    private void copy(UUID id, Entity where) {
        duplicates++;
        Location l = where.getLocation();
        plugin.getLogger().warning("animal stacking: " + id + " is in the world twice (a crash between two chunk saves), dropped the copy at "
                + l.getWorld().getName() + " " + l.getBlockX() + " " + l.getBlockY() + " " + l.getBlockZ());
    }

    private void vanish(Entity e) {
        boolean before = ownRemove;
        ownRemove = true;
        try { e.remove(); } finally { ownRemove = before; }
    }

    // ------------------------------------------------------------------ in and out
    /** All of {@code from} (alone or stacks) go into {@code into}, in this tick. Returns the front they have now. */
    private Animals joinAll(Animals into, List<Animals> from, java.util.function.Consumer<Animals> handOver) {
        List<Kept> rest = new ArrayList<>();
        Animals now;
        Herd h;
        try {
            if (stacked(into)) rest.addAll(herds.get(into.getUniqueId()).rest);
            for (Animals a : from) {
                if (stacked(a)) rest.addAll(herds.get(a.getUniqueId()).rest);
                rest.add(new Kept(self(a), alone(a), a instanceof Chicken c ? c.getEggLayTime() : 0));
            }
            now = (Animals) Bukkit.getUnsafe().deserializeEntity(alone(into), into.getWorld(), false, false);
            now.getPersistentDataContainer().set(SELF, PersistentDataType.STRING, self(into).toString());
            h = rest.isEmpty() ? null : new Herd(now, kind(into), rest);
            store(now, h);
        } catch (RuntimeException e) {                          // nothing has changed yet: they stay as they are
            plugin.getLogger().log(Level.WARNING, "animal stacking: could not put animals together at " + into.getLocation(), e);
            return into;
        }
        if (!enter(now, into.getLocation())) return into;
        long at = plugin.clock().millis();
        pennedSince.put(now.getUniqueId(), pennedSince.getOrDefault(into.getUniqueId(), at));
        handOver.accept(now);
        for (Animals a : from) leave(a);
        leave(into);
        known(now);
        if (h != null) {
            remember(now, h);
            tag(now, h);
        }
        merges += from.size();
        return now;
    }

    /** Its bytes without whoever it keeps. */
    private byte[] alone(Animals a) {
        Herd h = herds.get(a.getUniqueId());
        store(a, null);
        try {
            return Bukkit.getUnsafe().serializeEntity(a);
        } finally {
            store(a, h);
        }
    }

    private void leave(Animals a) {
        forget(a.getUniqueId());
        vanish(a);
    }

    /**
     * The same animal(s) under a new uuid: a chunk on disk may still have the old one with everybody who has left since.
     * Its lead, rider and boat stay with it.
     */
    private void renew(Animals a) {
        Entity holder = a.isLeashed() ? a.getLeashHolder() : null, vehicle = a.getVehicle();
        List<Entity> riders = a.getPassengers().stream().filter(p -> !isTag(p)).toList();
        Long bother = bothered.get(a.getUniqueId());
        Herd before = herds.get(a.getUniqueId());
        Vector push = a.getVelocity();
        Animals now = joinAll(a, List.of(), n -> {
            if (holder != null && n.setLeashHolder(holder)) a.setLeashHolder(null);         // (null: no lead drops)
        });
        if (now == a) return;
        now.setVelocity(push);
        if (bother != null) bothered.put(now.getUniqueId(), bother);
        if (before != null) herds.get(now.getUniqueId()).openSince = before.openSince;
        for (Entity e : riders) now.addPassenger(e);
        if (vehicle != null) vehicle.addPassenger(now);
    }

    private boolean enter(Animals a, Location at) {
        boolean before = ownSpawn;
        ownSpawn = true;
        try {
            return a.spawnAt(at, CreatureSpawnEvent.SpawnReason.CUSTOM);
        } finally {
            ownSpawn = before;
        }
    }

    /**
     * One of the others as a real animal again, exactly as it went in; with {@code rest}, as their new front. Null: it can't
     * be read (it stays in the data).
     */
    private Animals release(Kept k, Location at, Herd rest) {
        Animals a;
        try {
            a = (Animals) Bukkit.getUnsafe().deserializeEntity(k.data, at.getWorld(), rest == null, false);
            a.setVelocity(new Vector());
            a.setFallDistance(0);
            if (a instanceof Chicken c) c.setEggLayTime(k.egg);
            if (rest != null) a.getPersistentDataContainer().set(SELF, PersistentDataType.STRING, k.id.toString());
        } catch (RuntimeException e) {
            plugin.getLogger().log(Level.SEVERE, "animal stacking: can't read a kept animal " + k.id, e);
            return null;
        }
        Herd now = rest == null ? null : new Herd(a, rest.kind, rest.rest);
        if (now != null) {
            now.openSince = rest.openSince;
            store(a, now);
        }
        if (!enter(a, at)) return null;
        known(a);
        if (now != null) {
            remember(a, now);
            tag(a, now);
        }
        releases++;
        return a;
    }

    /**
     * The front stays what it is, alone; the others stand there as their own stack with a front of their own. Returns that
     * one, null when there were none.
     */
    private Animals peel(Animals front) {
        Herd h = herds.get(front.getUniqueId());
        if (h == null) return null;
        List<Kept> rest = new ArrayList<>(h.rest);
        forget(h.front);
        left.add(h.front);
        store(front, null);
        Location at = front.getLocation();
        rest.removeIf(k -> {
            boolean copy = here(k.id, front);
            if (copy) copy(k.id, front);
            return copy;
        });
        for (int i = 0; i < rest.size(); i++) {
            Kept k = rest.remove(i);
            Herd others = rest.isEmpty() ? null : new Herd(front, h.kind, List.copyOf(rest));
            if (others != null) others.openSince = h.openSince;
            Animals next = release(k, at, others);
            if (next != null) return next;
            rest.add(i, k);
        }
        if (rest.isEmpty()) return null;
        if (front.isDead()) {
            lost += rest.size();
            plugin.getLogger().severe("animal stacking: " + rest.size() + " " + h.kind + " could not come out at " + at);
        } else {
            Herd now = new Herd(front, h.kind, rest);           // nobody can be read: keep them where they are
            store(front, now);
            remember(front, now);
        }
        return null;
    }

    /**
     * The others step out as real animals, at most {@code room} of them. The first ones stand where the front stands, the rest
     * on the nearest free spots of the pen: more than 24 on one spot and vanilla crushes them.
     */
    private List<Animals> apart(Animals front, int here, int room, boolean force) {
        Herd h = herds.get(front.getUniqueId());
        if (h == null) return List.of();
        List<Kept> stay = new ArrayList<>(h.rest);
        forget(h.front);
        left.add(h.front);
        store(front, null);
        Location at = front.getLocation();
        List<Location> spots = new ArrayList<>();
        for (int i = 0; i < here; i++) spots.add(at);
        if (stay.size() > here)
            for (PenFill.Cell c : pen(front).cells()) {
                Location l = new Location(at.getWorld(), c.x() + 0.5, c.y() + footing(at.getWorld(), c), c.z() + 0.5, at.getYaw(), 0);
                if (l.getBlockX() >> 4 != at.getBlockX() >> 4 || l.getBlockZ() >> 4 != at.getBlockZ() >> 4) continue;
                int free = PER_SPOT - (int) at.getWorld().getNearbyEntities(l, 0.5, 0.5, 0.5, e -> e instanceof Animals).size();
                for (int i = 0; i < free; i++) spots.add(l);
            }
        List<Animals> out = new ArrayList<>();
        List<Kept> unread = new ArrayList<>();
        while (!stay.isEmpty() && out.size() < room && (out.size() < spots.size() || force)) {
            Kept k = stay.removeFirst();
            if (here(k.id, front)) {
                copy(k.id, front);
                continue;
            }
            Location l = out.size() < spots.size() ? spots.get(out.size()) : at;
            Animals a = release(k, nudged(l), null);
            if (a == null) unread.add(k);
            else {
                bother(a);
                out.add(a);
            }
        }
        stay.addAll(unread);
        if (!stay.isEmpty()) {
            Herd now = new Herd(front, h.kind, stay);
            now.openSince = h.openSince;
            store(front, now);
            remember(front, now);
            tag(front, now);
        }
        return out;
    }

    /** Two on exactly the same point never push each other apart. */
    private static Location nudged(Location l) {
        var r = ThreadLocalRandom.current();
        double mx = l.getBlockX() + 0.5 - l.getX(), mz = l.getBlockZ() + 0.5 - l.getZ();       // never towards the fence
        return l.clone().add(Math.signum(mx) * r.nextDouble(0.04) + (Math.abs(mx) < 0.04 ? r.nextDouble(-0.04, 0.04) : 0), 0,
                Math.signum(mz) * r.nextDouble(0.04) + (Math.abs(mz) < 0.04 ? r.nextDouble(-0.04, 0.04) : 0));
    }

    /** The one something was done to steps aside, so the next click meets the others again. */
    private void aside(Animals a, Entity from) {
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (!a.isValid() || a.isLeashed() || a.isInsideVehicle()) return;
            Location at = a.getLocation(), eye = from == null ? at : from.getLocation();
            Location best = null;
            for (PenFill.Cell c : pen(a).cells()) {
                Location l = new Location(at.getWorld(), c.x() + 0.5, c.y() + footing(at.getWorld(), c), c.z() + 0.5, at.getYaw(), at.getPitch());
                double d = l.distanceSquared(at);
                if (d > 6.3) break;                              // (nearest first)
                if (d < 0.9 || Math.abs(l.getY() - at.getY()) > 0.6 || l.getChunk() != at.getChunk() && !l.getChunk().equals(at.getChunk())) continue;
                if (best == null || l.distanceSquared(eye) > best.distanceSquared(eye)) best = l;
            }
            if (best != null) a.teleport(best);
        });
    }

    // ------------------------------------------------------------------ the pen
    private PenFill.Pen pen(Animals a) {
        PenFill.Cell c = spot(a);
        return PenFill.fill(grid(a.getWorld()), c.x(), c.y(), c.z(), a.getHeight() > 1, num("pen-blocks"));
    }

    private PenFill.Grid grid(World w) {
        return new PenFill.Grid() {
            @Override public int top(int x, int y, int z) { return Herds.this.top(w, x, y, z); }
            @Override public boolean fluid(int x, int y, int z) {
                return w.isChunkLoaded(x >> 4, z >> 4) && w.getBlockAt(x, y, z).isLiquid();
            }
        };
    }

    /** The spot it stands on. A chicken pressed against a fence has its middle inside the fence's block: then the one beside it. */
    private PenFill.Cell spot(Animals a) {
        World w = a.getWorld();
        Location l = a.getLocation();
        int y = (int) Math.floor(l.getY() + 0.01);
        return PenFill.standing(l.getX(), l.getZ(), y, (x, z) -> top(w, x, y, z) <= (l.getY() - y) * 16 + 1);
    }

    private int top(World w, int x, int y, int z) {
        if (!w.isChunkLoaded(x >> 4, z >> 4) || y < w.getMinHeight()) return -1;
        Block b = w.getBlockAt(x, y, z);
        Material m = b.getType();
        if (m.isAir()) return 0;
        if (m.isOccluding()) return 16;
        return tops.computeIfAbsent(b.getBlockData(), d -> {
            if (d instanceof Openable o && o.isOpen()) return 0;                                 // an open gate, an open door
            double t = 0;
            for (var box : d.getCollisionShape(b.getLocation()).getBoundingBoxes()) t = Math.max(t, box.getMaxY());
            return (int) Math.round(t * 16);
        });
    }

    private double footing(World w, PenFill.Cell c) {
        return Math.max(0, Math.max(top(w, c.x(), c.y(), c.z()), top(w, c.x(), c.y() - 1, c.z()) - 16)) / 16.0;
    }

    // ------------------------------------------------------------------ looking around
    private void bother(Entity e) {
        bothered.put(e.getUniqueId(), plugin.clock().millis());
    }

    /** Every 5 s: list the farms; {@link #work} goes through them, a little each tick. */
    private void look() {
        if (!jobs.isEmpty()) return;                            // the last round isn't through yet
        long old = plugin.clock().millis() - 600_000;
        bothered.values().removeIf(t -> t < old);
        pennedSince.keySet().removeIf(id -> Bukkit.getEntity(id) == null);
        for (World w : Bukkit.getWorlds()) {
            if (!plugin.settings().play(w) || plugin.museum().here(w)) continue;
            Map<Long, List<Animals>> chunks = new HashMap<>();
            for (Animals a : animals(w)) {
                Location l = a.getLocation();
                chunks.computeIfAbsent(org.bukkit.Chunk.getChunkKey(l.getBlockX() >> 4, l.getBlockZ() >> 4), k -> new ArrayList<>()).add(a);
            }
            for (List<Animals> l : chunks.values()) jobs.add(() -> farm(w, l));
        }
    }

    private void work() {
        long until = System.nanoTime() + BUDGET_NANOS;
        while (!jobs.isEmpty() && System.nanoTime() < until) jobs.poll().run();
    }

    /** A whole round at once (tests). */
    void lookNow() {
        jobs.clear();
        look();
        while (!jobs.isEmpty()) jobs.poll().run();
    }

    /** The animals of one chunk. */
    private void farm(World w, List<Animals> all) {
        boolean on = enabled(w);
        Map<String, List<Animals>> kinds = new LinkedHashMap<>();
        for (Animals a : all) {
            if (!a.isValid()) continue;
            if (stacked(a) && !on) {
                apart(a, 0, PER_SPOT, false);                   // switched off: out they come, a few at a time, as there is room
                continue;
            }
            if (stacked(a) ? a.getHealth() > 0 : on && plain(a)) kinds.computeIfAbsent(kind(a), k -> new ArrayList<>()).add(a);
            else pennedSince.remove(a.getUniqueId());
        }
        if (!on) return;
        long now = plugin.clock().millis(), calm = num("calm-seconds") * 1000L;
        int min = num("min-animals");
        for (List<Animals> same : kinds.values()) {
            boolean stack = same.stream().anyMatch(this::stacked);
            if (same.size() < min && !stack) {
                for (Animals a : same) pennedSince.remove(a.getUniqueId());
                continue;
            }
            var pens = PenFill.groups(grid(w), same.stream().map(this::spot).toList(), same.getFirst().getHeight() > 1, num("pen-blocks"));
            for (PenFill.Group g : pens) {
                List<Animals> in = g.who().stream().map(same::get).toList();
                if (g.closed()) penned(in, now, calm, min);
                else for (Animals a : in) open(a, now, calm);
            }
        }
    }

    private void penned(List<Animals> in, long now, long calm, int min) {
        List<HerdRules.One> ones = new ArrayList<>();
        for (int i = 0; i < in.size(); i++) {
            Animals a = in.get(i);
            long since = pennedSince.computeIfAbsent(a.getUniqueId(), k -> now);
            Herd h = herds.get(a.getUniqueId());
            if (h != null) h.openSince = -1;
            Long b = bothered.get(a.getUniqueId());
            boolean ready = plain(a) && now - since >= calm && (b == null || now - b >= calm);
            Location l = a.getLocation();
            ones.add(new HerdRules.One(i, size(a), ready, l.getX(), l.getY(), l.getZ()));
        }
        Map<Integer, List<Animals>> joins = new LinkedHashMap<>();
        for (HerdRules.Join j : HerdRules.joins(ones, min, num("max-stack"), dec("reach")))
            joins.computeIfAbsent(j.into(), k -> new ArrayList<>()).add(in.get(j.from()));
        for (var j : joins.entrySet()) {
            Location l = joinAll(in.get(j.getKey()), j.getValue(), n -> { }).getLocation();
            for (Player p : l.getWorld().getPlayers())
                if (p.getLocation().distanceSquared(l) < 12 * 12) plugin.hints().offer(p, "herds");
        }
    }

    /** Out of its pen for a while and nobody is leading it: a stack becomes a herd again. */
    private void open(Animals a, long now, long calm) {
        pennedSince.remove(a.getUniqueId());
        Herd h = herds.get(a.getUniqueId());
        if (h == null) return;
        if (h.openSince < 0) h.openSince = now;
        Long b = bothered.get(a.getUniqueId());
        if (now - h.openSince >= calm && (b == null || now - b >= calm)) apart(a, 0, PER_SPOT, false);
    }

    /** Once a second for each stack: its tag, the others' eggs and wool, and whether the front still is one of them. */
    private void second() {
        for (UUID id : List.copyOf(left)) {
            Entity e = Bukkit.getEntity(id);
            if (e instanceof Animals a && a.isValid() && a.getHealth() > 0) {
                if (a.getNoDamageTicks() > 0) continue;         // vanilla's half second of protection isn't saved: wait it out
                renew(a);
            }
            left.remove(id);
        }
        for (Herd h : List.copyOf(herds.values())) {
            if (!(Bukkit.getEntity(h.front) instanceof Animals a) || !a.isValid()) continue;
            if (plugin.museum().here(a.getWorld())) {
                tag(a, h);
                continue;
            }
            if (special(a) || !kind(a).equals(h.kind)) {        // no event told us (a dispenser, a command): sort it out now
                bother(a);
                peel(a);
                continue;
            }
            tag(a, h);
            int lived = Math.clamp(a.getTicksLived() - h.lived, 0, 100);
            h.lived = a.getTicksLived();
            if (a instanceof Chicken c) lay(c, h, lived);
            else if (a instanceof Sheep s && s.isSheared()) graze(s, h, lived);
        }
    }

    private void lay(Chicken c, Herd h, int lived) {
        int now = c.getEggLayTime(), ticks = HerdRules.ticked(h.egg, now, lived);
        h.egg = now;
        if (ticks <= 0) return;
        int[] left = h.rest.stream().mapToInt(Kept::egg).toArray();
        int laid = HerdRules.lay(left, ticks, () -> 6000 + ThreadLocalRandom.current().nextInt(6000));
        for (int i = 0; i < left.length; i++) h.rest.set(i, new Kept(h.rest.get(i).id, h.rest.get(i).data, left[i]));
        storeEggs(c.getPersistentDataContainer(), h);
        LootTable t = laid == 0 ? null : Bukkit.getLootTable(NamespacedKey.minecraft("gameplay/chicken_lay"));
        for (int i = 0; i < laid && t != null; i++) {
            for (ItemStack egg : t.populateLoot(ThreadLocalRandom.current(), new LootContext.Builder(c.getLocation()).lootedEntity(c).build()))
                c.getWorld().dropItem(c.getLocation(), egg);
            var r = ThreadLocalRandom.current();
            c.getWorld().playSound(c, Sound.ENTITY_CHICKEN_EGG, 1f, (r.nextFloat() - r.nextFloat()) * 0.2f + 1f);
            c.getWorld().sendGameEvent(c, GameEvent.ENTITY_PLACE, c.getLocation().toVector());
        }
    }

    /**
     * The others graze too: each rolls vanilla's 1 in 1000 a tick, somewhere in the pen (N sheep stand on N spots, not all on
     * the front's), needs grass there, eats it, and has its wool back. It steps out where it ate.
     */
    private void graze(Sheep front, Herd h, int ticks) {
        double p = HerdRules.eats(ticks);
        int hungry = 0;
        for (int i = 0; i < h.rest.size(); i++) if (ThreadLocalRandom.current().nextDouble() < p) hungry++;
        if (hungry == 0) return;
        List<PenFill.Cell> cells = pen(front).cells();
        World w = front.getWorld();
        Tag<Material> edible = Bukkit.getTag(Tag.REGISTRY_BLOCKS, NamespacedKey.minecraft("edible_for_sheep"), Material.class);
        for (; hungry > 0 && stacked(front); hungry--) {
            PenFill.Cell c = cells.get(ThreadLocalRandom.current().nextInt(cells.size()));
            if (c.x() >> 4 != front.getLocation().getBlockX() >> 4 || c.z() >> 4 != front.getLocation().getBlockZ() >> 4) continue;
            Block at = w.getBlockAt(c.x(), c.y(), c.z()), under = at.getRelative(BlockFace.DOWN);
            boolean plant = edible != null && edible.isTagged(at.getType());
            if (!plant && under.getType() != Material.GRASS_BLOCK) continue;
            eat(front, h, plant ? at : under, plant, c);
        }
    }

    private void eat(Sheep front, Herd h, Block b, boolean plant, PenFill.Cell c) {
        Kept k = h.rest.getLast();
        World w = front.getWorld();
        if (here(k.id, null) && !front.getUniqueId().equals(keptBy.get(k.id))) return;             // (a copy: the next peel drops it)
        List<Kept> rest = new ArrayList<>(h.rest.subList(0, h.rest.size() - 1));
        Herd now = rest.isEmpty() ? null : new Herd(front, h.kind, rest);
        if (now != null) now.openSince = h.openSince;
        forget(h.front);
        left.add(h.front);
        store(front, now);
        if (now != null) {
            remember(front, now);
            tag(front, now);
        }
        if (!(release(k, new Location(w, c.x() + 0.5, c.y() + footing(w, c), c.z() + 0.5, front.getYaw(), 0), null) instanceof Sheep s)) {
            rest.add(k);                                         // not readable: back in
            Herd again = new Herd(front, h.kind, rest);
            forget(h.front);
            store(front, again);
            remember(front, again);
            return;
        }
        EntityChangeBlockEvent e = new EntityChangeBlockEvent(s, b, (plant ? Material.AIR : Material.DIRT).createBlockData());
        e.setCancelled(!Boolean.TRUE.equals(w.getGameRuleValue(GameRules.MOB_GRIEFING)));
        if (e.callEvent()) {
            w.playEffect(b.getLocation(), org.bukkit.Effect.STEP_SOUND, b.getType());
            b.setType(plant ? Material.AIR : Material.DIRT);
        }
        if (new SheepRegrowWoolEvent(s).callEvent()) s.setSheared(false);
    }

    // ------------------------------------------------------------------ the tag
    private static boolean isTag(Entity e) {
        return e instanceof TextDisplay && e.getPersistentDataContainer().has(TAG, PersistentDataType.BYTE);
    }

    /** "×12" above the front: a passenger, so it moves with it on every screen; never saved; not seen through walls. */
    private void tag(Animals front, Herd h) {
        Component text = plugin.messenger().render("herd-tag", Messenger.Channel.ACTIONBAR, Placeholder.unparsed("count", Integer.toString(h.size())));
        TextDisplay t = null;
        for (Entity p : List.copyOf(front.getPassengers())) {
            if (!isTag(p)) continue;
            if (t == null) t = (TextDisplay) p;
            else p.remove();
        }
        if (t == null && front.isValid()) {
            t = TestGuard.trusted(TextDisplay.class, () -> front.getWorld().spawn(front.getLocation(), TextDisplay.class, d -> {
                d.setPersistent(false);
                d.getPersistentDataContainer().set(TAG, PersistentDataType.BYTE, (byte) 1);
                d.setBillboard(Display.Billboard.CENTER);
                d.setSeeThrough(false);
                d.setShadowed(true);
                d.setBackgroundColor(org.bukkit.Color.fromARGB(0, 0, 0, 0));
                d.setViewRange(0.4f);
                d.setTransformation(new Transformation(new Vector3f(0, 0.25f, 0), new AxisAngle4f(), new Vector3f(1.2f, 1.2f, 1.2f), new AxisAngle4f()));
                d.text(text);
            }));
            front.addPassenger(t);
        }
        if (t == null) return;
        h.tag = t.getUniqueId();
        if (text != null && !text.equals(t.text())) t.text(text);
    }

    private static void untag(Herd h) {
        Entity t = h.tag == null ? null : Bukkit.getEntity(h.tag);
        if (t != null) t.remove();
        h.tag = null;
    }

    // ------------------------------------------------------------------ in and out of the world
    @EventHandler(priority = EventPriority.MONITOR)
    void onAdd(EntityAddToWorldEvent e) {
        if (!ownSpawn && ours(e.getEntity())) take((Animals) e.getEntity());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onGone(EntityRemoveFromWorldEvent e) {
        if (!ours(e.getEntity())) return;
        aliases.remove(self(e.getEntity()), e.getEntity().getUniqueId());
        forget(e.getEntity().getUniqueId());
    }

    /** Taken out of the world by something else (a command, another plugin, lightning turning a pig): not the others with it. */
    @EventHandler(priority = EventPriority.MONITOR)
    void onRemove(EntityRemoveEvent e) {
        if (ownRemove || !stacked(e.getEntity())) return;
        switch (e.getCause()) {
            case UNLOAD, PLAYER_QUIT -> { }
            default -> peel((Animals) e.getEntity());
        }
    }

    /** Animals we let out were in the world before: no spawn rule or cap may refuse them, or they would be gone. */
    @EventHandler(priority = EventPriority.HIGHEST)
    void onSpawn(EntitySpawnEvent e) {
        if (ownSpawn && ours(e.getEntity())) e.setCancelled(false);
    }

    // ------------------------------------------------------------------ damage
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onDamage(EntityDamageEvent e) {
        if (!ours(e.getEntity())) return;
        bother(e.getEntity());
        if (!stacked(e.getEntity())) return;
        Animals front = (Animals) e.getEntity();
        if (sweeps(e)) {                                        // vanilla looks for the others right after this hit
            apart(front, CROWD, Integer.MAX_VALUE, true);
            return;
        }
        boolean car = plugin.cars() != null && plugin.cars().ramming(front);
        if (!HerdRules.hitsEveryone(e.getCause().name()) && !car) return;
        List<Animals> others = apart(front, CROWD, Integer.MAX_VALUE, true);
        double damage = e.getDamage();
        for (Animals a : others) {
            if (!a.isValid()) continue;
            a.setFireTicks(front.getFireTicks());
            a.setFreezeTicks(front.getFreezeTicks());
            a.setRemainingAir(front.getRemainingAir());
            a.damage(damage, e.getDamageSource());
        }
        Bukkit.getScheduler().runTask(plugin, () -> {            // the push comes after the damage
            if (front.isValid()) for (Animals a : others) if (a.isValid()) a.setVelocity(front.getVelocity());
        });
    }

    /** A sword hit that will sweep over whoever stands next to the target. */
    private boolean sweeps(EntityDamageEvent e) {
        if (e.getCause() != EntityDamageEvent.DamageCause.ENTITY_ATTACK || !(e instanceof EntityDamageByEntityEvent by)
                || !(by.getDamager() instanceof Player p) || p.isSprinting() || !p.isOnGround()) return false;
        ItemStack hand = p.getInventory().getItemInMainHand();
        if (!Tag.ITEMS_SWORDS.isTagged(hand.getType())) return false;
        return hand.getEnchantmentLevel(Enchantment.SWEEPING_EDGE) > 0
                || !(plugin.settings().on("legacy-combat.enabled") && plugin.settings().on("legacy-combat.sweep-needs-sweeping-edge"));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onDeath(EntityDeathEvent e) {
        if (stacked(e.getEntity())) peel((Animals) e.getEntity());
    }

    /** A piercing arrow flies on into the next one. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onArrow(ProjectileHitEvent e) {
        if (e.getHitEntity() != null && stacked(e.getHitEntity()) && e.getEntity() instanceof AbstractArrow a && a.getPierceLevel() > 0
                && !spared(a.getShooter(), (Animals) e.getHitEntity()))
            apart((Animals) e.getHitEntity(), CROWD, Integer.MAX_VALUE, true);
    }

    /** In somebody's base, and thrown by an outsider: nothing happens to it, so nobody steps out either. */
    private boolean spared(org.bukkit.projectiles.ProjectileSource by, Animals a) {
        return plugin.bases() != null && plugin.bases().guard().spares(by, a);
    }

    /** Before the protections look at it: everyone in the stack is in the splash. */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    void onSplash(PotionSplashEvent e) {
        for (LivingEntity v : List.copyOf(e.getAffectedEntities()))
            if (stacked(v) && !spared(e.getPotion().getShooter(), (Animals) v)) for (Animals a : apart((Animals) v, CROWD, Integer.MAX_VALUE, true)) e.setIntensity(a, e.getIntensity(v));
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    void onCloud(AreaEffectCloudApplyEvent e) {
        for (LivingEntity v : List.copyOf(e.getAffectedEntities()))
            if (stacked(v) && !spared(e.getEntity().getSource(), (Animals) v)) e.getAffectedEntities().addAll(apart((Animals) v, CROWD, Integer.MAX_VALUE, true));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onTransform(EntityTransformEvent e) {
        if (stacked(e.getEntity())) apart((Animals) e.getEntity(), CROWD, Integer.MAX_VALUE, true);
    }

    // ------------------------------------------------------------------ one at a time
    /** Something is about to happen to one of them: that one stays, the others stand beside it. */
    private void single(Entity e, Entity by, boolean aside) {
        if (!ours(e)) return;
        bother(e);
        if (!stacked(e)) return;
        peel((Animals) e);
        if (aside) aside((Animals) e, by);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onClick(PlayerInteractEntityEvent e) {
        if (!ours(e.getRightClicked())) return;
        bother(e.getRightClicked());
        if (!stacked(e.getRightClicked())) return;
        plugin.hints().offer(e.getPlayer(), "herds");
        Bukkit.getScheduler().runTask(plugin, () -> {            // a saddle has no event of its own
            if (e.getRightClicked() instanceof Animals a && a.isValid() && stacked(a) && special(a)) peel(a);
        });
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onShear(PlayerShearEntityEvent e) { single(e.getEntity(), e.getPlayer(), true); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onDispenserShear(BlockShearEntityEvent e) { single(e.getEntity(), null, true); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onDye(EntityDyeEvent e) { single(e.getEntity(), e.getPlayer(), true); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onDyeWool(SheepDyeWoolEvent e) { single(e.getEntity(), e.getPlayer(), true); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onName(PlayerNameEntityEvent e) { single(e.getEntity(), e.getPlayer(), true); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onLeash(PlayerLeashEntityEvent e) { single(e.getEntity(), e.getPlayer(), false); }

    @EventHandler(priority = EventPriority.MONITOR)
    void onUnleash(EntityUnleashEvent e) { if (ours(e.getEntity())) bother(e.getEntity()); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onLove(EntityEnterLoveModeEvent e) { single(e.getEntity(), e.getHumanEntity(), true); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onBreed(EntityBreedEvent e) {
        bother(e.getMother());
        bother(e.getFather());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onWool(SheepRegrowWoolEvent e) {
        if (e.getEntity().isSheared()) single(e.getEntity(), null, false);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onVehicle(VehicleEnterEvent e) { single(e.getEntered(), null, false); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onMount(EntityMountEvent e) {
        if (isTag(e.getEntity())) return;
        single(e.getEntity(), null, false);
        single(e.getMount(), null, false);
    }

    /** Following food: somebody is moving them. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onTempt(EntityTargetLivingEntityEvent e) {
        if (e.getReason() == EntityTargetEvent.TargetReason.TEMPT && ours(e.getEntity())) bother(e.getEntity());
    }

    void shutdown() {
        for (Herd h : List.copyOf(herds.values())) untag(h);      // (a reload: nothing without an owner stays in the world)
    }

    // ------------------------------------------------------------------ tests
    Map<String, Object> dump() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (Herd h : herds.values()) {
            Entity f = Bukkit.getEntity(h.front);
            if (f == null) continue;
            Location l = f.getLocation();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("front", h.front.toString());
            m.put("self", self(f).toString());
            m.put("kind", h.kind);
            m.put("size", h.size());
            m.put("world", l.getWorld().getName());
            m.put("at", List.of(l.getX(), l.getY(), l.getZ()));
            m.put("rest", h.rest.stream().map(k -> k.id.toString()).toList());
            m.put("eggs", h.rest.stream().map(Kept::egg).toList());
            m.put("bytes", h.rest.stream().mapToInt(k -> k.data.length).sum());
            Entity t = h.tag == null ? null : Bukkit.getEntity(h.tag);
            m.put("tag", t instanceof TextDisplay d ? net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(d.text()) : "");
            m.put("riding", t != null && f.equals(t.getVehicle()));
            list.add(m);
        }
        return Map.of("herds", list, "merges", merges, "releases", releases, "duplicates", duplicates, "lost", lost, "kept", keptBy.size());
    }

    Animals one(Entity e) { return ours(e) ? (Animals) e : null; }
}
