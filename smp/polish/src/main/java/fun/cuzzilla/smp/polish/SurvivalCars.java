package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.cars.net.CarCodec;
import fun.cuzzilla.smp.cars.net.CarInput;
import fun.cuzzilla.smp.cars.net.CarView;
import fun.cuzzilla.smp.cars.net.Collide;
import fun.cuzzilla.smp.cars.net.M;
import fun.cuzzilla.smp.cars.net.Net;
import fun.cuzzilla.smp.cars.net.PhysCar;
import fun.cuzzilla.smp.cars.physics.CarModifiers;
import fun.cuzzilla.smp.cars.physics.CarSpec;
import fun.cuzzilla.smp.cars.physics.CarState;
import fun.cuzzilla.smp.cars.physics.Vec3;
import fun.cuzzilla.smp.polish.core.CarRegistry;
import fun.cuzzilla.smp.polish.core.CarRegistry.Entry;
import fun.cuzzilla.smp.polish.core.CarRegistry.State;
import fun.cuzzilla.smp.polish.core.CarRegistry.Verdict;
import fun.cuzzilla.smp.polish.core.CarBorder;
import fun.cuzzilla.smp.polish.core.CarReturn;
import fun.cuzzilla.smp.polish.core.CarRules;
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.AbstractVillager;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.Tameable;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.EntityShootBowEvent;
import org.bukkit.event.entity.ExplosionPrimeEvent;
import org.bukkit.event.entity.ItemDespawnEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.world.WorldSaveEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Vector;

/**
 * Cars in survival (docs/CARS-PLAN.md § Survival), on top of {@link CarNet}: which cars exist and who built them, putting
 * one down and picking it up, fuel, tyres, damage, wrecks, repairs, ramming, the chunk-ahead governor, and what the owner
 * hears. Season worlds only, and only with the private geometry file: otherwise nothing of it is there (no recipes, no
 * items work) and the log says why.
 *
 * The {@link CarRegistry} on disk ({@link CarStore}) is the one authority. A car standing in the world is stood up from it
 * when its surroundings are loaded and written back into it when they unload; no copy is ever saved with a chunk.
 */
final class SurvivalCars implements Listener, CarNet.Rules {
    /** One car standing in the loaded world. */
    final class Live {
        final Entry e;
        final CarModels.Model m;
        final CarNet.Body b;
        /** Written for the driver but not yet in the simulation: these count until it has them. NaN = nothing. */
        double fuelOnItsWay = Double.NaN;
        final double[] wearOnItsWay;
        double governor = 1, sentScale = 1;
        boolean sentEngine = true;
        /** Who last drove it, and where the owner's marker was last told. */
        UUID driver;
        /** Who just parked it, and when (ms): the rest of that held right-click must not open the trunk or get in. */
        UUID placer;
        long placedMs;
        int ownX, ownY, ownZ;
        CarMenus.Trunk trunk;
        Repair repair;
        long portalSaid, burnt;
        double lastX = Double.NaN, lastZ;
        /** Where it was the last tick it stood inside the border: position, rotation (null: not yet). */
        double[] inside;

        Live(Entry e, CarModels.Model m, CarNet.Body b) {
            this.e = e;
            this.m = m;
            this.b = b;
            this.wearOnItsWay = new double[e.wear.length];
            Arrays.fill(wearOnItsWay, Double.NaN);
        }

        CarState state() {
            return b.sim.state();
        }

        double fuel() {
            return net.modsWaiting(b) > 0 && !Double.isNaN(fuelOnItsWay) ? fuelOnItsWay : state().fuel;
        }

        double wear(int i) {
            return net.modsWaiting(b) > 0 && !Double.isNaN(wearOnItsWay[i]) ? wearOnItsWay[i] : state().wear[i];
        }

        double speed() {
            return b.at.speed();
        }

        boolean wrecked() {
            return e.health <= 0;
        }

        Location at() {
            return new Location(b.world, b.at.px, b.at.py, b.at.pz);
        }
    }

    private static final class Repair {
        UUID who;
        int slot, ticks;
        Location from;
    }

    static final int REPAIR_TICKS = 60;
    private final SmpPolish plugin;
    private final CarNet net;
    private final CarParts parts;
    private final CarMenus menus;
    private final CarStore store;
    private final CarModels models;
    private CarRegistry reg = new CarRegistry();
    private final Map<Integer, Live> live = new LinkedHashMap<>();            // registry id → car
    private final Map<CarNet.Body, Live> byBody = new HashMap<>();
    private final Map<UUID, Long> used = new HashMap<>();                     // one interaction per 250 ms
    private final Map<UUID, String> ranOver = new HashMap<>();                // victim → who drove, for the death message
    private final Map<UUID, Float> primed = new HashMap<>();                  // explosives that went off (their power): hurt at the prime
    private final java.util.Set<Integer> noted = new java.util.HashSet<>();   // cars that can't be stood up: said once
    private final boolean on;
    private long tick;

