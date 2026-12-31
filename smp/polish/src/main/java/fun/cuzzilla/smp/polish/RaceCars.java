package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.cars.physics.Pull;
import fun.cuzzilla.smp.polish.core.race.RaceCarPolicy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiConsumer;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;

/**
 * The racing server's car rules (docs/RACING-PLAN.md § Needs 2, § Race cars). Set on CarNet in the plugin's onEnable,
 * before any car can exist, so CarNet's placeholder rules (which hurt players on foot by speed) never govern a car
 * here. Race cars belong to the plugin: one driver each (the player it was spawned for), no passengers, nobody else's
 * car, no damage to anyone; a stuck or fallen car asks for a reset, the R menu opens the race car menu, a car that
 * leaves the session is forgotten. What a reset or the menu does is the race's business (Racing sets the handlers);
 * this class keeps the cars and answers CarNet, and every answer is safe for a car that isn't a race car (none should
 * exist: an op's test car, a car with no session) and for a player with no session.
 */
final class RaceCars implements CarNet.Rules {
    /** Why a car asks to be put back on the track. */
    enum Reset { STUCK, VOID }

    private final SmpPolish plugin;
    private final CarNet net;
    private final Map<CarNet.Body, UUID> driverOf = new HashMap<>();
    /** Handlers (Racing): a car wants a reset; its driver opened the menu; its driver got out. */
    BiConsumer<CarNet.Body, Reset> onReset = (b, r) -> { };
    java.util.function.Predicate<CarNet.Body> free = b -> true;       // not held (RaceGame)
    BiConsumer<CarNet.Body, Player> onMenu = (b, p) -> { };
    BiConsumer<CarNet.Body, Player> onLeft = (b, p) -> { };
    /** Its driver took the wheel of a race car (each time: also after a placement re-seats them). */
    BiConsumer<CarNet.Body, Player> onSeated = (b, p) -> { };
    /** Racing: the server's pose of a race car (CarNet's read-only feed; never keep {@code at}, it is reused). */
    BiConsumer<CarNet.Body, fun.cuzzilla.smp.cars.net.CarView> onMoved = (b, at) -> { };
    /** Racing: two race cars touched (the stuck rule waits 1 s after any contact). */
    BiConsumer<CarNet.Body, CarNet.Body> onContact = (a, b) -> { };
    /** Racing: is this driver in a race that is still running (leaving now = retiring, so it asks first)? */
    java.util.function.Predicate<Player> racing = p -> false;
    /** Sneak twice (two PRESSES, core.race.LeaveAsk) within 2 s to leave a running race. */
    private final fun.cuzzilla.smp.polish.core.race.LeaveAsk asked = new fun.cuzzilla.smp.polish.core.race.LeaveAsk();
    private final List<String> log = new ArrayList<>();          // tests: what the rules heard

    RaceCars(SmpPolish plugin, CarNet net) {
        this.plugin = plugin;
        this.net = net;
        net.rules(this);
        plugin.testHooks().state("race-cars", a -> {
            String[] v = (a == null ? "" : a).trim().split("\\s+");
            if (v.length == 3 && v[0].equals("probe")) return probe(v[1], Integer.parseInt(v[2]));
            Map<String, Object> cars = new LinkedHashMap<>();
            for (var e : driverOf.entrySet()) {
                Player d = plugin.getServer().getPlayer(e.getValue());
                cars.put(Integer.toString(e.getKey().id), d == null ? e.getValue().toString() : d.getName());
            }
            return Map.of("rules", net.rules() == this ? "race" : net.rules().getClass().getSimpleName(),
                    "cars", cars, "log", List.copyOf(log));
        });
        // "race-spawn <player> <model>": a race car 6 blocks in front of them, them in it (the menus come in G4)
        plugin.testHooks().state("race-spawn", a -> {
            String[] v = (a == null ? "" : a).trim().split("\\s+");
            Player p = v.length == 2 ? plugin.getServer().getPlayerExact(v[0]) : null;
            if (p == null) return Map.of("error", "race-spawn <player> <model>");
            var at = p.getLocation().add(p.getLocation().getDirection().setY(0).normalize().multiply(6));
            CarNet.Body b = spawn(p, v[1], p.getWorld(), at.getX(), at.getY(), at.getZ(), p.getLocation().getYaw());
            if (b == null) return Map.of("error", "no such model here: " + v[1]);
            var st = b.sim.state();
            return Map.of("car", b.id, "running", st.running, "fuel", st.fuel, "seated", p.isInsideVehicle());
        });
    }

