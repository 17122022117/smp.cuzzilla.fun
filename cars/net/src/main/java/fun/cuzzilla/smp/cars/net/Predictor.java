package fun.cuzzilla.smp.cars.net;

import java.util.List;

/**
 * The driver's side (docs/CARS-PLAN.md § Netcode, "Driver"). The driver's client simulates its own car in real time at
 * the physics substep rate (120 Hz) with the controls sampled every step, tells the server where it is ({@link #poll})
 * and, when the server disagrees ({@link #correct}), rewinds to the corrected step, replays its inputs and blends the
 * drawn car over ({@link Blend}).
 *
 * Use, once per rendered frame: {@code advance(now, input)}, then {@code poll()} until null, then {@code view(out)}.
 */
public final class Predictor {
    private static final int HIST = 1024;                // steps of history kept for a rewind (8.5 s)
    /**
     * A frame may run at most this many steps: after a hitch of up to a second the car is where it would have been (the
     * server and everyone watching carried it on along the held controls meanwhile, so nothing jumps for anyone). Time
     * beyond that is dropped, never run fast afterwards.
     */
    public static final int MAX_STEPS_PER_FRAME = Net.STEP_HZ;

    public final int car;
    public final int epoch;
    public final CarSpec spec;
    public final Blend blend = new Blend();
    private final CarSim sim;
    private final CarView[] states = new CarView[HIST];
    private final int[] inputs = new int[HIST];
    private final CarView cur = new CarView(), prev = new CarView();
    private final CarView a = new CarView(), b = new CarView(), other = new CarView();
    /** A velocity change in one step (m/s) that only a hit can make. */
    private static final double HIT = 1.5;
    private final Collide.Contact contact = new Collide.Contact();
    private final CarCodec.StateMsg msg = new CarCodec.StateMsg();
    private final double[] q = new double[4];
    private int oldest;                                  // the oldest seq still in the history
    private int sentSeq;                                 // the last step the server has been told about
    private boolean forceSend;
    private int ack, contactCar, mods;
    /** Versions still to apply, in the order they came (one may leave out what an earlier one set). */
    private final java.util.ArrayDeque<byte[]> modsNext = new java.util.ArrayDeque<>();
    private int modsNewest;
    private double last = Double.NaN, acc;
    private List<RemoteCar> others;

    /** Counters for the HUD's debug line and the tests. */
    public int corrections, replayedSteps;
    public double lastCorrection, biggestCorrection;

    /** From a DRIVE message: the car's step, the input it held and the physics core's exact state at that step. */
    public Predictor(int car, int epoch, CarSim sim, CarSpec spec, int seq, int input, byte[] exact) {
        this.car = car;
        this.epoch = epoch;
        this.sim = sim;
        this.spec = spec;
        for (int i = 0; i < HIST; i++) {
            states[i] = new CarView();
        }
        restart(seq, input, exact);
    }

    private void restart(int seq, int input, byte[] exact) {
        sim.load(exact);
        sim.view(cur);
        cur.seq = seq;
        cur.input = input;
        // the picture runs between the last two steps; with only one step known, the one before it is where the car
        // was a step earlier at this velocity, so the picture neither waits nor skips when the next step comes
        prev.set(cur);
        prev.px -= cur.vx * Net.STEP;
        prev.py -= cur.vy * Net.STEP;
        prev.pz -= cur.vz * Net.STEP;
        M.fromRotVec(-cur.wx * Net.STEP, -cur.wy * Net.STEP, -cur.wz * Net.STEP, q);
        double rx = q[0], ry = q[1], rz = q[2], rw = q[3];
        M.mul(rx, ry, rz, rw, cur.qx, cur.qy, cur.qz, cur.qw, q);
        M.normalize(q);
        prev.qx = q[0];
        prev.qy = q[1];
        prev.qz = q[2];
        prev.qw = q[3];
        states[cur.seq & HIST - 1].set(cur);
        inputs[cur.seq & HIST - 1] = cur.input;
        oldest = cur.seq;
        sentSeq = cur.seq;
    }

    /** The other cars to bump into (their drawn poses). Null or empty = none. */
    public void others(List<RemoteCar> list) {
        others = list;
    }