    SurvivalCars(SmpPolish plugin, CarNet net) {
        this.plugin = plugin;
        this.net = net;
        this.parts = new CarParts(plugin);
        this.menus = new CarMenus(plugin, this);
        this.store = new CarStore(new File(plugin.getDataFolder(), storeName(Bukkit.getWorlds().get(0).getName())), plugin.getLogger());
        boolean race = plugin.settings().on("race.server");
        if (!fun.cuzzilla.smp.polish.core.race.CarsOnRace.survival(net.on(), race)) {
            this.models = new CarModels();
            models.why = race ? "the racing server: race cars only (Racing)" : "cars.enabled is false, or no season world here";
            this.on = false;
            hooks();
            return;
        }
        plugin.howTo().add(HowTo.card("car", p -> {
            org.bukkit.inventory.ItemStack it = new org.bukkit.inventory.ItemStack(Material.PAPER);
            it.editMeta(x -> x.setItemModel(new org.bukkit.NamespacedKey("smp", "car_t1")));
            return it;
        }).covers("car-enter").next(this::getIn));
        this.models = CarModels.load(CarModels.file(), parts.section("cars.models"), plugin.getLogger());
        if (models.why == null) {
            reg = store.load();
            if (store.broken) {
                models.why = store.note;
                plugin.relay().admin("cars are off: " + store.note);
            }
        }
        this.on = models.why == null;
        CarItemNames.models = n -> {
            Entry e = reg.get(n);
            return e == null ? null : e.model;
        };
        new CarItemNames(plugin);                                 // (also where cars are off: their items lie about there too)
        hooks();
        if (!on) {
            plugin.getLogger().warning("cars: OFF here: " + models.why);
            return;
        }
        plugin.getLogger().info("cars: " + models.all.size() + " models, " + reg.all().size() + " cars in the registry");
        net.rules(this);
        parts.recipes();
        plugin.guns().mayShoot = plugin.guns().mayShoot.and(p -> {   // (asked only on a try: a shot, a throw)
            if (driving(p)) {
                handsFull(p);
                return false;
            }
            return !inTrunk(p);
        });
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 1, 1);
        Bukkit.getScheduler().runTaskTimer(plugin, this::saveMoving, 600, 600);
    }

    boolean on() { return on; }
    CarParts parts() { return parts; }
    CarMenus menus() { return menus; }
    CarModels models() { return models; }
    CarRegistry registry() { return reg; }
    java.util.Collection<Live> live() { return live.values(); }

    private void say(Player p, String key, TagResolver... v) {
        plugin.messenger().send(p, key, Messenger.Channel.ACTIONBAR, v);
    }

    void log(String event, Object... kv) {
        if (!plugin.testHooks().active()) return;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("event", event);
        for (int i = 0; i < kv.length; i += 2) m.put(String.valueOf(kv[i]), kv[i + 1]);
        m.put("tick", Bukkit.getCurrentTick());                  // (tests: server-side timing, no RCON round trips)
        plugin.testHooks().log("SMPCAR", m);
    }

    /** At most one car interaction per player per 250 ms (docs/CARS-PLAN.md § Exactly once). */
    private boolean busy(Player p) {
        long now = System.nanoTime() / 1_000_000L;
        Long last = used.get(p.getUniqueId());
        if (last != null && now - last < 250) return true;
        used.put(p.getUniqueId(), now);
        return false;
    }

    // ------------------------------------------------------------------ the registry on disk

    /** What the car is this instant, into its registry entry. */
    private void capture(Live l) {
        CarState s = l.state();
        l.e.fuel = l.fuel();
        for (int i = 0; i < l.e.wear.length; i++) l.e.wear[i] = l.wear(i);
        l.e.world = l.b.world.getName();
        l.e.x = s.px;
        l.e.y = s.py;
        l.e.z = s.pz;
        l.e.yaw = (float) fun.cuzzilla.smp.cars.net.Seat.yawDegrees(l.b.at);
        l.e.exact = l.b.sim.save();
    }

    /** Everything on disk now. False: it could not be written, and the caller takes its step back. */
    boolean save() {
        for (Live l : live.values()) capture(l);
        return store.save(reg);
    }

    /**
     * One registry per world set (audit 2026-12-22): `phase test` (testworld) and `phase season` (world) shared one
     * cars.yml, so a car-id tag forged in the creative test world could reach a season car. Launch day archives the test
     * phase's (tools/launch.py TEST_DATA).
     */
    static String storeName(String level) {
        return "cars-" + level + ".yml";
    }

    // at most one write a tick (audit 2026-12-22: every trunk click wrote the whole cars.yml with an fsync on the main
    // thread, every hurt() built the whole YAML): changes mark, the next tick writes once
    private boolean flushQueued, dirtyNow, dirtySoon;
    private final Set<Player> dirtyPlayers = new HashSet<>();

    /** An exchange between a player and a car (the trunk): the registry, then their data, on disk next tick, together. */
    void saveWith(org.bukkit.entity.HumanEntity who) {
        dirtyNow = true;
        if (who instanceof Player p) dirtyPlayers.add(p);
        queueFlush();
    }

    /** Nothing changed hands (damage, the radio): soon, off the main thread. */
    void saveLater() {
        dirtySoon = true;
        queueFlush();
    }

    private void queueFlush() {
        if (flushQueued || !plugin.isEnabled()) return;
        flushQueued = true;
        Bukkit.getScheduler().runTask(plugin, this::flush);
    }

    /** (also from shutdown: whatever is marked is written before the plugin stops) */
    void flush() {
        flushQueued = false;
        if (dirtyNow) {
            if (!save()) {                                       // the players' side isn't written without the cars' (a thing
                flushQueued = true;                              // taken from a trunk would be in both after a crash)
                Bukkit.getScheduler().runTaskLater(plugin, this::flush, 20);
                return;
            }
            dirtyNow = dirtySoon = false;
            for (Player p : dirtyPlayers) if (p.isOnline()) plugin.savePlayer(p);
            dirtyPlayers.clear();
            writes++;
        } else if (dirtySoon) {
            dirtySoon = false;
            for (Live l : live.values()) capture(l);
            store.saveSoon(reg);
            writes++;
        }
    }

    /** (tests: how many writes the coalescing let through) */
    long writes;

    private void saveMoving() {
        boolean any = false;
        for (Live l : live.values()) {
            any |= l.e.exact == null || !l.b.at.atRest() || l.driver != null;
            capture(l);
        }
        if (any) store.saveSoon(reg);
    }

    @EventHandler
    void onWorldSave(WorldSaveEvent e) {
        if (!on) return;
        for (Live l : live.values()) capture(l);
        store.saveSoon(reg);
    }

    void shutdown() {                                          // (after CarNet.disable: every car was shelved into its entry)
        if (on) store.save(reg);
        for (Player p : dirtyPlayers) if (p.isOnline()) plugin.savePlayer(p);
        dirtyPlayers.clear();
        store.close();
    }

    @Override
    public void shelved(CarNet.Body b) {
        Live l = byBody.get(b);
        if (l == null) return;
        menus.closeTrunk(l);
        capture(l);
        forget(l);
        store.saveSoon(reg);
        log("shelved", "car", l.e.id);
    }

    private void forget(Live l) {
        live.remove(l.e.id);
        byBody.remove(l.b);
        l.repair = null;
    }

    // ------------------------------------------------------------------ standing up

    /** The blocks a car can touch where it stands are all there (what isn't loaded is a wall to the physics). */
    private static boolean surroundings(World w, double x, double z, double reach) {
        for (int cx = (int) Math.floor(x - reach) >> 4; cx <= (int) Math.floor(x + reach) >> 4; cx++)
            for (int cz = (int) Math.floor(z - reach) >> 4; cz <= (int) Math.floor(z + reach) >> 4; cz++)
                if (!w.isChunkLoaded(cx, cz) || !w.getChunkAt(cx, cz).isEntitiesLoaded()) return false;
        return true;
    }

    /** Every placed car whose place is loaded and which isn't standing there: stand it up (loading, a restart, a /kill). */
    private void standUp() {
        for (Entry e : new ArrayList<>(reg.all())) {
            if (e.state != State.PLACED || live.containsKey(e.id)) continue;
            Long wait = notBefore.get(e.id);
            if (wait != null && tick < wait) continue;           // (its entities were refused: not every 10 ticks)
            World w = Bukkit.getWorld(e.world);
            CarModels.Model m = models.all.get(e.model);
            if (w == null || m == null || !plugin.settings().play(w)) {
                if (noted.add(e.id)) plugin.getLogger().warning("car " + e.id + " (" + e.model + " of " + e.ownerName + ") waits: "
                        + (m == null ? "its model isn't here" : "its world " + e.world + " isn't a season world or the test plot here"));
                continue;
            }
            double reach = reach(m);
            if (nearTheBorder(w, e.x, e.z, reach) && e.y >= w.getMinHeight() - 16) {
                CarState at = stateOf(e, m);
                if (outside(w, m, at) > OUTSIDE) {               // the border went past it while it was away (or a restart)
                    CarState in = backInside(w, m, at, null);
                    if (in != null) stand(e, m, w, in);
                    else if (!mayStillLoad(w, m, at)) giveBack(e, "border", false, false);
                    continue;
                }
            }
            if (!surroundings(w, e.x, e.z, reach + 2)) continue;
            CarState s = stateOf(e, m);
            if (net.inBlocks(w, m.spec(), s) > 0.4) {           // built over while it was away: the nearest free spot
                CarState free = freeSpot(w, m, s);
                if (free == null) {
                    if (surroundings(w, e.x, e.z, reach + 6)) {
                        plugin.getLogger().info("car " + e.id + " is walled in at " + e.world + " " + (int) e.x + " " + (int) e.y + " " + (int) e.z + ": back to " + e.ownerName);
                        giveBack(e, "buried", false, false);
                    }
                    continue;
                }
                s = free;
            }
            stand(e, m, w, s);
        }
    }

    private static double reach(CarModels.Model m) {
        var n = PhysCar.bodySpec(m.spec());
        return M.len(n.hx, 0, n.hz) + M.len(n.cx, 0, n.cz);
    }

    /** The entry as a physics state: at rest, engine off, with what the registry says it has. */
    private CarState stateOf(Entry e, CarModels.Model m) {
        CarSpec spec = m.spec();
        CarState s = null;
        if (e.exact != null) {
            try {
                s = CarState.decode(e.exact);
                if (s.wheels != spec.wheelCount()) s = null;    // the model's shape changed since
            } catch (IllegalArgumentException old) {
                s = null;                                       // another version's bytes: the plain numbers do
            }
        }
        if (s == null) {
            s = CarState.spawn(spec, new Vec3(e.x, e.y, e.z), e.yaw, spec.fuelCapacity);
            s.setPosition(new Vec3(e.x, e.y, e.z));              // (the saved x y z is the centre of mass)
        }
        fun.cuzzilla.smp.polish.core.CarRestore.atRest(s, spec, e.fuel, e.wear, e.health > 0, CarRules.healthSpeed(e.health, m.health()));
        return s;
    }

    private CarState freeSpot(World w, CarModels.Model m, CarState s) {
        return freeSpot(w, m, s, t -> true);
    }

    /** ...that {@code ok} takes too (it may still move the state it is given). */
    private CarState freeSpot(World w, CarModels.Model m, CarState s, java.util.function.Predicate<CarState> ok) {
        for (int up = 0; up <= 6; up++)
            for (int r = 0; r <= 4; r += 2)
                for (int k = 0; k < (r == 0 ? 1 : 8); k++) {
                    CarState t = s.copy();
                    t.setPosition(new Vec3(s.px + r * Math.round(Math.cos(k * Math.PI / 4)), s.py + up, s.pz + r * Math.round(Math.sin(k * Math.PI / 4))));
                    if (surroundings(w, t.px, t.pz, reach(m)) && net.inBlocks(w, m.spec(), t) < 0.02 && ok.test(t)) return t;
                }
        return null;
    }

    // ------------------------------------------------------------------ the world border

    /** Further than this past the border (blocks) a car is outside: it can't have driven there (the border is a wall to it). */
    private static final double OUTSIDE = 0.25;
    /** A car is put back inside when that is no further than this; from further out it goes back to its owner. */
    private static final double BORDER_NEAR = 16;

    private static CarBorder border(World w) {
        var b = w.getWorldBorder();
        return CarBorder.of(b.getCenter().getX(), b.getCenter().getZ(), b.getSize());
    }

    private static boolean nearTheBorder(World w, double x, double z, double reach) {
        return border(w).past(x - reach, z - reach, x + reach, z + reach) > 0;
    }

    /** What the body covers seen from above: min x, min z, max x, max z. */
    private static double[] footprint(CarModels.Model m, CarState s) {
        double[] f = {Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE}, body = m.spec().body;
        var q = s.rotation();
        for (int b = 0; b + 5 < body.length; b += 6)
            for (int c = 0; c < 8; c++) {
                Vec3 p = q.rotate(new Vec3(body[b + ((c & 1) == 0 ? 0 : 3)], body[b + ((c & 2) == 0 ? 1 : 4)], body[b + ((c & 4) == 0 ? 2 : 5)]));
                f[0] = Math.min(f[0], s.px + p.x);
                f[1] = Math.min(f[1], s.pz + p.z);
                f[2] = Math.max(f[2], s.px + p.x);
                f[3] = Math.max(f[3], s.pz + p.z);
            }
        return f;
    }

    /** How far the car's body reaches past the border (blocks; 0 or less = inside). */
    private static double outside(World w, CarModels.Model m, CarState s) {
        double[] f = footprint(m, s);
        return border(w).past(f[0], f[1], f[2], f[3]);
    }

    /** The way back inside (x, z), a little further than needed so a border that keeps closing in isn't on it at once; null = too far. */
    private static double[] wayIn(World w, CarModels.Model m, CarState s) {
        double[] f = footprint(m, s), d = border(w).inside(f[0], f[1], f[2], f[3], 1.5);
        return d == null || Math.hypot(d[0], d[1]) > BORDER_NEAR ? null : d;
    }

    /** Near enough to go back inside, but the land there isn't loaded: that is decided once it is. */
    private boolean mayStillLoad(World w, CarModels.Model m, CarState s) {
        double[] d = wayIn(w, m, s);
        return d != null && !surroundings(w, s.px + d[0], s.pz + d[1], reach(m) + 4);
    }

    /**
     * The nearest place inside the border it can stand: no block and no other car in the way, ground under it (never over
     * the void or a drop), not in lava or water it wasn't in; null = none near.
     */
    private CarState backInside(World w, CarModels.Model m, CarState s, CarNet.Body self) {
        double[] d = wayIn(w, m, s);
        if (d == null) return null;
        CarState from = s.copy();
        from.setPosition(new Vec3(s.px + d[0], s.py, s.pz + d[1]));
        boolean wet = liquid(w, s);
        return freeSpot(w, m, from, t -> {
            boolean ground = false;
            for (int i = 0; i < 16 && !ground; i++) {            // (down onto what is under it, 4 blocks at most)
                CarState low = t.copy();
                low.setPosition(new Vec3(t.px, t.py - 0.25, t.pz));
                if (net.inBlocks(w, m.spec(), low) >= 0.02) ground = true;
                else t.setPosition(low.position());
            }
            return ground && underIt(w, t) && outside(w, m, t) <= 0 && (wet || !liquid(w, t)) && !onAnother(w, m, t, self);
        });
    }

    /** Ground under its middle too: held by one corner it would tip over the edge. */
    private static boolean underIt(World w, CarState s) {
        int x = (int) Math.floor(s.px), y = (int) Math.floor(s.py), z = (int) Math.floor(s.pz);
        for (int d = 0; d <= 3; d++) if (!w.getBlockAt(x, y - d, z).isPassable()) return true;
        return false;
    }

    private static boolean liquid(World w, CarState s) {
        return w.getBlockAt((int) Math.floor(s.px), (int) Math.floor(s.py), (int) Math.floor(s.pz)).isLiquid();
    }

    /**
     * Before the physics steps, every tick: past the border is solid to it, so a car the border jumped past would be deep in
     * a wall for the first step and be flung out of it (e2e 2026-12-26: 340 blocks up, with its passenger).
     */
    @Override
    public void beforeStep() {
        for (Live l : List.copyOf(live.values())) if (live.get(l.e.id) == l && l.b.root.isValid()) border(l);
    }

    /**
     * A border that closed in on a car (a sleeping one doesn't feel the wall): back inside with whoever sits in it, else out of the world and back to its owner. Below the world it is the void's ({@link #voided}).
     */
    private void border(Live l) {
        World w = l.b.world;
        CarState s = l.state();
        // a driver's packets step the car too, between two of these checks: a border that jumped past it has then thrown it
        // already (e2e 2026-12-26: 90 blocks up within a tick). So where it last stood inside is what is looked at.
        if (l.inside != null) {
            s = s.copy();
            s.setPosition(new Vec3(l.inside[0], l.inside[1], l.inside[2]));
            s.qx = l.inside[3];
            s.qy = l.inside[4];
            s.qz = l.inside[5];
            s.qw = l.inside[6];
        }
        double past = nearTheBorder(w, s.px, s.pz, reach(l.m)) ? outside(w, l.m, s) : 0;
        if (past <= OUTSIDE && l.inside != null) {               // the border isn't past where it was: where it is now
            s = l.state();
            past = nearTheBorder(w, s.px, s.pz, reach(l.m)) ? outside(w, l.m, s) : 0;
        }
        if (past <= OUTSIDE) {
            if (l.inside == null) l.inside = new double[7];
            l.inside[0] = s.px;
            l.inside[1] = s.py;
            l.inside[2] = s.pz;
            l.inside[3] = s.qx;
            l.inside[4] = s.qy;
            l.inside[5] = s.qz;
            l.inside[6] = s.qw;
            return;
        }
        if (tick < notBefore.getOrDefault(l.e.id, 0L) || s.py < w.getMinHeight()) return;
        CarState in = backInside(w, l.m, s, l.b);
        if (in == null) {
            if (!mayStillLoad(w, l.m, s)) giveBack(l.e, "border", false, false);
            return;
        }
        CarView to = l.b.at.copy();
        to.px = in.px;
        to.py = in.py;
        to.pz = in.pz;
        to.qx = in.qx;
        to.qy = in.qy;
        to.qz = in.qz;
        to.qw = in.qw;
        to.vx = to.vy = to.vz = to.wx = to.wy = to.wz = 0;
        net.jump(l.b, to);
        l.b.sim.takeImpact(new double[3]);                       // (the wall's push is no crash: no damage)
        l.inside = null;
        net.wake(l.b);                                           // (it settles onto its springs where it is now)
        saveLater();
        tellOwner(l, true);
        log("border-in", "car", l.e.id, "past", past, "x", in.px, "y", in.py, "z", in.pz);
    }

    /** (tests: a per-chunk entity cap, as the test plot's TestGuard has) */
    private boolean refuseDisplays;

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onTestRefuse(org.bukkit.event.entity.EntitySpawnEvent e) {
        if (refuseDisplays && e.getEntity() instanceof org.bukkit.entity.ItemDisplay) e.setCancelled(true);
    }

    /** Cars whose entities were refused (a per-chunk entity cap): when to try again (ticks). */
    private final Map<Integer, Long> notBefore = new HashMap<>();

    /** null: the world refused some of its entities (a per-chunk cap, a protection plugin): nothing stands, nothing is left. */
    private Live stand(Entry e, CarModels.Model m, World w, CarState s) {
        if (e.wear.length != s.wheels) e.wear = Arrays.copyOf(e.wear, s.wheels);
        e.paint = Math.max(0, Math.min(Math.max(0, m.fit().paints().size() - 1), e.paint));
        CarNet.Body b = net.spawn(w, s, m.spec(), e.model, e.paint, m.fit().seats(), m.fit().trunk(), Math.round(e.odometer * 10));
        if (!net.whole(b)) {                                     // (half a car would stand up and vanish every 10 ticks)
            net.remove(b);
            notBefore.put(e.id, tick + 200);
            log("entities-refused", "car", e.id);
            return null;
        }
        notBefore.remove(e.id);
        Live l = new Live(e, m, b);
        l.sentEngine = s.engineEnabled;
        l.sentScale = s.topSpeedScale;
        live.put(e.id, l);
        byBody.put(b, l);
        status(l);
        log("stands", "car", e.id, "gen", e.gen, "x", s.px, "y", s.py, "z", s.pz);
        return l;
    }

    // ------------------------------------------------------------------ placing

    private boolean worldThere(String name) {
        World w = Bukkit.getWorld(name);
        return w != null && plugin.settings().play(w);
    }

    int limit() {
        return Math.max(1, plugin.settings().merged().getInt("cars.limit"));
    }

    /** Vanilla's spawn protection square (0 = off, as on this server today). */
    static boolean spawnProtected(Location at) {
        int r = Bukkit.getSpawnRadius();
        if (r <= 0 || at.getWorld() != Bukkit.getWorlds().getFirst()) return false;
        Location s = at.getWorld().getSpawnLocation();
        return Math.max(Math.abs(at.getBlockX() - s.getBlockX()), Math.abs(at.getBlockZ() - s.getBlockZ())) <= r;
    }

    @EventHandler(priority = EventPriority.HIGH)
    void onUseItem(PlayerInteractEvent e) {
        Player p = e.getPlayer();
        ItemStack it = e.getItem();
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK && e.getAction() != Action.RIGHT_CLICK_AIR || it == null) return;
        if (on && driving(p) && (it.getType() == Material.BOW || it.getType() == Material.CROSSBOW || it.getType() == Material.TRIDENT)) {
            e.setUseItemInHand(Event.Result.DENY);
            handsFull(p);
            return;
        }
        int[] c = parts.carOf(it);
        if (c == null || e.getHand() == null) return;
        if (e.getAction() == Action.RIGHT_CLICK_BLOCK && e.getClickedBlock() != null && e.getClickedBlock().getType().isInteractable() && !p.isSneaking()) return;
        e.setCancelled(true);
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || e.useInteractedBlock() == Event.Result.DENY && p.isInsideVehicle()) return;
        if (!on || !plugin.settings().play(p.getWorld())) {
            say(p, plugin.settings().on("race.server") ? "race-car-item" : "car-not-here");   // racing: race cars only
            return;
        }
        if (p.isInsideVehicle() || busy(p)) return;
        place(p, e.getHand(), c, e.getClickedBlock(), e.getInteractionPoint());
    }

    /**
     * player → when they last picked a car up, or last right-clicked while that click was still held (ms): a held
     * right-click repeats every 4 ticks, and the one that picked the car up must not park it again however long it is held.
     */
    private final Map<UUID, Long> pickedMs = new HashMap<>();

    private void place(Player p, EquipmentSlot hand, int[] c, Block on, Location point) {
        Long picked = pickedMs.get(p.getUniqueId());
        long now = plugin.clock().millis();
        if (picked != null && now - picked < PLACE_GRACE_MS) {
            pickedMs.put(p.getUniqueId(), now);                 // (still held: the repeat keeps it going)
            return;
        }
        Entry e = reg.get(c[0]);
        Verdict v = reg.check(c[0], c[1], State.ITEM);
        if (v != Verdict.OK) {                                  // a clone, a backup's copy: worth nothing, wherever the car is
            p.getInventory().setItem(hand, parts.wreckage());
            p.playSound(p.getLocation(), Sound.ENTITY_ITEM_BREAK, 0.8f, 0.7f);
            say(p, "car-wreckage");
            plugin.getLogger().info("car item " + c[0] + " gen " + c[1] + " of " + p.getName() + " is a stale copy (" + v
                    + (e == null ? "" : ", the car is gen " + e.gen + " " + e.state) + "): wreckage");
            log("stale", "car", c[0], "gen", c[1], "player", p.getName());
            return;
        }
        CarModels.Model m = models.all.get(e.model);
        if (m == null) {
            say(p, "car-not-here");
            return;
        }
        if (reg.placedBy(p.getUniqueId(), this::worldThere) >= limit()) {     // (placing makes it yours: your limit)
            say(p, "car-limit", Placeholder.unparsed("n", String.valueOf(limit())));
            return;
        }
        World w = p.getWorld();
        double x = point != null ? point.getX() : on.getX() + 0.5, z = point != null ? point.getZ() : on.getZ() + 0.5;
        double y = point != null && point.getY() > on.getY() + 0.01 ? point.getY() : on.getBoundingBox().getMaxY();
        // far enough ahead not to stand in it
        Vector look = new Vector(-Math.sin(Math.toRadians(p.getYaw())), 0, Math.cos(Math.toRadians(p.getYaw())));
        double ahead = (x - p.getX()) * look.getX() + (z - p.getZ()) * look.getZ(), need = PhysCar.bodySpec(m.spec()).hz + 0.7;
        if (ahead < need) {
            x += look.getX() * (need - ahead);
            z += look.getZ() * (need - ahead);
        }
        // the clicked point is the middle of the car; the model's origin is over the rear axle
        double back = PhysCar.bodySpec(m.spec()).cz + m.spec().comZ;
        CarState s = CarState.spawn(m.spec(), new Vec3(x - look.getX() * back, y, z - look.getZ() * back), p.getYaw(), m.tank());
        Location at = new Location(w, s.px, s.py, s.pz);
        if (spawnProtected(at)) {
            say(p, "car-spawn-protected");
            return;
        }
        CarState free = null;
        for (int up = 0; up <= 4 && free == null; up++) {        // (uneven ground: a step or a slab under it)
            CarState t = s.copy();
            t.setPosition(new Vec3(s.px, s.py + up * 0.25 + 0.01, s.pz));
            if (net.inBlocks(w, m.spec(), t) < 0.02) free = t;
        }
        if (free == null || !surroundings(w, s.px, s.pz, reach(m)) || !w.getWorldBorder().isInside(at) || onAnother(w, m, free)) {
            say(p, "car-no-room");
            return;
        }
        // in this order (docs/CARS-PLAN.md § No dupes): the registry says "placed, one generation on" and is on disk,
        // then the car stands, then the item goes, all in this tick
        int gen = e.gen;
        boolean owed = e.owed;
        UUID wasOwner = e.owner;
        String wasName = e.ownerName;
        if (reg.place(e.id, e.gen, p.getUniqueId(), p.getName(), limit(), this::worldThere) != Verdict.OK) return;
        e.owed = false;
        e.world = w.getName();
        e.x = free.px;
        e.y = free.py;
        e.z = free.pz;
        e.yaw = p.getYaw();
        e.exact = free.encode();
        if (!save()) {
            e.state = State.ITEM;
            e.gen = gen;
            e.owed = owed;
            e.owner = wasOwner;
            e.ownerName = wasName;
            e.exact = null;
            e.world = "";
            say(p, "car-save-failed");
            return;
        }
        Live l = stand(e, m, w, stateOf(e, m));
        if (l == null) {                                         // the world won't have its entities here: still an item
            e.state = State.ITEM;
            e.gen = gen;
            e.owed = owed;
            e.owner = wasOwner;
            e.ownerName = wasName;
            e.exact = null;
            e.world = "";
            save();
            say(p, "car-no-room-entities");
            return;
        }
        p.getInventory().setItem(hand, null);
        p.saveData();
        l.placer = p.getUniqueId();
        l.placedMs = plugin.clock().millis();
        w.playSound(at, Sound.BLOCK_ANVIL_LAND, SoundCategory.BLOCKS, 0.4f, 1.6f);
        log("placed", "car", e.id, "gen", e.gen, "player", p.getName(), "model", e.model);
        plugin.howTo().offer(p, "car");                          // (says how to get in too: car-enter is for other people's cars)
        tellOwner(l, true);
    }

    /** Would it stand in another car? */
    private boolean onAnother(World w, CarModels.Model m, CarState s) {
        return onAnother(w, m, s, null);
    }

    private boolean onAnother(World w, CarModels.Model m, CarState s, CarNet.Body self) {
        CarView v = new CarView();
        v.px = s.px;
        v.py = s.py;
        v.pz = s.pz;
        v.qx = s.qx;
        v.qy = s.qy;
        v.qz = s.qz;
        v.qw = s.qw;
        for (CarNet.Body o : net.bodies())
            if (o != self && o.world == w && Collide.overlap(v, PhysCar.netSpec(m.spec()), o.at, PhysCar.netSpec(o.spec), new Collide.Contact())) return true;
        return false;
    }

    // ------------------------------------------------------------------ picking up, giving back

    /**
     * Anyone may set a car that is off its wheels (CarState.offItsWheels), still and empty, back on its wheels where it is (coordinator's default 2026-12-22,
     * the owner may still veto): same spot and heading, at rest and parked; damage and everything else as it was.
     */
    private void right(Player p, Live l) {
        for (Player r : l.b.riders) {
            if (r != null) {
                say(p, "car-right-occupied");
                return;
            }
        }
        if (l.speed() > 0.3) {
            say(p, "car-right-moving");
            return;
        }
        CarState now = l.state();
        CarState upright = uprightAt(l.b.world, l.m, now, l.b);
        if (upright == null) {
            say(p, "car-right-no-room");
            return;
        }
        net.right(l.b, upright);
        say(p, "car-righted");
        l.b.world.playSound(new Location(l.b.world, upright.px, upright.py, upright.pz), Sound.ENTITY_IRON_GOLEM_STEP, 1f, 0.6f);
        log("right", "car", l.e.id, "by", p.getName(), "at", (int) Math.floor(upright.px) + " " + (int) Math.floor(upright.py) + " " + (int) Math.floor(upright.pz));
    }

    /**
     * The car on its wheels where it lies: the heading it had (its nose's direction; nose-down, where its roof points),
     * on the ground under its centre of mass, raised in quarter blocks (a slab, a step) up to a block; null = no room.
     */
    private CarState uprightAt(World w, CarModels.Model m, CarState s, CarNet.Body self) {
        var q = s.rotation();
        var fwd = q.rotate(Vec3.FORWARD);
        var dir = Math.hypot(fwd.x, fwd.z) > 0.3 ? fwd : q.rotate(Vec3.UP);
        double yaw = Math.toDegrees(Math.atan2(-dir.x, dir.z));
        int x = (int) Math.floor(s.px), z = (int) Math.floor(s.pz);
        Double ground = null;
        for (int y = (int) Math.floor(s.py) + 1; y >= (int) Math.floor(s.py) - 4 && ground == null; y--) {
            var b = w.getBlockAt(x, y, z);
            if (b.getType().isAir() || b.isPassable()) continue;
            double top = 0;
            for (var box : b.getCollisionShape().getBoundingBoxes()) top = Math.max(top, box.getMaxY());
            ground = y + top;
        }
        if (ground == null) return null;
        CarState base = CarState.spawn(m.spec(), new Vec3(s.px, ground, s.pz), yaw, s.fuel);
        var off = base.position().sub(new Vec3(s.px, ground, s.pz));
        base.setPosition(new Vec3(s.px, ground + off.y, s.pz));          // (its centre of mass where it lay, seen from above)
        for (int up = 0; up <= 4; up++) {
            CarState t = base.copy();
            t.setPosition(new Vec3(base.px, base.py + up * 0.25 + 0.01, base.pz));
            if (net.inBlocks(w, m.spec(), t) < 0.02 && !onAnother(w, m, t, self)) return t;
        }
        return null;
    }

    private void pickup(Player p, Live l) {
        if (!l.e.owner.equals(p.getUniqueId())) {
            if (!plugin.hints().offer(p, "car-not-yours", Placeholder.unparsed("owner", l.e.ownerName)))
                say(p, "car-not-yours", Placeholder.unparsed("owner", l.e.ownerName));
            return;
        }
        if (l.b.riders[0] != null) {
            say(p, "car-in-use");
            return;
        }
        if (l.speed() > 1.5) {
            say(p, "car-rolling");
            return;
        }
        for (Player r : l.b.riders) if (r != null) r.leaveVehicle();
        Entry e = l.e;
        settleTrunk(l);
        capture(l);
        CarState was = l.state().copy();
        int gen = e.gen;
        String world = e.world;
        byte[] exact = e.exact;
        if (reg.pickup(e.id, e.gen) != Verdict.OK) return;
        e.owed = true;
        forget(l);                                              // (save() must not write it back as standing)
        if (!save()) {
            e.state = State.PLACED;
            e.gen = gen;
            e.owed = false;
            e.world = world;
            e.exact = exact;
            live.put(e.id, l);
            byBody.put(l.b, l);
            say(p, "car-save-failed");
            return;
        }
        Location at = l.at();
        net.remove(l.b);
        hand(p, e, at);
        p.playSound(p.getLocation(), Sound.ITEM_ARMOR_EQUIP_IRON, 0.8f, 0.8f);
        pickedMs.put(p.getUniqueId(), plugin.clock().millis());
        log("picked-up", "car", e.id, "gen", e.gen, "player", p.getName(), "y", was.py);
        tellOwner(p);
    }

    /**
     * The item of a car the registry already calls an item and owes ({@link Entry#owed}): into the inventory, their data on
     * disk, and only then no longer owed. No room: it lies at {@code at}, still owed until someone takes it up.
     */
    void hand(Player p, Entry e, Location at) {
        ItemStack it = parts.car(e, models.all.get(e.model));
        if (intoAFreeSlotNotInHand(p, it) || p.getInventory().addItem(it).isEmpty()) {
            plugin.savePlayer(p);
            e.owed = false;
            save();
        } else {
            at.getWorld().dropItem(at, it, d -> d.setInvulnerable(true));
        }
    }

    /**
     * A car that comes back into the inventory never lands in the hand: the right-click that picked it up (empty-handed)
     * is often still held, and its repeats would park it again at once. The time grace alone isn't enough: a slow
     * client's repeats come further apart than it (e2e 2026-12-22: picked up and parked 1 s later at the next repeat).
     */
    private static boolean intoAFreeSlotNotInHand(Player p, ItemStack it) {
        var inv = p.getInventory();
        int held = inv.getHeldItemSlot();
        for (int i = 0; i < 36; i++) {
            if (i != held && (inv.getItem(i) == null || inv.getItem(i).isEmpty())) {
                inv.setItem(i, it);
                return true;
            }
        }
        return false;                                           // (only the hand is free: the time grace still holds)
    }

    /** A mob never takes a car item (an allay, a fox, a zombie): the car would leave with it, or vanish when it despawns. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onMobPickItem(EntityPickupItemEvent e) {
        if (on && !(e.getEntity() instanceof Player) && parts.carOf(e.getItem().getItemStack()) != null) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onPickItem(EntityPickupItemEvent e) {
        if (!on) return;
        ItemStack it = e.getItem().getItemStack();
        if (e.getEntity() instanceof Player p) taken(it, p);
        if (e.getEntity() instanceof Player p && it.getType() == Material.IRON_BLOCK && plugin.settings().play(p.getWorld())) plugin.hints().offer(p, "cars");
    }

    /** A hopper (or a hopper minecart) collects a car item: settled as when a player takes it up (audit 2026-12-22). */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onHopperPickItem(org.bukkit.event.inventory.InventoryPickupItemEvent e) {
        if (on) taken(e.getItem().getItemStack(), null);
    }

    /** An owed car's item was taken up: no longer owed (its holder's data, then the registry, on disk). */
    private void taken(ItemStack it, Player by) {
        int[] c = parts.carOf(it);
        if (c != null) {
            Entry x = reg.get(c[0]);
            if (x != null && x.owed && x.gen == c[1]) {
                x.owed = false;
                log("owed-taken", "car", x.id, "by", by == null ? "hopper" : by.getName());
                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (by != null) plugin.savePlayer(by);
                    save();
                });
            }
        }
    }

    /**
     * Out of the world and back to its owner ("no car is ever lost"): their mailbox if they have one, else their
     * inventory, now or at their next login.
     */
    private CarReturn.Result giveBack(Entry e, String why, boolean wreck, boolean itemGone) {
        Live l = live.get(e.id);
        if (l != null) {
            settleTrunk(l);
            capture(l);
            forget(l);                                           // (save() must not write it back as standing)
        }
        CarReturn.Result r = CarReturn.giveBack(reg, e, wreck, itemGone, new CarReturn.Steps() {
            @Override
            public boolean save() {
                return SurvivalCars.this.save();
            }

            @Override
            public void takeOut() {
                if (l == null) return;
                live.put(e.id, l);                               // (riders get out of a car the rules still know)
                byBody.put(l.b, l);
                for (Player r : l.b.riders) if (r != null) r.leaveVehicle();
                forget(l);
                net.remove(l.b);
            }

            @Override
            public boolean mail() {
                log("given-back", "car", e.id, "gen", e.gen, "why", why, "owner", e.ownerName);
                CarModels.Model m = models.all.get(e.model);
                var letter = plugin.messenger().render("car-letter-" + why, Messenger.Channel.ACTIONBAR, Placeholder.unparsed("car", m == null ? "car" : m.name()));
                String text = letter == null ? "" : PlainTextComponentSerializer.plainText().serialize(letter);
                return plugin.mailboxes() != null && plugin.mailboxes().deliver(e.owner, "smp.cuzzilla.fun", text, List.of(parts.car(e, m)));
            }

            @Override
            public void owed() {
                Player p = Bukkit.getPlayer(e.owner);
                if (p != null && !p.isDead() && plugin.settings().play(p.getWorld())) giveOwed(p);
            }
        });
        if (r == CarReturn.Result.NOT_SAVED) {
            if (l != null) {
                live.put(e.id, l);
                byBody.put(l.b, l);
            }
            notBefore.put(e.id, tick + SAVE_AGAIN);
            if (itemGone) again.put(e.id, new Again(e.gen, why, wreck));
            log("give-back-failed", "car", e.id, "gen", e.gen, "why", why);
        } else {
            notBefore.remove(e.id);
            again.remove(e.id);
        }
        return r;
    }

    /** After a write that failed: how long until the next try (ticks). */
    private static final long SAVE_AGAIN = 200;

    /** A car whose item fell out of the world while the registry couldn't be written: given back once it can. */
    private record Again(int gen, String why, boolean wreck) {
    }

    private final Map<Integer, Again> again = new HashMap<>();
    /** Owners who are owed a car that couldn't be written: asked again, not only at their next login. */
    private final Set<UUID> owedAgain = new HashSet<>();

    private void saveAgain() {
        for (var x : List.copyOf(again.entrySet())) {
            Entry e = reg.get(x.getKey());
            if (e == null || e.state != State.ITEM || e.gen != x.getValue().gen()) again.remove(x.getKey());   // (theirs already)
            else if (tick >= notBefore.getOrDefault(e.id, 0L)) giveBack(e, x.getValue().why(), x.getValue().wreck(), true);
        }
        for (UUID u : List.copyOf(owedAgain)) {
            owedAgain.remove(u);
            Player p = Bukkit.getPlayer(u);
            if (p != null && !p.isDead() && plugin.settings().play(p.getWorld())) giveOwed(p);
        }
    }

    /** The trunk closed, and what was moved in or out of it on disk on both sides, before the car goes anywhere. */
    private void settleTrunk(Live l) {
        menus.closeTrunk(l);
        if (flushQueued) flush();
    }

    /** What this player is still owed, one generation on: a copy that did make it before a crash is worth nothing now. */
    private void giveOwed(Player p) {
        for (Entry e : reg.owed(p.getUniqueId())) {
            if (!CarReturn.renew(reg, e, new CarReturn.Steps() {
                @Override
                public boolean save() {
                    return SurvivalCars.this.save();
                }

                @Override
                public void takeOut() {
                }

                @Override
                public boolean mail() {
                    return false;
                }

                @Override
                public void owed() {
                }
            })) {
                owedAgain.add(p.getUniqueId());
                log("owed-not-saved", "car", e.id, "gen", e.gen, "player", p.getName());
                return;
            }
            for (World w : Bukkit.getWorlds())                  // one lying around from before: gone
                for (Item i : w.getEntitiesByClass(Item.class)) {
                    int[] c = parts.carOf(i.getItemStack());
                    if (c != null && c[0] == e.id) i.remove();
                }
            hand(p, e, p.getLocation());
            CarModels.Model m = models.all.get(e.model);
            plugin.messenger().send(p, "car-returned", Messenger.Channel.CHAT, Placeholder.unparsed("car", m == null ? "car" : m.name()));
        }
    }

    /** Owed while on the death screen (a car given back meanwhile): it arrives when they respawn (audit 2026-12-22). */
    @EventHandler
    void onRespawn(org.bukkit.event.player.PlayerRespawnEvent e) {
        if (!on) return;
        Player p = e.getPlayer();
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (p.isOnline() && !p.isDead() && plugin.settings().play(p.getWorld())) giveOwed(p);
        });
    }

    /** ...or when they come into a season world from somewhere else. */
    @EventHandler
    void onChangedWorld(org.bukkit.event.player.PlayerChangedWorldEvent e) {
        Player p = e.getPlayer();
        if (on && !p.isDead() && plugin.settings().play(p.getWorld())) giveOwed(p);
    }

    @EventHandler
    void onJoin(PlayerJoinEvent e) {
        if (!on) return;
        Player p = e.getPlayer();
        for (Entry x : reg.all()) if (x.owner.equals(p.getUniqueId())) x.ownerName = p.getName();
        if (plugin.hints().seen(p, "car-workshop")) learn(p);
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (p.isOnline() && !p.isDead() && plugin.settings().play(p.getWorld())) giveOwed(p);
        }, 40);
    }

    /** The tyre and the repair kit join the recipe book once a workshop was made. */
    void learn(Player p) {
        p.discoverRecipe(parts.tyreRecipe);
        p.discoverRecipe(parts.kitRecipe);
    }

    // a car as an item never just disappears
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    void onDespawn(ItemDespawnEvent e) {
        if (on && parts.carOf(e.getEntity().getItemStack()) != null) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    void onItemHurt(EntityDamageEvent e) {
        if (!on || !(e.getEntity() instanceof Item i)) return;
        int[] c = parts.carOf(i.getItemStack());
        if (c == null) return;
        e.setCancelled(true);
        if (e.getCause() == EntityDamageEvent.DamageCause.VOID) lostItem(i, c);
    }

    @EventHandler
    void onItemGone(org.bukkit.event.entity.EntityRemoveEvent e) {
        if (!on || e.getCause() != org.bukkit.event.entity.EntityRemoveEvent.Cause.OUT_OF_WORLD || !(e.getEntity() instanceof Item i)) return;
        int[] c = parts.carOf(i.getItemStack());
        if (c != null) lostItem(i, c);
    }

    private void lostItem(Item i, int[] c) {
        if (reg.check(c[0], c[1], State.ITEM) != Verdict.OK) return;
        i.setItemStack(parts.wreckage());                       // (this copy is worth nothing from here)
        Entry e = reg.get(c[0]);
        Bukkit.getScheduler().runTask(plugin, () -> {
            i.remove();
            if (e.gen == c[1] && e.state == State.ITEM) giveBack(e, "void", false, true);
        });
    }

    /** Built at the workshop: an entry in the registry, on disk, then the item. The caller has taken the cost. */
    Entry build(Player p, CarModels.Model m) {
        Entry e = reg.create(p.getUniqueId(), p.getName(), m.id(), m.spec().wheelCount(), CarMenus.TRUNK, m.health(), 0);
        e.fuel = Math.min(m.tank(), plugin.settings().merged().getDouble("cars.new-car-fuel"));
        e.owed = true;
        if (!save()) {
            reg.remove(e.id);
            return null;
        }
        hand(p, e, p.getLocation());
        log("built", "car", e.id, "model", m.id(), "player", p.getName());
        plugin.hints().offerAfterScreen(p, "car-built");
        return e;
    }

    // ops: /smppolish cars, /smppolish cars restore <id>
    List<String> report() {
        List<String> out = new ArrayList<>();
        if (!on) return List.of("cars are off here: " + models.why);
        for (Entry e : reg.all()) {
            Live l = live.get(e.id);
            if (l != null) capture(l);
            out.add(e.id + "  " + e.model + "  " + e.ownerName + "  " + e.state + " gen " + e.gen + (e.owed ? " (owed)" : "")
                    + (e.state == State.PLACED ? "  " + e.world + " " + (int) e.x + " " + (int) e.y + " " + (int) e.z + (l == null ? " (unloaded)" : "") : "")
                    + "  health " + Math.round(e.health) + "  fuel " + Math.round(e.fuel));
        }
        if (out.isEmpty()) out.add("no cars yet.");
        return out;
    }

    /** The owner gets the car's item (now or at their next login), whatever became of it; every other copy is worthless. */
    String restore(int id) {
        if (!on) return "cars are off here: " + models.why;
        Entry e = reg.get(id);
        if (e == null) return "no car " + id + ".";
        if (giveBack(e, "restored", false, false) == CarReturn.Result.NOT_SAVED) return "car " + id + " couldn't be saved (disk?): nothing changed.";
        return "car " + id + " (" + e.model + ") goes back to " + e.ownerName + ", gen " + e.gen + (e.owed ? ", at their next login." : ".");
    }

    // ------------------------------------------------------------------ a click on the car

    /** A held right-click repeats every 200 ms: a gap longer than this means the button went up. */
    static final long PLACE_GRACE_MS = 450;

    @Override
    public boolean click(CarNet.Body b, Player p, double[] at) {
        Live l = byBody.get(b);
        if (l == null) return false;
        if (p.getUniqueId().equals(l.placer) && plugin.clock().millis() - l.placedMs < PLACE_GRACE_MS) {
            l.placedMs = plugin.clock().millis();   // (a held right-click repeats every 4 ticks: the one that parked it is
            return true;                            //  not a click on it, however long it is held)
        }
        ItemStack hand = p.getInventory().getItemInMainHand();
        boolean inside = net.ridden(p) == b;
        if (!inside && !mayEnter(b, p)) return true;
        String part = parts.partOf(hand);
        if (CarRules.fuelUnits(hand.getType().getKey().getKey()) > 0 && !hand.hasItemMeta()) {
            if (!busy(p)) refuel(p, l);
            return true;
        }
        if (inside) return true;
        if (CarParts.TYRE.equals(part)) {
            if (!busy(p)) tyre(p, l, at);
            return true;
        }
        if (CarParts.KIT.equals(part)) {
            if (!busy(p)) startRepair(p, l);
            return true;
        }
        boolean over = l.state().offItsWheels();               // (any angle: on its roof, its side, jammed in a gap; still 1 s+)
        if (p.isSneaking()) log("sneak-click", "car", l.e.id, "by", p.getName(), "empty", hand.isEmpty(), "over", over, "inside", inside, "riders0", l.b.riders[0] == null ? "" : l.b.riders[0].getName());
        if (over && p.isSneaking() && !(hand.isEmpty() && l.e.owner.equals(p.getUniqueId()))) {
            if (!busy(p)) right(p, l);                          // (its owner with an empty hand picks it up instead)
            return true;
        }
        if (p.isSneaking() && hand.isEmpty()) {
            if (!busy(p)) pickup(p, l);
            return true;
        }
        if (over) plugin.hints().offer(p, "car-overturned");
        if (parts.carOf(hand) != null) return true;              // (putting a car down against another one: not a seat)
        if (atTheBack(l, p, at)) {
            if (!busy(p)) menus.trunk(p, l);
            return true;
        }
        if (!p.isInsideVehicle()) plugin.hints().offer(p, "car-drive");
        return false;
    }

    /** Where the player's look meets the car's box, in the car's frame about the centre of mass; null = it misses. */
    private double[] looksAt(Live l, Player p) {
        CarView v = l.b.at;
        var n = PhysCar.bodySpec(l.b.spec);
        Location eye = p.getEyeLocation();
        Vector d = eye.getDirection();
        double[] o = new double[3], r = new double[3];
        M.unrotate(v.qx, v.qy, v.qz, v.qw, eye.getX() - v.px, eye.getY() - v.py, eye.getZ() - v.pz, o);
        M.unrotate(v.qx, v.qy, v.qz, v.qw, d.getX(), d.getY(), d.getZ(), r);
        double t = fun.cuzzilla.smp.polish.core.GunMath.rayBox(o[0], o[1], o[2], r[0], r[1], r[2],
                n.cx - n.hx, n.cy - n.hy - 0.4, n.cz - n.hz, n.cx + n.hx, n.cy + n.hy, n.cz + n.hz);
        return t < 0 ? null : new double[] {o[0] + r[0] * t, o[1] + r[1] * t, o[2] + r[2] * t};
    }

    /**
     * Standing behind the car and clicking its back (the tail, or the lid on top of its rear quarter): the trunk. Not a
     * moving car's (faster than a pickup allows): a click on the tail of a car that drives past takes the wheel, like a
     * click on its nose. {@code at}: the client's pick (C_PICK), else the server's ray.
     */
    private boolean atTheBack(Live l, Player p, double[] at) {
        if (l.speed() > 1.5) return false;
        CarView v = l.b.at;
        var n = PhysCar.bodySpec(l.b.spec);
        double[] o = new double[3];
        M.unrotate(v.qx, v.qy, v.qz, v.qw, p.getX() - v.px, p.getY() - v.py, p.getZ() - v.pz, o);
        double[] hit = at != null ? at : looksAt(l, p);
        return o[2] < n.cz - n.hz && Math.abs(o[0] - n.cx) < n.hx + 0.4 && (hit == null || hit[2] < n.cz - n.hz * 0.5);
    }

    // ------------------------------------------------------------------ fuel, tyres, repairs, paint

    void refuel(Player p, Live l) {
        ItemStack hand = p.getInventory().getItemInMainHand();
        int units = CarRules.fuelUnits(hand.getType().getKey().getKey());
        int n = hand.hasItemMeta() ? 0 : CarRules.fuelTake(l.fuel(), l.m.tank(), units, hand.getAmount());
        if (n <= 0) {
            say(p, "car-tank-full");
            return;
        }
        l.fuelOnItsWay = Math.min(l.m.tank(), l.fuel() + n * units);
        push(l, true, 0);
        hand.setAmount(hand.getAmount() - n);
        p.getInventory().setItemInMainHand(hand.getAmount() > 0 ? hand : null);
        save();
        p.saveData();
        l.b.world.playSound(l.at(), Sound.ITEM_BOTTLE_EMPTY, SoundCategory.BLOCKS, 0.8f, 0.7f);
        say(p, "car-refuelled", Placeholder.unparsed("pct", String.valueOf(Math.round(100 * l.fuelOnItsWay / l.m.tank()))));
        log("refuelled", "car", l.e.id, "player", p.getName(), "items", n, "fuel", l.fuelOnItsWay);
        status(l);
    }

    private void tyre(Player p, Live l, double[] picked) {
        if (l.speed() > 1) {
            say(p, "car-rolling");
            return;
        }
        double[] at = picked != null ? picked : looksAt(l, p);
        if (at == null) return;
        CarSpec.Wheel[] ws = l.b.spec.wheels;
        double[][] xz = new double[ws.length][];
        for (int i = 0; i < ws.length; i++) xz[i] = new double[] {ws[i].x, ws[i].z};
        int w = CarRules.nearestWheel(xz, at[0], at[2], 1.2);
        if (w < 0) {
            say(p, "car-which-wheel");
            return;
        }
        if (l.wear(w) < 0.05) {
            say(p, "car-tyre-good");
            return;
        }
        ItemStack hand = p.getInventory().getItemInMainHand();
        hand.setAmount(hand.getAmount() - 1);
        p.getInventory().setItemInMainHand(hand.getAmount() > 0 ? hand : null);
        newTyres(l, 1 << w);
        p.saveData();
        l.b.world.playSound(l.at(), Sound.ITEM_ARMOR_EQUIP_LEATHER, SoundCategory.BLOCKS, 1f, 0.7f);
        say(p, "car-tyre-new");
        log("tyre", "car", l.e.id, "wheel", w, "player", p.getName());
    }

    /** New tyres on these wheels (bit i = wheel i). */
    void newTyres(Live l, int mask) {
        for (int i = 0; i < l.wearOnItsWay.length; i++) if ((mask >>> i & 1) != 0) l.wearOnItsWay[i] = 0;
        push(l, false, mask);
        save();
        status(l);
    }

    int wornMask(Live l) {
        int m = 0;
        for (int i = 0; i < l.e.wear.length; i++) if (l.wear(i) >= 0.05) m |= 1 << i;
        return m;
    }

    private void startRepair(Player p, Live l) {
        if (l.repair != null) {
            if (!l.repair.who.equals(p.getUniqueId())) say(p, "car-repair-busy");
            return;
        }
        if (l.e.health >= l.m.health()) {
            say(p, "car-repair-none");
            return;
        }
        if (l.speed() > 1) {
            say(p, "car-rolling");
            return;
        }
        Repair r = new Repair();
        r.who = p.getUniqueId();
        r.slot = p.getInventory().getHeldItemSlot();
        r.from = p.getLocation();
        l.repair = r;
        log("repair-start", "car", l.e.id, "player", p.getName());
    }

    /** One tick of a repair: 3 s with the kit in hand, on the spot, the car standing; the kit goes when it is done. */
    private void repairing(Live l) {
        Repair r = l.repair;
        if (r == null) return;
        Player p = Bukkit.getPlayer(r.who);
        ItemStack hand = p == null ? null : p.getInventory().getItemInMainHand();
        if (p == null || p.isDead() || p.isInsideVehicle() || p.getWorld() != l.b.world || p.getInventory().getHeldItemSlot() != r.slot
                || !CarParts.KIT.equals(parts.partOf(hand)) || p.getLocation().distanceSquared(r.from) > 1 || l.speed() > 1) {
            l.repair = null;
            if (p != null) say(p, "car-repair-stopped");
            log("repair-stopped", "car", l.e.id);
            return;
        }
        if (r.ticks % 10 == 0) {
            say(p, "car-repairing", Placeholder.unparsed("bar", "▮".repeat(r.ticks / 10) + "▯".repeat(REPAIR_TICKS / 10 - r.ticks / 10)));
            l.b.world.playSound(l.at(), Sound.BLOCK_ANVIL_USE, SoundCategory.BLOCKS, 0.35f, 1.5f);
            p.swingMainHand();
        }
        if (++r.ticks < REPAIR_TICKS) return;
        l.repair = null;
        hand.setAmount(hand.getAmount() - 1);
        p.getInventory().setItemInMainHand(hand.getAmount() > 0 ? hand : null);
        heal(l, l.m.health() * 0.5);
        plugin.savePlayer(p);
        say(p, "car-repaired", Placeholder.unparsed("pct", String.valueOf(Math.round(100 * l.e.health / l.m.health()))));
        log("repaired", "car", l.e.id, "player", p.getName(), "health", l.e.health);
    }

    void heal(Live l, double by) {
        l.e.health = Math.min(l.m.health(), Math.max(0, l.e.health) + by);
        push(l, false, 0);
        save();
        status(l);
        l.b.world.playSound(l.at(), Sound.BLOCK_SMITHING_TABLE_USE, SoundCategory.BLOCKS, 0.9f, 1f);
    }

    void paint(Live l, int paint) {
        l.e.paint = paint;
        save();
        status(l);
        l.b.world.playSound(l.at(), Sound.ITEM_DYE_USE, SoundCategory.BLOCKS, 1f, 1f);
    }

    /** The card's button: into the driver's seat of their nearest car. */
    private void getIn(Player p) {
        if (p.isInsideVehicle()) return;
        for (Live l : near(p.getLocation(), 6)) if (l.e.owner.equals(p.getUniqueId())) { net.enter(p, l.b, 0); return; }
        say(p, "car-card-none-near");
    }

    /** Cars standing within reach of a spot, the nearest first (the workshop's repair, tyres and paint). */
    List<Live> near(Location at, double r) {
        List<Live> out = new ArrayList<>();
        for (Live l : live.values()) if (l.b.world == at.getWorld() && l.at().distanceSquared(at) <= (r + reach(l.m) / 2) * (r + reach(l.m) / 2)) out.add(l);
        out.sort(java.util.Comparator.comparingDouble(l -> l.at().distanceSquared(at)));
        return out;
    }

    // ------------------------------------------------------------------ what the physics reads

    /** The server-owned values the car should have now; fuel and tyres only where they were just changed. */
    private void push(Live l, boolean fuel, int wear) {
        double scale = CarRules.healthSpeed(l.e.health, l.m.health()) * l.governor;
        boolean engine = !l.wrecked();
        if (!fuel && wear == 0 && engine == l.sentEngine && Math.abs(scale - l.sentScale) < 1e-6) return;
        CarModifiers m = CarModifiers.of(l.state());
        m.engineEnabled = engine;
        m.powerScale = 1;
        m.topSpeedScale = scale;
        m.flatMask = 0;
        if (fuel) m.fuel = l.fuelOnItsWay;
        for (int i = 0; i < m.wear.length; i++) if ((wear >>> i & 1) != 0) m.wear[i] = l.wearOnItsWay[i];
        l.sentEngine = engine;
        l.sentScale = scale;
        net.mods(l.b, PhysCar.modsBlob(m, fuel, wear));
    }

    private void status(Live l) {
        CarCodec.Status s = new CarCodec.Status();
        s.health = (float) Math.max(0, l.e.health);
        s.maxHealth = (float) Math.max(l.m.health(), s.health);
        s.flags = (l.wrecked() ? Net.STATUS_WRECKED : 0) | (menus.lidOpen(l) ? Net.STATUS_LID : 0);
        s.radio = l.e.radio;
        for (int i = 0; i < l.e.wear.length && i < 8; i++) if (l.wear(i) >= 1) s.flatMask |= 1 << i;
        s.paint = l.e.paint;
        s.fuel = CarCodec.Status.fuelLevel(l.fuel(), l.m.tank());
        net.status(l.b, s);
    }

    // ------------------------------------------------------------------ every tick

    private long busyNanos, costFrom;

    private void tick() {
        long t0 = System.nanoTime();
        try {
            tickInner();
        } finally {
            busyNanos += System.nanoTime() - t0;
        }
    }

    private void tickInner() {
        tick++;
        if (tick % 10 == 0) standUp();
        if (tick % SAVE_AGAIN == 0 && !(again.isEmpty() && owedAgain.isEmpty())) saveAgain();
        for (Live l : new ArrayList<>(live.values())) {
            if (!l.b.root.isValid() && live.get(l.e.id) == l) {  // /kill, a plugin: the registry still has it
                menus.closeTrunk(l);                             // (its screen goes too: the car that stands up has its own)
                capture(l);
                forget(l);
                net.remove(l.b);
                log("entity-gone", "car", l.e.id);
                continue;
            }
            if (net.modsWaiting(l.b) == 0) {
                l.fuelOnItsWay = Double.NaN;
                Arrays.fill(l.wearOnItsWay, Double.NaN);
            }
            repairing(l);
            if (l.lastX != l.lastX) { l.lastX = l.b.at.px; l.lastZ = l.b.at.pz; }
            double moved = Math.hypot(l.b.at.px - l.lastX, l.b.at.pz - l.lastZ);
            if (moved < 5) l.e.odometer += moved;                // (a nudge or a teleport isn't driving)
            if (tick % 20 == l.e.id % 20) net.odometer(l.b, Math.round(l.e.odometer * 10));
            l.lastX = l.b.at.px;
            l.lastZ = l.b.at.pz;
            if (tick % 5 == l.e.id % 5) {
                governor(l);
                status(l);
                driverHints(l);
            }
            if (tick % 10 == l.e.id % 10) burn(l);
        }
        pushing();
        menus.tick();
        if (tick % 40 == 0) {
            for (Live l : live.values()) if (movedForOwner(l)) tellOwner(l, false);
            nearby();
        }
        if (tick % 1200 == 0) {
            used.clear();
            primed.clear();
        }
    }

    /** Land that isn't made yet ahead of a driven car: its top speed eases down, and up again once it is there. */
    private void governor(Live l) {
        CarView v = l.b.at;
        boolean clear = true;
        if (l.b.riders[0] != null && Math.hypot(v.vx, v.vz) > 3)
            for (long c : CarRules.chunksAhead(v.px, v.pz, v.vx, v.vz))
                if (!l.b.world.isChunkLoaded(CarRules.chunkX(c), CarRules.chunkZ(c)) || CarRules.chunkX(c) * 16 >= unmadeFromX) {
                    clear = false;
                    break;
                }
        double now = CarRules.governor(l.governor, clear, l.b.spec.topSpeed, 0.25);
        if (now < l.governor && now < 0.95 && l.b.riders[0] != null) plugin.hints().offer(l.b.riders[0], "car-new-land");
        l.governor = now;
        push(l, false, 0);
    }

    private void driverHints(Live l) {
        Player p = l.b.riders[0];
        if (p == null) return;
        double f = l.fuel() / l.m.tank();
        if (f < 0.2) plugin.hints().offer(p, "car-fuel");
        for (int i = 0; i < l.e.wear.length; i++) if (l.wear(i) >= 0.6) {
            plugin.hints().offer(p, "car-tyres");
            break;
        }
    }

    /** Lava and fire. */
    private void burn(Live l) {
        CarView v = l.b.at;
        if ((v.flags & PhysCar.IN_LAVA) != 0) {
            hurt(l, 2, "lava", null);
            return;
        }
        Location at = l.at();
        for (double dz : new double[] {-1, 0, 1}) {
            Material m = at.clone().add(l.b.root.getLocation().getDirection().multiply(dz * 1.2)).getBlock().getType();
            if (m == Material.FIRE || m == Material.SOUL_FIRE) {
                hurt(l, 0.5, "fire", null);
                return;
            }
        }
    }

    /** People walking against a car nobody drives: it rolls at walking pace along its own length. */
    private void pushing() {
        Map<Live, double[]> now = new HashMap<>();
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.isInsideVehicle() || p.getGameMode() == GameMode.SPECTATOR || p.isFlying() || !plugin.settings().play(p.getWorld())) continue;
            var in = p.getCurrentInput();
            double f = (in.isForward() ? 1 : 0) - (in.isBackward() ? 1 : 0), s = (in.isLeft() ? 1 : 0) - (in.isRight() ? 1 : 0);
            if (f == 0 && s == 0) continue;
            double yaw = Math.toRadians(p.getYaw()), sin = Math.sin(yaw), cos = Math.cos(yaw), len = Math.hypot(f, s);
            double wx = (-sin * f + cos * s) / len, wz = (cos * f + sin * s) / len;
            for (Live l : live.values()) {
                if (l.b.world != p.getWorld() || l.b.riders[0] != null) continue;
                CarView v = l.b.at;
                var n = PhysCar.bodySpec(l.b.spec);
                double dx = p.getX() - v.px, dz = p.getZ() - v.pz;
                if (dx * dx + dz * dz > (n.hz + 3) * (n.hz + 3)) continue;
                double[] o = new double[3], d = new double[3], fwd = new double[3];
                M.unrotate(v.qx, v.qy, v.qz, v.qw, dx, p.getY() + 0.9 - v.py, dz, o);
                double gx = Math.abs(o[0] - n.cx) - n.hx, gz = Math.abs(o[2] - n.cz) - n.hz;
                if (gx > 0.55 || gz > 0.55 || Math.abs(o[1] - n.cy) > n.hy + 1.2) continue;
                M.unrotate(v.qx, v.qy, v.qz, v.qw, wx, 0, wz, d);
                // against the end they stand at (nose or tail), not along the doors
                boolean end = gz > gx && d[2] * (o[2] - n.cz) < 0;
                if (!end || Math.abs(d[2]) < 0.5) continue;
                M.rotate(v.qx, v.qy, v.qz, v.qw, 0, 0, 1, fwd);
                double along = Math.signum(d[2]), rolls = (v.vx * fwd[0] + v.vz * fwd[2]) * along;
                double force = CarRules.pushForce(l.b.spec.mass, rolls) * along;
                double[] sum = now.computeIfAbsent(l, k -> new double[2]);
                sum[0] = fwd[0] * force;                        // (two people push no faster than one: walking pace is the limit)
                sum[1] = fwd[2] * force;
            }
        }
        for (Live l : live.values()) {
            double[] f = now.get(l);
            net.push(l.b, f == null ? 0 : f[0], f == null ? 0 : f[1]);
        }
    }

    /** The first car someone walks up to, and the first iron they own. */
    private void nearby() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.isInsideVehicle() || !plugin.settings().play(p.getWorld()) || plugin.hints().seen(p, "car-enter")) continue;
            for (Live l : live.values())
                if (l.b.world == p.getWorld() && !l.e.owner.equals(p.getUniqueId()) && l.at().distanceSquared(p.getLocation()) < 64) {
                    plugin.hints().offer(p, "car-enter");
                    break;
                }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onCraft(CraftItemEvent e) {
        if (!on || !(e.getWhoClicked() instanceof Player p) || !plugin.settings().play(p.getWorld())) return;
        Material m = e.getRecipe().getResult().getType();
        if (m == Material.IRON_BLOCK || m == Material.BLAST_FURNACE) plugin.hints().offerAfterScreen(p, "cars");
    }

    // ------------------------------------------------------------------ damage

    private BaseGuard guard() { return plugin.bases() == null ? null : plugin.bases().guard(); }

    /** In somebody's base an outsider takes no car that isn't theirs, and does nothing to it. */
    @Override
    public boolean mayEnter(CarNet.Body b, Player p) { return !kept(byBody.get(b), p); }

    private boolean kept(Live l, Player p) {
        if (l == null || p == null || guard() == null || !guard().car(p, l.e.owner, l.at(), l.b.riders)) return false;
        guard().tell(p, plugin.bases().baseAt(l.at()));
        return true;
    }

    boolean trunkShut(Player p, Live l) {
        if (guard() == null || !guard().trunk(p, l.e.owner, l.at())) return false;
        guard().tell(p, plugin.bases().baseAt(l.at()));
        return true;
    }

    private static boolean empty(Live l) {
        for (Player r : l.b.riders) if (r != null) return false;
        return true;
    }

    /** Takes health from the car. {@code by}: whose doing it is, if anyone's. */
    void hurt(Live l, double amount, String how, Player by) {
        if (amount <= 0 || l.wrecked() || kept(l, by)) return;
        l.e.health = Math.max(0, l.e.health - amount);
        log("hurt", "car", l.e.id, "how", how, "amount", amount, "health", l.e.health, "by", by == null ? "" : by.getName());
        if (l.wrecked()) {
            l.b.world.playSound(l.at(), Sound.ENTITY_GENERIC_EXTINGUISH_FIRE, SoundCategory.BLOCKS, 1f, 0.5f);
            l.b.world.spawnParticle(Particle.LARGE_SMOKE, l.at().add(0, 0.8, 0), 25, 0.6, 0.3, 0.6, 0.03);
            for (Player r : l.b.riders) if (r != null) plugin.hints().offer(r, "car-wrecked");
            if (l.repair != null) l.repair = null;
        }
        push(l, false, 0);
        saveLater();                                        // (a bullet, a lava tick: one write a tick at most)
        status(l);
    }

    /** {@code other}: who drove the car that hit this one (null: a wall, a parked car). A friend's crash hurts nobody in it. */
    private void crash(Live l, double dv, Player other) {
        // (an empty car in a base drives into nothing by itself: an outsider ran into it, or it was shoved against a wall)
        boolean spared = guard() != null && empty(l) && plugin.bases().baseAt(l.at()) != null
                && (other == null || guard().car(other, l.e.owner, l.at(), l.b.riders));
        if (!spared) hurt(l, CarRules.crashDamage(dv), "crash", null);
        for (Player r : l.b.riders) {
            if (r == null || r.isDead() || r.getGameMode() == GameMode.CREATIVE) continue;
            double d = CarRules.occupantDamage(dv, r.getHealth());
            if (d > 0 && other != null && plugin.friendFire().stops(r, other.getUniqueId(), "crash")) continue;
            if (d > 0) r.damage(d, DamageSource.builder(DamageType.FLY_INTO_WALL).build());
        }
    }

    @Override
    public void impact(CarNet.Body b, double closing, Vector normal) {
        Live l = byBody.get(b);
        if (l != null) crash(l, closing, null);
    }

    @Override
    public void crash(CarNet.Body a, CarNet.Body b, double impulse, double closing) {
        Live x = byBody.get(a), y = byBody.get(b);
        if (x != null) crash(x, impulse / a.spec.mass, b.riders[0]);
        if (y != null) crash(y, impulse / b.spec.mass, a.riders[0]);
        // an open car doesn't shield who sits in it
        if (x != null && x.m.open() && y != null) openHit(x, y, closing);
        if (y != null && y.m.open() && x != null) openHit(y, x, closing);
    }

    private void openHit(Live open, Live by, double closing) {
        for (Player r : open.b.riders) if (r != null && mayRam(r)) hitBy(r, by, by.b.riders[0], CarRules.ramDamage(closing, by.m.ram()));
    }

    private static boolean mayRam(Player p) {
        return !p.isDead() && p.getGameMode() != GameMode.CREATIVE && p.getGameMode() != GameMode.SPECTATOR && !spawnProtected(p.getLocation());
    }

    /** This one is being run over right now: a car meets everyone on the spot (animal stacking). */
    boolean ramming(org.bukkit.entity.Entity v) {
        return ranOver.containsKey(v.getUniqueId());
    }

    /** A melee-like hit from the driver: armour and Protection count, PvP rules, kill credit and combat tag are vanilla's. */
    private void hitBy(LivingEntity v, Live l, Player driver, double damage) {
        if (damage <= 0) return;
        DamageSource.Builder s = DamageSource.builder(DamageType.MOB_ATTACK).withDamageLocation(l.at());
        if (driver != null && driver != v) s = s.withCausingEntity(driver).withDirectEntity(driver);
        else s = DamageSource.builder(DamageType.CRAMMING);      // a car rolling on its own: nobody's hit
        ranOver.put(v.getUniqueId(), driver == null ? "" : driver.getName());
        try {
            v.damage(damage, s.build());
        } finally {
            ranOver.remove(v.getUniqueId());
        }
    }

    @Override
    public void ram(CarNet.Body b, LivingEntity v, Player driver, Vector velocity) {
        Live l = byBody.get(b);
        if (l == null || v instanceof ArmorStand || v.isInvulnerable()) return;
        if (v instanceof Player p && (!mayRam(p) || driver != null && !b.world.getPVP())) return;
        if (driver != null && plugin.friendFire().stops(v, driver.getUniqueId(), "ram")) return;   // (nor the push)
        if (guard() != null && guard().refused(driver, v)) return;                                 // an animal in somebody's base
        double speed = velocity.length();
        boolean friend = v instanceof AbstractVillager || v instanceof Tameable t && t.isTamed();
        double dmg = friend ? CarRules.ramTame(speed, l.m.ram()) : CarRules.ramDamage(speed, l.m.ram());
        double before = v.getHealth();
        hitBy(v, l, driver, dmg);
        Vector flat = new Vector(velocity.getX(), 0, velocity.getZ());
        if (flat.lengthSquared() > 1e-6) {
            double k = CarRules.ramKnock(speed);
            var res = v.getAttribute(org.bukkit.attribute.Attribute.KNOCKBACK_RESISTANCE);
            if (res != null) k *= 1 - Math.min(1, res.getValue());
            v.setVelocity(flat.normalize().multiply(k).setY(CarRules.ramHop(speed)));
        }
        log("ram", "car", l.e.id, "victim", v.getName(), "type", v.getType().getKey().getKey(), "speed", speed, "damage", dmg,
                "before", before, "after", v.isDead() ? 0 : v.getHealth(), "driver", driver == null ? "" : driver.getName());
    }

    @Override
    public void lean(CarNet.Body b, LivingEntity on, Vector velocity) {
        if (on instanceof ArmorStand || !on.hasAI() || guard() != null && guard().refuses(b.riders[0], on)) return;
        on.setVelocity(new Vector(velocity.getX() * 0.06, on.getVelocity().getY(), velocity.getZ() * 0.06));
    }

    @EventHandler(priority = EventPriority.HIGH)
    void onDeath(PlayerDeathEvent e) {
        String who = ranOver.get(e.getPlayer().getUniqueId());
        if (who == null) return;
        var by = Component.text(who.isEmpty() ? "a car" : who);
        e.deathMessage(e.getPlayer().name().append(Component.text(" was run over by ")).append(by));
    }

    /** A hit on someone in a closed car lands on the car. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onRiderHit(EntityDamageByEntityEvent e) {
        if (!on || !(e.getEntity() instanceof Player p) || ranOver.containsKey(p.getUniqueId())) return;
        CarNet.Body b = net.ridden(p);
        Live l = b == null ? null : byBody.get(b);
        if (l == null || l.m.open()) return;
        e.setCancelled(true);
        if (e.getCause() == EntityDamageEvent.DamageCause.ENTITY_EXPLOSION || e.getCause() == EntityDamageEvent.DamageCause.BLOCK_EXPLOSION) {
            return;                                               // (the blast hurts the car itself, once: onPrime, onExplode)
        }
        Entity d = e.getDamager();
        Player by = d instanceof Player a ? a : d instanceof Projectile pr && pr.getShooter() instanceof Player a ? a : null;
        if (by == null || net.ridden(by) != b) hurt(l, e.getDamage(), "hit", by);
        if (d instanceof Projectile pr) pr.remove();
    }

    /** Punched (weapons as they hit anything: the attack's damage and how charged the swing was). */
    @EventHandler(priority = EventPriority.HIGH)
    void onPunch(io.papermc.paper.event.player.PrePlayerAttackEntityEvent e) {
        CarNet.Body b = on ? net.of(e.getAttacked()) : null;
        Live l = b == null ? null : byBody.get(b);
        if (l == null) return;
        e.setCancelled(true);
        Player p = e.getPlayer();
        if (net.ridden(p) == b || p.getGameMode() == GameMode.SPECTATOR) return;
        if (net.firstAttack(p)) punch(p, l);                    // (a pick of the same press, C_PICK, counts once)
    }

    /** A left-click on a car the player's client picked as it draws it (C_PICK): a punch, as on its boxes. */
    @Override
    public void punched(CarNet.Body b, Player p) {
        Live l = byBody.get(b);
        if (l != null) punch(p, l);
    }

    private void punch(Player p, Live l) {
        var a = p.getAttribute(org.bukkit.attribute.Attribute.ATTACK_DAMAGE);
        double c = p.getAttackCooldown();
        double d = (a == null ? 1 : a.getValue()) * (0.2 + 0.8 * c * c);
        p.resetCooldown();
        ItemStack hand = p.getInventory().getItemInMainHand();
        if (d >= 2) {                                             // a bare hand does nothing to steel
            hurt(l, d, "punch", p);
            if (hand.getType().getMaxDurability() > 0) hand.damage(1, p);
        }
        l.b.world.playSound(l.at(), Sound.BLOCK_COPPER_HIT, SoundCategory.BLOCKS, 0.9f, 0.8f);
    }

    /** The first car a bullet meets within {@code max}: how far along, or -1. Not the shooter's own. */
    Object[] bullet(Player shooter, Location eye, Vector dir, double max) {
        if (!on || live.isEmpty()) return null;
        CarNet.Body own = net.ridden(shooter);
        Live best = null;
        double at = max;
        double[] o = new double[3], d = new double[3];
        for (Live l : live.values()) {
            if (l.b == own || l.b.world != eye.getWorld()) continue;
            CarView v = l.b.at;
            M.unrotate(v.qx, v.qy, v.qz, v.qw, eye.getX() - v.px, eye.getY() - v.py, eye.getZ() - v.pz, o);
            M.unrotate(v.qx, v.qy, v.qz, v.qw, dir.getX(), dir.getY(), dir.getZ(), d);
            double[] bx = l.b.spec.body;
            for (int i = 0; i + 5 < bx.length; i += 6) {
                double t = fun.cuzzilla.smp.polish.core.GunMath.rayBox(o[0], o[1], o[2], d[0], d[1], d[2], bx[i], bx[i + 1], bx[i + 2], bx[i + 3], bx[i + 4], bx[i + 5]);
                if (t >= 0 && t < at) {
                    at = t;
                    best = l;
                }
            }
        }
        return best == null ? null : new Object[] {best, at};
    }

    /** Someone in a closed car: bullets and blasts meet the car, not them. */
    boolean shielded(Player p) {
        CarNet.Body b = on ? net.ridden(p) : null;
        Live l = b == null ? null : byBody.get(b);
        return l != null && !l.m.open();
    }

    /** Someone in a closed car and a bed, an anchor (a block's blast): the car takes it (blast() hurts it once). */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onRiderBlockBlast(org.bukkit.event.entity.EntityDamageByBlockEvent e) {
        if (on && e.getCause() == EntityDamageEvent.DamageCause.BLOCK_EXPLOSION && e.getEntity() instanceof Player p && shielded(p)) e.setCancelled(true);
    }

    /**
     * An explosive about to go off: the car is hurt here, as the blast goes off right after at the same spot. Not in
     * onExplode: that event only comes for a blast that may break blocks (none with mob_griefing off, nor TNT in water),
     * and the blast hurts every entity either way.
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onPrime(ExplosionPrimeEvent e) {
        if (!on) return;
        UUID id = e.getEntity().getUniqueId();
        primed.put(id, e.getRadius());
        Bukkit.getScheduler().runTask(plugin, () -> primed.remove(id));   // (the blast comes in this tick, if at all)
        explosion(e.getEntity().getLocation(), e.getRadius(), e.getEntity());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onExplode(EntityExplodeEvent e) {
        if (!on) return;
        if (primed.remove(e.getEntity().getUniqueId()) != null) return;   // (onPrime hurt the car already)
        explosion(e.getLocation(), 3, e.getEntity());                     // (one without a prime: a power-3 blast)
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onBlockExplode(BlockExplodeEvent e) {
        if (on && !(e instanceof LuckyBlocks.MayChange)) explosion(e.getBlock().getLocation().add(0.5, 0.5, 0.5), 5, null);
    }

    /** Vanilla's explosion damage at the car's nearest point (cover counts as for anyone). */
    void explosion(Location at, double power, Entity by) {
        blast(at, power * 2, null, (dist, r) -> {
            double i = 1 - dist / r;
            return (i * i + i) / 2 * 7 * r + 1;
        }, l -> guard() != null && empty(l) && guard().carBlast(by, at, l.at()));
    }

    interface Falloff {
        double at(double dist, double radius);
    }

    void blast(Location at, double r, Player by, Falloff f) { blast(at, r, by, f, l -> false); }

    private void blast(Location at, double r, Player by, Falloff f, java.util.function.Predicate<Live> spares) {
        if (!on) return;
        double[] o = new double[3];
        for (Live l : new ArrayList<>(live.values())) {
            if (l.b.world != at.getWorld()) continue;
            CarView v = l.b.at;
            var n = PhysCar.bodySpec(l.b.spec);
            M.unrotate(v.qx, v.qy, v.qz, v.qw, at.getX() - v.px, at.getY() - v.py, at.getZ() - v.pz, o);
            double dist = M.len(Math.max(0, Math.abs(o[0] - n.cx) - n.hx), Math.max(0, Math.abs(o[1] - n.cy) - n.hy), Math.max(0, Math.abs(o[2] - n.cz) - n.hz));
            if (dist >= r || spares.test(l)) continue;
            Vector to = l.at().toVector().subtract(at.toVector());
            double len = to.length();
            if (len > 0.5 && at.getWorld().rayTraceBlocks(at, to.normalize(), len - 0.4, org.bukkit.FluidCollisionMode.NEVER, true) != null) continue;
            hurt(l, f.at(dist, r), "explosion", by);
        }
    }

    // ------------------------------------------------------------------ driving, and what the driver may not

    /** Lying in a saloon's trunk place (the joke seat): no items, no shooting, no driving, no car menu. */
    boolean inTrunk(Player p) {
        CarNet.Body b = on ? net.ridden(p) : null;
        int t = b == null ? -1 : b.trunk();
        return t >= 0 && b.riders[t] == p;
    }

    /** The lid opened or closed: everyone who sees the car hears of it (S_STATUS, Net.STATUS_LID). */
    void lid(Live l) {
        if (live.containsValue(l)) status(l);
    }

    /** Climb into the trunk place (the trunk menu's tenth slot). */
    void climbIn(Player p, Live l) {
        if (inTrunk(p) || !net.enterTrunk(p, l.b)) return;
        plugin.hints().offer(p, "car-trunk-seat");
        p.playSound(p.getLocation(), Sound.BLOCK_IRON_TRAPDOOR_CLOSE, 0.8f, 0.7f);
    }

    // the trunk rider holds nothing and uses nothing
    @EventHandler(priority = EventPriority.LOW)
    void onTrunkUse(org.bukkit.event.player.PlayerInteractEvent e) {
        if (inTrunk(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOW)
    void onTrunkUseOn(org.bukkit.event.player.PlayerInteractEntityEvent e) {
        if (inTrunk(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOW)
    void onTrunkHit(io.papermc.paper.event.player.PrePlayerAttackEntityEvent e) {
        if (inTrunk(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOW)
    void onTrunkDrop(org.bukkit.event.player.PlayerDropItemEvent e) {
        if (inTrunk(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOW)
    void onTrunkEat(org.bukkit.event.player.PlayerItemConsumeEvent e) {
        if (inTrunk(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOW)
    void onTrunkPlace(org.bukkit.event.block.BlockPlaceEvent e) {
        if (inTrunk(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOW)
    void onTrunkBreak(org.bukkit.event.block.BlockBreakEvent e) {
        if (inTrunk(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOW)
    void onTrunkBow(EntityShootBowEvent e) {
        if (e.getEntity() instanceof Player p && inTrunk(p)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOW)
    void onTrunkThrow(org.bukkit.event.entity.ProjectileLaunchEvent e) {
        if (e.getEntity().getShooter() instanceof Player p && inTrunk(p)) e.setCancelled(true);
    }

    boolean driving(Player p) {
        CarNet.Body b = net.ridden(p);
        return b != null && b.riders.length > 0 && b.riders[0] == p;
    }

    /** How far a rider's eye may be from where the server has them: the car moved on while the shot travelled. */
    double eyeSlack(Player p) {
        CarNet.Body b = on ? net.ridden(p) : null;
        return b == null ? 0 : 1 + b.at.speed() * (0.15 + Math.min(500, p.getPing()) / 1000.0);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onBow(EntityShootBowEvent e) {
        if (on && e.getEntity() instanceof Player p && driving(p)) {
            e.setCancelled(true);
            handsFull(p);
        }
    }

    /** Tests: {a written book of 100 random 1024-character pages, a shulker box of `books` copies of it}. */
    private static ItemStack[] heavyBox(int books) {
        ItemStack book = new ItemStack(Material.WRITTEN_BOOK);
        book.editMeta(org.bukkit.inventory.meta.BookMeta.class, m -> {
            m.setTitle("heavy");
            m.setAuthor("test");
            List<Component> pages = new ArrayList<>();
            java.util.Random r = new java.util.Random(7);       // (random text: the item bytes are compressed, a repeated
            for (int i = 0; i < 100; i++) {                     //  letter weighed 1.3 kB a book)
                StringBuilder text = new StringBuilder();
                for (int k = 0; k < 1024; k++) text.append((char) (0x4e00 + r.nextInt(0x5000)));
                pages.add(Component.text(text.toString()));
            }
            m.pages(pages);
        });
        ItemStack box = new ItemStack(Material.SHULKER_BOX);   // (copies: a book is ~300 kB raw, past the compressor's 32 kB window)
        box.editMeta(org.bukkit.inventory.meta.BlockStateMeta.class, m -> {
            var sb = (org.bukkit.block.ShulkerBox) m.getBlockState();
            for (int i = 0; i < books; i++) sb.getInventory().setItem(i, book.clone());
            m.setBlockState(sb);
        });
        return new ItemStack[] {book, box};
    }

    /** Tests (`state garage-unmade`): chunks from this block x eastwards count as not made yet. */
    private int unmadeFromX = Integer.MAX_VALUE;

    /**
     * Where cars are off (the side servers): a car item that got there anyway is refused with a line, at most once in
     * 2 s (a held right-click repeats every 4 ticks), and stays in hand.
     */
    final class Off implements Listener {
        private final Map<UUID, Long> told = new HashMap<>();

        @EventHandler(priority = EventPriority.HIGH)
        void onUse(PlayerInteractEvent e) {
            if (e.getAction() != Action.RIGHT_CLICK_BLOCK && e.getAction() != Action.RIGHT_CLICK_AIR || parts.carOf(e.getItem()) == null) return;
            e.setCancelled(true);
            if (e.getHand() != EquipmentSlot.HAND) return;
            long now = plugin.clock().millis();
            Long last = told.get(e.getPlayer().getUniqueId());
            if (last != null && now - last < 2000) return;
            told.put(e.getPlayer().getUniqueId(), now);
            say(e.getPlayer(), "car-not-here");
        }

        @EventHandler
        void onQuit(org.bukkit.event.player.PlayerQuitEvent e) {
            told.remove(e.getPlayer().getUniqueId());
        }
    }

    /** How long a passenger sits before the car-radio hint (5 s). */
    static final long RADIO_HINT_TICKS = 100;

    /** This player has a car in the registry (parked, carried or owed). */
    boolean owns(Player p) {
        for (Entry x : reg.all()) if (x.owner.equals(p.getUniqueId())) return true;
        return false;
    }

    /** Drivers told this drive why their weapon did nothing (a held trigger asks many times a second). */
    private final Set<UUID> toldHands = new HashSet<>();

    /** The driver's weapon refused: the line once per drive. */
    void handsFull(Player p) {
        if (toldHands.add(p.getUniqueId())) say(p, "car-hands-full");
    }

    /** What a driver's hands can't use at the wheel: a gun, a grenade, a bow, a crossbow, a trident. */
    private boolean weapon(ItemStack it) {
        if (it == null || it.getType().isAir()) return false;
        Material m = it.getType();
        return m == Material.BOW || m == Material.CROSSBOW || m == Material.TRIDENT || plugin.guns().isGun(it) || plugin.grenades().isGrenade(it);
    }

    /**
     * The driver's client swallowed a click with a weapon in hand (it never reaches the server as a shot, so nothing
     * above would say why nothing happened): the same line, once per drive. Only if it is true here: they drive, and a
     * weapon is in one of their hands; anything else is ignored without a word.
     */
    @Override
    public void note(Player who, int reason) {
        if (reason != fun.cuzzilla.smp.cars.net.Net.NOTE_ARMED_CLICK || !driving(who)) return;
        if (weapon(who.getInventory().getItemInMainHand()) || weapon(who.getInventory().getItemInOffHand())) handsFull(who);
    }

    @Override
    public void seat(CarNet.Body b, int seat, Player who, boolean in) {
        Live l = byBody.get(b);
        if (l == null) return;
        log("seat", "car", l.e.id, "seat", seat, "player", who.getName(), "in", in);
        Player owner = Bukkit.getPlayer(l.e.owner);
        boolean other = !l.e.owner.equals(who.getUniqueId());
        if (seat == 0) toldHands.remove(who.getUniqueId());      // (a new drive: told again)
        if (seat == 0 && in) {
            boolean again = who.getUniqueId().equals(l.driver);
            l.driver = who.getUniqueId();
            // one a drive; the gearbox can wait: some seconds in, for who still drives (at once it held up the hints that belong to
            // a moment, 3 s each, and came after them all: e2e 2026-12-27)
            if (!plugin.hints().offer(who, "car-keys")) Bukkit.getScheduler().runTaskLater(plugin, () -> {
                if (who.isOnline() && net.ridden(who) == b && b.riders[0] == who) plugin.hints().offer(who, "car-gearbox");
            }, RADIO_HINT_TICKS);
            if (l.wrecked()) plugin.hints().offer(who, "car-wrecked");
            else if (l.fuel() <= 0) say(who, "car-tank-empty");
            if (other && !again && owner != null) plugin.messenger().send(owner, "car-stolen", Messenger.Channel.CHAT, Placeholder.unparsed("who", who.getName()));
        }
        if (seat == 0 && !in) {
            l.driver = null;
            if (other && owner != null) plugin.messenger().send(owner, "car-left", Messenger.Channel.CHAT, Placeholder.unparsed("who", who.getName()),
                    Placeholder.unparsed("x", String.valueOf((int) Math.floor(b.at.px))), Placeholder.unparsed("y", String.valueOf((int) Math.floor(b.at.py))),
                    Placeholder.unparsed("z", String.valueOf((int) Math.floor(b.at.pz))));
        }
        if (!in) menus.leftCar(who);
        if (seat == 0) tellOwner(l, true);
        if (in && seat != 0 && seat != b.trunk()) {             // a passenger with nothing to do: the radio, once they sit a while
            Bukkit.getScheduler().runTaskLater(plugin, () -> {   // (not over the hint that seated them)
                if (who.isOnline() && net.ridden(who) == b && b.riders[seat] == who) plugin.hints().offer(who, "car-radio");
            }, RADIO_HINT_TICKS);
        }
        if (!in && seat != b.trunk()) {                         // out (next tick: a seat change is out and in again)
            boolean own = !other;
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (!who.isOnline() || who.isInsideVehicle()) return;
                if (!(own && plugin.hints().offer(who, "car-pickup"))) plugin.hints().offer(who, "car-trunk");
            });
        }
        if (seat == b.trunk()) {
            menus.refreshTrunk(l);                              // (the menu shows who is in there)
        }
    }

    @Override
    public void stuck(CarNet.Body b, double pitch) {
        Player p = b.riders[0];
        if (p == null || byBody.get(b) == null) return;
        if (pitch > 14 || (b.at.flags & PhysCar.CLIMB_BLOCKED) != 0 && stepAhead(b)) plugin.hints().offer(p, "car-steep");
    }

    /**
     * What stops the car is a step (a block at its wheels with room above it: stairs, a ledge), not a wall: slabs would
     * get it up there. The physics' climb-blocked flag is also set by a wall it drives into (an impact, touching).
     */
    private boolean stepAhead(CarNet.Body b) {
        CarView v = b.at;
        var n = PhysCar.bodySpec(b.spec);
        double[] f = new double[3];
        M.rotate(v.qx, v.qy, v.qz, v.qw, n.cx, n.cy - n.hy + 0.5, n.cz + n.hz + 0.45, f);   // just past the front bumper, low
        int x = (int) Math.floor(v.px + f[0]), y = (int) Math.floor(v.py + f[1]), z = (int) Math.floor(v.pz + f[2]);
        if (!b.world.isChunkLoaded(x >> 4, z >> 4)) return false;
        org.bukkit.block.Block low = b.world.getBlockAt(x, y, z);
        return !low.isPassable() && low.getRelative(org.bukkit.block.BlockFace.UP).isPassable();
    }

    @Override
    public void voided(CarNet.Body b) {
        Live l = byBody.get(b);
        if (l != null && tick >= notBefore.getOrDefault(l.e.id, 0L)) giveBack(l.e, "void", true, false);
    }

    @Override
    public void portal(CarNet.Body b, Material portal) {
        Live l = byBody.get(b);
        if (l == null) return;
        CarView to = b.at.copy();
        double v = Math.hypot(to.vx, to.vz);
        double[] f = new double[3];
        M.rotate(to.qx, to.qy, to.qz, to.qw, 0, 0, -1, f);       // standing in it: back out the way it points away from
        double bx = v > 0.3 ? -to.vx / v : f[0], bz = v > 0.3 ? -to.vz / v : f[2];
        to.px += bx;
        to.pz += bz;
        to.vx = to.vy = to.vz = to.wx = to.wy = to.wz = 0;
        net.nudge(b, to);
        long now = System.nanoTime() / 1_000_000L;
        if (b.riders[0] != null && now - l.portalSaid > 3000) {
            l.portalSaid = now;
            say(b.riders[0], "car-portal");
        }
        log("portal", "car", l.e.id);
    }

    @Override
    public void menu(CarNet.Body b, Player who) {
        Live l = byBody.get(b);
        if (l != null && !inTrunk(who)) menus.car(who, l);
    }

    private final Set<UUID> toldMismatch = new HashSet<>();

    @Override
    public void seatTaken(CarNet.Body b, Player who) {
        plugin.messenger().send(who, "car-seat-taken", Messenger.Channel.ACTIONBAR);
    }

    @Override
    public void full(CarNet.Body b, Player who) {
        plugin.messenger().send(who, "car-full", Messenger.Channel.ACTIONBAR);
    }

    @Override
    public void mismatched(Player who, int theirVersion) {
        log("client-mismatch", "player", who.getName(), "version", theirVersion, "ours", Net.VERSION);
        if (toldMismatch.add(who.getUniqueId())) say(who, "car-client-mismatch");
    }

    @Override
    public void horn(CarNet.Body b) {
        Live l = byBody.get(b);
        if (l != null) log("horn", "car", l.e.id);                // (the sound went out as S_FX: the model's own horn)
    }

    // ------------------------------------------------------------------ radio, headlights, the owner's marker

    /** The channel the car around this player plays, 0 = none. */
    int radio(Player p) {
        CarNet.Body b = on ? net.ridden(p) : null;
        Live l = b == null ? null : byBody.get(b);
        return l == null ? 0 : l.e.radio;
    }

    void tune(Live l, int channel) {
        l.e.radio = channel;
        saveLater();
        status(l);
        log("radio", "car", l.e.id, "channel", channel);
    }

    /** Where headlights fall: two spots ahead of every car that has them on. */
    void headlights(java.util.function.BiConsumer<UUID, Location> spot) {
        if (!on) return;
        double[] f = new double[3];
        for (Live l : live.values()) {
            if (!CarInput.has(l.b.at.input, CarInput.LIGHTS) || l.wrecked()) continue;
            CarView v = l.b.at;
            var n = PhysCar.bodySpec(l.b.spec);
            for (int i = 0; i < 2; i++) {
                M.rotate(v.qx, v.qy, v.qz, v.qw, 0, 0, n.cz + n.hz + (i == 0 ? 2 : 8), f);
                spot.accept(new UUID(0x736d702d63617200L + i, l.e.id), new Location(l.b.world, v.px + f[0], v.py + f[1] + 0.3, v.pz + f[2]));
            }
        }
    }

    private boolean movedForOwner(Live l) {
        double dx = l.b.at.px - l.ownX, dy = l.b.at.py - l.ownY, dz = l.b.at.pz - l.ownZ;
        return dx * dx + dy * dy + dz * dz > 16;
    }

    private void tellOwner(Live l, boolean always) {
        Player o = Bukkit.getPlayer(l.e.owner);
        if (o != null && (always || movedForOwner(l))) tellOwner(o);
    }

    /** Their own placed cars, for the marker on their map: to the owner and nobody else. */
    void tellOwner(Player o) {
        if (!net.speaks(o)) return;
        List<CarCodec.Own> out = new ArrayList<>();
        for (Entry e : reg.all()) {
            if (e.state != State.PLACED || !e.owner.equals(o.getUniqueId())) continue;
            World w = Bukkit.getWorld(e.world);
            if (w == null) continue;
            Live l = live.get(e.id);
            CarModels.Model m = models.all.get(e.model);
            CarCodec.Own c = new CarCodec.Own();
            c.id = e.id;
            c.name = m == null ? "car" : m.name();
            c.world = w.getKey().toString();
            c.x = (int) Math.floor(l == null ? e.x : l.b.at.px);
            c.y = (int) Math.floor(l == null ? e.y : l.b.at.py);
            c.z = (int) Math.floor(l == null ? e.z : l.b.at.pz);
            if (l != null) {
                l.ownX = c.x;
                l.ownY = c.y;
                l.ownZ = c.z;
                Player d = l.b.riders[0];
                if (d != null && d != o) c.flags |= Net.OWN_DRIVEN;
            }
            if (e.health <= 0) c.flags |= Net.OWN_WRECKED;
            out.add(c);
        }
        net.tell(o, CarCodec.own(out));
        log("own", "to", o.getName(), "cars", out.size());
    }

    @Override
    public void hello(Player who) {
        tellOwner(who);
    }

    // ------------------------------------------------------------------ test hooks

    private Map<String, Object> show(Entry e) {
        Live l = live.get(e.id);
        if (l != null) capture(l);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", e.id);
        m.put("owner", e.ownerName);
        m.put("model", e.model);
        m.put("state", e.state.name());
        m.put("gen", e.gen);
        m.put("owed", e.owed);
        m.put("health", e.health);
        m.put("fuel", e.fuel);
        List<Double> wear = new ArrayList<>();
        for (double w : e.wear) wear.add(w);
        m.put("wear", wear);
        m.put("paint", e.paint);
        m.put("odometer", e.odometer);
        m.put("radio", e.radio);
        int n = 0;
        for (byte[] b : e.trunk) if (b != null) n++;
        m.put("trunk", n);
        m.put("world", e.world);
        m.put("x", e.x);
        m.put("y", e.y);
        m.put("z", e.z);
        m.put("live", l != null);
        if (l != null) {
            m.put("net", l.b.id);
            m.put("root", l.b.root.getEntityId());
            m.put("box", l.b.boxes[l.b.boxes.length / 2].getEntityId());
            m.put("speed", l.speed());
            m.put("mode", net.mode(l.b));
            m.put("throttle", CarInput.throttle(l.b.at.input));          // the input the server steps it with (launch traces)
            m.put("steps", l.state().steps);
            m.put("lx", l.b.at.px);                                 // where it is now (x y z above: as last saved)
            m.put("ly", l.b.at.py);
            m.put("lz", l.b.at.pz);
            List<List<Double>> seatsAt = new ArrayList<>();                // each normal seat, in the world (x, y, z)
            for (int i = 0; i < l.b.normal; i++) {
                double[] w = new double[3], sa = l.b.seatAt[i];
                M.rotate(l.b.at.qx, l.b.at.qy, l.b.at.qz, l.b.at.qw, sa[0] - l.b.spec.comX, sa[1] - l.b.spec.comY, sa[2] - l.b.spec.comZ, w);
                seatsAt.add(List.of(l.b.at.px + w[0], l.b.at.py + w[1], l.b.at.pz + w[2]));
            }
            m.put("seatsAt", seatsAt);
            var box = net.exitBox(l.b);
            m.put("outline", List.of(box.cx(), box.cz(), box.yaw(), box.hx(), box.hz(), box.floor()));
            var body = PhysCar.bodySpec(l.b.spec);                      // the body's box about the centre of mass: centre xyz, half sizes xyz
            m.put("body", List.of(body.cx, body.cy, body.cz, body.hx, body.hy, body.hz));
            List<List<Double>> clickBoxes = new ArrayList<>();      // the click boxes: x y z (bottom centre), width, height
            for (var bx : l.b.boxes) if (bx instanceof org.bukkit.entity.Interaction i)
                clickBoxes.add(List.of(i.getX(), i.getY(), i.getZ(), (double) i.getInteractionWidth(), (double) i.getInteractionHeight()));
            m.put("clickBoxes", clickBoxes);
            // the boxes against the server's pose: as placed in the last tick that moved it [before, after, speed then],
            // and now (between ticks the pose runs ahead of the boxes by what the driver reported since)
            m.put("boxLag", List.of(l.b.boxLagBefore, l.b.boxLagAfter, l.b.boxLagSpeed, net.boxLag(l.b)));
            m.put("overturned", l.state().overturned());
            m.put("offWheels", l.state().offItsWheels());
            m.put("exact", java.util.Base64.getEncoder().encodeToString(l.state().encode()));   // (every bit: repeatability checks)
            m.put("upY", l.state().rotation().rotate(Vec3.UP).y);
            List<List<Double>> boxesAt = new ArrayList<>();                // the click boxes (feet of each Interaction)
            for (var bx : l.b.boxes) boxesAt.add(List.of(bx.getLocation().getX(), bx.getLocation().getY(), bx.getLocation().getZ(), (double) bx.getInteractionHeight()));
            m.put("boxesAt", boxesAt);
            m.put("parked", l.state().parked);
            m.put("scale", l.sentScale);
            m.put("running", l.state().running);
            List<String> r = new ArrayList<>();
            for (Player p : l.b.riders) r.add(p == null ? "" : p.getName());
            m.put("riders", r);
            m.put("seats", l.b.normal);
            m.put("lid", menus.lidOpen(l));
            m.put("inTrunk", l.b.trunk() >= 0 && l.b.riders[l.b.trunk()] != null);
        }
        return m;
    }

    private void hooks() {
        TestHooks t = plugin.testHooks();
        t.state("garage", a -> {                                   // everything the registry knows
            List<Object> l = new ArrayList<>();
            for (Entry e : reg.all()) l.add(show(e));
            List<String> unknown = new ArrayList<>();            // cost keys that are neither a part nor an item
            List<Map<String, Integer>> costs = new ArrayList<>(parts.parts.values());
            for (CarModels.Model m : models.all.values()) costs.add(parts.cost(m));
            for (int tier = 1; tier <= 3; tier++) costs.add(parts.repairCost(tier));
            for (Map<String, Integer> c : costs)
                for (String k : c.keySet())
                    if (!parts.parts.containsKey(k) && !k.startsWith("#") && (Material.matchMaterial(k) == null || !Material.matchMaterial(k).isItem())) unknown.add(k);
            return Map.of("on", on, "why", models.why == null ? "" : models.why, "models", new ArrayList<>(models.all.keySet()), "cars", l, "unknown", unknown,
                    "recipes", Bukkit.getRecipe(parts.tyreRecipe) != null && Bukkit.getRecipe(parts.kitRecipe) != null);
        });
        t.state("garage-part", a -> {                              // `state garage-part <player> <part> [n]`
            String[] v = a.trim().split("\\s+");
            Player p = Bukkit.getPlayerExact(v[0]);
            ItemStack it = parts.part(v[1], v.length > 2 ? Integer.parseInt(v[2]) : 1);
            if (p != null && it != null) p.getInventory().addItem(it);
            return Map.of("given", p != null && it != null);
        });
        t.state("garage-kit", a -> {                               // `state garage-kit <player> <model>`: what the workshop takes for it
            String[] v = a.trim().split("\\s+");
            Player p = Bukkit.getPlayerExact(v[0]);
            CarModels.Model m = models.all.get(v[1]);
            if (p == null || m == null) return Map.of("error", "no");
            Map<String, Integer> cost = parts.cost(m);
            for (var c : cost.entrySet()) {
                ItemStack it = parts.part(c.getKey(), c.getValue());
                if (it == null) it = new ItemStack(java.util.Objects.requireNonNullElse(Material.matchMaterial(c.getKey()), Material.BARRIER), c.getValue());
                p.getInventory().addItem(it);
            }
            java.util.List<String> order = new java.util.ArrayList<>();
            for (CarModels.Model o : models.all.values()) if (o.tier() == m.tier()) order.add(o.id());
            return Map.of("cost", cost, "slot", 9 * (1 + (m.tier() - 1) * 2) + order.indexOf(m.id()));
        });
        t.state("garage-build", a -> {                             // `state garage-build <player> <model>`: free, as the workshop does it
            String[] v = a.trim().split("\\s+");
            Player p = Bukkit.getPlayerExact(v[0]);
            CarModels.Model m = models.all.get(v[1]);
            Entry e = !on || p == null || m == null ? null : build(p, m);
            return e == null ? Map.of("error", "no") : show(e);
        });
        t.state("garage-set", a -> {                               // `state garage-set <id> health|fuel|wear|speed|paint|radio|trunk <v>`
            String[] v = a.trim().split("\\s+");
            Live l = live.get(Integer.parseInt(v[0]));
            if (l == null) return Map.of("error", "not standing");
            double x = Double.parseDouble(v[2]);
            switch (v[1]) {
                case "health" -> { l.e.health = x; push(l, false, 0); }
                case "fuel" -> { l.fuelOnItsWay = x; push(l, true, 0); }
                case "wear" -> { Arrays.fill(l.wearOnItsWay, x); push(l, false, (1 << l.e.wear.length) - 1); }
                case "paint" -> paint(l, (int) x);
                case "radio" -> tune(l, (int) x);
                case "trunk" -> {                                   // (x diamonds in its first slot; the menu reads it when opened)
                    menus.closeTrunk(l);
                    l.e.trunk[0] = new ItemStack(Material.DIAMOND, (int) x).serializeAsBytes();
                }
                case "speed" -> {
                    CarView to = l.b.at.copy();
                    double[] f = new double[3];
                    M.rotate(to.qx, to.qy, to.qz, to.qw, 0, 0, x, f);
                    to.vx = f[0];
                    to.vy = f[1];
                    to.vz = f[2];
                    net.nudge(l.b, to);
                }
                default -> { return Map.of("error", v[1]); }
            }
            status(l);
            return show(l.e);
        });
        t.state("garage-click", a -> {                             // `state garage-click <player> <id>`: an entity click on the car
            String[] v = a.trim().split("\\s+");                  // from where the player stands, as a client (modified or
            Player p = Bukkit.getPlayerExact(v[0]);                // laggy) can send it while a screen is open
            Live l = live.get(Integer.parseInt(v[1]));
            if (p == null || l == null) return Map.of("error", "no");
            var ev = new org.bukkit.event.player.PlayerInteractEntityEvent(p, l.b.boxes[0], org.bukkit.inventory.EquipmentSlot.HAND);
            Bukkit.getPluginManager().callEvent(ev);
            return Map.of("cancelled", ev.isCancelled());
        });
        t.state("garage-heavy", a -> {                             // `state garage-heavy <player> <books> [n]`: a shulker of full written books
            String[] hv = a.trim().split("\\s+");                 // (100 pages of 1024 random characters each; 27 of them made a
            Player p = Bukkit.getPlayerExact(hv[0]);               //  6 MB item: the player holding it was kicked, packet too large)
            if (p == null) return Map.of("error", "no");
            ItemStack[] bb = heavyBox(Integer.parseInt(hv[1]));
            ItemStack book = bb[0], box = bb[1];
            p.getInventory().addItem(box);
            if (hv.length > 2) {                                // `... <n>`: and a stack of n of the books (they stack: one
                ItemStack stack = book.clone();                 //  book's bytes, whatever the count)
                stack.setAmount(Integer.parseInt(hv[2]));
                p.getInventory().addItem(stack);
            }
            return Map.of("book", book.serializeAsBytes().length, "box", box.serializeAsBytes().length);
        });
        t.state("garage-overfull", a -> {                          // `state garage-overfull <id> <books>`: a trunk over the cap, as
            String[] v = a.trim().split("\\s+");                  // one filled before the cap was the rule
            Live l = live.get(Integer.parseInt(v[0]));
            if (l == null) return Map.of("error", "not standing");
            menus.closeTrunk(l);
            byte[] box = heavyBox(Integer.parseInt(v[1]))[1].serializeAsBytes();
            l.e.trunk[0] = box;
            return Map.of("box", box.length);
        });
        t.state("garage-writes", a -> Map.of("writes", writes));
        t.state("garage-unmade", a -> {                            // `state garage-unmade <x>|off`: land from block x on counts as
            unmadeFromX = a.trim().equals("off") ? Integer.MAX_VALUE : Integer.parseInt(a.trim());   // not made yet (the governor)
            return Map.of("unmadeFromX", unmadeFromX);
        });
        t.state("garage-refuse", a -> {                            // `state garage-refuse on|off`: item displays may not spawn
            refuseDisplays = a.trim().equals("on");                // (as a per-chunk entity cap does)
            return Map.of("refusing", refuseDisplays);
        });
        t.state("garage-hurt", a -> {                              // `state garage-hurt <id> <n> <amount>`: n hits in this tick
            String[] v = a.trim().split("\\s+");
            Live l = live.get(Integer.parseInt(v[0]));
            if (l == null) return Map.of("error", "not standing");
            long w0 = writes;
            for (int i = 0; i < Integer.parseInt(v[1]); i++) hurt(l, Double.parseDouble(v[2]), "test", null);
            return Map.of("writesNow", writes - w0, "health", l.e.health);
        });
        t.state("garage-respawn", a -> {                           // `state garage-respawn <player>`: the death screen's Respawn
            Player p = Bukkit.getPlayerExact(a.trim());
            if (p == null || !p.isDead()) return Map.of("error", "not dead");
            p.spigot().respawn();
            return Map.of("ok", true);
        });
        t.state("garage-root", a -> {                              // `state garage-root <id>`: the car's root entity (an op's /kill)
            Live l = live.get(Integer.parseInt(a.trim()));
            return l == null ? Map.of("error", "not standing") : Map.of("uuid", l.b.root.getUniqueId().toString());
        });
        t.state("garage-at", a -> {                                // `state garage-at <id> <x> <y> <z>`: put it somewhere
            String[] v = a.trim().split("\\s+");
            Live l = live.get(Integer.parseInt(v[0]));
            if (l == null) return Map.of("error", "not standing");
            CarView to = l.b.at.copy();
            to.px = Double.parseDouble(v[1]);
            to.py = Double.parseDouble(v[2]);
            to.pz = Double.parseDouble(v[3]);
            to.vx = to.vy = to.vz = 0;
            net.nudge(l.b, to);
            return show(l.e);
        });
        t.state("garage-jump", a -> {                              // `state garage-jump <id> <x> <y> <z>`: a hard teleport, riders along
            String[] v = a.trim().split("\\s+");
            Live l = live.get(Integer.parseInt(v[0]));
            if (l == null) return Map.of("error", "not standing");
            CarView to = l.b.at.copy();
            to.px = Double.parseDouble(v[1]);
            to.py = Double.parseDouble(v[2]);
            to.pz = Double.parseDouble(v[3]);
            to.vx = to.vy = to.vz = 0;
            net.jump(l.b, to);
            return show(l.e);
        });
        t.state("garage-seat", a -> {                              // `state garage-seat <player> <id> <seat>`: to the car and into
            String[] v = a.trim().split("\\s+");                  // the seat in one tick, as a plugin seats someone in a car
            Player p = Bukkit.getPlayerExact(v[0]);               // placed far away (racing): their client knows no car there yet
            Live l = live.get(Integer.parseInt(v[1]));
            if (p == null || l == null) return Map.of("error", "no");
            p.teleport(new Location(l.b.world, l.b.at.px, l.b.at.py, l.b.at.pz + 2.5));
            net.enter(p, l.b, Integer.parseInt(v[2]));
            return show(l.e);
        });
        t.state("garage-pose", a -> {                            // `state garage-pose <id> <x> <y> <z> <yaw> <pitch> <roll>`: dropped there, turned so
            String[] v = a.trim().split("\\s+");                  // (degrees: pitch + = nose down, roll + = onto its right side)
            Live l = live.get(Integer.parseInt(v[0]));
            if (l == null) return Map.of("error", "not standing");
            double[] y = new double[4], p = new double[4], r = new double[4], yp = new double[4], q = new double[4];
            M.fromRotVec(0, -Math.toRadians(Double.parseDouble(v[4])), 0, y);       // (Minecraft yaw: clockwise seen from above)
            M.fromRotVec(Math.toRadians(Double.parseDouble(v[5])), 0, 0, p);        // about the car's left axis: + tips the nose down
            M.fromRotVec(0, 0, Math.toRadians(Double.parseDouble(v[6])), r);        // about its forward axis
            M.mul(y[0], y[1], y[2], y[3], p[0], p[1], p[2], p[3], yp);
            M.mul(yp[0], yp[1], yp[2], yp[3], r[0], r[1], r[2], r[3], q);
            CarView to = new CarView();
            to.px = Double.parseDouble(v[1]);
            to.py = Double.parseDouble(v[2]);
            to.pz = Double.parseDouble(v[3]);
            to.qx = q[0];
            to.qy = q[1];
            to.qz = q[2];
            to.qw = q[3];
            net.nudge(l.b, to);
            return show(l.e);
        });
        t.state("garage-copy", a -> {                              // `state garage-copy <player> <id> <gen>`: a forged/cloned item
            String[] v = a.trim().split("\\s+");
            Player p = Bukkit.getPlayerExact(v[0]);
            Entry e = reg.get(Integer.parseInt(v[1]));
            if (p == null || e == null) return Map.of("error", "no");
            int gen = e.gen;
            e.gen = Integer.parseInt(v[2]);
            ItemStack it = parts.car(e, models.all.get(e.model));
            e.gen = gen;
            p.getInventory().addItem(it);
            return Map.of("given", true);
        });
        // `state garage-old <player> <model>`: a car item and a letter as they were written before 2026-12-29 (the pack's name, no kind),
        // the item once more with a player's name from an anvil, and a shulker box with one in it. `state garage-old off|on`: whether
        // such items are put right (off = as before that day, to lay them into chests, vaults and mail the way players did).
        t.state("garage-old", a -> {
            String[] v = a.trim().split("\\s+");
            if (v.length == 1) {
                CarItemNames.asBefore = v[0].equals("off");
                return Map.of("off", CarItemNames.asBefore);
            }
            Player p = Bukkit.getPlayerExact(v[0]);
            CarModels.Model m = models.all.get(v[1]);
            if (p == null || m == null) return Map.of("error", "no");
            String was = CarItemNames.old(CarModels.file()).entrySet().stream().filter(x -> x.getValue().equals(m.id())).map(Map.Entry::getKey).findFirst().orElse(null);
            if (was == null) return Map.of("error", "the pack has no other name for it");
            Entry e = reg.create(p.getUniqueId(), p.getName(), m.id(), m.spec().wheelCount(), CarMenus.TRUNK, m.health(), m.tank());
            ItemStack now = parts.car(e, m), old = now.clone(), named = now.clone(), box = new ItemStack(Material.SHULKER_BOX), book = new ItemStack(Material.WRITTEN_BOOK);
            old.editMeta(x -> {
                x.displayName(Component.text(was, Brand.GLOW).decoration(TextDecoration.ITALIC, false));
                if (fun.cuzzilla.smp.cars.physics.CarNames.kind(m.id()) != null) x.lore(x.lore().subList(1, x.lore().size()));
            });
            named.setItemMeta(old.getItemMeta());
            named.editMeta(x -> x.displayName(Component.text("my baby")));
            box.setData(io.papermc.paper.datacomponent.DataComponentTypes.CONTAINER,
                    io.papermc.paper.datacomponent.item.ItemContainerContents.containerContents(List.of(old)));
            book.editMeta(org.bukkit.inventory.meta.BookMeta.class, x -> {
                x.setTitle("Letter from " + CarItemNames.SERVER);
                x.setAuthor(CarItemNames.SERVER);
                x.pages(Component.text("Your " + was + " was walled in where you left it, so here it is."));
            });
            boolean before = CarItemNames.asBefore;
            CarItemNames.asBefore = false;
            String stored = java.util.Base64.getEncoder().encodeToString(old.asOne().serializeAsBytes());
            boolean same = ShopFiles.decode(stored, 1).kind().equals(ShopFiles.stack(now).kind())             // stock saved back then, an item of today
                    && ShopFiles.stack(old).kind().equals(ShopFiles.stack(now).kind())
                    && !ShopFiles.stack(named).kind().equals(ShopFiles.stack(now).kind());
            CarItemNames.asBefore = before;
            p.getInventory().addItem(old, named, box, book);
            return Map.of("was", was, "id", e.id, "shop", same);
        });
        t.state("garage-spawn", a -> {                             // `state garage-spawn <owner> <model> <x> <y> <z>`: built and parked, no item
            String[] v = a.trim().split("\\s+");
            Player p = Bukkit.getPlayerExact(v[0]);
            CarModels.Model m = models.all.get(v[1]);
            if (!on || p == null || m == null) return Map.of("error", "no");
            Entry e = reg.create(p.getUniqueId(), p.getName(), m.id(), m.spec().wheelCount(), CarMenus.TRUNK, m.health(), m.tank());
            reg.place(e.id, e.gen, Integer.MAX_VALUE, w -> true);
            World w = p.getWorld();
            CarState st = CarState.spawn(m.spec(), new Vec3(Double.parseDouble(v[2]), Double.parseDouble(v[3]) + 0.01, Double.parseDouble(v[4])), -90, m.tank());
            e.world = w.getName();
            e.x = st.px;
            e.y = st.py;
            e.z = st.pz;
            e.exact = st.encode();
            save();
            return show(stand(e, m, w, stateOf(e, m)).e);
        });
        t.state("garage-cost", a -> {                              // `state garage-cost [reset]`: main-thread time on cars
            if (a != null && a.trim().equals("reset")) {
                net.busyNanos = 0;
                busyNanos = 0;
                costFrom = tick;
            }
            long ticks = Math.max(1, tick - costFrom);
            int driven = 0;
            for (Live l : live.values()) if (l.b.riders[0] != null) driven++;
            return Map.of("ticks", ticks, "netUsPerTick", net.busyNanos / 1000.0 / ticks, "survivalUsPerTick", busyNanos / 1000.0 / ticks,
                    "cars", live.size(), "driven", driven);
        });
        t.state("garage-restore", a -> Map.of("said", restore(Integer.parseInt(a.trim()))));
        t.reset("garage", () -> {
            CarItemNames.asBefore = false;
            for (Live l : List.copyOf(live.values())) {
                for (Player r : l.b.riders) if (r != null) r.leaveVehicle();
                menus.closeTrunk(l);
                forget(l);
                net.remove(l.b);
            }
            for (Entry e : List.copyOf(reg.all())) reg.remove(e.id);
            store.save(reg);
        });
        t.ledgerExtra(() -> {                                      // what lies in trunks (cars as items are items)
            List<TestHooks.Held> all = new ArrayList<>();
            for (Live l : live.values()) menus.sync(l);
            for (Entry e : reg.all()) for (byte[] b : e.trunk) if (b != null) all.add(new TestHooks.Held(null, 0, 0, 0, ItemStack.deserializeBytes(b)));
            return all;
        });
    }
}