    /**
     * Tests: every rule CarNet can call, on a car that is not a race car (car-spawn's) and a player with no session:
     * nothing may throw, nobody may be seated, nobody hurt.
     */
    private Map<String, Object> probe(String name, int carId) {
        Player p = plugin.getServer().getPlayerExact(name);
        CarNet.Body b = null;
        for (CarNet.Body x : net.bodies()) if (x.id == carId) b = x;
        if (p == null || b == null) return Map.of("error", "no such player or car");
        double health = p.getHealth();
        boolean clickAll = click(b, p, null);
        seat(b, 1, p, true);
        seat(b, 0, p, true);
        seat(b, 0, p, false);
        crash(b, b, 5, 5);
        ram(b, p, null, new Vector(20, 0, 0));
        ram(b, p, p, new Vector(20, 0, 0));
        stuck(b, 45);
        voided(b);
        menu(b, p);
        impact(b, 10, new Vector(0, 1, 0));
        horn(b);
        return Map.of("clickWasAll", clickAll, "seated", p.isInsideVehicle(), "hurt", p.getHealth() < health,
                "raceCar", isRaceCar(b));
    }

    /**
     * A race car for this driver at a pose (the grid slot, the time trial's start, a reset after it was removed): the
     * model's geometry and seats with the race spec (no fuel use, no tyre wear: core.race.RaceSpec), not saved with
     * the world, the engine already running (no cranking at GO), the driver put in the driver's seat. Null when the
     * model is unknown here.
     */
    CarNet.Body spawn(Player driver, String model, org.bukkit.World w, double x, double y, double z, float yaw) {
        return spawn(driver, model, w, x, y, z, yaw, false);
    }

    /** {@code drift}: with the drift handling on top (core.race.DriftSpec, tuned by race.tuning.drift; docs/DRIFT-PLAN.md). Needs a client that knows it. */
    CarNet.Body spawn(Player driver, String model, org.bukkit.World w, double x, double y, double z, float yaw, boolean drift) {
        if (models == null) models = CarModels.load(CarModels.file(), new CarParts(plugin).section("cars.models"), plugin.getLogger());
        CarModels.Model m = models.all.get(model);
        if (m == null) return null;
        var spec = drift ? fun.cuzzilla.smp.polish.core.race.DriftSpec.of(m.spec(), driftTuning())
                : tuning().on(fun.cuzzilla.smp.polish.core.race.RaceSpec.of(m.spec(), pull()));
        var s = fun.cuzzilla.smp.cars.physics.CarState.spawn(spec, new fun.cuzzilla.smp.cars.physics.Vec3(x, y, z), yaw, spec.fuelCapacity);
        s.running = true;
        // (cars that drift never touch: nobody can spoil another's slide, and a slide is worth the same with others there as alone)
        CarNet.Body b = drift ? net.spawnApart(w, s, spec, m.id(), 0, m.fit().seats()) : net.spawn(w, s, spec, m.id(), 0, m.fit().seats());
        claim(b, driver);
        net.enter(driver, b, 0);
        note("spawn " + b.id + " " + model + " " + driver.getName());
        return b;
    }

    /** The drift values of the config as they are now: a new car after a reload has the new ones. */
    fun.cuzzilla.smp.polish.core.race.DriftTuning driftTuning() {
        var c = plugin.settings().merged();
        return fun.cuzzilla.smp.polish.core.race.DriftTuning.read(k -> c.get("race.tuning.drift." + k), plugin.getLogger()::warning);
    }

    /** The race cars' values and the slipstream's, as they are in the config now. */
    fun.cuzzilla.smp.polish.core.race.RaceTuning tuning() {
        var c = plugin.settings().merged();
        return fun.cuzzilla.smp.polish.core.race.RaceTuning.read(k -> c.get("race.tuning." + k), plugin.getLogger()::warning);
    }

    /** How strongly race cars accelerate: race.acceleration. */
    Pull pull() {
        return Pull.of(plugin.settings().merged().getString("race.acceleration"), Pull.CALM);
    }

    /** The car models (the geometry file), loaded on the first race car. */
    private CarModels models;

    /** A model by id (null: not on this server). */
    CarModels.Model model(String id) {
        if (models == null) models = CarModels.load(CarModels.file(), new CarParts(plugin).section("cars.models"), plugin.getLogger());
        return id == null ? null : models.all.get(id);
    }

    /** A race car the plugin spawned for this driver. */
    void claim(CarNet.Body car, Player driver) {
        driverOf.put(car, driver.getUniqueId());
    }

    boolean isRaceCar(CarNet.Body car) {
        return car != null && driverOf.containsKey(car);
    }

    /** Whether this player is the one the car was spawned for (false for anything else, nulls included). */
    private boolean yours(CarNet.Body car, Player who) {
        return car != null && who != null && who.getUniqueId().equals(driverOf.get(car));
    }

    /** The race car spawned for this player, or null. */
    CarNet.Body carOf(Player p) {
        for (var e : driverOf.entrySet()) if (e.getValue().equals(p.getUniqueId())) return e.getKey();
        return null;
    }

    /** Takes the car out of the world for good (session over, the driver left). */
    void remove(CarNet.Body car) {
        if (car != null && driverOf.remove(car) != null) net.remove(car);
    }

