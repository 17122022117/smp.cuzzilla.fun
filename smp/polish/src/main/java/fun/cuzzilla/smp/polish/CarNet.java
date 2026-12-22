package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.cars.net.CarBlocks;
import fun.cuzzilla.smp.cars.net.CarCodec;
import fun.cuzzilla.smp.cars.net.CarServer;
import fun.cuzzilla.smp.cars.net.CarView;
import fun.cuzzilla.smp.cars.net.M;
import fun.cuzzilla.smp.cars.net.Net;
import fun.cuzzilla.smp.cars.net.PhysCar;
import fun.cuzzilla.smp.cars.net.Seat;
import fun.cuzzilla.smp.cars.physics.CarSim;
import fun.cuzzilla.smp.cars.physics.CarSpec;
import fun.cuzzilla.smp.cars.physics.CarState;
import fun.cuzzilla.smp.cars.physics.Surfaces;
import fun.cuzzilla.smp.cars.physics.Vec3;
import io.papermc.paper.entity.TeleportFlag;
import io.papermc.paper.event.player.PlayerTrackEntityEvent;
import io.papermc.paper.event.player.PlayerUntrackEntityEvent;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Levelled;
import org.bukkit.block.data.Waterlogged;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDismountEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.event.world.EntitiesUnloadEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.messaging.PluginMessageListener;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Cars, the server's side of the wire (docs/CARS-PLAN.md § Netcode): the plugin channel, the vanilla entities that
 * carry a car, and the {@link CarServer} session that decides where every car is. Off unless {@code cars.enabled}.
 *
 * What a car is to vanilla: one ItemDisplay (the root: no physics, no ticking, persistent; it holds the car's exact
 * state between restarts), one ItemDisplay per seat (players ride these) and three Interaction boxes along the body
 * (right-click to get in). None of them moves on its own: every tick they are put where the session says the car is.
 * Nobody controls a display entity, so the vanilla client never sends vehicle moves and Paper's "moved too quickly"
 * checks have nothing to check.
 *
 * Survival rules (fuel, wear, repairs, keys, items) sit on top of this through {@link #spawn}, {@link #mods} and the
 * crash/ram callbacks; they are not here.
 */
final class CarNet implements Listener, PluginMessageListener {
    /** One car's vanilla side. */
    final class Body {
        final int id;
        final World world;
        final CarSpec spec;
        final PhysCar sim;
        final ItemDisplay root;
        final Entity[] seats;
        final double[][] seatAt;                        // per seat: left, up, forward from the model origin
        final Player[] riders;
        final Interaction[] boxes = new Interaction[3];
        final Set<Long> watchers = new HashSet<>();
        final CarView at = new CarView();
        boolean moved = true;
        int wet;                                        // 0 dry, 1 water, 2 lava
        long stuckSince = -1;
        long savedMs = Long.MIN_VALUE / 2;              // when the exact state last went onto the root entity
        boolean savedAsleep;

        Body(int id, World world, CarSpec spec, PhysCar sim, ItemDisplay root, double[][] seatAt) {
            this.id = id;
            this.world = world;
            this.spec = spec;
            this.sim = sim;
            this.root = root;
            this.seatAt = seatAt;
            this.seats = new Entity[seatAt.length];
            this.riders = new Player[seatAt.length];
        }
    }

    /**
     * What the survival layer hears and decides (worker C implements this and sets it with {@link #rules}). Every call
     * comes from the main thread, from the server's own authoritative car: nothing here is a client's word.
     */
    interface Rules {
        /** The client's car protocol is another version (C_HELLO refused): tell the player, once a session. */
        default void mismatched(Player who, int theirVersion) {
        }

        /** Two cars hit (once per hit): the normal impulse in N·s and the closing speed in m/s. */
        default void crash(Body a, Body b, double impulse, double closing) {
        }

        /** The car hit blocks: closing speed in m/s and the direction the blocks pushed back. At most once a tick. */
        default void impact(Body car, double closing, Vector normal) {
        }

        /**
         * A moving car's body is on someone who is not riding a car (at most once per 0.5 s per pair, only above
         * {@code cars.ram.min-speed}). {@code velocity} is the car's velocity at the victim, m/s. The rule decides
         * the damage, the knockback, PvP, pets, and whether the car pays for it.
         */
        default void ram(Body car, LivingEntity victim, Player driver, Vector velocity) {
        }

        /** Someone took a seat (0 = the driver's) or left it. */
        default void seat(Body car, int seat, Player who, boolean in) {
        }

        /** Driven with the pedal down for 1.5 s and going nowhere; pitch in degrees (nose up positive): too steep, or stuck. */
        default void stuck(Body car, double pitchDegrees) {
        }

        /** The car went into or came out of water or lava. */
        default void fluid(Body car, boolean lava, boolean entered) {
        }

        /** The car is below the world. */
        default void voided(Body car) {
        }

        /** The car's middle is inside a portal block (each tick while it is). */
        default void portal(Body car, Material portal) {
        }
    }

    /** Until the survival layer sets its own: players on foot take damage by speed, nothing else happens. */
    private final class Placeholder implements Rules {
        @Override
        public void ram(Body car, LivingEntity victim, Player driver, Vector velocity) {
            if (!(victim instanceof Player p) || p.getGameMode() == org.bukkit.GameMode.CREATIVE || p.getGameMode() == org.bukkit.GameMode.SPECTATOR) {
                return;
            }
            double dmg = Math.min(ramMost, (velocity.length() - ramMin) * ramPerSpeed + 1);
            if (driver != null && driver != p) {
                p.damage(dmg, driver);
            } else {
                p.damage(dmg);
            }
            p.setVelocity(new Vector(velocity.getX(), 0, velocity.getZ()).multiply(0.05 * 0.6).add(new Vector(0, 0.35, 0)));
        }
    }

    private Rules rules = new Placeholder();

    void rules(Rules r) {
        rules = r;
    }

    private final SmpPolish plugin;
    private final boolean on;
    private final NamespacedKey keyModel, keyState, keySpec, keySeats, keyPart;
    private final CarServer server;
    private final Map<Integer, Body> cars = new HashMap<>();
    private final Map<Integer, Body> byEntity = new HashMap<>();       // any of a car's entities → the car
    private final Map<Long, Player> players = new HashMap<>();
    private int outdatedCount;
    private final Map<Long, Set<Integer>> tracked = new HashMap<>();   // player → cars whose root the client holds
    private final Map<World, PaperWorld> worlds = new HashMap<>();
    private final Map<String, Long> rammed = new HashMap<>();
    private final Surfaces surfaces = Surfaces.standard();
    private final double ramMin, ramPerSpeed, ramMost;
    private int nextId = 1;

    CarNet(SmpPolish plugin) {
        this.plugin = plugin;
        org.bukkit.configuration.Configuration cfg = plugin.settings().merged();   // public defaults + the private file
        this.on = plugin.settings().on("cars.enabled");
        this.ramMin = cfg.getDouble("cars.ram.min-speed");
        this.ramPerSpeed = cfg.getDouble("cars.ram.damage-per-speed");
        this.ramMost = cfg.getDouble("cars.ram.max-damage");
        this.keyModel = new NamespacedKey(plugin, "car");
        this.keyState = new NamespacedKey(plugin, "car-state");
        this.keySpec = new NamespacedKey(plugin, "car-spec");
        this.keySeats = new NamespacedKey(plugin, "car-seats");
        this.keyPart = new NamespacedKey(plugin, "car-part");
        this.server = new CarServer(new CarServer.Host() {
            @Override
            public void send(long player, byte[] msg) {
                Player p = players.get(player);
                if (p != null && p.isOnline()) {
                    p.sendPluginMessage(plugin, Net.CHANNEL, msg);
                }
            }

            @Override
            public void moved(int car, CarView s) {
                Body b = cars.get(car);
                if (b != null) {
                    b.at.set(s);
                    b.moved = true;
                }
            }

            @Override
            public void crash(int a, int b, double impulse, double closing) {
                Body x = cars.get(a), y = cars.get(b);
                if (x != null && y != null) {
                    rules.crash(x, y, impulse, closing);    // (the sound and the picture went out as S_FX)
                }
            }

            @Override
            public int latencyMs(long player) {
                Player p = players.get(player);
                return p == null ? 0 : p.getPing() / 2;
            }

            @Override
            public void outdated(long player, int version) {
                Player p = players.get(player);
                if (p == null) {
                    return;
                }
                rules.mismatched(p, version);            // (the survival layer says the line, once a session, and logs)
                outdatedCount++;
            }

            @Override
            public void seat(long player, int car, int seat) {
                Player p = players.get(player);
                if (p == null) {
                    return;
                }
                if (car == 0) {
                    p.leaveVehicle();
                } else {
                    enter(p, cars.get(car), seat);
                }
            }
        });
        if (!on) {
            return;
        }
        server.tune.resim = cfg.getBoolean("cars.net.resim");
        Bukkit.getMessenger().registerIncomingPluginChannel(plugin, Net.CHANNEL, this);
        Bukkit.getMessenger().registerOutgoingPluginChannel(plugin, Net.CHANNEL);
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 1, 1);
        // "car-spawn <player>": the generic sedan 4 blocks in front of the player. "car-spawn <player> <model> [ahead]":
        // a launch car on its real pack geometry (SMP_CARS_GEOMETRY = the private cars-geometry.json), its seats the
        // pack's, [ahead] blocks in front (default 6); the driving client's tests drive these.
        plugin.testHooks().state("car-spawn", a -> {
            String[] arg = a.trim().split(" +");
            Player p = Bukkit.getPlayerExact(arg[0]);
            if (p == null) {
                return Map.of("error", "no such player");
            }
            if (arg.length == 1) {
                Location at = p.getLocation().add(p.getLocation().getDirection().setY(0).normalize().multiply(4));
                Body b = spawn(at, p.getLocation().getYaw(), CarSpec.tier(2), "sedan", new double[][] {{0.45, 0.55, 0.1}, {-0.45, 0.55, 0.1}});
                return Map.of("car", b.id, "entity", b.root.getEntityId());
            }
            String file = System.getenv("SMP_CARS_GEOMETRY");
            if (file == null || !new java.io.File(file).isFile()) {
                return Map.of("error", "no SMP_CARS_GEOMETRY file");
            }
            try (java.io.Reader r = java.nio.file.Files.newBufferedReader(java.nio.file.Path.of(file))) {
                Map<?, ?> all = (Map<?, ?>) new com.google.gson.Gson().fromJson(r, Map.class).get("cars");
                @SuppressWarnings("unchecked") Map<String, ?> g = (Map<String, ?>) all.get(arg[1]);
                if (g == null) {
                    return Map.of("error", "no such car");
                }
                CarSpec spec = fun.cuzzilla.smp.cars.physics.CarGeometry.forCar(arg[1], g);
                List<double[]> seats = new ArrayList<>();
                for (Object o : (List<?>) g.get("seats")) {
                    List<?> at = (List<?>) ((Map<?, ?>) o).get("pos");
                    double[] v = {((Number) at.get(0)).doubleValue(), ((Number) at.get(1)).doubleValue(), ((Number) at.get(2)).doubleValue()};
                    if (Boolean.TRUE.equals(((Map<?, ?>) o).get("driver"))) {
                        seats.add(0, v);
                    } else {
                        seats.add(v);
                    }
                }
                double ahead = arg.length > 2 ? Double.parseDouble(arg[2]) : 6;
                Location at = p.getLocation().add(p.getLocation().getDirection().setY(0).normalize().multiply(ahead));
                Body b = spawn(at, p.getLocation().getYaw(), spec, arg[1], seats.toArray(new double[0][]));
                return Map.of("car", b.id, "entity", b.root.getEntityId(), "seats", seats.size());
            } catch (java.io.IOException | RuntimeException e) {
                return Map.of("error", String.valueOf(e));
            }
        });
        // "car-blocks <file>": what this server's world adapter answers for every block state there is, one line each
        // ("state|surface fluid height boxes..." with the numbers as raw bits), each state set in turn at one place
        // (8 200 8 of the main world; a shape that depends on the place depends on x and z). The driving client's
        // parity test compares its own adapter's answers with these (docs/CARS-PLAN.md § Driving client).
        plugin.testHooks().state("car-blocks", a -> {
            World w = Bukkit.getWorlds().get(0);
            org.bukkit.block.Block at = w.getBlockAt(8, 200, 8);
            BlockData before = at.getBlockData();
            PaperWorld pw = new PaperWorld(w);
            double[] box = new double[6 * fun.cuzzilla.smp.cars.physics.World.MAX_BOXES];
            int n = 0;
            try (java.io.Writer out = java.nio.file.Files.newBufferedWriter(java.nio.file.Path.of(a.trim()))) {
                for (org.bukkit.block.BlockType type : org.bukkit.Registry.BLOCK) {
                    for (BlockData d : type.createBlockDataStates()) {
                        at.setBlockData(d, false);
                        int boxes = pw.shape(8, 200, 8, box);
                        StringBuilder sb = new StringBuilder(d.getAsString()).append('|').append(pw.surface(8, 200, 8)).append(' ')
                                .append(pw.fluid(8, 200, 8)).append(' ').append(Double.doubleToLongBits(pw.fluidHeight(8, 200, 8)))
                                .append(' ').append(boxes);
                        for (int k = 0; k < boxes * 6; k++) {
                            sb.append(' ').append(Double.doubleToLongBits(box[k]));
                        }
                        out.write(sb.append('\n').toString());
                        n++;
                    }
                }
            } catch (java.io.IOException e) {
                return Map.of("error", String.valueOf(e));
            } finally {
                at.setBlockData(before, false);
            }
            return Map.of("states", n);
        });
        // "car-clicks": every right-click on an entity this server saw since the last ask, after every handler ran
        // (was it one of a car's entities, did a handler cancel it, was the player seated by then): the driving
        // client's tests tell "the click never reached the server" from "the server refused it" with this.
        if (plugin.testHooks().active()) {
            List<Map<String, Object>> clicks = new ArrayList<>();
            Bukkit.getPluginManager().registerEvents(new Listener() {
                @EventHandler(priority = EventPriority.MONITOR)
                public void seen(PlayerInteractEntityEvent e) {
                    Body b = byEntity.get(e.getRightClicked().getEntityId());
                    Location l = e.getPlayer().getLocation();
                    clicks.add(Map.of("player", e.getPlayer().getName(), "type", e.getRightClicked().getType().name(), "car", b == null ? 0 : b.id,
                            "cancelled", e.isCancelled(), "hand", e.getHand().name(), "seated", e.getPlayer().isInsideVehicle(),
                            "tick", Bukkit.getCurrentTick(),
                            "from centre", b == null ? -1 : Math.sqrt(l.distanceSquared(new Location(b.world, b.at.px, b.at.py, b.at.pz)))));
                }
            }, plugin);
            plugin.testHooks().state("car-clicks", a -> {
                List<Map<String, Object>> out = new ArrayList<>(clicks);
                clicks.clear();
                return Map.of("clicks", out);
            });
        }
        plugin.testHooks().state("cars", a -> {
            List<Map<String, Object>> out = new ArrayList<>();
            for (Body b : cars.values()) {
                CarServer.Car c = server.car(b.id);
                out.add(Map.of("car", b.id, "x", b.at.px, "y", b.at.py, "z", b.at.pz, "speed", b.at.speed(), "mode", c.mode, "driver", c.driver,
                        "watchers", b.watchers.size(), "uuid", b.root.getUniqueId().toString(), "exact", java.util.HexFormat.of().formatHex(b.sim.save())));
            }
            return Map.of("cars", out, "accepted", server.accepted, "corrected", server.corrected, "dropped", server.dropped,
                    "malformed", server.malformed, "saved", new HashMap<>(savedHex), "restored", new HashMap<>(restoredHex), "tracking", tracked.values().stream().mapToInt(Set::size).sum(), "hello", players.keySet().stream().filter(server::saidHello).count(),
                    "net", Map.of("outdated", outdatedCount, "tows", server.tows, "jointsBegun", server.jointsBegun, "jointsEnded", server.jointsEnded, "inputsTaken", server.inputsTaken,
                            "jointSteps", server.jointSteps, "jointLateSteps", server.jointLateSteps, "takeovers", server.takeovers));
        });
    }

    /** Tests only (SMP_POLISH_TEST): the exact bytes written when a car was last shelved, and what it was when it came back. */
    private final Map<String, String> savedHex = new HashMap<>(), restoredHex = new HashMap<>();

    boolean on() {
        return on;
    }

    // ------------------------------------------------------------------ the world, as the simulation reads it

    /** Paper's blocks for the physics core. Never loads a chunk: what is not loaded is a wall. */
    private static final class PaperWorld implements fun.cuzzilla.smp.cars.physics.World {
        private final World world;

        PaperWorld(World world) {
            this.world = world;
        }

        private Block at(int x, int y, int z) {
            return world.isChunkLoaded(x >> 4, z >> 4) ? world.getBlockAt(x, y, z) : null;
        }

        @Override
        public int shape(int x, int y, int z, double[] out) {
            if (y < world.getMinHeight() || y >= world.getMaxHeight()) {
                return 0;
            }
            Block b = at(x, y, z);
            if (b == null) {
                return UNKNOWN;
            }
            if (b.isEmpty() || b.isPassable()) {
                return 0;
            }
            Collection<BoundingBox> boxes = b.getCollisionShape().getBoundingBoxes();
            int n = 0;
            for (BoundingBox bb : boxes) {
                if (n == MAX_BOXES) {
                    break;
                }
                int o = n++ * 6;
                out[o] = bb.getMinX();
                out[o + 1] = bb.getMinY();
                out[o + 2] = bb.getMinZ();
                out[o + 3] = bb.getMaxX();
                out[o + 4] = bb.getMaxY();
                out[o + 5] = bb.getMaxZ();
            }
            return n;
        }

        @Override
        public int surface(int x, int y, int z) {
            Block b = at(x, y, z);
            return b == null ? Surfaces.GROUND : CarBlocks.surface(b.getType().getKey().getKey());
        }

        @Override
        public int fluid(int x, int y, int z) {
            Block b = at(x, y, z);
            if (b == null) {
                return FLUID_NONE;
            }
            Material m = b.getType();
            if (m == Material.LAVA) {
                return FLUID_LAVA;
            }
            BlockData d = b.getBlockData();
            return m == Material.WATER || m == Material.BUBBLE_COLUMN || m == Material.KELP || m == Material.KELP_PLANT || m == Material.SEAGRASS
                    || m == Material.TALL_SEAGRASS || d instanceof Waterlogged w && w.isWaterlogged() ? FLUID_WATER : FLUID_NONE;
        }

        @Override
        public double fluidHeight(int x, int y, int z) {
            Block b = at(x, y, z);
            if (b == null) {
                return 0;
            }
            return b.getBlockData() instanceof Levelled l ? CarBlocks.fluidHeight(l.getLevel()) : 1.0;
        }
    }

    // ------------------------------------------------------------------ cars

    /**
     * A new car with its model origin (centre, on the ground) at a place, facing a Minecraft yaw, engine off, full
     * tank. {@code seats}: per seat left / up / forward from the model origin, seat 0 is the driver's.
     */
    Body spawn(Location at, float yaw, CarSpec spec, String model, double[][] seats) {
        CarState s = CarState.spawn(spec, new Vec3(at.getX(), at.getY(), at.getZ()), yaw, spec.fuelCapacity);
        s.running = false;
        ItemDisplay root = at.getWorld().spawn(at, ItemDisplay.class, d -> {
            d.setPersistent(true);
            d.setViewRange(4f);                                     // 4 × 64 × the client's entity distance scale
            d.setTeleportDuration(2);
            d.setItemStack(new ItemStack(Material.MINECART));       // what a client without our overlay sees
            d.setTransformation(new Transformation(new Vector3f(0, 0.6f, 0), new Quaternionf(), new Vector3f(2.4f, 2.4f, 2.4f), new Quaternionf()));
            PersistentDataContainer pdc = d.getPersistentDataContainer();
            pdc.set(keyModel, PersistentDataType.STRING, model);
            pdc.set(keySpec, PersistentDataType.BYTE_ARRAY, spec.encode());
            pdc.set(keySeats, PersistentDataType.STRING, seatsText(seats));
        });
        return adopt(root, spec, model, seats, s);
    }

    private static String seatsText(double[][] seats) {
        StringBuilder sb = new StringBuilder();
        for (double[] s : seats) {
            sb.append(s[0]).append(' ').append(s[1]).append(' ').append(s[2]).append(';');
        }
        return sb.toString();
    }

    private static double[][] seatsOf(String text) {
        String[] parts = text.split(";");
        List<double[]> out = new ArrayList<>();
        for (String p : parts) {
            String[] v = p.trim().split(" ");
            if (v.length == 3) {
                out.add(new double[] {Double.parseDouble(v[0]), Double.parseDouble(v[1]), Double.parseDouble(v[2])});
            }
        }
        return out.toArray(new double[0][]);
    }

    private PaperWorld world(World w) {
        return worlds.computeIfAbsent(w, PaperWorld::new);
    }

    private Body adopt(ItemDisplay root, CarSpec spec, String model, double[][] seats, CarState state) {
        int id = nextId++;
        PhysCar sim = new PhysCar(new CarSim(spec, surfaces), world(root.getWorld()), state);
        Body b = new Body(id, root.getWorld(), spec, sim, root, seats);
        sim.view(b.at);
        Location here = root.getLocation();
        for (int i = 0; i < seats.length; i++) {
            b.seats[i] = root.getWorld().spawn(here, ItemDisplay.class, d -> {
                d.setPersistent(false);
                d.getPersistentDataContainer().set(keyPart, PersistentDataType.INTEGER, id);
            });
            byEntity.put(b.seats[i].getEntityId(), b);
        }
        float wide = (float) Math.max(1.2, PhysCar.netSpec(spec).hx * 2), tall = (float) (PhysCar.netSpec(spec).hy * 2 + 0.3);
        for (int i = 0; i < 3; i++) {
            b.boxes[i] = root.getWorld().spawn(here, Interaction.class, e -> {
                e.setPersistent(false);
                e.setInteractionWidth(wide);
                e.setInteractionHeight(tall);
                e.setResponsive(true);
                e.getPersistentDataContainer().set(keyPart, PersistentDataType.INTEGER, id);
            });
            byEntity.put(b.boxes[i].getEntityId(), b);
        }
        byEntity.put(root.getEntityId(), b);
        cars.put(id, b);
        CarServer.Car c = server.add(id, PhysCar.netSpec(spec), sim, b.at, now());
        c.entity = root.getEntityId();
        c.model = model;
        c.physSpec = spec.encode();
        place(b);
        seen(b);
        Bukkit.getScheduler().runTaskLater(plugin, () -> seen(b), 2);
        return b;
    }

    /** Takes a car out of the session (its chunk unloads, the plugin stops): the root keeps the exact state. */
    private void shelve(Body b, boolean removeRoot) {
        for (int i = 0; i < b.riders.length; i++) {
            if (b.riders[i] != null) {
                b.riders[i].leaveVehicle();
            }
        }
        if (!removeRoot) {
            persist(b);
        }
        for (long w : b.watchers) {
            server.unwatch(w, b.id);
        }
        server.remove(b.id);
        cars.remove(b.id);
        byEntity.remove(b.root.getEntityId());
        for (Entity e : b.seats) {
            byEntity.remove(e.getEntityId());
            e.remove();
        }
        for (Entity e : b.boxes) {
            byEntity.remove(e.getEntityId());
            e.remove();
        }
        if (removeRoot) {
            b.root.remove();
        }
    }

    /**
     * The exact state onto the root entity. Not only when a car is shelved: by the time a chunk's entities are told to
     * unload they may no longer take it (found on the first live run: nothing was saved, the car came back at its
     * entity's position with a fresh state). So also once a second while a car is awake and at the moment it falls
     * asleep; a sleeping car is saved exactly, a moving one is at most a second old.
     */
    private void persist(Body b) {
        byte[] exact = b.sim.save();
        b.root.getPersistentDataContainer().set(keyState, PersistentDataType.BYTE_ARRAY, exact);
        b.savedMs = now();
        if (plugin.testHooks().active()) {
            savedHex.put(b.root.getUniqueId().toString(), java.util.HexFormat.of().formatHex(exact));
        }
    }

    /** Removes a car for good (the survival layer: picked up, destroyed). */
    void remove(Body b) {
        shelve(b, true);
    }

    /** Server-owned values changed (fuel, wear, flats, engine allowed): CarModifiers.encode(). */
    void mods(Body b, byte[] blob) {
        server.setMods(b.id, blob, now());
    }

    void disable() {
        for (Body b : new ArrayList<>(cars.values())) {
            shelve(b, false);
        }
    }

    @EventHandler
    public void onLoad(EntitiesLoadEvent e) {
        if (!on) {
            return;
        }
        for (Entity en : e.getEntities()) {
            if (!(en instanceof ItemDisplay d) || byEntity.containsKey(en.getEntityId())) {
                continue;
            }
            PersistentDataContainer pdc = d.getPersistentDataContainer();
            String model = pdc.get(keyModel, PersistentDataType.STRING);
            byte[] spec = pdc.get(keySpec, PersistentDataType.BYTE_ARRAY), state = pdc.get(keyState, PersistentDataType.BYTE_ARRAY);
            if (model == null || spec == null) {
                continue;
            }
            try {
                CarSpec cs = CarSpec.decode(spec);
                CarState s = state != null ? CarState.decode(state) : CarState.spawn(cs, new Vec3(d.getX(), d.getY(), d.getZ()), d.getYaw(), cs.fuelCapacity);
                s.running = false;
                Body b = adopt(d, cs, model, seatsOf(pdc.getOrDefault(keySeats, PersistentDataType.STRING, "")), s);
                if (plugin.testHooks().active()) {       // what the car is right after it came back, before any step
                    restoredHex.put(d.getUniqueId().toString(), java.util.HexFormat.of().formatHex(b.sim.save()));
                }
            } catch (RuntimeException ex) {
                plugin.getLogger().warning("car at " + d.getLocation().toVector() + " could not be restored: " + ex);
            }
        }
    }

    @EventHandler
    public void onUnload(EntitiesUnloadEvent e) {
        if (!on) {
            return;
        }
        for (Entity en : e.getEntities()) {
            Body b = byEntity.get(en.getEntityId());
            if (b != null && b.root == en) {
                shelve(b, false);
            }
        }
    }

    // ------------------------------------------------------------------ every tick

    private static long now() {
        return System.nanoTime() / 1_000_000L;
    }

    private void tick() {
        long now = now();
        server.tick(now);
        for (Body b : new ArrayList<>(cars.values())) {     // (a rule may take a car away)
            if (!cars.containsKey(b.id)) {
                continue;
            }
            if (b.moved) {
                b.moved = false;
                place(b);
                ram(b, now);
            }
            if (cars.containsKey(b.id)) {
                events(b, now);
            }
            CarServer.Car c = server.car(b.id);
            if (c != null) {
                boolean asleep = c.mode == CarServer.ASLEEP;
                if (asleep != b.savedAsleep || !asleep && now - b.savedMs >= 1000) {
                    b.savedAsleep = asleep;
                    persist(b);
                }
            }
        }
    }

    private final double[] t3 = new double[3];

    /** Puts the car's vanilla entities where the session says the car is. */
    private void place(Body b) {
        CarView v = b.at;
        float yaw = (float) Seat.yawDegrees(v);
        // the model origin: the centre of mass minus the spec's offset, turned with the car
        M.rotate(v.qx, v.qy, v.qz, v.qw, -b.spec.comX, -b.spec.comY, -b.spec.comZ, t3);
        double ox = v.px + t3[0], oy = v.py + t3[1], oz = v.pz + t3[2];
        b.root.teleport(new Location(b.world, ox, oy, oz, yaw, 0), TeleportFlag.EntityState.RETAIN_PASSENGERS);
        for (int i = 0; i < b.seats.length; i++) {
            double[] s = b.seatAt[i];
            M.rotate(v.qx, v.qy, v.qz, v.qw, s[0], s[1], s[2], t3);
            b.seats[i].teleport(new Location(b.world, ox + t3[0], oy + t3[1], oz + t3[2], yaw, 0), TeleportFlag.EntityState.RETAIN_PASSENGERS);
        }
        double reach = PhysCar.netSpec(b.spec).hz * 0.62;
        for (int i = 0; i < 3; i++) {
            M.rotate(v.qx, v.qy, v.qz, v.qw, 0, 0, (i - 1) * reach, t3);
            b.boxes[i].teleport(new Location(b.world, ox + t3[0], oy + t3[1], oz + t3[2]));
        }
    }

    /** A moving car's body on someone on foot: the server decides that it happened, the rules decide what it does. */
    private void ram(Body b, long now) {
        CarView v = b.at;
        if (v.speed() < ramMin) {
            return;
        }
        fun.cuzzilla.smp.cars.net.CarSpec hull = PhysCar.netSpec(b.spec);
        double reach = Math.max(hull.hx, hull.hz) + 1.5;
        Player driver = b.riders.length > 0 ? b.riders[0] : null;
        for (LivingEntity e : b.world.getNearbyLivingEntities(new Location(b.world, v.px, v.py, v.pz), reach)) {
            if (e.isDead() || e.isInsideVehicle() && byEntity.containsKey(e.getVehicle().getEntityId())) {
                continue;
            }
            // the victim's middle in the car's frame, against the hull grown by the victim's half size
            double half = e.getWidth() / 2, tall = e.getHeight() / 2;
            double rx = e.getX() - v.px, ry = e.getY() + tall - v.py, rz = e.getZ() - v.pz;
            M.unrotate(v.qx, v.qy, v.qz, v.qw, rx, ry, rz, t3);
            if (Math.abs(t3[0] - hull.cx) > hull.hx + half || Math.abs(t3[1] - hull.cy) > hull.hy + tall || Math.abs(t3[2] - hull.cz) > hull.hz + half) {
                continue;
            }
            // the car's velocity at the victim: v + ω × r
            Vector at = new Vector(v.vx + v.wy * rz - v.wz * ry, v.vy + v.wz * rx - v.wx * rz, v.vz + v.wx * ry - v.wy * rx);
            if (at.length() < ramMin || at.getX() * rx + at.getZ() * rz < 0) {
                continue;                                // that part of the car is slow, or moving away from them
            }
            String key = b.id + ":" + e.getEntityId();
            Long last = rammed.get(key);
            if (last != null && now - last < 500) {
                continue;
            }
            rammed.put(key, now);
            rules.ram(b, e, driver, at);
            byte[] fx = CarCodec.fx(b.id, Net.FX_RAM, Math.min(120, at.length()));
            for (long w : b.watchers) {
                Player to = players.get(w);
                if (to != null) {
                    to.sendPluginMessage(plugin, Net.CHANNEL, fx);
                }
            }
        }
        if (rammed.size() > 256) {
            rammed.values().removeIf(t -> now - t > 1000);
        }
    }

    private final double[] n3 = new double[3];

    /** What happened to the car this tick, for the rules. */
    private void events(Body b, long now) {
        CarView v = b.at;
        double hit = b.sim.takeImpact(n3);
        if (hit > 0.5) {
            rules.impact(b, hit, new Vector(n3[0], n3[1], n3[2]));
        }
        int wet = (v.flags & PhysCar.IN_LAVA) != 0 ? 2 : (v.flags & PhysCar.IN_FLUID) != 0 ? 1 : 0;
        if (wet != b.wet) {
            if (b.wet != 0) {
                rules.fluid(b, b.wet == 2, false);
            }
            if (wet != 0) {
                rules.fluid(b, wet == 2, true);
            }
            b.wet = wet;
        }
        if (v.py < b.world.getMinHeight() - 16) {
            rules.voided(b);
        }
        int bx = (int) Math.floor(v.px), by = (int) Math.floor(v.py), bz = (int) Math.floor(v.pz);
        if (by >= b.world.getMinHeight() && by < b.world.getMaxHeight() && b.world.isChunkLoaded(bx >> 4, bz >> 4)) {
            Material m = b.world.getBlockAt(bx, by, bz).getType();
            if (m == Material.NETHER_PORTAL || m == Material.END_PORTAL || m == Material.END_GATEWAY) {
                rules.portal(b, m);
            }
        }
        boolean pushing = b.riders.length > 0 && b.riders[0] != null && fun.cuzzilla.smp.cars.net.CarInput.throttle(v.input) > 0.5 && v.speed() < 0.5;
        if (!pushing) {
            b.stuckSince = -1;
        } else if (b.stuckSince < 0) {
            b.stuckSince = now;
        } else if (now - b.stuckSince >= 1500) {
            b.stuckSince = now;                          // (and again every 1.5 s while it lasts)
            M.rotate(v.qx, v.qy, v.qz, v.qw, 0, 0, 1, t3);
            rules.stuck(b, Math.toDegrees(Math.asin(M.clamp(t3[1], -1, 1))));
        }
    }

    // ------------------------------------------------------------------ players

    private static long pid(Player p) {
        return p.getEntityId();
    }

    @Override
    public void onPluginMessageReceived(String channel, Player p, byte[] data) {
        if (!on || !Net.CHANNEL.equals(channel)) {
            return;
        }
        long id = pid(p);
        players.put(id, p);
        boolean knew = server.saidHello(id);
        server.receive(id, data, now());
        if (!knew && server.saidHello(id)) {             // a fresh client: tell it every car it already sees
            for (int car : tracked.getOrDefault(id, Set.of())) {
                watch(id, cars.get(car));
            }
        }
    }

    private void watch(long player, Body b) {
        if (b == null || !b.watchers.add(player)) {
            return;
        }
        server.watch(player, b.id);
        Player p = players.get(player);
        for (int i = 0; p != null && i < b.riders.length; i++) {
            if (b.riders[i] != null) {
                p.sendPluginMessage(plugin, Net.CHANNEL, CarCodec.seat(b.id, i, b.riders[i].getEntityId()));
            }
        }
    }

    @EventHandler
    public void onTrack(PlayerTrackEntityEvent e) {
        Body b = on ? byEntity.get(e.getEntity().getEntityId()) : null;
        if (b == null || b.root != e.getEntity()) {
            return;
        }
        track(e.getPlayer(), b);
    }

    private void track(Player p, Body b) {
        long id = pid(p);
        players.put(id, p);
        tracked.computeIfAbsent(id, k -> new HashSet<>()).add(b.id);
        if (server.saidHello(id)) {
            watch(id, b);
        }
    }

    /**
     * Whoever already sees the car's root. A new entity's track events can fire before the car is in our tables
     * (seen on the first live run: a car placed next to two players had no watchers), so we also ask once it is.
     */
    private void seen(Body b) {
        if (cars.get(b.id) != b || !b.root.isValid()) {
            return;
        }
        for (Player p : b.root.getTrackedBy()) {
            track(p, b);
        }
    }

    @EventHandler
    public void onUntrack(PlayerUntrackEntityEvent e) {
        Body b = on ? byEntity.get(e.getEntity().getEntityId()) : null;
        if (b == null || b.root != e.getEntity()) {
            return;
        }
        long id = pid(e.getPlayer());
        Set<Integer> t = tracked.get(id);
        if (t != null) {
            t.remove(b.id);
        }
        if (b.watchers.remove(id)) {
            server.unwatch(id, b.id);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        if (!on) {
            return;
        }
        long id = pid(e.getPlayer());
        e.getPlayer().leaveVehicle();                    // (the dismount handler frees the seat and the wheel)
        server.quit(id, now());
        for (Body b : cars.values()) {
            b.watchers.remove(id);
        }
        tracked.remove(id);
        players.remove(id);
    }

    @EventHandler(ignoreCancelled = true)
    public void onClick(PlayerInteractEntityEvent e) {
        Body b = on ? byEntity.get(e.getRightClicked().getEntityId()) : null;
        if (b == null || e.getHand() != org.bukkit.inventory.EquipmentSlot.HAND) {
            return;
        }
        e.setCancelled(true);
        enter(e.getPlayer(), b, 255);
    }

    /** Anyone may take any free seat; the driver's first. */
    private void enter(Player p, Body b, int seat) {
        if (b == null || p.isInsideVehicle() || p.getWorld() != b.world
                || p.getLocation().distanceSquared(new Location(b.world, b.at.px, b.at.py, b.at.pz)) > 6 * 6) {
            return;
        }
        int take = -1;
        for (int i = 0; i < b.riders.length; i++) {
            if (b.riders[i] == null && (seat == 255 || seat == i)) {
                take = i;
                break;
            }
        }
        if (take < 0 || !b.seats[take].addPassenger(p)) {
            return;
        }
        long id = pid(p);
        players.put(id, p);
        b.riders[take] = p;
        seatChanged(b, take, p.getEntityId());
        rules.seat(b, take, p, true);
        if (take == 0) {
            server.setDriver(b.id, id, now());
        } else {
            server.wake(b.id, now());
        }
    }

    private void seatChanged(Body b, int seat, int playerEntity) {
        byte[] m = CarCodec.seat(b.id, seat, playerEntity);
        for (long w : b.watchers) {
            Player to = players.get(w);
            if (to != null) {
                to.sendPluginMessage(plugin, Net.CHANNEL, m);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDismount(EntityDismountEvent e) {
        Body b = on ? byEntity.get(e.getDismounted().getEntityId()) : null;
        if (b == null || !(e.getEntity() instanceof Player p)) {
            return;
        }
        for (int i = 0; i < b.riders.length; i++) {
            if (b.riders[i] == p) {
                b.riders[i] = null;
                seatChanged(b, i, 0);
                rules.seat(b, i, p, false);
                if (i == 0 && cars.containsKey(b.id)) {
                    server.setDriver(b.id, 0, now());    // the car rolls on by itself from here
                }
            }
        }
    }
}