    /**
     * The server wrote the values it owns (fuel ran out, a tyre was swapped, the car was repaired). They apply at the
     * next report boundary ({@link #poll}, at most a frame away); the reports from then on carry the version, so the
     * server re-simulates every report with the numbers the client used and nothing has to be corrected.
     */
    public void mods(int version, byte[] blob) {
        modsNewest = version;
        modsNext.add(blob);
        forceSend = true;
    }

    private void applyMods() {
        if (!modsNext.isEmpty()) {
            for (byte[] b : modsNext) {
                sim.mods(b);
            }
            modsNext.clear();
            mods = modsNewest;
        }
    }

    /** Runs the steps this frame owes. {@code now} in seconds (any monotonic clock). Returns the steps run. */
    public int advance(double now, int input) {
        if (Double.isNaN(last)) {
            last = now;
        }
        double dt = M.clamp(now - last, 0, MAX_STEPS_PER_FRAME * Net.STEP);
        last = now;
        acc += dt;
        blend.advance(dt);
        int n = 0;
        while (acc >= Net.STEP) {
            acc -= Net.STEP;
            step(input);
            n++;
        }
        return n;
    }

    private void step(int input) {
        prev.set(cur);
        sim.step(input);
        sim.view(cur);
        cur.seq = prev.seq + 1;
        cur.input = input;
        if (others != null) {
            bump();
        }
        double dvx = cur.vx - prev.vx, dvy = cur.vy - prev.vy, dvz = cur.vz - prev.vz;
        if (dvx * dvx + dvy * dvy + dvz * dvz > HIT * HIT) {
            forceSend = true;                            // a hit: the watchers hear of it this frame, not at the next report
        }
        inputs[cur.seq & HIST - 1] = input;
        states[cur.seq & HIST - 1].set(cur);
        if (cur.seq - oldest >= HIST) {
            oldest = cur.seq - HIST + 1;
        }
    }

    /** Answer a touch with another car at once, on our car only; the server decides what it really did. */
    private void bump() {
        boolean hit = false;
        for (int i = 0; i < others.size(); i++) {
            RemoteCar r = others.get(i);
            if (r.id == car) {
                continue;
            }
            r.pose(other);
            if (!Collide.overlap(cur, spec, other, r.spec, contact)) {
                continue;
            }
            double bvx = other.vx, bvy = other.vy, bvz = other.vz;
            Collide.resolve(cur, spec, other, r.spec, contact, true, true, 1);
            if (contact.closing > 1) {                   // a real hit (not leaning on it): show the other car taking it
                r.kick(other.vx - bvx, other.vy - bvy, other.vz - bvz);
            }
            double share = Double.isInfinite(r.spec.mass) ? 1 : Math.max(0.5, r.spec.mass / (spec.mass + r.spec.mass));
            Collide.separate(cur, contact, -1, share);
            contactCar = r.id;
            hit = true;
        }
        if (hit) {
            sim.motion(cur);
            sim.view(cur);
        }
    }

    /** The next STATE message to send, or null when none is due. */
    public byte[] poll() {
        int owed = cur.seq - sentSeq;
        if (owed <= 0) {
            applyMods();
            return null;
        }
        boolean idle = cur.atRest() && CarInput.throttle(cur.input) == 0;
        // going from rest to moving or back is told at once: a watcher must not wait a heartbeat to see it start, nor
        // carry the car on along its last crawl after it has stopped
        boolean change = sentSeq >= oldest && states[sentSeq & HIST - 1].atRest() != idle;
        boolean due = owed >= (idle ? Net.SEND_EVERY_IDLE : Net.SEND_EVERY) || change;
        if (!forceSend && !due) {
            return null;
        }
        forceSend = false;
        msg.car = car;
        msg.epoch = epoch;
        msg.ack = ack;
        msg.mods = mods;
        msg.contact = contactCar;
        contactCar = 0;
        msg.seq = cur.seq;
        msg.exact = sim.save();
        // the inputs of the steps since the last report (or since the corrected step), run-length encoded
        int from = Math.max(sentSeq + 1, oldest + 1);
        int runs = 0;
        for (int s = from; s <= cur.seq; s++) {
            int in = inputs[s & HIST - 1];
            if (runs > 0 && msg.runInputs[runs - 1] == in && msg.runSteps[runs - 1] < 255) {
                msg.runSteps[runs - 1]++;
            } else {
                if (runs == CarCodec.MAX_RUNS) {             // too many to tell: keep the newest (the server then
                    System.arraycopy(msg.runSteps, 1, msg.runSteps, 0, runs - 1);   // checks this one more loosely)
                    System.arraycopy(msg.runInputs, 1, msg.runInputs, 0, runs - 1);
                    runs--;
                }
                msg.runSteps[runs] = 1;
                msg.runInputs[runs] = in;
                runs++;
            }
        }
        msg.runs = runs;
        sentSeq = cur.seq;
        applyMods();
        return CarCodec.state(msg);
    }

