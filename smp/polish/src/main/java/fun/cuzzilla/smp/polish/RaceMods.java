package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.cars.net.PhysCar;
import fun.cuzzilla.smp.polish.core.race.RaceHold;
import fun.cuzzilla.smp.polish.core.race.Slipstream;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * The ONE place the racing server changes a car's server-owned values (S_MODS), docs/RACING-PLAN.md § Needs 4: the grid
 * hold, the slipstream (core.race.Slipstream), the per-class balance later. The grid's release is step-stamped (protocol 7, CarNet.modsAt): announced a
 * lead ahead (core.race.RaceStart) and taken by every car, on its driver's client and on the server alike, at the step
 * that is lights out on its race clock, whatever its ping (RACING-PLAN § The start). The instant is the same for every
 * car; a driver's measured latency only sets how early the announcement goes out, never when their car goes.
 */
final class RaceMods {
    private final CarNet net;
    private final Set<CarNet.Body> held = new HashSet<>();
    /** The slipstream each car was last told: its level, and what that does (not in it: none). */
    private final Map<CarNet.Body, Tow> tow = new HashMap<>();

    private record Tow(int level, double power, double topSpeed) { }

    /** Cars whose driver changes gear, whatever they chose: on the proving ground's drag strip. */
    private final Set<CarNet.Body> byHand = new HashSet<>();

    RaceMods(CarNet net) {
        this.net = net;
    }

    /** The drag strip: this car's gears are its driver's (false: as they chose). */
    void byHand(CarNet.Body car, boolean on) {
        if (on ? byHand.add(car) : byHand.remove(car)) send(car, held(car));
    }

    /** On the grid: engine running, no drive (RaceHold). */
    void hold(CarNet.Body car) {
        held.add(car);
        tow.remove(car);
        send(car, true);
    }

    /**
     * The grid's release, announced ahead: each of {@code cars} still held lets go at the step that is {@code serverMs}
     * (CarNet.clock() ms) on its race clock. Returns the smallest lead a driver got (ms; +inf when no driven car was held),
     * under 0 = announced too late for that driver (one correction at most, CarServer.setModsAt).
     */
    double releaseAt(java.util.Collection<CarNet.Body> cars, double serverMs) {
        double least = Double.POSITIVE_INFINITY;
        for (CarNet.Body car : cars) {
            if (car == null || !held.remove(car)) continue;
            double lead = net.modsAt(car, blob(car, false, 1, 1), serverMs);
            if (lead != 0) least = Math.min(least, lead);    // (0: a car nobody drives, it took the values at once)
        }
        return least;
    }

    /** GO, for a car still held then (it was placed after the announcement): it lets go at once. */
    void releaseNow(java.util.Collection<CarNet.Body> cars) {
        for (CarNet.Body car : cars) if (car != null) release(car);
    }

    /**
     * One car lets go at once (the 1 s hold after a reset, docs/RACING-PLAN.md § Car-game review). Never the start: the
     * grid lets go together through {@link #releaseAt}.
     */
    void release(CarNet.Body car) {
        if (held.remove(car)) send(car, false);
    }

    /**
     * The car's slipstream level (a race only, RaceGame.tow): sent when it changes, taken by its driver's client and the
     * server at the same step (CarServer.setMods), so it corrects nobody. A held car has none.
     */
    void tow(CarNet.Body car, int level, Slipstream.Tow strength) {
        if (held.contains(car) || tow(car) == level) return;
        if (level == 0) tow.remove(car);
        else tow.put(car, new Tow(level, strength.power(level), strength.topSpeed(level)));
        send(car, false);
    }

    int tow(CarNet.Body car) {
        Tow t = tow.get(car);
        return t == null ? 0 : t.level;
    }

    boolean held(CarNet.Body car) {
        return held.contains(car);
    }

    /** A car that left (removed, its driver left): nothing more to send it. */
    void forget(CarNet.Body car) {
        held.remove(car);
        tow.remove(car);
        byHand.remove(car);
    }

    private void send(CarNet.Body car, boolean hold) {
        Tow t = tow.get(car);
        net.mods(car, blob(car, hold, t == null ? 1 : t.power, t == null ? 1 : t.topSpeed));
    }

    private byte[] blob(CarNet.Body car, boolean hold, double power, double topSpeed) {
        return PhysCar.modsBlob(RaceHold.mods(car.sim.state(), hold, power, topSpeed, byHand.contains(car)), false, 0);
    }
}
