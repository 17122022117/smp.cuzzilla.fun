package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.cars.net.PhysCar;
import fun.cuzzilla.smp.polish.core.race.RaceHold;
import java.util.HashSet;
import java.util.Set;

/**
 * The ONE place the racing server changes a car's server-owned values (S_MODS), docs/RACING-PLAN.md § Needs 4: the grid
 * hold now, the per-class balance later. The grid's release is step-stamped (protocol 7, CarNet.modsAt): announced a
 * lead ahead (core.race.RaceStart) and taken by every car, on its driver's client and on the server alike, at the step
 * that is lights out on its race clock, whatever its ping (RACING-PLAN § The start). The instant is the same for every
 * car; a driver's measured latency only sets how early the announcement goes out, never when their car goes.
 */
final class RaceMods {
    private final CarNet net;
    private final Set<CarNet.Body> held = new HashSet<>();

    RaceMods(CarNet net) {
        this.net = net;
    }

    /** On the grid: engine running, no drive (RaceHold). */
    void hold(CarNet.Body car) {
        held.add(car);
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
            double lead = net.modsAt(car, blob(car, false), serverMs);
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

    boolean held(CarNet.Body car) {
        return held.contains(car);
    }

    /** A car that left (removed, its driver left): nothing more to send it. */
    void forget(CarNet.Body car) {
        held.remove(car);
    }

    private void send(CarNet.Body car, boolean hold) {
        net.mods(car, blob(car, hold));
    }

    private static byte[] blob(CarNet.Body car, boolean hold) {
        return PhysCar.modsBlob(RaceHold.mods(car.sim.state(), hold, 1, 1), false, 0);
    }
}
