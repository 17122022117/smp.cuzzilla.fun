package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.cars.net.CarBlocks;
import fun.cuzzilla.smp.cars.net.CarCodec;
import fun.cuzzilla.smp.cars.net.CarInput;
import fun.cuzzilla.smp.cars.net.CarServer;
import fun.cuzzilla.smp.cars.net.CarView;
import fun.cuzzilla.smp.cars.net.M;
import fun.cuzzilla.smp.cars.net.Net;
import fun.cuzzilla.smp.cars.net.PhysCar;
import fun.cuzzilla.smp.cars.net.Seat;
import fun.cuzzilla.smp.polish.core.CarExit;
import fun.cuzzilla.smp.polish.core.CarFx;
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
import java.util.UUID;

/**
 * Cars, the server's side of the wire (docs/CARS-PLAN.md § Netcode): the plugin channel, the vanilla entities that
 * carry a car, and the {@link CarServer} session that decides where every car is. Off unless {@code cars.enabled}.
 *
 * What a car is to vanilla: one ItemDisplay (the root: no physics, no ticking, persistent; it holds the car's exact
 * state between restarts), one ItemDisplay per seat (players ride these) and a row of Interaction boxes along the body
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
        final fun.cuzzilla.smp.polish.core.CarFx fx = new fun.cuzzilla.smp.polish.core.CarFx();   // (block-hit sounds for watchers)
        final Player[] riders;
        final Interaction[] boxes;
        final fun.cuzzilla.smp.polish.core.CarClickBoxes.Placed boxesAt;
        /** The click boxes' size as last sent (see place). */
        double boxWide, boxTall;
        /** Its speed over the last half second (a pick's reach: core/CarPicks.Recent). */
        final fun.cuzzilla.smp.polish.core.CarPicks.Recent recent = new fun.cuzzilla.smp.polish.core.CarPicks.Recent();
        /** Tests only (see boxLag): before and after the last placing, and the speed then. */
        double boxLagBefore, boxLagAfter, boxLagSpeed;
        final Set<Long> watchers = new HashSet<>();
        final CarView at = new CarView();
        boolean moved = true;
        int wet;                                        // 0 dry, 1 water, 2 lava
        long stuckSince = -1;
        fun.cuzzilla.smp.polish.core.WallHint wallHint = new fun.cuzzilla.smp.polish.core.WallHint();
        Player wallDriver;                              // whose it is: the next driver starts fresh
        long savedMs = Long.MIN_VALUE / 2;              // when the exact state last went onto the root entity
        /** The seats players choose from: places from here on (the trunk place) are taken only through {@link #enterTrunk}. */
        int normal;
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
            this.normal = seatAt.length;
            var n = PhysCar.bodySpec(spec);
            this.boxes = new Interaction[fun.cuzzilla.smp.polish.core.CarClickBoxes.count(new double[] {n.hx, n.hy, n.hz})];
            this.boxesAt = new fun.cuzzilla.smp.polish.core.CarClickBoxes.Placed(boxes.length);
        }

        /** The trunk place's index, or -1. */
        int trunk() {
            return normal < riders.length ? normal : -1;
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

        /**
         * The player's client says it swallowed something (C_NOTE, reason {@link Net#NOTE_ARMED_CLICK}: a driver's
         * click with a weapon in hand). A client's word, at most one a second per player: check that it fits.
         */
        default void note(Player who, int reason) {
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

        /** May this car's driver move at all now (not held at a start or by a reset)? No hint about walls otherwise. */
        default boolean free(Body car) {
            return true;
        }

        /** The car went into or came out of water or lava. */
        default void fluid(Body car, boolean lava, boolean entered) {
        }

        /** Once a tick, before any car is stepped: the world as this tick's physics will see it. */
        default void beforeStep() {
        }

        /** The car is below the world. */
        default void voided(Body car) {
        }

        /** The car's middle is inside a portal block (each tick while it is). */
        default void portal(Body car, Material portal) {
        }

        /**
         * A right-click on the car, from outside or by someone in it. True = that was all it did (nobody gets in).
         * {@code at}: where the click met the car (its pick box, car frame about the centre of mass) when the player's
         * client picked it (C_PICK, a passing car as it is drawn); null = a click on its Interaction boxes, where the
         * server's own ray from the eye tells.
         */
        default boolean click(Body car, Player who, double[] at) {
            return false;
        }

        /** May this player get into it, or change seats in it? (Says why not itself.) */
        default boolean mayEnter(Body car, Player who) {
            return true;
        }

        /** A left-click on the car the player's client picked (C_PICK attack): what a punch on its boxes does. */
        default void punched(Body car, Player who) {
        }

        /** The menu key, from someone seated in the car. */
        default void menu(Body car, Player who) {
        }

        /** The driver sounds the horn (at most once a second). */
        default void horn(Body car) {
        }

        /** A rider asked for a seat someone sits in. */
        default void seatTaken(Body car, Player who) {
        }

        /** Every seat is taken: say so (a click asked for one). */
        default void full(Body car, Player who) {
        }

        /** A slow car leans on a mob or an animal (below ram speed): each tick it does. */
        default void lean(Body car, LivingEntity on, Vector velocity) {
        }

        /** The car leaves the session but not the world (its chunk unloads, the plugin stops): keep what it is now. */
        default void shelved(Body car) {
        }

        /** The player's client speaks our protocol from now on. */
        default void hello(Player who) {
        }

        /**
         * Read-only pose feed (the racing server's timing, docs/RACING-PLAN.md § Needs 6): the server's state of the car
         * changed (a driver's report taken, its own step of a car nobody drives). {@code at} is the car's pose as the
         * server holds it, with {@code at.seq} its step: never write to it, never keep it (it is reused).
         */
        default void moved(Body car, CarView at) {
        }

        /**
         * Someone seated wants out (sneak, a dismount that can be refused): false keeps them in (the racing server asks
         * first, docs/RACING-PLAN.md § Needs 7). Not asked for the dead, a seat change or a player leaving the server.
         */
        default boolean mayLeave(Body car, int seat, Player who) {
            return true;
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

    /** Who decides now (the racing server's tests check it is the race's from the start). */
    Rules rules() {
        return rules;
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
        // season worlds, or the racing server (its race cars: docs/RACING-PLAN.md § Needs 1)
        this.on = fun.cuzzilla.smp.polish.core.race.CarsOnRace.net(plugin.settings().on("cars.enabled"),
                !plugin.settings().qolWorlds().isEmpty(), plugin.settings().on("race.server"));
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
                    CarNet.this.send(p, msg);
                }
            }

            @Override
            public void moved(int car, CarView s) {
                Body b = cars.get(car);
                if (b != null) {
                    b.at.set(s);
                    b.moved = true;
                    rules.moved(b, b.at);
                }
            }

            @Override
            public void crash(int a, int b, double impulse, double closing) {
                Body x = cars.get(a), y = cars.get(b);
                long now = now();
                if (x != null) CarFx.carHit(x.fx, now);         // (its watchers heard it from the server: not again as a block hit)
                if (y != null) CarFx.carHit(y.fx, now);
                if (x != null && y != null) {
                    rules.crash(x, y, impulse, closing);    // (the sound and the picture went out as S_FX)
                }
            }

            @Override
            public void menu(long player) {
                Player p = players.get(player);
                Body b = p == null ? null : ridden(p);       // only from a seat of that car, whatever the client says
                if (b != null) {
                    rules.menu(b, p);
                }
            }

            @Override
            public void note(long player, int reason) {
                Player p = players.get(player);
                if (p != null && p.isOnline()) {
                    rules.note(p, reason);                // (the client's word: the rules check that it fits)
                }
            }

            @Override
            public void pick(long player, int car, int button, double x, double y, double z) {
                picked(players.get(player), cars.get(car), button, x, y, z);
            }

            @Override
            public void failed(long player, int type, RuntimeException e) {
                Player p = players.get(player);
                plugin.handlerLog().failed("smp:car " + type, p == null ? "entity " + player : p.getName(), e, now());
            }

            @Override
            public void horn(int car) {
                Body b = cars.get(car);
                if (b != null) {
                    rules.horn(b);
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
                    eject(p);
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
        // "car-dialog <player>": a two-button server dialog (as the race server's and the mailbox's), to see that it
        // shows at once wherever the player is, a car seat too. "car-dialog <player> lost": its button's click waits for an
        // answer that never comes
        plugin.testHooks().state("car-dialog", a -> {
            String[] v = a.trim().split("\\s+");
            Player p = Bukkit.getPlayerExact(v[0]);
            if (p == null) {
                return Map.of("error", "no such player");
            }
            boolean lost = v.length > 1 && v[1].equals("lost");
            var one = io.papermc.paper.registry.data.dialog.ActionButton.builder(net.kyori.adventure.text.Component.text("one"));
            if (lost) one.action(io.papermc.paper.registry.data.dialog.action.DialogAction.customClick((view, who) -> { },
                    net.kyori.adventure.text.event.ClickCallback.Options.builder().build()));
            p.showDialog(io.papermc.paper.dialog.Dialog.create(f -> f.empty()
                    .base(io.papermc.paper.registry.data.dialog.DialogBase.builder(net.kyori.adventure.text.Component.text("a test dialog"))
                            .canCloseWithEscape(true).pause(false)
                            .afterAction(lost ? io.papermc.paper.registry.data.dialog.DialogBase.DialogAfterAction.WAIT_FOR_RESPONSE
                                    : io.papermc.paper.registry.data.dialog.DialogBase.DialogAfterAction.CLOSE).build())
                    .type(io.papermc.paper.registry.data.dialog.type.DialogType.multiAction(List.of(
                            one.build(),
                            io.papermc.paper.registry.data.dialog.ActionButton.builder(net.kyori.adventure.text.Component.text("two")).build())).build())));
            return Map.of("shown", true, "vehicle", String.valueOf(p.getVehicle()));
        });
        // "car-chest <player>": a plain chest screen from the server (as a chest block or a mailbox opens one)
        plugin.testHooks().state("car-chest", a -> {
            Player p = Bukkit.getPlayerExact(a.trim());
            if (p == null) {
                return Map.of("error", "no such player");
            }
            p.openInventory(Bukkit.createInventory(null, 27, net.kyori.adventure.text.Component.text("a test chest")));
            return Map.of("open", String.valueOf(p.getOpenInventory().getType()), "vehicle", String.valueOf(p.getVehicle()));
        });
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
                if (arg.length > 3 && "race".equals(arg[3])) {     // "... race": the race server's spec
                    spec = fun.cuzzilla.smp.polish.core.race.RaceSpec.of(spec);
                }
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
            plugin.testHooks().state("car-picks", a -> {    // the clients' own picks (C_PICK) and what the server judged
                List<Map<String, Object>> out = new ArrayList<>(pickLog);
                pickLog.clear();
                return Map.of("picks", out);
            });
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
                Map<String, Object> row = new HashMap<>(Map.of("car", b.id, "x", b.at.px, "y", b.at.py, "z", b.at.pz, "speed", b.at.speed(), "mode", c.mode, "driver", c.driver,
                        "watchers", b.watchers.size(), "uuid", b.root.getUniqueId().toString(), "exact", java.util.HexFormat.of().formatHex(b.sim.save())));
                List<String> by = new ArrayList<>(), serverBy = new ArrayList<>();   // who is kept posted, here and in the netcode
                players.forEach((id, pl) -> {
                    if (b.watchers.contains(id)) by.add(pl.getName());
                    if (server.watches(id, b.id)) serverBy.add(pl.getName());
                });
                row.put("watchedBy", by);
                row.put("serverWatchedBy", serverBy);
                double[] lo = new double[3], hi = new double[3];                // the pick box (CarPick), in the model's frame (as the seats)
                fun.cuzzilla.smp.cars.net.CarPick.box(PhysCar.bodySpec(b.spec), lo, hi);
                row.put("pickBox", List.of(lo[0] + b.spec.comX, lo[1] + b.spec.comY, lo[2] + b.spec.comZ, hi[0] + b.spec.comX, hi[1] + b.spec.comY, hi[2] + b.spec.comZ));
                out.add(row);
            }
            return Map.of("cars", out, "accepted", server.accepted, "corrected", server.corrected, "dropped", server.dropped,
                    "malformed", server.malformed, "saved", new HashMap<>(savedHex), "restored", new HashMap<>(restoredHex), "tracking", tracked.values().stream().mapToInt(Set::size).sum(), "hello", players.keySet().stream().filter(server::saidHello).count(),
                    "net", Map.of("outdated", outdatedCount, "tows", server.tows, "jointsBegun", server.jointsBegun, "jointsEnded", server.jointsEnded, "inputsTaken", server.inputsTaken,
                            "jointSteps", server.jointSteps, "jointLateSteps", server.jointLateSteps, "takeovers", server.takeovers, "jointsStayed", server.jointsStayed, "touchesRefused", server.touchesRefused));
        });
        plugin.testHooks().state("car-unsound", a -> Map.of(   // states handed to a driver that fail the server's own check
                "unsound", server.unsound,
                "why", server.lastUnsoundWhy == null ? "" : server.lastUnsoundWhy,
                "exact", server.lastUnsound == null ? "" : java.util.HexFormat.of().formatHex(server.lastUnsound)));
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

        private int borderTick = Integer.MIN_VALUE;
        private double bMinX, bMinZ, bMaxX, bMaxZ;

        /** The block's boxes and, past the world border, the border's wall (cars.physics.Border; the client does the same). */
        @Override
        public int shape(int x, int y, int z, double[] out) {
            int n = blockShape(x, y, z, out);
            if (y < world.getMinHeight() || y >= world.getMaxHeight()) return n;
            int tick = Bukkit.getCurrentTick();
            if (tick != borderTick) {                      // (read once a tick: a shrinking border moves between ticks)
                borderTick = tick;
                org.bukkit.WorldBorder wb = world.getWorldBorder();
                Location c = wb.getCenter();
                double half = wb.getSize() / 2;
                bMinX = c.getX() - half;
                bMaxX = c.getX() + half;
                bMinZ = c.getZ() - half;
                bMaxZ = c.getZ() + half;
            }
            return fun.cuzzilla.smp.cars.physics.Border.clip(bMinX, bMinZ, bMaxX, bMaxZ, x, z, n, out);
        }

        private int blockShape(int x, int y, int z, double[] out) {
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
            dress(d);
            d.setPersistent(true);
            PersistentDataContainer pdc = d.getPersistentDataContainer();
            pdc.set(keyModel, PersistentDataType.STRING, model);
            pdc.set(keySpec, PersistentDataType.BYTE_ARRAY, spec.encode());
            pdc.set(keySeats, PersistentDataType.STRING, seatsText(seats));
        });
        return adopt(root, spec, model, 0, seats, s);
    }

    /**
     * A car of the survival layer: in exactly this state, its root not saved with the chunk (the car registry is the one
     * place that remembers it, so no copy of a car can ever come out of a region file; it is stood up again from there).
     */
    /** As below, with the odometer its S_ADD carries from the first watcher on (tenths of a block). */
    Body spawn(World w, CarState s, CarSpec spec, String model, int paint, double[][] seats, long odometer) {
        return spawn(w, s, spec, model, paint, seats, null, odometer);
    }

    /** As below, plus the trunk place (null: none) after the seats, and the odometer its S_ADD carries (tenths of a block). */
    Body spawn(World w, CarState s, CarSpec spec, String model, int paint, double[][] seats, double[] trunk, long odometer) {
        nextOdometer = odometer;
        nextSeats = seats.length;
        if (trunk != null) {
            seats = java.util.Arrays.copyOf(seats, seats.length + 1);
            seats[seats.length - 1] = trunk;
        }
        try {
            return spawn(w, s, spec, model, paint, seats);
        } finally {
            nextOdometer = 0;
            nextSeats = -1;
        }
    }

    private long nextOdometer;
    private int nextSeats = -1;
    private boolean nextApart;

    /** A car that goes through all others, and they through it (drift maps; cars.net.CarSpec.apart). */
    Body spawnApart(World w, CarState s, CarSpec spec, String model, int paint, double[][] seats) {
        nextApart = true;
        try {
            return spawn(w, s, spec, model, paint, seats);
        } finally {
            nextApart = false;
        }
    }

    Body spawn(World w, CarState s, CarSpec spec, String model, int paint, double[][] seats) {
        // a car's entities are the plugin's own, as many as the car limit allows: the test plot's per-chunk entity cap
        // (TestGuard, display: 64) doesn't count them, or a car park there would lose cars to it
        ItemDisplay root = TestGuard.trusted(ItemDisplay.class, () -> w.spawn(new Location(w, s.px, s.py, s.pz), ItemDisplay.class, d -> {
            dress(d);
            d.setPersistent(false);
        }));
        return adopt(root, spec, model, paint, seats, s);
    }

    /** What a client without our overlay sees. */
    private static void dress(ItemDisplay d) {
        d.setViewRange(4f);                                         // 4 × 64 × the client's entity distance scale
        d.setTeleportDuration(2);
        d.setItemStack(new ItemStack(Material.MINECART));
        d.setTransformation(new Transformation(new Vector3f(0, 0.6f, 0), new Quaternionf(), new Vector3f(2.4f, 2.4f, 2.4f), new Quaternionf()));
    }

    /** How deep a car in this state would sit in blocks (loaded ones; the rest counts as solid). */
    double inBlocks(World w, CarSpec spec, CarState s) {
        return new CarSim(spec, surfaces).maxPenetration(s, world(w));
    }

    Collection<Body> bodies() {
        return cars.values();
    }

    /** The car someone sits in, or null. */
    Body ridden(Player p) {
        return p.getVehicle() == null ? null : byEntity.get(p.getVehicle().getEntityId());
    }

    /** The car this entity is a part of, or null. */
    Body of(Entity e) {
        return e == null ? null : byEntity.get(e.getEntityId());
    }

    boolean speaks(Player p) {
        return on && server.saidHello(pid(p));
    }

    void tell(Player p, byte[] msg) {
        send(p, msg);
    }

    /** The odometer the next S_ADD carries (tenths of a block). */
    void odometer(Body b, long tenths) {
        CarServer.Car c = server.car(b.id);
        if (c != null) c.odometer = tenths;
    }

    void status(Body b, CarCodec.Status s) {
        server.setStatus(b.id, s);
    }

    /** Versions of the server-owned values the driver has yet to take (0: the simulation has them all). */
    int modsWaiting(Body b) {
        return server.modsWaiting(b.id);
    }

    /** Moves the car softly to a state of ours (the driver's picture blends over). */
    void nudge(Body b, CarView to) {
        server.nudge(b.id, to, now());
    }

    /** Puts the car somewhere at once, its riders with it (a jump for every picture of it). */
    void jump(Body b, CarView to) {
        server.teleport(b.id, to, now());
    }

    /** Something about where it stands changed: a sleeping car looks again. */
    void wake(Body b) {
        server.wake(b.id, now());
    }

    /** People push a car nobody drives: the force (N, world axes) for the coming tick; zero ends it. */
    void push(Body b, double x, double z) {
        b.sim.push(x, 0, z);
        if (x != 0 || z != 0) {
            server.pushed(b.id, now());
        }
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

    private Body adopt(ItemDisplay root, CarSpec spec, String model, int paint, double[][] seats, CarState state) {
        int id = nextId++;
        PhysCar sim = new PhysCar(new CarSim(spec, surfaces), world(root.getWorld()), state);
        Body b = new Body(id, root.getWorld(), spec, sim, root, seats);
        if (nextSeats >= 0) {
            b.normal = nextSeats;
        }
        sim.view(b.at);
        Location here = root.getLocation();
        for (int i = 0; i < seats.length; i++) {
            b.seats[i] = TestGuard.trusted(ItemDisplay.class, () -> root.getWorld().spawn(here, ItemDisplay.class, d -> {
                d.setPersistent(false);
                d.getPersistentDataContainer().set(keyPart, PersistentDataType.INTEGER, id);
            }));
            byEntity.put(b.seats[i].getEntityId(), b);
        }
        for (int i = 0; i < b.boxes.length; i++) {
            b.boxes[i] = TestGuard.trusted(Interaction.class, () -> root.getWorld().spawn(here, Interaction.class, e -> {
                e.setPersistent(false);
                e.setResponsive(true);
                e.getPersistentDataContainer().set(keyPart, PersistentDataType.INTEGER, id);
                // which car a box belongs to, for the driving client: it leaves a passing car's boxes to its own pick of
                // the car as drawn (C_PICK), and must know them (an Interaction has nothing else to tell; never drawn)
                e.customName(net.kyori.adventure.text.Component.text(BOX_NAME + id));
            }));
            byEntity.put(b.boxes[i].getEntityId(), b);
        }
        byEntity.put(root.getEntityId(), b);
        cars.put(id, b);
        var body = PhysCar.netSpec(spec);
        body.apart = nextApart;
        CarServer.Car c = server.add(id, body, sim, b.at, now());
        c.entity = root.getEntityId();
        c.model = model;
        c.paint = paint;
        c.physSpec = spec.encode();
        c.odometer = nextOdometer;
        place(b);
        seen(b);
        Bukkit.getScheduler().runTaskLater(plugin, () -> seen(b), 2);
        return b;
    }

    /** Takes a car out of the session (its chunk unloads, the plugin stops): the root keeps the exact state. */
    private void shelve(Body b, boolean removeRoot) {
        if (!removeRoot) {
            rules.shelved(b);                            // (with its riders still in it, moving or not)
        }
        for (int i = 0; i < b.riders.length; i++) {
            if (b.riders[i] != null) {
                eject(b.riders[i]);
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
        if (removeRoot || !b.root.isPersistent()) {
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
        if (!b.root.isPersistent()) {
            return;                                      // a survival car: the registry (SurvivalCars) is its only save
        }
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

    /** Every entity of the car is in the world (a spawn a plugin or a per-chunk cap cancelled is not). */
    boolean whole(Body b) {
        if (!b.root.isValid()) return false;
        for (Entity e : b.seats) if (e == null || !e.isValid()) return false;
        for (Entity e : b.boxes) if (e == null || !e.isValid()) return false;
        return true;
    }

    /** Does this car's driver change gear by hand (what their client last sent)? */
    static boolean byHand(Body b) {
        return b != null && CarInput.has(b.at.input, CarInput.MANUAL);
    }

    /** The car menu's gearbox button: their client keeps the choice on that device and sends it with the controls. */
    void box(Player p, boolean manual) {
        send(p, fun.cuzzilla.smp.cars.net.CarCodec.box(manual));
        plugin.messenger().send(p, manual ? "car-box-manual" : "car-box-auto", Messenger.Channel.ACTIONBAR);
    }

    /** Server-owned values changed (fuel, wear, flats, engine allowed): PhysCar.modsBlob(). */
    void mods(Body b, byte[] blob) {
        server.setMods(b.id, blob, now());
    }

    /**
     * Racing: the values hold from the step that is {@code serverMs} on the car's race clock ({@link #serverMs}), so
     * every car of a grid switches at the same server instant whatever its ping (a release: RaceMods' topSpeedScale
     * back to 1). Call it at least a round trip and a margin ahead; returns the lead its driver gets (ms), 0 for a car
     * nobody drives (it takes the values at once). See CarServer.setModsAt.
     */
    double modsAt(Body b, byte[] blob, double serverMs) {
        return server.setModsAt(b.id, blob, serverMs, now());
    }

    /**
     * THE race clock (CarServer.serverMs): the server time, ms on this plugin's clock ({@link #clock()}), at which the
     * car's step {@code seq} counts as run. Monotonic in seq; a client that holds its reports back is never credited
     * earlier than they imply. Race timing (start, splits, finish) reads this, never a time a client states. NaN while
     * nobody drives the car.
     */
    double serverMs(Body b, int seq) {
        return server.serverMs(b.id, seq);
    }

    /** The car step of the server's newest state of the car (with {@link #serverMs}: when it was run). */
    int seq(Body b) {
        CarServer.Car c = server.car(b.id);
        return c == null ? 0 : c.now.seq;
    }

    /** The clock setModsAt and serverMs count in (ms). */
    static long clock() {
        return now();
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
                CarState s = null;
                try {
                    if (state != null) s = CarState.decode(state);
                } catch (IllegalArgumentException old) {
                    plugin.getLogger().info("car at " + d.getLocation().toVector() + ": state of another version, it stands where it was");
                }
                if (s == null) s = CarState.spawn(cs, new Vec3(d.getX(), d.getY(), d.getZ()), d.getYaw(), cs.fuelCapacity);
                s.running = false;
                Body b = adopt(d, cs, model, 0, seatsOf(pdc.getOrDefault(keySeats, PersistentDataType.STRING, "")), s);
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

    /** Test hooks only: a scripted client (CarBot) hears what this player is sent. */
    private final Map<UUID, java.util.function.Consumer<byte[]>> taps = new HashMap<>();

    private void send(Player p, byte[] msg) {
        java.util.function.Consumer<byte[]> tap = taps.get(p.getUniqueId());
        if (tap != null) tap.accept(msg);
        else p.sendPluginMessage(plugin, Net.CHANNEL, msg);
    }

    void tap(Player p, java.util.function.Consumer<byte[]> to) {
        if (to == null) taps.remove(p.getUniqueId());
        else taps.put(p.getUniqueId(), to);
    }

    /** As if the player's client had sent it (CarBot). */
    void inject(Player p, byte[] msg) {
        onPluginMessageReceived(Net.CHANNEL, p, msg);
    }

    fun.cuzzilla.smp.cars.physics.World physicsWorld(World w) {
        return world(w);
    }

    private static long now() {
        return System.nanoTime() / 1_000_000L;
    }

    /** Main-thread time spent on cars (ticks + incoming reports, re-simulation included), for the measurements. */
    long busyNanos;

    private void tick() {
        long t0 = System.nanoTime();
        try {
            tickInner();
        } finally {
            busyNanos += System.nanoTime() - t0;
        }
    }

    private void tickInner() {
        long now = now();
        rules.beforeStep();
        server.tick(now);
        for (Body b : new ArrayList<>(cars.values())) {     // (a rule may take a car away)
            if (!cars.containsKey(b.id)) {
                continue;
            }
            if (b.moved) {
                b.moved = false;
                boolean probe = plugin.testHooks().active();
                if (probe) {
                    b.boxLagBefore = boxLag(b);          // (how far the pose moved on since the boxes were last placed)
                    b.boxLagSpeed = b.at.speed();
                }
                place(b);
                if (probe) {
                    b.boxLagAfter = boxLag(b);
                }
                ram(b, now);
            }
            b.recent.add(b.at.speed());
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

    /**
     * Tests only: how far the click boxes' row stands from where the pose the server holds now would put it, along the
     * car's heading (blocks; negative: the boxes trail the pose).
     */
    double boxLag(Body b) {
        CarView v = b.at;
        var n = PhysCar.bodySpec(b.spec);
        var want = new fun.cuzzilla.smp.polish.core.CarClickBoxes.Placed(b.boxes.length);
        fun.cuzzilla.smp.polish.core.CarClickBoxes.place(new double[] {v.qx, v.qy, v.qz, v.qw}, new double[] {v.px, v.py, v.pz},
                new double[] {n.cx, n.cy, n.cz}, new double[] {n.hx, n.hy, n.hz}, want);
        double dx = 0, dz = 0;
        for (int i = 0; i < b.boxes.length; i++) {
            dx += (b.boxes[i].getX() - want.at[i][0]) / b.boxes.length;
            dz += (b.boxes[i].getZ() - want.at[i][2]) / b.boxes.length;
        }
        double[] f = new double[3];
        M.rotate(v.qx, v.qy, v.qz, v.qw, 0, 0, 1, f);
        return dx * f[0] + dz * f[2];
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
        // the click boxes along the car's body box (not the model origin: for a car whose origin isn't at the middle of
        // its body, the boxes sat 1.35 blocks behind it and its bonnet couldn't be clicked; e2e 2026-12-22), wrapped
        // around the body however it lies (core/CarClickBoxes: on its roof they stood in the air above it)
        var n = PhysCar.bodySpec(b.spec);
        fun.cuzzilla.smp.polish.core.CarClickBoxes.place(new double[] {v.qx, v.qy, v.qz, v.qw}, new double[] {v.px, v.py, v.pz},
                new double[] {n.cx, n.cy, n.cz}, new double[] {n.hx, n.hy, n.hz}, b.boxesAt);
        var boxesAt = b.boxesAt;
        // (a new size is a metadata packet to everyone who sees the car: only when it really changed, not for every
        // bump of a slope)
        boolean resize = Math.abs(boxesAt.width - b.boxWide) > 0.05 || Math.abs(boxesAt.height - b.boxTall) > 0.05;
        if (resize) {
            b.boxWide = boxesAt.width;
            b.boxTall = boxesAt.height;
        }
        for (int i = 0; i < b.boxes.length; i++) {
            if (resize && b.boxes[i] instanceof Interaction e) {
                e.setInteractionWidth((float) b.boxWide);
                e.setInteractionHeight((float) b.boxTall);
            }
            double[] at = boxesAt.at[i];
            b.boxes[i].teleport(new Location(b.world, at[0], at[1], at[2]));
        }
    }

    /** A moving car's body on someone on foot: the server decides that it happened, the rules decide what it does. */
    private void ram(Body b, long now) {
        CarView v = b.at;
        if (v.speed() < 0.5) {
            return;
        }
        boolean slow = v.speed() < ramMin;
        fun.cuzzilla.smp.cars.net.CarSpec hull = PhysCar.bodySpec(b.spec);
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
            if (slow) {
                if (!(e instanceof Player) && at.getX() * rx + at.getZ() * rz > 0) {
                    rules.lean(b, e, at);
                }
                continue;
            }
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
                    send(to, fx);
                }
            }
        }
        if (rammed.size() > 256) {
            rammed.values().removeIf(t -> now - t > 1000);
        }
    }

    private final double[] n3 = new double[3];

    /**
     * A wall or block hit, for the watchers' crash sound (the driver's own client hears its own): car-to-car contacts
     * get FX_CRASH from CarServer; this is the rest. At most one per CarFx.WINDOW_MS per car, the hardest of the
     * window: a car grinding along a wall doesn't spam. Below CarFx.MIN nobody would hear it.
     */
    private void blockFx(Body b, double hit, long now) {
        double send = fun.cuzzilla.smp.polish.core.CarFx.offer(b.fx, hit, now);
        if (send > 0) {
            byte[] fx = CarCodec.fx(b.id, Net.FX_CRASH, Math.min(120, send));
            for (long w : b.watchers) {
                Player to = players.get(w);
                if (to != null && b.riders[0] != to) {
                    send(to, fx);
                }
            }
        }
    }

    /** What happened to the car this tick, for the rules. */
    private void events(Body b, long now) {
        CarView v = b.at;
        double hit = b.sim.takeImpact(n3);
        if (hit > 0.5) {
            rules.impact(b, hit, new Vector(n3[0], n3[1], n3[2]));
        }
        blockFx(b, hit, now);                            // (hit: the core's CarState.impact, the closing speed in m/s)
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
        atWall(b, now);
        boolean pushing = b.riders.length > 0 && b.riders[0] != null && CarInput.throttle(v.input) > 0.5 && v.speed() < 0.5;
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

    /** "hold S to back out" for a driver who stands at a wall on the gas ({@link fun.cuzzilla.smp.polish.core.WallHint}). */
    private void atWall(Body b, long now) {
        Player p = b.riders.length > 0 ? b.riders[0] : null;
        if (p != b.wallDriver) {
            b.wallDriver = p;
            b.wallHint = new fun.cuzzilla.smp.polish.core.WallHint();
        }
        if (p == null) return;
        CarView v = b.at;
        double gas = fun.cuzzilla.smp.cars.net.CarInput.throttle(v.input), speed = v.speed();
        M.rotate(v.qx, v.qy, v.qz, v.qw, 0, 0, 1, t3);
        double along = v.vx * t3[0] + v.vy * t3[1] + v.vz * t3[2];
        boolean at = gas > 0.5 && speed < fun.cuzzilla.smp.polish.core.WallHint.STILL && rules.free(b) && wallAtNose(b);
        switch (b.wallHint.step(now, at, gas, fun.cuzzilla.smp.cars.net.CarInput.brake(v.input), speed, along,
                at && (plugin.hints().seen(p, WALL_KNOWN + 3) || plugin.hints().holdsActionBar(p)))) {
            case SHOW -> {
                String mode = plugin.inputs().mode(p);
                plugin.hints().now(p, "car-wall", "pad".equals(mode) ? "hint-car-wall-pad" : "touch".equals(mode) ? "hint-car-wall-touch" : "hint-car-wall");
            }
            case CLEAR -> plugin.hints().over(p, "car-wall");
            case BACKED_OUT -> {                             // three times by themselves: they know it
                for (int i = 1; i <= 3; i++) if (plugin.hints().firstTime(p, WALL_KNOWN + i)) break;
            }
            case NOTHING -> { }
        }
    }

    private static final String WALL_KNOWN = "car-wall-known-";

    /** A solid block right in front of the bumper, at bumper or bonnet height, in the middle or at a corner. */
    private static boolean wallAtNose(Body b) {
        CarView v = b.at;
        var n = PhysCar.bodySpec(b.spec);
        double[] f = new double[3];
        for (double up : new double[] {0.5, 1.1}) {
            for (int side = -1; side <= 1; side++) {
                M.rotate(v.qx, v.qy, v.qz, v.qw, n.cx + side * 0.95 * n.hx, n.cy - n.hy + up, n.cz + n.hz + 0.45, f);
                int x = (int) Math.floor(v.px + f[0]), y = (int) Math.floor(v.py + f[1]), z = (int) Math.floor(v.pz + f[2]);
                if (b.world.isChunkLoaded(x >> 4, z >> 4) && !b.world.getBlockAt(x, y, z).isPassable()) return true;
            }
        }
        return false;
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
        long t0 = System.nanoTime();
        try {
            received(p, data);
        } finally {
            busyNanos += System.nanoTime() - t0;
        }
    }

    private void received(Player p, byte[] data) {
        long id = pid(p);
        players.put(id, p);
        boolean knew = server.saidHello(id);
        server.receive(id, data, now());
        if (!knew && server.saidHello(id)) {             // a fresh client: tell it every car it already sees
            for (int car : tracked.getOrDefault(id, Set.of())) {
                watch(id, cars.get(car));
            }
            rules.hello(p);
        }
    }

    /** Test hooks: every car this player's client holds is sent to it again (REMOVE, then ADD and its seats). */
    void rewatch(Player p) {
        long id = pid(p);
        for (int car : List.copyOf(tracked.getOrDefault(id, Set.of()))) {
            Body b = cars.get(car);
            if (b != null && b.watchers.remove(id)) {
                server.unwatch(id, b.id);
            }
            if (b != null && server.saidHello(id)) {
                watch(id, b);
            }
        }
    }

    private void watch(long player, Body b) {
        if (b == null || !b.watchers.add(player)) {
            return;
        }
        CarServer.Car c = server.car(b.id);
        boolean drives = c != null && c.driver == player;
        server.watch(player, b.id);
        Player p = players.get(player);
        for (int i = 0; p != null && i < b.riders.length; i++) {
            if (b.riders[i] != null) {
                send(p, CarCodec.seat(b.id, i, b.riders[i].getEntityId()));
            }
        }
        if (drives) {
            // Its client takes S_DRIVE only for a car it knows: the wheel went to it before this (a car placed far away
            // and the driver seated at once, before Paper tracked it for them), so it is handed over again, after the
            // car and its seats as on any way in (racing's e2e 2026-12-23: seated, no wheel).
            server.redrive(b.id, now());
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
        if (rides(b, e.getPlayer())) {
            // Never for one of its own riders: Paper untracks and tracks again around a long teleport or a view
            // distance edge, and the S_REMOVE would take the driver's wheel (and a rider's seat) on their client while
            // the server keeps them seated. They keep the car until they are out of it (onDismount).
            return;
        }
        if (b.watchers.remove(id)) {
            server.unwatch(id, b.id);
        }
    }

    private static boolean rides(Body b, Player p) {
        for (Player r : b.riders) {
            if (r == p) {
                return true;
            }
        }
        return false;
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        if (!on) {
            return;
        }
        long id = pid(e.getPlayer());
        eject(e.getPlayer());                            // (the dismount handler frees the seat and the wheel)
        server.quit(id, now());
        for (Body b : cars.values()) {
            b.watchers.remove(id);
        }
        tracked.remove(id);
        players.remove(id);
        exits.remove(e.getPlayer().getUniqueId());
        once.forget(e.getPlayer().getUniqueId());
    }

    /** Tests only: who simulates the car now (the net layer's mode, by name). */
    String mode(Body b) {
        CarServer.Car c = server.car(b.id);
        if (c == null) {
            return "NONE";
        }
        return switch (c.mode) {
            case CarServer.DRIVEN -> "DRIVEN";
            case CarServer.SILENT -> "SILENT";
            case CarServer.TAKEN -> "TAKEN";
            case CarServer.FREE -> "FREE";
            case CarServer.ASLEEP -> "ASLEEP";
            case CarServer.TOWED -> "TOWED";
            case CarServer.JOINT -> "JOINT";
            default -> String.valueOf(c.mode);
        };
    }

    /** Tests only: every right-click on an entity that reaches the server, before anyone may cancel it (did a click arrive?). */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onAnyClick(PlayerInteractEntityEvent e) {
        if (!plugin.testHooks().active()) {
            return;
        }
        Body b = byEntity.get(e.getRightClicked().getEntityId());
        // where the clicker's look meets the car's body as the server holds it now, along the body from its middle
        // (blocks, + towards the nose; -99: the look misses the body), and the car's speed
        Click at = b == null ? null : clicked(b, e.getPlayer());
        double along = at == null ? -99 : at.point()[2] - b.spec.comZ - PhysCar.bodySpec(b.spec).cz;
        plugin.testHooks().log("SMPCAR", Map.of("event", "entity-click", "player", e.getPlayer().getName(), "entity", e.getRightClicked().getType().name(),
                "car", b == null ? -1 : b.id, "hand", String.valueOf(e.getHand()), "sneaking", e.getPlayer().isSneaking(), "at", e instanceof org.bukkit.event.player.PlayerInteractAtEntityEvent,
                "along", along, "speed", b == null ? 0.0 : b.at.speed()));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onClickCancelled(PlayerInteractEntityEvent e) {
        if (plugin.testHooks().active() && e.isCancelled() && byEntity.containsKey(e.getRightClicked().getEntityId()) && !handled.remove(e.getPlayer().getUniqueId())) {
            plugin.testHooks().log("SMPCAR", Map.of("event", "entity-click-cancelled-elsewhere", "player", e.getPlayer().getName()));
        }
    }

    /** (tests: clicks CarNet itself took; the rest that end cancelled were cancelled by someone else) */
    private final Set<UUID> handled = new HashSet<>();

    @EventHandler(ignoreCancelled = true)
    public void onClick(PlayerInteractEntityEvent e) {
        Body b = on ? byEntity.get(e.getRightClicked().getEntityId()) : null;
        if (b == null || e.getHand() != org.bukkit.inventory.EquipmentSlot.HAND) {
            return;
        }
        e.setCancelled(true);
        Player p = e.getPlayer();
        if (plugin.testHooks().active()) {
            handled.add(p.getUniqueId());
        }
        if (ridden(p) == b) {
            return;                                      // (their own car's boxes are hidden from riders: see boxes())
        }
        if (!once.first(p.getUniqueId(), 1, Bukkit.getCurrentTick())) {
            return;                                      // (this press already came as the client's pick: C_PICK)
        }
        if (rules.click(b, p, null)) {
            return;
        }
        if (ridden(p) != null) {
            return;                                      // (seat changes: the car menu, C_ENTER)
        }
        // the seat by where the car was clicked (core/CarSeats): a door takes its seat, anywhere else the wheel if free;
        // the server's own ray from the player's eye, in this click's tick, against the car's box: the click-position
        // event (PlayerInteractAtEntityEvent) was used first, and in the e2e run of 2026-12-22 the server had no
        // position for a click on these Interaction boxes (B got the first free seat instead of the rear door's). Why
        // it didn't arrive wasn't pinned down; the ray needs nothing from the client and it hits the car, not a box
        seatBy(b, p, clicked(b, p), fun.cuzzilla.smp.polish.core.CarPicks.SEAT_RANGE);
    }

    /** The name every click box of car {@code id} carries (the driving client reads the id from it). */
    static final String BOX_NAME = "smp-car ";
    /** One car click per player and button per tick (an Interaction click and a C_PICK of one press count once). */
    private final fun.cuzzilla.smp.polish.core.CarPicks.Once once = new fun.cuzzilla.smp.polish.core.CarPicks.Once();

    /** The first car attack of this player in this tick (the survival layer's punch asks: a pick and a box hit count once). */
    boolean firstAttack(Player p) {
        return once.first(p.getUniqueId(), 0, Bukkit.getCurrentTick());
    }

    /** Tests only: the picks this server judged since the last ask (the car-picks test hook). */
    private final List<Map<String, Object>> pickLog = new ArrayList<>();

    /**
     * A player's client picked a car as it draws it (C_PICK; docs/CARS-PLAN.md § Driving client, "Clicking a car that
     * drives past"; the netcode passed it on for a car this player watches, at most one per 50 ms). The point (car
     * frame about the centre of mass) must lie in the car's pick box and within reach of the eye at the pose the server
     * holds now (core/CarPicks); then the click does what a click on the car's boxes does, the seat by the claimed point.
     */
    void picked(Player p, Body b, int button, double x, double y, double z) {
        if (p == null || b == null || !p.isOnline() || p.isDead() || p.getGameMode() == org.bukkit.GameMode.SPECTATOR || p.getWorld() != b.world) {
            return;
        }
        boolean use = (button & Net.PICK_USE) != 0;
        CarView v = b.at;
        double[] lo = new double[3], hi = new double[3], pt = {x, y, z}, w = new double[3];
        fun.cuzzilla.smp.cars.net.CarPick.box(PhysCar.bodySpec(b.spec), lo, hi);
        fun.cuzzilla.smp.cars.net.CarPick.world(x, y, z, v.px, v.py, v.pz, v.qx, v.qy, v.qz, v.qw, w);
        Location eye = p.getEyeLocation();
        var range = p.getAttribute(org.bukkit.attribute.Attribute.ENTITY_INTERACTION_RANGE);
        double reach = range == null ? 3 : range.getValue();
        double speed = Math.max(v.speed(), b.recent.max());     // (the picture may be half a second old: run 8's braking car)
        var verdict = (button & Net.PICK_OFF_HAND) != 0 ? null      // (vanilla's click on a car is the main hand's: the boxes ignore the off hand too)
                : fun.cuzzilla.smp.polish.core.CarPicks.judge(lo, hi, pt, w, new double[] {eye.getX(), eye.getY(), eye.getZ()}, reach, speed, p.getPing());
        boolean own = ridden(p) == b;
        boolean first = verdict == fun.cuzzilla.smp.polish.core.CarPicks.Verdict.OK && !own && once.first(p.getUniqueId(), use ? 1 : 0, Bukkit.getCurrentTick());
        if (plugin.testHooks().active()) {
            double d = Math.sqrt((w[0] - eye.getX()) * (w[0] - eye.getX()) + (w[1] - eye.getY()) * (w[1] - eye.getY()) + (w[2] - eye.getZ()) * (w[2] - eye.getZ()));
            Map<String, Object> m = new HashMap<>();
            m.put("player", p.getName());
            m.put("car", b.id);
            m.put("use", use);
            m.put("verdict", verdict == null ? "OFF_HAND" : verdict.name());
            m.put("own", own);
            m.put("first", first);
            m.put("distance", d);
            m.put("reach", fun.cuzzilla.smp.polish.core.CarPicks.reach(reach, speed, p.getPing()));
            m.put("speed", speed);
            m.put("ping", p.getPing());
            m.put("point", List.of(x, y, z));
            m.put("along", z - PhysCar.bodySpec(b.spec).cz);
            m.put("tick", Bukkit.getCurrentTick());
            pickLog.add(m);
            plugin.testHooks().log("SMPCAR", Map.of("event", "pick", "player", p.getName(), "car", b.id, "use", use, "verdict", m.get("verdict"),
                    "first", first, "along", m.get("along"), "speed", speed, "distance", d));
        }
        if (!first) {
            return;
        }
        if (!use) {
            rules.punched(b, p);
            return;
        }
        if (rules.click(b, p, pt)) {
            return;
        }
        if (ridden(p) != null) {
            return;                                      // (seat changes: the car menu, C_ENTER)
        }
        seatBy(b, p, new Click(new double[] {x + b.spec.comX, y + b.spec.comY, z + b.spec.comZ}, fun.cuzzilla.smp.polish.core.CarSeats.face(pt, lo, hi)),
                fun.cuzzilla.smp.polish.core.CarPicks.seatRange(speed, p.getPing()));
    }

    /** The seat by where the click met the car (null: the look missed it), or the line that every seat is taken. */
    private void seatBy(Body b, Player p, Click at, double range) {
        boolean[] taken = new boolean[b.riders.length];
        for (int i = 0; i < taken.length; i++) {
            taken[i] = b.riders[i] != null;
        }
        int seat = fun.cuzzilla.smp.polish.core.CarSeats.choose(b.seatAt, b.normal, taken, at == null ? null : at.point(), at == null ? null : at.face());
        if (seat < 0) {
            rules.full(b, p);
            return;
        }
        enter(p, b, seat, range);
    }

    /** Anyone may take any free seat; the driver's first. */
    /**
     * Where the player's look meets the car's box, in the model's frame (left, up, forward from its origin, as
     * seatAt); null = the look misses it (a click from an odd angle: then the first free seat).
     */
    /** Where the look met the car: the point (model frame, as seatAt) and the face of the box it is on. */
    record Click(double[] point, fun.cuzzilla.smp.polish.core.CarSeats.Face face) {
    }

    Click clicked(Body b, Player p) {
        CarView v = b.at;
        var n = PhysCar.bodySpec(b.spec);
        Location eye = p.getEyeLocation();
        org.bukkit.util.Vector d = eye.getDirection();
        double[] o = new double[3], r = new double[3];
        M.unrotate(v.qx, v.qy, v.qz, v.qw, eye.getX() - v.px, eye.getY() - v.py, eye.getZ() - v.pz, o);
        M.unrotate(v.qx, v.qy, v.qz, v.qw, d.getX(), d.getY(), d.getZ(), r);
        double[] lo = new double[3], hi = new double[3];
        fun.cuzzilla.smp.cars.net.CarPick.box(n, lo, hi);                // (the same box a client's pick is judged against)
        double t = fun.cuzzilla.smp.polish.core.GunMath.rayBox(o[0], o[1], o[2], r[0], r[1], r[2], lo[0], lo[1], lo[2], hi[0], hi[1], hi[2]);
        if (t < 0) {
            return null;
        }
        double[] hit = {o[0] + r[0] * t, o[1] + r[1] * t, o[2] + r[2] * t};
        return new Click(new double[] {hit[0] + b.spec.comX, hit[1] + b.spec.comY, hit[2] + b.spec.comZ},
                fun.cuzzilla.smp.polish.core.CarSeats.face(hit, lo, hi));
    }

    /** Vanilla puts someone who gets out on top of the car: put them beside the door instead (see exitSpot). */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDismountTo(org.bukkit.event.player.PlayerTeleportEvent e) {
        if (e.getCause() != org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.DISMOUNT) {
            return;
        }
        Location to = exits.remove(e.getPlayer().getUniqueId());
        if (to != null) {
            e.setTo(to);
        }
    }

    /**
     * Where someone leaving place {@code seat} of the car stands (supervisor ruling 2026-12-22, core/CarExit): beside
     * that seat's door, then the other side, behind, in front, the nearest free spot; null = vanilla's spot. The trunk
     * place gets out behind the car first.
     */
    Location exitSpot(Body b, int seat, Player p) {
        CarView v = b.at;
        double[] s = new double[3];
        double[] sa = b.seatAt[seat];
        M.rotate(v.qx, v.qy, v.qz, v.qw, sa[0] - b.spec.comX, sa[1] - b.spec.comY, sa[2] - b.spec.comZ, s);
        boolean trunk = seat == b.trunk();
        int side = trunk ? 0 : sa[0] >= 0 ? 1 : -1;                                  // (+x: the car's left, the driver's side)
        CarExit.Car car = exitBox(b);
        float yaw = (float) car.yaw();
        double[] at = CarExit.place(new BlocksAround(b.world), car, v.px + s[0], v.pz + s[2], side);
        return at == null ? null : new Location(b.world, at[0], at[1], at[2], yaw, p.getLocation().getPitch());
    }

    /**
     * Set the car back on its wheels where it is (the "right the car" action): {@code upright} gives the pose (a
     * spawned state: on its springs, at rest); everything else of the car's state (fuel, wear, flats, scales) stays.
     * Parked at once. Everyone sees it jump upright.
     */
    void right(Body b, fun.cuzzilla.smp.cars.physics.CarState upright) {
        var s = b.sim.state();
        System.arraycopy(upright.compression, 0, s.compression, 0, Math.min(s.compression.length, upright.compression.length));
        java.util.Arrays.fill(s.spin, 0);
        s.running = false;
        s.occupied = false;
        s.parked = true;
        s.offWheels = 0;                                 // (on its wheels now: asleep it would keep the old answer)
        CarView v = new CarView();
        v.px = upright.px;
        v.py = upright.py;
        v.pz = upright.pz;
        v.qx = upright.qx;
        v.qy = upright.qy;
        v.qz = upright.qz;
        v.qw = upright.qw;
        server.teleport(b.id, v, now());                 // (zero motion: at rest, it sleeps)
    }

    /**
     * Put a car on a pose the server chose (the racing server's "reset to track", docs/RACING-PLAN.md § Needs 3):
     * {@code pose} gives where (a spawned state: on its springs, at rest); the car stops dead there, the wheels stop
     * turning, a forward gear, no creep; everything else stays (its driver, the engine running, its modifiers). Only the existing correction
     * path: CarServer.teleport (a correction to the driver, a jump for everyone else; NetSimPlaceTest: one correction on
     * the driver's screen, no rate hold, the watchers see one jump).
     */
    void place(Body b, fun.cuzzilla.smp.cars.physics.CarState pose) {
        fun.cuzzilla.smp.polish.core.race.ResetPoses.stand(b.sim.state(), pose);
        CarView v = new CarView();
        v.px = pose.px;
        v.py = pose.py;
        v.pz = pose.pz;
        v.qx = pose.qx;
        v.qy = pose.qy;
        v.qz = pose.qz;
        v.qw = pose.qw;
        server.teleport(b.id, v, now());                 // (zero motion: stopped dead where it is put)
    }

    /** The car's box seen from above and its floor height, as CarExit takes it. */
    CarExit.Car exitBox(Body b) {
        CarView v = b.at;
        var n = PhysCar.bodySpec(b.spec);
        double[] c = new double[3], g = new double[3];
        M.rotate(v.qx, v.qy, v.qz, v.qw, n.cx, 0, n.cz, c);                        // the box's centre, from the centre of mass
        M.rotate(v.qx, v.qy, v.qz, v.qw, b.spec.comX, b.spec.comY + b.spec.originHeight, b.spec.comZ, g);   // centre of mass above the ground
        return new CarExit.Car(v.px + c[0], v.pz + c[2], Seat.yawDegrees(v), n.hx, n.hz, v.py - g[1]);
    }

    /** The blocks around a car, for CarExit: chunks that aren't loaded count as walls. */
    private record BlocksAround(World w) implements CarExit.Terrain {
        private static final java.util.Set<Material> HARM_IN = java.util.EnumSet.of(Material.FIRE, Material.SOUL_FIRE, Material.COBWEB,
                Material.SWEET_BERRY_BUSH, Material.WITHER_ROSE, Material.POWDER_SNOW, Material.END_PORTAL, Material.NETHER_PORTAL);
        private static final java.util.Set<Material> HARM_ON = java.util.EnumSet.of(Material.MAGMA_BLOCK, Material.CAMPFIRE,
                Material.SOUL_CAMPFIRE, Material.CACTUS, Material.POINTED_DRIPSTONE);

        private org.bukkit.block.Block at(int x, int y, int z) {
            return y < w.getMinHeight() || y >= w.getMaxHeight() || !w.isChunkLoaded(x >> 4, z >> 4) ? null : w.getBlockAt(x, y, z);
        }

        @Override
        public double top(int x, int y, int z) {
            var b = at(x, y, z);
            if (b == null) {
                return Double.NaN;
            }
            double top = Double.NaN;
            for (var box : b.getCollisionShape().getBoundingBoxes()) {
                top = Double.isNaN(top) ? box.getMaxY() : Math.max(top, box.getMaxY());
            }
            return top;
        }

        @Override
        public boolean free(int x, int y, int z) {
            var b = at(x, y, z);
            return b != null && b.getCollisionShape().getBoundingBoxes().isEmpty() && !b.isLiquid() && !HARM_IN.contains(b.getType());
        }

        @Override
        public boolean harmful(int x, int y, int z) {
            var b = at(x, y, z);
            return b == null || HARM_ON.contains(b.getType());
        }
    }

    void enter(Player p, Body b, int seat) {
        enter(p, b, seat, fun.cuzzilla.smp.polish.core.CarPicks.SEAT_RANGE);
    }

    /** As enter, with the car's centre at most {@code range} blocks from the feet (a pick: CarPicks.seatRange). */
    void enter(Player p, Body b, int seat, double range) {
        boolean change = b != null && ridden(p) == b && seat != 255;    // from one seat of the car to another
        if (change) {
            int from = -1;
            boolean[] taken = new boolean[b.riders.length];
            for (int i = 0; i < taken.length; i++) {
                taken[i] = b.riders[i] != null;
                if (b.riders[i] == p) {
                    from = i;
                }
            }
            switch (fun.cuzzilla.smp.polish.core.CarSeats.change(from, seat, b.normal, b.trunk(), taken)) {
                case TAKEN -> {
                    rules.seatTaken(b, p);
                    return;
                }
                case REFUSED -> {
                    return;                              // (the trunk place: in or out only by getting out)
                }
                case MOVE -> { }
            }
        }
        if (b == null || p.isInsideVehicle() && !change || p.getWorld() != b.world
                || p.getLocation().distanceSquared(new Location(b.world, b.at.px, b.at.py, b.at.pz)) > range * range) {
            return;
        }
        int take = -1;
        for (int i = 0; i < b.normal; i++) {               // (never the trunk place: see enterTrunk)
            if (b.riders[i] == null && (seat == 255 || seat == i)) {
                take = i;
                break;
            }
        }
        if (take < 0 || !rules.mayEnter(b, p)) {
            return;
        }
        if (change) {
            changingSeat.add(p.getUniqueId());
            boolean out;
            try {
                out = p.leaveVehicle();
            } finally {
                changingSeat.remove(p.getUniqueId());
            }
            if (!out) {
                return;
            }
        }
        if (!cars.containsKey(b.id) || !b.seats[take].addPassenger(p)) {
            return;
        }
        long id = pid(p);
        players.put(id, p);
        b.riders[take] = p;
        boxes(b, p, false);
        seatChanged(b, take, p.getEntityId());
        rules.seat(b, take, p, true);
        if (take == 0) {
            server.setDriver(b.id, id, now());
        } else {
            server.wake(b.id, now());
        }
    }

    /** The trunk place (the saloons' joke seat): only from the trunk menu, for anyone, when it is free. */
    boolean enterTrunk(Player p, Body b) {
        int t = b == null ? -1 : b.trunk();
        if (t < 0 || b.riders[t] != null || p.isInsideVehicle() || p.getWorld() != b.world
                || p.getLocation().distanceSquared(new Location(b.world, b.at.px, b.at.py, b.at.pz)) > 6 * 6
                || !cars.containsKey(b.id) || !b.seats[t].addPassenger(p)) {
            return false;
        }
        long id = pid(p);
        players.put(id, p);
        b.riders[t] = p;
        boxes(b, p, false);
        seatChanged(b, t, p.getEntityId());
        rules.seat(b, t, p, true);
        server.wake(b.id, now());
        return true;
    }

    /**
     * The car's click boxes, for one of its riders: hidden while they sit in it, so their right-click on their own car
     * is a right-click in the air (food, a passenger's gun or frag; the driver's weapons are refused with a line). Only
     * the boxes: the root display and the seats stay tracked (onUntrack acts on the root alone). Shown again on every
     * way out: each of them (getting out, a seat change, the car removed, a quit) passes onDismount.
     */
    private void boxes(Body b, Player p, boolean show) {
        for (Entity box : b.boxes) {
            if (box == null) continue;
            if (show) p.showEntity(plugin, box);
            else p.hideEntity(plugin, box);
        }
    }

    private void seatChanged(Body b, int seat, int playerEntity) {
        byte[] m = CarCodec.seat(b.id, seat, playerEntity);
        for (long w : b.watchers) {
            Player to = players.get(w);
            if (to != null) {
                send(to, m);
            }
        }
    }

    /** Players getting out right now → where they stand (vanilla's dismount teleport is pointed there, see onDismountTo). */
    private final Map<UUID, Location> exits = new HashMap<>();
    /** Players moving from one seat of a car to another: their dismount places nobody. */
    private final Set<UUID> changingSeat = new HashSet<>();

    /**
     * Someone who dies in a car is out of it at once. Vanilla keeps a dead player on what they rode until the body is
     * gone, a second later: a dead driver held the wheel that long, and at 15 m/s the car was 17 blocks on before it
     * began to brake (e2e 2026-12-23). After everyone else's say (the grave is made where they died).
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDeath(org.bukkit.event.entity.PlayerDeathEvent e) {
        if (on && ridden(e.getPlayer()) != null) {
            if (plugin.testHooks().active()) plugin.testHooks().log("SMPCAR", Map.of("event", "rider-death",
                    "player", e.getPlayer().getName(), "tick", Bukkit.getCurrentTick()));
            eject(e.getPlayer());                        // (the dismount handler frees the seat and the wheel)
        }
    }

    /** Players the plugin itself is taking out of a seat (the car goes, they quit or died): never asked mayLeave. */
    private final java.util.Set<UUID> ejecting = new java.util.HashSet<>();

    /** Out of the car, whatever Rules.mayLeave would say (the plugin's own reasons). */
    void eject(Player p) {
        ejecting.add(p.getUniqueId());
        try {
            p.leaveVehicle();
        } finally {
            ejecting.remove(p.getUniqueId());
        }
    }

    /** Rules.mayLeave: a rider who may not get out yet stays in (asked before anything else sees the dismount). */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDismountAsk(EntityDismountEvent e) {
        Body b = on ? byEntity.get(e.getDismounted().getEntityId()) : null;
        if (b == null || !(e.getEntity() instanceof Player p) || p.isDead() || !p.isOnline() || !plugin.isEnabled()
                || changingSeat.contains(p.getUniqueId()) || ejecting.contains(p.getUniqueId())) {
            return;
        }
        for (int i = 0; i < b.riders.length; i++) {
            if (b.riders[i] == p && !rules.mayLeave(b, i, p)) {
                e.setCancelled(true);
                return;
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
                if (!changingSeat.contains(p.getUniqueId()) && !p.isDead()) {      // (the dead are put nowhere)
                    Location to = exitSpot(b, i, p);
                    if (to != null) {
                        exits.put(p.getUniqueId(), to);
                        UUID id = p.getUniqueId();
                        if (plugin.isEnabled()) Bukkit.getScheduler().runTask(plugin, () -> {   // (stopping: the teleport only)    // (a way out that doesn't teleport: next tick)
                            Location left = exits.remove(id);
                            Player q = Bukkit.getPlayer(id);
                            if (left != null && q != null && !q.isDead() && !q.isInsideVehicle()) {
                                q.teleport(left);
                            }
                        });
                    }
                }
                b.riders[i] = null;
                boxes(b, p, true);
                seatChanged(b, i, 0);
                rules.seat(b, i, p, false);
                if (i == 0 && cars.containsKey(b.id)) {
                    server.setDriver(b.id, 0, now());    // the car rolls on by itself from here
                }
                long id = pid(p);
                if (!changingSeat.contains(p.getUniqueId()) && !tracked.getOrDefault(id, Set.of()).contains(b.id)
                        && b.watchers.remove(id)) {
                    server.unwatch(id, b.id);            // kept while they rode it (onUntrack): Paper no longer shows it them
                }
            }
        }
    }
}