    /** The server moved our car at step m.state.seq: take that, replay what we did since, blend the picture over. */
    public void correct(CarCodec.Correct m) {
        if (m.car != car || m.epoch != epoch) {
            return;
        }
        body(a);
        ack = m.id;
        forceSend = true;
        if (!modsNext.isEmpty()) {                           // the server put these into the state it just sent
            modsNext.clear();
            mods = modsNewest;
        }
        int target = cur.seq, from = m.seq;
        if (from >= target || from < oldest) {
            restart(from, cur.input, m.exact);               // the server is ahead of us (or far behind): start there
        } else {
            CarView base = states[from & HIST - 1];
            sim.load(m.exact);
            sim.view(base);
            cur.set(base);
            for (int s = from + 1; s <= target; s++) {
                prev.set(cur);
                sim.step(inputs[s & HIST - 1]);
                sim.view(cur);
                cur.seq = s;
                cur.input = inputs[s & HIST - 1];
                states[s & HIST - 1].set(cur);
                replayedSteps++;
            }
            sentSeq = from;                                  // the next report carries every replayed input
        }
        body(b);
        corrections++;
        lastCorrection = M.len(a.px - b.px, a.py - b.py, a.pz - b.pz);
        biggestCorrection = Math.max(biggestCorrection, lastCorrection);
        if (m.why == Net.WHY_TELEPORT) {
            blend.clear();
        } else {
            blend.moved(a, b);
        }
    }

    /** The simulated body between the last two steps (no blend). */
    private void body(CarView out) {
        lerp(prev, cur, acc / Net.STEP, out, q);
    }

    /** The car as it should be drawn right now (after {@link #advance}): the body plus what is left of the blend. */
    public void view(CarView out) {
        body(out);
        blend.apply(out);
    }

    /**
     * We just became the driver of a car we were watching (possibly rolling): {@code drawn} is where its playback showed
     * it at the last frame ({@code drawnAt}, the clock of {@link #advance}), a little in the past. Start the picture
     * there and blend onto our own simulation; the first advance runs the time since that frame.
     */
    public void startFrom(CarView drawn, double drawnAt) {
        last = drawnAt;
        body(b);
        blend.clear();
        blend.moved(drawn, b);
        blend.stretch(1.0);                              // a few blocks of playback delay to make up: take a second
    }

    /** The simulated body at an earlier step, if it is still in the history. */
    public boolean stateAt(int seq, CarView out) {
        if (seq > cur.seq || seq < oldest) {
            return false;
        }
        out.set(states[seq & HIST - 1]);
        return true;
    }

    /** The simulated body right now, without the blend (what the blend is measured against). */
    public void bodyNow(CarView out) {
        body(out);
    }

    /** The newest simulated step (for the HUD: speed, rpm, gear). */
    public CarView state() {
        return cur;
    }

    static void lerp(CarView p, CarView c, double t, CarView out, double[] q) {
        out.set(c);
        out.px = p.px + (c.px - p.px) * t;
        out.py = p.py + (c.py - p.py) * t;
        out.pz = p.pz + (c.pz - p.pz) * t;
        M.nlerp(p.qx, p.qy, p.qz, p.qw, c.qx, c.qy, c.qz, c.qw, t, q);
        out.qx = q[0];
        out.qy = q[1];
        out.qz = q[2];
        out.qw = q[3];
        out.steer = p.steer + (c.steer - p.steer) * t;
        out.rpm = p.rpm + (c.rpm - p.rpm) * t;
        for (int i = 0; i < c.wheels; i++) {
            out.compression[i] = p.compression[i] + (c.compression[i] - p.compression[i]) * t;
            out.spin[i] = p.spin[i] + (c.spin[i] - p.spin[i]) * t;
        }
    }
}
