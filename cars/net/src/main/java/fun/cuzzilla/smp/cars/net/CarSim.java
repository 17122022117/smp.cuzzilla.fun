package fun.cuzzilla.smp.cars.net;

/**
 * One car's simulation, as the net layer sees it: the adapter over the shared physics core (cars/physics). It must be
 * deterministic: the same exact state + the same inputs + the same world + the same modifiers give the same exact
 * state, on the server (HotSpot) and in the browser (TeaVM/Wasm).
 *
 * The simulation's state is the physics core's record. The net layer never looks inside it: it moves it around as the
 * bytes of {@link #save} and reads the {@link CarView} for everything it needs to compare, collide, relay and draw.
 */
public interface CarSim {
    /** Advance one {@link Net#STEP} (one physics substep) with these controls ({@link CarInput}). */
    void step(int input);

    /** The view of the current state. The adapter does not touch out.seq and out.input (the net layer's). */
    void view(CarView out);

    /** The current state, every bit (the physics core's CarState.encode()). At most {@link Net#MAX_EXACT} bytes. */
    byte[] save();

    /** Resume exactly from {@link #save} bytes. Throws IllegalArgumentException when they are not a state. */
    void load(byte[] exact);

    /**
     * Server only: take the MOTION of a driver's claimed state (pose, velocities, wheels, drivetrain) but keep the
     * values the server owns as this simulation has them now (fuel, wear, tick count, anything in the modifiers).
     * Throws IllegalArgumentException when the bytes are not a state.
     */
    void loadMotion(byte[] claimed);

    /** Something outside the simulation changed the body: take position, orientation, velocity and spin from the view. */
    void motion(CarView changed);

    /**
     * Server-owned values (engine enabled, power scale, flat tyres, fuel, wear): an opaque record written by the server.
     * It overwrites this simulation's copy from the next step on.
     */
    void mods(byte[] blob);

    /**
     * Server only: someone took the wheel (the engine starts, if it can) or the car lost its driver (the engine goes
     * off, so the car rolls out and can sleep). The driver's client learns it through the exact state it is handed.
     */
    void engine(boolean on);

    /**
     * The hardest hit against blocks since the last call: closing speed in m/s (0 = none) and, in {@code normal}, the
     * direction the blocks pushed back. Calling it forgets the hit.
     */
    default double takeImpact(double[] normal) {
        return 0;
    }

    /**
     * True while the simulation, at rest, still counts towards an answer it will only have some steps on (the core:
     * a second without a loaded wheel on each side before a car is "off its wheels"). The server goes on stepping a
     * car at rest until this is false, so no such count is frozen short of its answer when the car is put to sleep.
     */
    default boolean settling() {
        return false;
    }
}