    private void note(String what) {
        if (plugin.testHooks().active()) log.add(what);
    }

    // ------------------------------------------------------------------ CarNet.Rules

    @Override
    public boolean click(CarNet.Body car, Player who, double[] at) {
        if (car == null || who == null) return true;
        boolean seated = false;
        for (Player r : car.riders) if (r == who) seated = true;
        switch (RaceCarPolicy.click(isRaceCar(car), yours(car, who), seated)) {
            case ENTER_DRIVER -> net.enter(who, car, 0);
            case NOT_YOURS -> plugin.messenger().send(who, "race-car-not-yours", Messenger.Channel.ACTIONBAR);
            case NOTHING -> note("click refused " + who.getName());
        }
        return true;                                    // CarNet never seats anyone on its own here
    }

    @Override
    public void seat(CarNet.Body car, int seat, Player who, boolean in) {
        if (car == null || who == null) return;
        note((in ? "in " : "out ") + who.getName() + " " + seat);
        if (in && !RaceCarPolicy.allowedSeat(yours(car, who), seat)) {
            net.eject(who);                             // (only through click: this is the backstop)
            return;
        }
        if (!in && seat == 0 && isRaceCar(car)) onLeft.accept(car, who);
        if (in && seat == 0 && isRaceCar(car)) onSeated.accept(car, who);
    }

    /**
     * Their client took a right-click with the race menu (or the restart item) in hand as a shift down: they change gear
     * by hand and roll (GEARBOX-PLAN.md § Controls). Said once, at that moment, with the way that does work. Only if it
     * fits what is known here; anything else is ignored without a word.
     */
    @Override
    public void note(Player who, int reason) {
        if (reason != fun.cuzzilla.smp.cars.net.Net.NOTE_WHEEL_CLICK || who == null) return;
        CarNet.Body b = net.ridden(who);
        if (b == null || !isRaceCar(b) || !yours(b, who) || !CarNet.byHand(b)) return;
        plugin.hints().offer(who, "race-menu-rolling");
    }

    @Override
    public void crash(CarNet.Body a, CarNet.Body b, double impulse, double closing) {
        // contact is on (owner 12-23): the physics did it all; nothing breaks, nobody is hurt
        if (isRaceCar(a) || isRaceCar(b)) onContact.accept(a, b);
        onHit.accept(a, closing);
        onHit.accept(b, closing);
    }

    /** A race car hit blocks or another car, and how hard (m/s): the drift points lose their combo. */
    java.util.function.BiConsumer<CarNet.Body, Double> onHit = (car, closing) -> { };

    @Override
    public void impact(CarNet.Body car, double closing, Vector normal) {
        onHit.accept(car, closing);
    }

    @Override
    public void moved(CarNet.Body car, fun.cuzzilla.smp.cars.net.CarView at) {
        if (isRaceCar(car)) onMoved.accept(car, at);
    }

    @Override
    public void ram(CarNet.Body car, LivingEntity victim, Player driver, Vector velocity) {
        // race cars hurt nobody: never CarNet's placeholder damage
    }

    @Override
    public boolean free(CarNet.Body car) {
        return free.test(car);
    }

    @Override
    public void stuck(CarNet.Body car, double pitchDegrees) {
        if (!isRaceCar(car)) return;
        note("stuck " + car.id);
        onReset.accept(car, Reset.STUCK);
    }

    @Override
    public void voided(CarNet.Body car) {
        if (!isRaceCar(car)) return;
        note("void " + car.id);
        onReset.accept(car, Reset.VOID);
    }

    @Override
    public void menu(CarNet.Body car, Player who) {
        if (yours(car, who)) onMenu.accept(car, who);
    }

    /**
     * Shift out asks first during a running race (sneak again within 2 s: retire); always allowed otherwise (time
     * trial, the lobby, after the race). Phones and gamepads sneak the same way (the touch layout's sneak button).
     */
    @Override
    public boolean mayLeave(CarNet.Body car, int seat, Player who) {
        if (!isRaceCar(car) || who == null || !racing.test(who)) return true;
        switch (asked.attempt(who.getUniqueId(), plugin.clock().millis())) {
            case LEAVE -> {
                note("leave " + who.getName());
                return true;
            }
            case SAME_PRESS -> {
                return false;                                    // the key is still down: the same press, asked already
            }
            default -> {
                note("leave asked " + who.getName());
                plugin.messenger().send(who, "race-leave-ask", Messenger.Channel.ACTIONBAR);
                return false;
            }
        }
    }

    /** The client's sneak key went down or up (Racing's PlayerInputEvent): "sneak again" counts presses of it. */
    void input(Player p, boolean sneak) {
        asked.input(p.getUniqueId(), sneak);
    }

    void forget(Player p) {
        asked.forget(p.getUniqueId());
    }

    @Override
    public void shelved(CarNet.Body car) {
        if (car != null) driverOf.remove(car);          // its chunk went: a race car is never kept
    }
}
