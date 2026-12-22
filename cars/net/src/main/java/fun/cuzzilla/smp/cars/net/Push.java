package fun.cuzzilla.smp.cars.net;

/**
 * A driver's car and the driverless cars it pushes, stepped as one simulation (docs/CARS-PLAN.md § Netcode,
 * "Pushing"). The driver's client and the server run this very loop from the same states with the same inputs, so both
 * get the same result to the bit: body 0 is the driven car, the others follow in the order they were attached.
 *
 * One step: every body's own physics step, then the contacts between them, by the physics core's {@code CarPair}: a
 * slow touch is a resting contact (nothing bounces, the overlap is pushed out a fifth per step), a fast one is a hit
 * with the cars' own bounce.
 */
public final class Push {
    /** Share of an overlap taken out per step, and the overlap that may stay. */
    private static final double OUT = 0.2, SLOP = 0.005;

    private final CarView[] v = new CarView[1 + Net.MAX_PUSHED];
    private final boolean[] dirty = new boolean[1 + Net.MAX_PUSHED];
    private final Collide.Contact c = new Collide.Contact();
    /** The hardest touch of the last {@link #step}: closing speed (m/s), its impulse (N·s) and the two bodies' indices. */
    public double closing, impulse;
    public int hitA, hitB;
    /** Did any two bodies touch in the last step? */
    public boolean touching;

    public Push() {
        for (int i = 0; i < v.length; i++) {
            v[i] = new CarView();
        }
    }

    /** Forget the hardest touch (before a run of steps whose hardest touch is wanted). */
    public void clear() {
        closing = impulse = 0;
        hitA = hitB = -1;
    }

    /**
     * One 120 Hz step of n bodies. {@code input} drives body 0; body k &gt; 0 has nothing pressed but its handbrake
     * ({@code CarInput.park(inputs[k])}; the physics core parks an empty car by itself).
     *
     * With the real physics ({@link PhysCar}) the contacts are the core's own {@code CarPair.solve}: every corner a
     * contact point, solved together, so a bumper pressed flat on another carries a steady force. Any other
     * {@link CarSim} (tests) gets the single-point answer of {@link Collide}.
     */
    public void step(CarSim[] sims, CarSpec[] specs, int[] inputs, int n, int input) {
        sims[0].step(input);
        for (int k = 1; k < n; k++) {
            sims[k].step(CarInput.park(inputs[k]));
        }
        touching = false;
        if (n < 2) {
            return;
        }
        if (sims[0] instanceof PhysCar) {
            for (int i = 0; i < n; i++) {
                for (int j = i + 1; j < n; j++) {
                    PhysCar a = (PhysCar) sims[i], b = (PhysCar) sims[j];
                    fun.cuzzilla.smp.cars.physics.CarPair p = pair(i, j, a, b);
                    if (p.solve(a.state(), b.state())) {
                        touching = true;
                        if (p.closing > closing) {
                            closing = p.closing;
                            impulse = M.len(p.impulseX, p.impulseY, p.impulseZ);
                            hitA = i;
                            hitB = j;
                        }
                    }
                }
            }
            return;
        }
        for (int k = 0; k < n; k++) {
            sims[k].view(v[k]);
            dirty[k] = false;
        }
        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j < n; j++) {
                if (!Collide.overlap(v[i], specs[i], v[j], specs[j], c)) {
                    continue;
                }
                touching = true;
                Collide.resolve(v[i], specs[i], v[j], specs[j], c, true, true, 1);
                if (c.closing > closing) {
                    closing = c.closing;
                    impulse = c.impulse;
                    hitA = i;
                    hitB = j;
                }
                double d = Math.max(0, c.depth - SLOP) * OUT;
                double mi = specs[i].mass, mj = specs[j].mass;
                double si = Double.isInfinite(mi) ? 0 : Double.isInfinite(mj) ? 1 : mj / (mi + mj);
                move(v[i], -d * si);
                move(v[j], d * (1 - si));
                dirty[i] = dirty[j] = true;
            }
        }
        for (int k = 0; k < n; k++) {
            if (dirty[k]) {
                sims[k].motion(v[k]);
            }
        }
    }

    private final fun.cuzzilla.smp.cars.physics.CarPair[][] pairs = new fun.cuzzilla.smp.cars.physics.CarPair[1 + Net.MAX_PUSHED][1 + Net.MAX_PUSHED];
    private final Object[][] pairOf = new Object[(1 + Net.MAX_PUSHED) * (1 + Net.MAX_PUSHED)][2];

    /** The core's pair solver for these two cars' specs (kept while the same two specs stand at i and j). */
    private fun.cuzzilla.smp.cars.physics.CarPair pair(int i, int j, PhysCar a, PhysCar b) {
        Object[] of = pairOf[i * (1 + Net.MAX_PUSHED) + j];
        if (pairs[i][j] == null || of[0] != a.spec() || of[1] != b.spec()) {
            pairs[i][j] = new fun.cuzzilla.smp.cars.physics.CarPair(a.spec(), b.spec());
            of[0] = a.spec();
            of[1] = b.spec();
        }
        return pairs[i][j];
    }

    private void move(CarView s, double d) {
        s.px += c.nx * d;
        s.py += c.ny * d;
        s.pz += c.nz * d;
    }
}
