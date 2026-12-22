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
    /** Steps in one frame from which it counts as a hitch (150 ms), and how long the held controls stay (500 ms). */
    private static final int HITCH = 18, HOLD = 60;

    public final int car;
    /** Changes when a joint simulation begins or ends ({@link #joint}). */
    public int epoch;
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
    private int firstSeq;
    private int oldest;                                  // the oldest seq still in the history
    private int sentSeq;                                 // the last step the server has been told about
    private boolean forceSend;
    private int ack, contactCar, mods;
    /** Versions still to apply, in the order they came (one may leave out what an earlier one set). */
    private final java.util.ArrayDeque<byte[]> modsNext = new java.util.ArrayDeque<>();
    private int modsNewest;
    private double last = Double.NaN, acc;
    private List<RemoteCar> others;

    /** A driverless car this driver pushes: simulated here with our own car (see {@link Push}). */
    private static final class Body {
        int car, input, seq;                             // (seq: waiting to join, its step there; then its step − ours)
        int nextInput;                                   // its own driver's steering, from the next report boundary on
        boolean hasNext;
        CarSim sim;
        CarSpec spec;
        final CarView cur = new CarView(), prev = new CarView();
        final Blend blend = new Blend();
        byte[] exact;                                    // (waiting to join: where it starts)
        CarView drawn;                                   // (waiting to join: where the picture had it)
    }

    /** Told when a pushed car is no longer ours to simulate: its picture goes back to the snapshots from there. */
    public interface Handoff {
        void released(int car, CarView drawn);
    }

    public Handoff handoff;
    private final Push push = new Push();
    private final Body[] bodies = new Body[Net.MAX_PUSHED];
    private int nBodies;
    private final List<Body> joining = new java.util.ArrayList<>();
    private final List<Integer> leaving = new java.util.ArrayList<>();
    private final CarSim[] gSims = new CarSim[1 + Net.MAX_PUSHED];
    private final CarSpec[] gSpecs = new CarSpec[1 + Net.MAX_PUSHED];
    private final int[] gInputs = new int[1 + Net.MAX_PUSHED];
    private final CarView ba = new CarView(), bb = new CarView();

    // ---- a joint simulation with another driver's car (docs/CARS-PLAN.md § Netcode, "Two drivers leaning on each other")
    private boolean joint;                               // we send inputs, the server simulates, we predict
    private int jointCar;                                // the other car (bodies[0] once its first state has come)
    private boolean anchor, leadKnown;
    private double lead;
    private Body jointBody;                              // (given by the caller, waiting for that first state)
    private long[] hashes;                               // per step: both exact states as we predicted them
    private int[] otherIn;                               // per step: the input we let the other car hold over it
    private int[] plan;                                  // per step: the other's input as the server told it ...
    private int planTo = Integer.MIN_VALUE, otherHold;   // ... known up to this step; after it, this one
    /** Joint states that were what we had predicted, and those that were not (each a replay). */
    public int jointAgreed, jointReplays;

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
        firstSeq = seq;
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
        if (joint) {
            takeMods();                                  // (the server's simulation has them already; its states say so)
        }
    }

    private void takeMods() {
        for (byte[] b : modsNext) {
            sim.mods(b);
        }
        modsNext.clear();
        mods = modsNewest;
    }

    private void applyMods() {
        if (!modsNext.isEmpty()) {
            for (byte[] b : modsNext) {
                sim.mods(b);
            }
            modsNext.clear();
            mods = modsNewest;
        }
        regroup();
    }

    // ------------------------------------------------------------------ pushed cars

    /**
     * The server gave us a driverless car to push ({@code S_TOW}): from the next report boundary on it is simulated
     * here together with our car, starting from {@code exact}. {@code drawn} is where its picture is right now (its
     * {@link RemoteCar#pose}); the picture carries on from there.
     */
    public void tow(int car, CarSim bodySim, CarSpec bodySpec, int seq, int input, byte[] exact, CarView drawn) {
        if (find(car) >= 0) {
            return;
        }
        joining.removeIf(b -> b.car == car);
        leaving.remove((Integer) car);
        Body b = new Body();
        b.car = car;
        b.sim = bodySim;
        b.spec = bodySpec;
        b.input = input;
        b.seq = seq;
        b.exact = exact;
        b.drawn = new CarView();
        b.drawn.set(drawn);
        joining.add(b);
        forceSend = true;
    }

    /** The server takes the car back ({@code S_UNTOW}): our next report is the last that carries it. */
    public void untow(int car) {
        if (joining.removeIf(b -> b.car == car)) {
            return;
        }
        if (find(car) >= 0 && !leaving.contains(car)) {
            leaving.add(car);
            forceSend = true;
        }
    }

    private int find(int car) {
        for (int i = 0; i < nBodies; i++) {
            if (bodies[i].car == car) {
                return i;
            }
        }
        return -1;
    }

    /**
     * The pushed car's own driver turned the wheel ({@code S_WHEEL}): the car holds this input from our next report
     * boundary on (every report says which input each pushed car held over it).
     */
    public void wheel(int car, int input) {
        int at = find(car);
        Body b = at >= 0 ? bodies[at] : null;
        for (Body j : joining) {
            if (j.car == car) {
                b = j;
            }
        }
        if (b != null) {
            b.nextInput = input;
            b.hasNext = true;
            forceSend = true;                                // (so it bites at the next step, not the next report)
        }
    }

    /** At a report boundary: who is in the group from here on, and what each pushed car holds. */
    private void regroup() {
        for (int i = 0; i < nBodies; i++) {
            if (bodies[i].hasNext) {
                bodies[i].input = bodies[i].nextInput;
                bodies[i].hasNext = false;
            }
        }
        for (int k = 0; k < leaving.size(); k++) {
            drop(find(leaving.get(k)));
        }
        leaving.clear();
        while (!joining.isEmpty() && nBodies < Net.MAX_PUSHED) {
            Body b = joining.remove(0);
            join(b, b.exact, b.seq, cur.seq, b.drawn);
        }
    }

    private void join(Body b, byte[] exact, int seq, int ourSeq, CarView drawn) {
        if (b.hasNext) {
            b.input = b.nextInput;
            b.hasNext = false;
        }
        b.sim.load(exact);
        b.sim.view(b.cur);
        b.seq = seq - ourSeq;
        b.cur.seq = seq;
        b.cur.input = b.input;
        b.prev.set(b.cur);
        b.blend.clear();
        if (drawn != null) {
            b.blend.moved(drawn, b.cur);
        }
        b.exact = null;
        b.drawn = null;
        bodies[nBodies++] = b;
    }

    private void drop(int i) {
        if (i < 0) {
            return;
        }
        Body b = bodies[i];
        if (handoff != null) {
            bodyView(b, ba);
            handoff.released(b.car, ba);
        }
        System.arraycopy(bodies, i + 1, bodies, i, nBodies - i - 1);
        bodies[--nBodies] = null;
    }

    private void bodyView(Body b, CarView out) {
        lerp(b.prev, b.cur, acc / Net.STEP, out, q);
        b.blend.apply(out);
    }

    /** How many cars we push right now, their ids, and each as it should be drawn (after {@link #advance}). */
    public int pushed() {
        return nBodies;
    }

    public int pushedCar(int i) {
        return bodies[i].car;
    }

    public void pushedView(int i, CarView out) {
        bodyView(bodies[i], out);
    }

    public boolean pushes(int car) {
        return find(car) >= 0;
    }

    // ------------------------------------------------------------------ the joint simulation

    /** Are we in a joint simulation (between S_JOINT start and end)? */
    public boolean inJoint() {
        return joint;
    }

    /** The other car of the joint simulation, when its simulation is still wanted from the caller ({@link #jointBody}); else 0. */
    public int jointWants() {
        return joint && jointBody == null && nBodies == 0 ? jointCar : 0;
    }

    /**
     * The other car's simulation in our world (like {@link #tow}'s) and where its picture is right now: from the next
     * joint state on it is predicted here, in the present, together with ours.
     */
    public void jointBody(CarSim otherSim, CarSpec otherSpec, CarView drawn) {
        Body b = new Body();
        b.car = jointCar;
        b.sim = otherSim;
        b.spec = otherSpec;
        b.drawn = new CarView();
        b.drawn.set(drawn);
        jointBody = b;
    }

    /** {@code S_JOINT}. Before a state message, give the other car's simulation if {@link #jointWants} asks. */
    public void joint(CarCodec.Joint m) {
        if (m.car != car) {
            return;
        }
        if ((m.flags & Net.JOINT_START) != 0) {
            while (nBodies > 0) {
                drop(0);
            }
            joining.clear();
            leaving.clear();
            joint = true;
            jointCar = m.other;
            jointBody = null;
            epoch = m.epoch;
            if (hashes == null) {
                hashes = new long[HIST];
                otherIn = new int[HIST];
                plan = new int[HIST];
            }
            planTo = Integer.MIN_VALUE;
            sentSeq = Math.max(oldest, Math.min(cur.seq, m.seq));   // every input since the report it starts from
            forceSend = true;
            takeMods();
            return;
        }
        if (!joint || m.epoch != epoch && (m.flags & Net.JOINT_END) == 0) {
            return;
        }
        body(a);
        boolean had = nBodies == 1;
        if (had) {
            bodyView(bodies[0], ba);
        }
        if ((m.flags & Net.JOINT_END) != 0) {
            while (nBodies > 0) {
                drop(0);                                 // (its picture goes back to the snapshots)
            }
            joint = false;
            jointBody = null;
            epoch = m.epoch;
            replayFrom(m.seq, m.exact);
            sentSeq = Math.min(cur.seq, m.seq);          // our next report covers every step since
            forceSend = true;
            body(b);
            blend.moved(a, b);
            return;
        }
        if (!had && jointBody == null || m.other != jointCar) {
            return;                                      // (the caller has no simulation for it: we stay as we are)
        }
        // what the server knows of the other's inputs after this step
        int n = m.seq, to = n;
        otherHold = m.otherInput;
        for (int i = 0; i < m.runs; i++) {
            for (int k = 0; k < m.runSteps[i] && to - n < HIST / 2; k++) {
                plan[++to & HIST - 1] = m.runInputs[i];
            }
            otherHold = m.runInputs[i];
        }
        planTo = to;
        if (had && n <= cur.seq && !anchor) {
            lead += ((cur.seq - n) - lead) * (leadKnown ? 0.1 : 1);     // how far ahead of the server's word we run
            leadKnown = true;
        }
        boolean same = had && n <= cur.seq && n >= oldest && hashes[n & HIST - 1] == hash(m.exact, m.otherExact);
        for (int q = n + 1; same && q <= cur.seq; q++) {
            same = otherIn[q & HIST - 1] == planned(q);
        }
        if (same) {
            jointAgreed++;
            return;
        }
        Body o;
        if (had) {
            o = bodies[0];
        } else {
            o = jointBody;
            jointBody = null;
            ba.set(o.drawn);
            o.drawn = null;
            bodies[nBodies++] = o;
        }
        o.seq = m.otherSeq - n;
        o.sim.load(m.otherExact);
        o.sim.view(o.cur);
        o.cur.seq = m.otherSeq;
        o.cur.input = m.otherInput;
        o.prev.set(o.cur);
        replayFrom(n, m.exact);
        jointReplays++;
        body(b);
        blend.moved(a, b);
        bodyView0(o, bb);
        o.blend.moved(ba, bb);
        if (!had) {
            o.blend.stretch(0.5);                        // (from a late picture to the present: gently)
        }
    }

    private void bodyView0(Body b, CarView out) {
        lerp(b.prev, b.cur, acc / Net.STEP, out, q);
    }

    private int planned(int seq) {
        return seq <= planTo ? plan[seq & HIST - 1] : otherHold;
    }

    /** Our car is at {@code exact} at step {@code from}: replay our inputs since (with the joint body, if there is one). */
    private void replayFrom(int from, byte[] exact) {
        int target = cur.seq;
        if (from >= target || from < oldest) {
            // The server is ahead of us: our browser hung and the simulation went on without us. Start from its word;
            // the time this frame thinks it owes is the hang, which the server has already lived through (advance()).
            restart(from, cur.input, exact);
            noteJoint();
            anchor = true;
            return;
        }
        CarView base = states[from & HIST - 1];
        sim.load(exact);
        sim.view(base);
        base.seq = from;
        base.input = inputs[from & HIST - 1];
        cur.set(base);
        noteJoint();
        for (int s = from + 1; s <= target; s++) {
            prev.set(cur);
            stepGroup(inputs[s & HIST - 1]);
            sim.view(cur);
            cur.seq = s;
            cur.input = inputs[s & HIST - 1];
            states[s & HIST - 1].set(cur);
            noteJoint();
            replayedSteps++;
        }
    }

    /** Remember what we predicted for the step just run (both cars, exactly), to compare with the server's word. */
    private void noteJoint() {
        if (joint && nBodies == 1) {
            hashes[cur.seq & HIST - 1] = hash(sim.save(), bodies[0].sim.save());
        }
    }

    private static long hash(byte[] x, byte[] y) {
        long h = 0xcbf29ce484222325L;
        for (byte v : x) {
            h = (h ^ v & 0xff) * 0x100000001b3L;
        }
        h = (h ^ 0x1ff) * 0x100000001b3L;
        for (byte v : y) {
            h = (h ^ v & 0xff) * 0x100000001b3L;
        }
        return h;
    }

    /** One step of our car and the cars it pushes. */
    private void stepGroup(int input) {
        if (joint && nBodies == 1) {                     // the pair, the lower car id first (as on the server)
            Body o = bodies[0];
            int theirs = planned(prev.seq + 1);
            otherIn[prev.seq + 1 & HIST - 1] = theirs;
            o.input = theirs;
            o.prev.set(o.cur);
            boolean first = car < o.car;
            gSims[first ? 0 : 1] = sim;
            gSpecs[first ? 0 : 1] = spec;
            gSims[first ? 1 : 0] = o.sim;
            gSpecs[first ? 1 : 0] = o.spec;
            gInputs[1] = first ? theirs : input;
            push.clear();
            push.step(gSims, gSpecs, gInputs, 2, first ? input : theirs);
            o.sim.view(o.cur);
            o.cur.seq = prev.seq + 1 + o.seq;
            o.cur.input = theirs;
            return;
        }
        if (nBodies == 0) {
            sim.step(input);
            return;
        }
        gSims[0] = sim;
        gSpecs[0] = spec;
        for (int i = 0; i < nBodies; i++) {
            Body b = bodies[i];
            b.prev.set(b.cur);
            gSims[i + 1] = b.sim;
            gSpecs[i + 1] = b.spec;
            gInputs[i + 1] = b.input;
        }
        push.clear();
        push.step(gSims, gSpecs, gInputs, nBodies + 1, input);
        for (int i = 0; i < nBodies; i++) {
            Body b = bodies[i];
            b.sim.view(b.cur);
            b.cur.seq = prev.seq + 1 + b.seq;
            b.cur.input = b.input;
        }
        if (push.closing > Collide.REST) {
            forceSend = true;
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
        if (anchor) {
            // back from a hang, restarted at the server's step: we belong as far ahead of its word as we always are
            // (its word is a trip old when it gets here, and our inputs take a trip back), not a hang ahead of it
            anchor = false;
            acc = (joint ? Math.max(0, Math.min(Net.STEP_HZ, Math.round(lead))) : 0) * Net.STEP;
        }
        blend.advance(dt);
        for (int i = 0; i < nBodies; i++) {
            bodies[i].blend.advance(dt);
        }
        int owed = 0;
        for (double left = acc; left >= Net.STEP; left -= Net.STEP) {
            owed++;
        }
        // A frame that took longer than HITCH (the browser froze): nobody sampled the controls meanwhile, so the car
        // went on as the server carries a silent driver's car on for the watchers (CarServer.Tuning.holdInputMs): the
        // controls it held for half a second, then nothing pressed. The same line on both sides, so nothing jumps for
        // anyone when the reports resume; the new controls bite from this frame's last two steps.
        int held = cur.input, n = 0;
        boolean hitch = owed > HITCH;
        while (acc >= Net.STEP) {
            acc -= Net.STEP;
            step(hitch && n < owed - 2 ? n < HOLD ? held : CarInput.coast(held) : input);
            n++;
        }
        return n;
    }

    /** The instant (the clock of {@link #advance}) the newest step stands for: steps are 1/120 s apart from there. */
    public double stepTime() {
        return last - acc;
    }

    private void step(int input) {
        prev.set(cur);
        stepGroup(input);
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
        noteJoint();
        if (cur.seq - oldest >= HIST) {
            oldest = cur.seq - HIST + 1;
        }
    }

    /** Answer a touch with another car at once, on our car only; the server decides what it really did. */
    private void bump() {
        boolean hit = false;
        for (int i = 0; i < others.size(); i++) {
            RemoteCar r = others.get(i);
            if (r.id == car || find(r.id) >= 0) {
                continue;                                // (a car we push is in our own simulation, not a picture)
            }
            if (r.clearing()) {
                continue;                                // (just handed back: the car is ahead of its picture)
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
        // (a new driver reports 20 times a second for its first second even standing: the server learns its clock)
        boolean due = owed >= (idle && !joint && cur.seq - firstSeq > Net.STEP_HZ ? Net.SEND_EVERY_IDLE : Net.SEND_EVERY) || change;
        if (joint && owed >= 2 && sentSeq >= oldest) {   // a pedal is told at once (the server waits for it), a wheel
            int was = inputs[sentSeq & HIST - 1];        // being turned 20 times a second
            due |= ((was ^ cur.input) & ~0xff00) != 0;
        }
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
        msg.pushed = nBodies;
        for (int i = 0; i < nBodies; i++) {
            msg.pushedCar[i] = bodies[i].car;
            msg.pushedInput[i] = bodies[i].input;
            msg.pushedExact[i] = bodies[i].sim.save();
        }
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
        if (joint) {
            return CarCodec.input(msg);
        }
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
        // the cars we push are, from this step on, exactly the ones the correction names, at its states
        CarView[] was = new CarView[m.pushed];
        Body[] next = new Body[m.pushed];
        for (int i = 0; i < m.pushed; i++) {
            int at = find(m.pushedCar[i]);
            Body body = at >= 0 ? bodies[at] : null;
            if (body == null) {
                for (Body j : joining) {
                    if (j.car == m.pushedCar[i]) {
                        body = j;
                    }
                }
            }
            if (body == null) {
                continue;                                // (never told about it: the server will see it missing)
            }
            was[i] = new CarView();
            if (at >= 0) {
                bodyView(body, was[i]);
            } else {
                was[i].set(body.drawn);
            }
            next[i] = body;
        }
        for (int i = nBodies - 1; i >= 0; i--) {
            boolean kept = false;
            for (Body n : next) {
                kept |= n == bodies[i];
            }
            if (!kept) {
                drop(i);
            }
        }
        nBodies = 0;
        for (int i = 0; i < m.pushed; i++) {
            if (next[i] != null) {
                joining.remove(next[i]);
                leaving.remove((Integer) next[i].car);
                next[i].input = m.pushedInput[i];        // (the server's newest: nothing older is still to come)
                next[i].hasNext = false;
                join(next[i], m.pushedExact[i], m.pushedSeq[i], m.seq, null);
            }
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
                stepGroup(inputs[s & HIST - 1]);
                sim.view(cur);
                cur.seq = s;
                cur.input = inputs[s & HIST - 1];
                states[s & HIST - 1].set(cur);
                replayedSteps++;
            }
            sentSeq = from;                                  // the next report carries every replayed input
        }
        for (int i = 0, k = 0; i < m.pushed; i++) {
            if (next[i] != null) {
                Body body = bodies[k++];
                lerp(body.prev, body.cur, acc / Net.STEP, bb, q);
                if (m.why == Net.WHY_TELEPORT) {
                    body.blend.clear();
                } else {
                    body.blend.moved(was[i], bb);
                }
            }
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

    /**
     * Call for every other car after its {@link RemoteCar#view}: a car just handed back to its own driver is drawn no
     * deeper than touching ours while its picture falls back into the past (see {@link RemoteCar#clearing}).
     */
    public boolean keepOff(RemoteCar r, CarView out) {
        if (!r.clearing()) {
            return false;
        }
        view(a);
        return r.keepOff(a, spec, out, contact);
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
