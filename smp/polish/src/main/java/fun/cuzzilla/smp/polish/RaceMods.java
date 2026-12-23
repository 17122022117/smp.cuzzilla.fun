package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.cars.net.PhysCar;
import fun.cuzzilla.smp.polish.core.race.RaceHold;
import java.util.HashSet;
import java.util.Set;

/**
 * The ONE place the racing server changes a car's server-owned values (S_MODS), docs/RACING-PLAN.md § Needs 4: the grid
 * hold now, the per-class balance later. S_MODS becomes step-stamped (the cars team's N6); when it does, only this class
 * changes, and the release at GO can be stamped with the step every client applies it on (§ Named limit: the launch
 * step). Until then the release goes out at GO, the same message to every held car on the same server step; it is
 * never staggered by anyone's measured latency (client-influenced: a faked ping would be an invisible jump start).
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

    /** GO: every held car, in one go (the same server step). */
    void releaseAll() {
        for (CarNet.Body car : held) send(car, false);
        held.clear();
    }

    /**
     * One car lets go (the 1 s hold after a reset, docs/RACING-PLAN.md § Car-game review). Never at GO: the start
     * releases every car together through {@link #releaseAll}.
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
        net.mods(car, PhysCar.modsBlob(RaceHold.mods(car.sim.state(), hold, 1, 1), false, 0));
    }
}
