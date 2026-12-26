package fun.cuzzilla.smp.polish.core;

import fun.cuzzilla.smp.polish.core.CarRegistry.Entry;

/**
 * The order in which a car goes back to its owner (docs/CARS-PLAN.md § No dupes, § No car is ever lost). Here and not in
 * SurvivalCars so the crash tests run this very order against writes that fail and a server that dies at any step.
 */
public final class CarReturn {
    /** What the order touches outside the registry's memory. */
    public interface Steps {
        /** The registry, on disk now; false = it could not be written. */
        boolean save();

        /** The standing car (if it stands) leaves the world, its riders out first. */
        void takeOut();

        /** The item of this generation into the owner's mailbox; true only once that is on disk. */
        boolean mail();

        /** No mailbox took it: to the owner if they can have it now, else it waits, owed. */
        void owed();
    }

    public enum Result { NOT_SAVED, MAILED, OWED }

    private CarReturn() {
    }

    /**
     * The car becomes an owed item, and nothing happens in the world before that is on disk. Not written: everything is as
     * it was (the car stands, its generation unchanged), so the generation that is given out next is one no copy has.
     * Handing out an item the file doesn't know was the dupe: after a crash the old file stands the car up again, and its
     * next pickup makes the same generation a second time.
     *
     * @param itemGone the car was an item and that item is gone (it fell out of the world): not written, it is still owed
     */
    public static Result giveBack(CarRegistry reg, Entry e, boolean wreck, boolean itemGone, Steps s) {
        CarRegistry.State state = e.state;
        int gen = e.gen;
        boolean owed = e.owed;
        double health = e.health;
        String world = e.world;
        byte[] exact = e.exact;
        if (wreck) e.health = 0;
        reg.restore(e.id);
        e.owed = true;
        if (!s.save()) {
            e.state = state;
            e.gen = gen;
            e.owed = owed || itemGone;
            e.health = health;
            e.world = world;
            e.exact = exact;
            return Result.NOT_SAVED;
        }
        s.takeOut();
        if (s.mail()) {                                          // (on disk before "not owed" is: a crash in between makes
            e.owed = false;                                      //  that copy stale at the owner's login; so does this save
            s.save();                                            //  failing)
            return Result.MAILED;
        }
        s.owed();
        return Result.OWED;
    }

    /** An owed car, one generation on, before its item is handed over; false = nothing may be handed over, still owed. */
    public static boolean renew(CarRegistry reg, Entry e, Steps s) {
        int gen = e.gen;
        reg.restore(e.id);
        if (s.save()) return true;
        e.gen = gen;
        return false;
    }
}
