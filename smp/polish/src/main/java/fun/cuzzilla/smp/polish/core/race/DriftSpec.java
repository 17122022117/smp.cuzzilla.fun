package fun.cuzzilla.smp.polish.core.race;

import fun.cuzzilla.smp.cars.physics.CarGeometry;
import fun.cuzzilla.smp.cars.physics.CarSpec;
import fun.cuzzilla.smp.cars.physics.Pull;

/**
 * A drift car's physics: the {@link RaceSpec race car} with the drift handling ({@link CarSpec.Drift}) on it. The cars of
 * the smp and of normal racing never carry it, so they drive bit for bit as they did (DriftSpecTest).
 */
public final class DriftSpec {
    private DriftSpec() {
    }

    /**
     * MIX is the game's: it drives like FIRST and slides like LOOSE (the owner's choice, 2026-12-27; docs/DRIFT-PLAN.md § The swing).
     * The other two are only measured against (tests); they go once the gears are in and tuned.
     */
    public enum Feel {
        MIX, FIRST, LOOSE;

        private CarSpec.Free free() {
            if (this == FIRST) return null;
            CarSpec.Free f = new CarSpec.Free();
            f.hands = 6;
            f.swing = 1.1;
            f.wide = 0.70;
            f.help = 4;
            f.most = 8;
            f.firm = 0.6;
            f.settle = 3;
            f.keep = 1;
            f.calm = 2;
            f.carry = 0.1;
            f.ahead = 0.11;
            f.front = 1;
            if (this == MIX) f.start = 0.20;
            return f;
        }
    }

    public static CarSpec of(CarSpec model) { return of(model, DriftTuning.SHIPPED); }

    /** The game's drift car, with the values of the config. */
    public static CarSpec of(CarSpec model, DriftTuning tuning) { return of(model, Feel.MIX, tuning); }

    public static CarSpec of(CarSpec model, Feel feel) { return of(model, feel, DriftTuning.SHIPPED); }

    /** The classic cars by their model's exact bytes: solving the engine runs the simulation some forty times, and every drift map's boards ask for every car on the start. */
    private static final java.util.Map<java.nio.ByteBuffer, byte[]> CLASSIC = new java.util.concurrent.ConcurrentHashMap<>();

    private static CarSpec of(CarSpec model, Feel feel, DriftTuning tuning) {
        // the engine and the few, tall gears of the owner's drift drives, whatever the smp's or racing's cars get (the owner, 2026-12-27)
        CarSpec s = RaceSpec.of(CarSpec.decode(CLASSIC.computeIfAbsent(java.nio.ByteBuffer.wrap(model.encode()), k -> CarGeometry.classic(model).encode())), Pull.FULL);
        s.spinCatch = null;                                   // the drift handling holds its slides itself
        s.drift = new CarSpec.Drift();
        s.drift.free = feel.free();
        tuning.handling(s);
        // the front wheels turn as far as the steering says (some cars' turn 0.6 to 0.9 of it): the slide is held by them
        double ratio = 0;
        for (CarSpec.Wheel w : s.wheels) ratio = Math.max(ratio, w.steer);
        for (CarSpec.Wheel w : s.wheels) w.steer /= ratio;
        s.maxSteerTan *= ratio;
        s.rollCenterHeight = Math.max(s.rollCenterHeight, rollCentre(s));
        // one natural radius for every car: a slide held with no key goes round on it, so a map's bends suit them all
        s.drift.pace = Math.min(0.9 * s.topSpeed, Math.sqrt(RADIUS * PULL * s.mu * s.drift.rear * s.gravity));
        // a short car turns more for the same wheel: a tap corrects it no more than the long ones
        double front = Double.NEGATIVE_INFINITY, back = Double.POSITIVE_INFINITY;
        for (CarSpec.Wheel w : s.wheels) { front = Math.max(front, w.z); back = Math.min(back, w.z); }
        s.drift.turnIn *= Math.min(1, (front - back) / BASE);
        // and the push to keep it up: the small engines get what a slide costs, the strong ones keep theirs
        double most = 0;
        for (int i = 0; i < s.torqueRpm.length; i++) most = Math.max(most, s.torqueNm[i] * s.torqueRpm[i] * 2 * Math.PI / 60);
        s.torqueScale = Math.max(s.torqueScale, PUSH * s.mass * s.drift.pace / (most * s.efficiency));
        tuning.pull(s);
        // by hand: without the short first ones of the truck and the 4x4s, and up to the one that reaches its top speed
        s.drift.handLow = Math.max(1, s.gears.length - 5);
        double radius = 0, driven = 0;
        for (CarSpec.Wheel w : s.wheels) { radius += w.drive * w.radius; driven += w.drive; }
        int top = s.drift.handLow;
        while (top < s.gears.length && s.redlineRpm * Math.PI / 30 * radius / driven < 1.02 * s.topSpeed * s.gears[top - 1] * s.finalDrive) top++;
        s.drift.handTop = top;
        s.validate();
        return s;
    }

    /** Blocks: the radius of a slide held with the throttle down and no key. */
    static final double RADIUS = 26;
    /** Blocks between the axles from which a car has the whole {@link CarSpec.Drift#turnIn}. */
    static final double BASE = 2.6;
    /** The share of the rear's grip a slide at the angle of no key turns with (measured). */
    static final double PULL = 0.62;
    /** Engine power for a slide: this much acceleration (b/s²) at the slide's own speed. */
    static final double PUSH = 9;

    /** The most of its half track a drift car's weight may move over in a full slide: the tall ones slide, they don't tip. */
    static final double LEAN = 0.5;

    /**
     * Where the tyres' sideways force has to act so that a full slide leaves the inner wheels their share of the weight:
     * force × what is left of the centre of mass's height over it = {@link #LEAN} × half the track × the weight.
     */
    private static double rollCentre(CarSpec s) {
        int n = s.wheels.length;
        double half = Double.POSITIVE_INFINITY, height = 0;
        for (CarSpec.Axle a : s.axles) half = Math.min(half, Math.abs(s.wheels[a.left].x - s.wheels[a.right].x) / 2);
        for (CarSpec.Wheel w : s.wheels) height += (w.restLength - s.mass * s.gravity / n / w.spring + w.radius - w.y) / n;
        return height - LEAN * half / (s.mu * s.drift.front);
    }
}
