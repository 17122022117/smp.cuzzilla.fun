package fun.cuzzilla.smp.polish.core.race;

import fun.cuzzilla.smp.cars.physics.CarGeometry;
import fun.cuzzilla.smp.cars.physics.CarSpec;
import fun.cuzzilla.smp.cars.physics.Pull;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A race car's physics: a copy of the model's spec that burns no fuel, wears no tyre (owner 2026-12-23) and is
 * {@link #SPEED} times faster (owner 2026-12-26: the fastest two at 130 km/h, the rest in proportion). The copy is what
 * the car is spawned with, so the driver's client simulates the same spec (its exact bytes come in the car's S_ADD, like
 * any car's: no client build). The model's spec is untouched: the cars on the smp drive as they always did.
 *
 * <p>Here and not in CarModifiers.topSpeedScale: the spec's top speed is also what the server's speed and teleport
 * checks allow (a scaled car would be corrected at its own top speed), the grid hold and its release own that scale
 * (RaceHold), it can't carry grip, brakes or steering, and records are kept per spec ({@link #layoutKey}).
 *
 * <p>The other factors keep the cars' character on tracks laid out for the old speeds (measured, docs/DECISIONS.md
 * § Race cars ×1.2).
 */
public final class RaceSpec {
    /** Top speed, on the road and off it. Reverse stays as it is. */
    public static final double SPEED = 1.2;
    /** Engine torque of a car without its own time below ({@link #TO_90}). */
    public static final double POWER = 1.2;
    /**
     * Seconds from a standstill to 90 % of the top speed: 1.2 × what each race car took while the governor still held them
     * (2026-12-27, the pack's geometry), so the last part of the way up is felt instead of a wall; the four-wheel drives, the van
     * and the truck a little less, so none takes over 1.2 × as long as on the smp (RaceCarsTest). The engine is solved for it.
     */
    private static final Map<String, Double> TO_90 = Map.ofEntries(Map.entry("quad", 5.90), Map.entry("cagouille", 6.20),
            Map.entry("crocodile", 6.05), Map.entry("prospector", 4.80), Map.entry("diplomat", 5.06), Map.entry("diplomat_estate", 5.15),
            Map.entry("hippo", 5.05), Map.entry("highwayman", 5.02), Map.entry("thunderclap", 3.31), Map.entry("vandal", 3.88),
            Map.entry("longhauler", 7.70));
    /** What lifting off at top speed costs a race car, air drag alone (blocks/s²); the smp's cars half of it (docs/GEARBOX-PLAN.md). */
    public static final double LIFT = 3.5;
    /**
     * The most tyre grip a race car gets, and the brakes with it (they brake at the tyres' limit); see {@link #grip}.
     * The least that keeps every corner of both circuits what it was built as (flat, a lift, a braking corner:
     * TrackRulesTest): 1.2 made a flat-out bend of Ridgeway a braking corner; the speed alone, five slow corners of three.
     */
    public static final double GRIP = 1.3;
    /** How fast the wheels turn: at speed a key tap swings a fast car further, so the wheel turns slower. */
    public static final double STEER = 0.7;

    /** Ends every layout key since race laps and time trial laps have boards of their own (2026-12-27): the mixed ones are archived. */
    static final String SPLIT = ":split";

    private RaceSpec() {
    }

    /** The finished race cars by their model's exact bytes: solving an engine runs the simulation some forty times. */
    private static final Map<java.nio.ByteBuffer, byte[]> DONE = new ConcurrentHashMap<>();

    /** At the strength the game starts with ({@link Pull#CALM}). */
    public static CarSpec of(CarSpec model) {
        return of(model, Pull.CALM);
    }

    /** With this strength of acceleration, whatever the smp's model has. */
    public static CarSpec of(CarSpec model, Pull pull) {
        CarSpec full = CarSpec.decode(DONE.computeIfAbsent(java.nio.ByteBuffer.wrap(model.encode()), k -> build(model).encode()));
        return pull.on(full, true);
    }

    private static CarSpec build(CarSpec model) {
        CarSpec s = Pull.FULL.on(CarSpec.decode(model.encode()), false);
        s.fuelIdle = 0;
        s.fuelPerBlock = 0;
        s.wearPerMeter = 0;
        s.wearPerSlipMeter = 0;
        s.topSpeed *= SPEED;
        s.offRoadTopSpeed *= SPEED;
        s.torqueScale *= POWER;
        if (s.box != null) {                                  // the same gears, each as much faster as the car
            s.finalDrive /= SPEED;
            s.box.lift = LIFT;
        }
        double grip = grip(model);
        s.mu *= grip;
        for (CarSpec.Wheel w : s.wheels) w.brakeNm *= grip;
        s.steerRate *= STEER;
        s.spinCatch = new CarSpec.SpinCatch();
        if (s.box != null) {
            Double seconds = TO_90.get(s.id);
            if (seconds != null) CarGeometry.calibrate(s, seconds);
            else s.balance();
        }
        return s;
    }

    /**
     * This car's grip factor, 1 to {@link #GRIP}: as much as it carries without tipping before its tyres slide (its
     * static stability, half the narrowest track over the centre of mass height, with the margin the physics' own roll
     * cap uses). The low cars get most or all of it; the off-roaders, the van and the truck none: with 1.2 the quad
     * and the truck went over in a handbrake turn (RaceCarsTest).
     */
    static double grip(CarSpec model) {
        int n = model.wheels.length;
        double halfTrack = Double.POSITIVE_INFINITY, height = 0;
        for (CarSpec.Axle a : model.axles)
            halfTrack = Math.min(halfTrack, Math.abs(model.wheels[a.left].x - model.wheels[a.right].x) / 2);
        for (CarSpec.Wheel w : model.wheels) height += (w.restLength - model.mass * model.gravity / n / w.spring + w.radius - w.y) / n;
        double carries = 0.85 * halfTrack / Math.max(0.2, height) / (1.1 * model.mu);
        return Math.max(1, Math.min(GRIP, carries));
    }

    /**
     * The layout key a track × car's records are kept under (docs/RACING-PLAN.md § Car-game review, Records): the
     * track's hash, the race spec's exact bytes and the balance version. Any change to how the car drives is a new key,
     * and {@link Records#layout} then archives the old board. {@code model} null: the car isn't known here.
     */
    public static String layoutKey(String trackHash, CarSpec model, int balance) {
        return layoutKey(trackHash, model, Pull.CALM, balance);
    }

    public static String layoutKey(String trackHash, CarSpec model, Pull pull, int balance) {
        return layoutKey(trackHash, model, pull, RaceTuning.SHIPPED, balance);
    }

    public static String layoutKey(String trackHash, CarSpec model, Pull pull, RaceTuning tuning, int balance) {
        String spec = model == null ? "?" : Integer.toHexString(Arrays.hashCode(tuning.on(of(model, pull)).encode()));
        return trackHash.substring(0, 16) + ":" + spec + ":b" + balance + SPLIT;
    }
}
