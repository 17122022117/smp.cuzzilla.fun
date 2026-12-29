package fun.cuzzilla.smp.cars.physics;

/**
 * The server's check of a driver's claimed car state. The driver's client owns the car's motion (no input lag); the
 * server re-runs the same simulation from its last authoritative state with the driver's inputs and accepts the claim
 * only if it's plausible. Otherwise it answers with a correction: the re-simulated state, which the client adopts
 * exactly ({@link CarState#encode()}). Server-owned values (fuel, tyre wear, tick count) always come from the
 * re-simulation, never from the client (the client lockdown is UX, not enforcement).
 */
public final class CarValidator {
    /** How much a claim may differ before it's corrected. */
    public static final class Tolerance {
        /** Claimed speed above topSpeed × this is a speed hack (room for downhill and collisions). */
        public double maxSpeedFactor = 1.25;
        /** Extra distance allowed on top of the fastest legal move (blocks). */
        public double slack = 1.0;
        /**
         * Re-simulated vs claimed position: allowed gap (blocks) over a batch of positionTicks or more (shorter batches
         * get their share of it, so many small claims can't add up to free speed) plus a share of the distance moved.
         */
        public double position = 0.75, positionPerBlock = 0.05;
        public int positionTicks = 10;
        /** Re-simulated vs claimed velocity: allowed gap (m/s). */
        public double velocity = 3;
        /** Deepest allowed body penetration into a wall (blocks). */
        public double penetration = 0.3;
    }

    public enum Reason { NONE, INSANE, SPEED, TELEPORT, WALL, DIVERGED }

    /** The decision and the state the server now holds as authoritative. */
    public static final class Verdict {
        public final boolean accepted;
        public final Reason reason;
        public final CarState state;

        Verdict(boolean accepted, Reason reason, CarState state) {
            this.accepted = accepted;
            this.reason = reason;
            this.state = state;
        }
    }

    private final CarSim sim;
    private final Tolerance tol;
    private final Terrain.Hit hit = new Terrain.Hit();

    public CarValidator(CarSim sim, Tolerance tol) {
        this.sim = sim;
        this.tol = tol;
    }

    /**
     * @param authoritative the server's state before these ticks (not modified)
     * @param inputs        the driver's inputs, one per tick since then
     * @param claimed       the driver's state after those ticks
     */
    public Verdict check(CarState authoritative, CarInput[] inputs, CarState claimed, World world) {
        if (claimed.wheels != authoritative.wheels || !claimed.atTick() || !authoritative.atTick())
            return new Verdict(false, Reason.TELEPORT, simulate(authoritative, inputs, world));
        CarState re = simulate(authoritative, inputs, world);
        CarSpec spec = sim.spec();
        double maxSpeed = spec.topSpeed * tol.maxSpeedFactor;
        Vec3 from = authoritative.position(), to = claimed.position();
        double moved = to.sub(from).length();

        Reason why = Reason.NONE;
        if (!claimed.sane(spec)) why = Reason.INSANE;
        else if (claimed.speed() > maxSpeed) why = Reason.SPEED;
        else if (moved > maxSpeed * inputs.length * CarSim.TICK + tol.slack) why = Reason.TELEPORT;
        else if (sim.maxPenetration(claimed, world) > tol.penetration || pathBlocked(authoritative, claimed, world)) why = Reason.WALL;
        else if (re.position().sub(to).length() > tol.position * Math.min(1, inputs.length / (double) tol.positionTicks)
                + tol.positionPerBlock * moved || re.velocity().sub(claimed.velocity()).length() > tol.velocity)
            why = Reason.DIVERGED;
        if (why != Reason.NONE) return new Verdict(false, why, re);

        // the claim's motion, the server's own fields (fuel, wear, engine, modifiers, sleep, tick count, damage)
        CarState ok = claimed.copy();
        ok.fuel = re.fuel;
        System.arraycopy(re.wear, 0, ok.wear, 0, re.wheels);
        ok.running = re.running;
        ok.occupied = re.occupied;
        ok.crankTimer = re.crankTimer;
        ok.engineEnabled = re.engineEnabled;
        ok.manualOnly = re.manualOnly;
        ok.powerScale = re.powerScale;
        ok.topSpeedScale = re.topSpeedScale;
        ok.flatMask = re.flatMask;
        ok.asleep = re.asleep;
        ok.sleepTimer = re.sleepTimer;
        ok.rockTimer = re.rockTimer;
        System.arraycopy(re.rock, 0, ok.rock, 0, re.rock.length);
        ok.offWheels = re.offWheels;
        ok.steps = re.steps;
        ok.clutchLocked = claimed.clutchLocked;
        ok.impact = re.impact;
        ok.impactNx = re.impactNx; ok.impactNy = re.impactNy; ok.impactNz = re.impactNz;
        ok.impactPx = re.impactPx; ok.impactPy = re.impactPy; ok.impactPz = re.impactPz;
        ok.impactVx = re.impactVx; ok.impactVy = re.impactVy; ok.impactVz = re.impactVz;
        ok.inLava = re.inLava;
        return new Verdict(true, Reason.NONE, ok);
    }

    private CarState simulate(CarState authoritative, CarInput[] inputs, World world) {
        CarState re = authoritative.copy();
        for (CarInput in : inputs) sim.tick(re, in, world);
        return re;
    }

    /** A straight line between the two car centres, raised to above kerb height, passes through a solid block. */
    private boolean pathBlocked(CarState a, CarState b, World world) {
        double lift = 0.5;                                      // above kerbs and slabs, below the roof
        Vec3 pa = a.position().add(a.rotation().rotate(new Vec3(0, lift, 0)));
        Vec3 pb = b.position().add(b.rotation().rotate(new Vec3(0, lift, 0)));
        Vec3 d = pb.sub(pa);
        double len = d.length();
        if (len < 1e-6) return false;
        Vec3 u = d.scale(1 / len);
        return sim.terrain(world).raycast(pa.x, pa.y, pa.z, u.x, u.y, u.z, len, hit);
    }
}
