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
    /** The server-owned records and the car step each holds from, in step order: taken at that step, in replays too. */
    private final java.util.ArrayList<int[]> modsAt = new java.util.ArrayList<>();
    private final java.util.ArrayList<byte[]> modsBlob = new java.util.ArrayList<>();
    private double last = Double.NaN, acc, frame;
    private List<RemoteCar> others;

    /** A driverless car this driver pushes: simulated here with our own car (see {@link Push}). */
    private static final class Body {
        int car, input, seq;                             // (seq: waiting to join, its step there; then its step − ours)
        CarSim sim;
        CarSpec spec;
        final CarView cur = new CarView(), prev = new CarView();
        final Blend blend = new Blend();
        {
            blend.maxRot = 3.2;                          // (another car guessed to be spinning that wasn't: turned back, no leap)
        }
        byte[] exact;                                    // (waiting to join: where it starts)
        CarView drawn;                                   // (waiting to join: where the picture had it)
        // in a joint simulation: per step the input we let it hold; its driver's inputs as the server told them,
        // known up to planTo, and after that this one
        int[] held, plan;
        int planTo = Integer.MIN_VALUE, hold;
        /** A car that comes in at a later step of ours than the replay starts from (JOINT_FIRST): stepped from here. */
        int joinAt = Integer.MIN_VALUE;
        /**
         * Drawn from the snapshots for now (JOINT_FIRST with a report older than ours: its inputs since are a guess):
         * simulated for our own car's contacts, drawn as the snapshots have it ({@link #shownHeld}) until the group's
         * first real state, when its picture eases from there into the simulation.
         */
        boolean snapHeld, heldSeen;
        /** Drawn from its picture ({@link RemoteCar}), in the present, because it is not about to touch anything (pictures). */
        boolean pictured;
        final CarView heldShown = new CarView();
    }

    /** Told when a pushed car is no longer ours to simulate: its picture goes back to the snapshots from there. */
    public interface Handoff {
        void released(int car, CarView drawn);
    }

    public Handoff handoff;
    private final Push push = new Push();
    private final Body[] bodies = new Body[Net.MAX_BODIES];
    private int nBodies;
    private final List<Body> joining = new java.util.ArrayList<>();
    private final List<Integer> leaving = new java.util.ArrayList<>();
    private final CarSim[] gSims = new CarSim[1 + Net.MAX_BODIES];
    private final CarSpec[] gSpecs = new CarSpec[1 + Net.MAX_BODIES];
    private final int[] gInputs = new int[1 + Net.MAX_BODIES];
    private final CarView ba = new CarView(), bb = new CarView();

    // ---- a joint simulation with another driver's car (docs/CARS-PLAN.md § Netcode, "Two drivers leaning on each other")
    private boolean joint;                               // we send inputs, the server simulates, we predict
    private boolean anchor, leadKnown;
    private double lead;
    /** The other cars' simulations, given by the caller ({@link #jointBody}), each waiting for the first state that names it. */
    private final List<Body> jointWaiting = new java.util.ArrayList<>();
    private long[] hashes;                               // per step: every member's exact state as we predicted it
    private final CarView[] before = new CarView[Net.MAX_BODIES];
    private final Body[] listed = new Body[Net.MAX_BODIES];
    /** Joint states that were what we had predicted, and those that were not (each a replay). */
    public int jointAgreed, jointReplays;

    /** Counters for the HUD's debug line and the tests. */
    public int corrections, replayedSteps;
    /** Corrections that changed nothing a driver can see (the same state we already had: a takeover sent again). */
    public int confirmed;
    private int tookAt = Integer.MIN_VALUE;
    /**
     * The server's word to a driver comes at least every BEAT (CarServer.Tuning.beatMs). No word for SILENT (a beat,
     * 300 ms that a line may hiccup without the driver seeing anything, and a margin): the line is dead. TAKEN_AFTER:
     * the server's Tuning.takeoverMs.
     */
    static final double BEAT = 0.25, SILENT = BEAT + 0.3 + 0.05, TAKEN_AFTER = 2.5;
    /** The silence after which the line counts as dead: SILENT, or more on a slow line (see link). */
    private double silent = SILENT;
    private double heardAt = Double.NaN;
    private int silentHeld;
    /**
     * The car is the server's, which is stopping it: we run its steps as the server does (CarInput.stop) and our keys
     * drive nothing. {@code told}: a takeover said so (else we only reckon it, from the length of the silence).
     */
    private boolean serverHas, told;
    private int yours;
    /** Steps run as the server runs a silent driver's car (see advance). */
    public int mirrored;

    /** Any message of the server's has come, at this instant on the clock of {@link #advance}. Never called: no mirror. */
    public void heard(double now) {
        heardAt = now;
    }

    /**
     * The round trip the server measured for our line (seconds; S_BEAT carries it: the fastest of its samples). One
     * lost packet is not a dead line: it comes again after max(200 ms, about 1.5 round trips) (TCP's retransmission
     * timer) and holds what is behind it, so the server's word can be a beat, that long and the line's jitter apart
     * without anything being wrong; the server has heard every report meanwhile. A beat, 2.5 of the fastest round
     * trip and a tenth of a second: 0.6 s up to a ping of about 140 ms, 0.8 at 250, never more than 1.2 (well inside
     * the 1.5 s the server's clock rule takes a pedal for, so the steps beyond those are still run with nothing
     * pressed, and a stall costs what it did). At 0.6 s for every line, an honest driver at ping 250 had the pedal
     * lifted for up to 0.1 s by every lost packet.
     */
    public void link(double rtt) {
        silent = M.clamp(BEAT + 2.5 * rtt + 0.1, SILENT, 1.2);
    }

    /**
     * An S_BEAT: whose the car is, as the server has it (Net.BEAT_*). After a takeover the car is ours again when the
     * server says so, which it does once it has our answer: until then it brakes the car on, and so do we, so every
     * later sending of the takeover finds us where it is, and the keys bite from one step on both sides. (Driving on
     * from the first sending, the keys ran up to 0.3 s ahead of a server that was still braking: a second correction
     * of half a block.) A takeover we only reckoned: the line gives back at most one beat from before it died that
     * says "yours" (the server stands in after 150 ms, a beat comes every 250), so the second in a row counts.
     */
    public void beat(int says) {
        if (says != Net.BEAT_YOURS) {
            yours = 0;
        } else if (told || ++yours >= 2) {
            serverHas = false;
            told = false;
        }
    }
    /** The server's Tuning.restSteps: a car it stops is stepped until it has been at rest this long. */
    static final int REST_STEPS = 120;
    /** Takeovers taken at our present step without a replay (the car was parked while our line was dead). */
    public int jumped;
    /**
     * The server sent a state this car's simulation refuses ({@link PhysCar#load}): never thrown at the caller. The
     * predictor is over: it steps and reports nothing more, {@link #poll} gives one C_EXIT (out of the seat: the next
     * click starts from a fresh S_DRIVE) and the host drops it. {@link #refusedWhy} and {@link #refusedExact} are for the log.
     */
    public boolean refused;
    public String refusedWhy;
    public byte[] refusedExact;
    private boolean exitSent;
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
        M.fromRotVec(M.neg(cur.wx) * Net.STEP, M.neg(cur.wy) * Net.STEP, M.neg(cur.wz) * Net.STEP, q);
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

    private final double[] hitN = new double[3], ownHitN = new double[3];
    private double ownHit, hitLast;
    private int hitSeq = Integer.MIN_VALUE;
    private static final int FIRST_RUN = Integer.MIN_VALUE;

    /**
     * The simulation's hit at this step, kept for {@link #takeImpact}. A step that is run again (a correction's
     * replay, from step {@code first}; FIRST_RUN: a step run for the first time) tells its hit only when none was told in the steps being run again or the
     * tenth of a second before them: the same crash is heard once, and a crash that only the server's version of
     * those steps has (we had predicted past the wall) is still heard, late.
     */
    private void hit(int step, int first) {
        double h = sim.takeImpact(hitN);
        if (h <= 0 || first != FIRST_RUN && hitSeq > first - Net.STEP_HZ / 10) {
            return;
        }
        // (the core keeps a hit until its next 20 Hz tick: the steps up to there show the same one again)
        boolean same = step > hitSeq && step - hitSeq < Net.SEND_EVERY && h <= hitLast;
        if (same) {
            return;
        }
        hitSeq = Math.max(hitSeq, step);
        hitLast = h;
        if (h > ownHit) {
            ownHit = h;
            ownHitN[0] = hitN[0];
            ownHitN[1] = hitN[1];
            ownHitN[2] = hitN[2];
        }
    }

    /**
     * The driver's own car's hardest hit against blocks since the last call (closing speed in m/s, 0 = none; in
     * {@code normal} the direction the blocks pushed back), each hit once whatever the frame rate and however often
     * its steps are run again. Calling it forgets the hit.
     */
    public double takeImpact(double[] normal) {
        double h = ownHit;
        normal[0] = ownHitN[0];
        normal[1] = ownHitN[1];
        normal[2] = ownHitN[2];
        ownHit = 0;
        return h;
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
    /**
     * The server's new values, holding from car step {@code from} on. Already past it (heard late): taken now, and kept
     * for any replay through that step; the server's run takes it at that very step, so we are corrected at most once.
     */
    public void mods(int version, int from, byte[] blob) {
        int i = modsAt.size();
        while (i > 0 && modsAt.get(i - 1)[0] > from) {
            i--;
        }
        modsAt.add(i, new int[] {from, version});
        modsBlob.add(i, blob);
        if (from <= cur.seq) {
            sim.mods(blob);
            mods = version;
        }
        forceSend = true;
    }

    /** Before step {@code seq} is run (the first time or in a replay): the records that hold from it. */
    private void modsStep(int seq) {
        for (int i = 0; i < modsAt.size(); i++) {
            if (modsAt.get(i)[0] == seq) {
                sim.mods(modsBlob.get(i));
                mods = modsAt.get(i)[1];
            }
        }
        while (!modsAt.isEmpty() && modsAt.get(0)[0] < oldest - 1) {   // (no replay reaches back that far)
            modsAt.remove(0);
            modsBlob.remove(0);
        }
    }

    private void applyMods() {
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

    /** At a report boundary: who is in the group from here on, and what each pushed car holds. */
    private void regroup() {
        for (int k = 0; k < leaving.size(); k++) {
            drop(find(leaving.get(k)));
        }
        leaving.clear();
        while (!joining.isEmpty() && nBodies < Net.MAX_PUSHED) {
            Body b = joining.remove(0);
            b.heldShown.set(b.drawn);
            RemoteCar r = picture(b.car);
            if (r != null) {
                r.pose(b.heldShown);                     // (it was drawn on since the message came)
            }
            join(b, b.exact, b.seq, cur.seq, null);
            easeIn(b, frame);
        }
    }

    private void join(Body b, byte[] exact, int seq, int ourSeq, CarView drawn) {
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
        free(b);
        RemoteCar r = b.pictured ? picture(b.car) : null;
        if (handoff != null && (r == null || !r.inPresent())) {      // (else its picture just goes on)
            if ((b.snapHeld || b.pictured) && b.heldSeen) {
                ba.set(b.heldShown);
            } else {
                bodyView(b, ba);
            }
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

    /** Is this car drawn from our simulation? (false while its picture is held on the snapshots: {@link #shownHeld}) */
    public boolean draws(int car) {
        int i = find(car);
        return i >= 0 && !bodies[i].snapHeld && !bodies[i].pictured;
    }

    /** In a joint simulation the others are drawn as everywhere, in the present ({@link RemoteCar#known}), until they are this near (blocks between the hulls; and away again). */
    static final double TOUCH = 0.5, PART = 1.5;
    /** s: the ease from the picture into the simulation takes about this long. */
    private static final double SOONER = 0.4;

    private void free(Body o) {
        RemoteCar r = picture(o.car);
        if (r != null) {
            r.held = false;
        }
    }

    private RemoteCar picture(int car) {
        for (int i = 0; others != null && i < others.size(); i++) {
            if (others.get(i).id == car) {
                return others.get(i);
            }
        }
        return null;
    }

    /**
     * Once a frame: which of the others in a joint simulation are drawn from it (about to touch us or another of its
     * cars, where only the simulation knows what a push does) and which from their picture. The simulation holds the
     * other driver's last keys until it hears of new ones, 0.4 s later at a ping of 300, and every state puts it right
     * with a jolt; the picture averages (RunOn). Both are of now, so going from one to the other is a small step.
     */
    private void pictures(double dt) {
        for (int i = 0; i < nBodies; i++) {
            Body o = bodies[i];
            RemoteCar r = joint ? picture(o.car) : null;
            boolean near = r == null || !r.known() || near(cur, spec, o, o.pictured ? TOUCH : PART);
            for (int k = 0; k < nBodies && !near; k++) {
                near = k != i && near(bodies[k].cur, bodies[k].spec, o, o.pictured ? TOUCH : PART);
            }
            if (near && o.pictured) {
                o.pictured = false;
                if (o.heldSeen) {
                    easeIn(o, dt);
                }
            } else if (!near && !o.pictured && !o.snapHeld && o.blend.size() < 0.25) {
                o.pictured = true;
                bodyView(o, bb);
                r.handedBack(bb, last);
                o.heldSeen = false;
            }
            if (joint && !o.pictured && !o.snapHeld && o.blend.size() > 0.02) {
                standOff(o);
            }
        }
    }

    /** On its way from the picture into the simulation it is not drawn through our own car (RemoteCar.standOff). */
    private void standOff(Body o) {
        view(ba);
        bodyView(o, bb);
        if (!Collide.overlap(ba, spec, bb, o.spec, contact)) {
            return;
        }
        double h = Math.sqrt(contact.nx * contact.nx + contact.nz * contact.nz), ux = contact.nx / h, uz = contact.nz / h, by = Math.min(RemoteCar.OUT_MOST, contact.depth / h);
        if (h < 0.3 || near(cur, spec, o, 0.3)) {
            return;                                      // (one above the other, or they really touch, or are about to)
        }
        if ((o.cur.px - cur.px) * ux + (o.cur.pz - cur.pz) * uz < 0) {
            return;                                      // (it is on our other side: the picture has to get past us, or hangs beside us)
        }
        a.set(bb);
        double in = Math.max(0, (ba.vx - bb.vx) * ux + (ba.vz - bb.vz) * uz);
        a.px += ux * by;
        a.pz += uz * by;
        a.vx += ux * in;
        a.vz += uz * in;
        o.blend.moved(a, bb);
    }

    /** From what the last frame drew of it (heldShown) into our simulation of it. */
    private void easeIn(Body o, double dt) {
        bodyView0(o, bb);
        o.heldShown.px += o.heldShown.vx * dt;           // (that was the last frame's: a car doesn't stand still for one)
        o.heldShown.py += o.heldShown.vy * dt;
        o.heldShown.pz += o.heldShown.vz * dt;
        o.blend.clear();
        o.blend.expect(o.heldShown.speed() + 2);         // (as far as it goes in a second: an error, not a teleport)
        o.blend.moved(o.heldShown, bb);
        // (after a line that hung for a second it can be 14 blocks: caught up at 22 m/s at most, not in a leap)
        o.blend.stretch(Math.max(M.clamp(Math.sqrt(o.blend.size() / 4), 0.3, 0.75), o.blend.size() * 1.5 / 22));
    }

    private boolean near(CarView a, CarSpec sa, Body o, double by) {
        // (the faster they come together the sooner: the ease into the simulation should be over when they touch)
        double dx = o.cur.px - a.px, dy = o.cur.py - a.py, dz = o.cur.pz - a.pz;
        double closing = ((a.vx - o.cur.vx) * dx + (a.vy - o.cur.vy) * dy + (a.vz - o.cur.vz) * dz) / Math.max(1e-6, M.len(dx, dy, dz));
        double was = sa.grow;
        sa.grow = was + by + M.clamp(closing * SOONER, 0, 4);
        boolean in = Collide.overlap(a, sa, o.cur, o.spec, contact);
        sa.grow = was;
        return in;
    }

    /** The car as the snapshots draw it, this frame: where a held picture eases from when it is let go. */
    public void shownHeld(int car, CarView shown) {
        int i = find(car);
        if (i >= 0 && (bodies[i].snapHeld || bodies[i].pictured)) {
            bodies[i].heldShown.set(shown);
            bodies[i].heldSeen = true;
        }
    }

    private void unhold(Body o) {
        if (!o.snapHeld) {
            return;
        }
        o.snapHeld = false;
        free(o);
        if (o.heldSeen) {
            bodyView0(o, bb);
            o.blend.clear();
            o.blend.moved(o.heldShown, bb);
            o.blend.stretch(M.clamp(Math.sqrt(o.blend.size() / 4), 0.5, 0.75));
        }
    }

    // ------------------------------------------------------------------ the joint simulation

    /** Are we in a joint simulation (between S_JOINT start and end)? */
    public boolean inJoint() {
        return joint;
    }

    /**
     * Does a joint state naming this other car still need its simulation from the caller ({@link #jointBody})? Ask for
     * every other car of an {@code S_JOINT} state before handing the message to {@link #joint}.
     */
    public boolean jointWants(int other) {
        if (!joint || find(other) >= 0) {
            return false;
        }
        for (Body b : jointWaiting) {
            if (b.car == other) {
                return false;
            }
        }
        return true;
    }

    /**
     * Another member's simulation in our world (like {@link #tow}'s) and where its picture is right now: from the next
     * joint state that names it, it is predicted here, in the present, together with ours.
     */
    public void jointBody(int other, CarSim otherSim, CarSpec otherSpec, CarView drawn) {
        Body b = new Body();
        b.car = other;
        b.sim = otherSim;
        b.spec = otherSpec;
        b.drawn = new CarView();
        b.drawn.set(drawn);
        b.held = new int[HIST];
        b.plan = new int[HIST];
        jointWaiting.removeIf(x -> x.car == other);
        jointWaiting.add(b);
    }

    /** {@code S_JOINT}. Before a state message, give the simulation of every other car {@link #jointWants} asks for. */
    public void joint(CarCodec.Joint m) {
        try {
            joint0(m);
        } finally {
            jointWaiting.clear();                        // (a simulation not taken now is asked for again, with a fresh picture)
        }
    }

    private void joint0(CarCodec.Joint m) {
        if (m.car != car) {
            return;
        }
        if ((m.flags & Net.JOINT_START) != 0) {
            while (nBodies > 0) {
                drop(0);
            }
            joining.clear();
            leaving.clear();
            jointWaiting.clear();
            joint = true;
            epoch = m.epoch;
            if (hashes == null) {
                hashes = new long[HIST];
            }
            sentSeq = Math.max(oldest, Math.min(cur.seq, m.seq));   // every input since the report it starts from
            forceSend = true;
            return;
        }
        if (!joint || m.epoch != epoch && (m.flags & Net.JOINT_END) == 0) {
            return;
        }
        body(a);
        if ((m.flags & Net.JOINT_END) != 0) {
            // The joint ran behind our own clock by the slowest driver's lateness, so there are steps to replay to our
            // present. A car the message names lost its driver and is ours to push from the joint's last step: it
            // stays in our simulation through the replay and after it, as if S_TOW had come at that step. (Replayed
            // alone, a car leaning on it sprang into its place for those steps.) Every other member has left.
            int n = m.seq, kept = 0;
            for (int i = nBodies - 1; i >= 0; i--) {
                if (m.find(bodies[i].car) < 0) {
                    drop(i);
                }
            }
            for (int k = 0; k < m.others; k++) {
                int at = find(m.other[k]);
                Body o = at >= 0 ? bodies[at] : null;
                for (int w = 0; o == null && w < jointWaiting.size(); w++) {
                    o = jointWaiting.get(w).car == m.other[k] ? jointWaiting.get(w) : null;
                }
                if (o == null) {
                    continue;                            // (the caller has no simulation for it: the server takes it back)
                }
                if (before[kept] == null) {
                    before[kept] = new CarView();
                }
                if (at >= 0) {
                    bodyView0(o, before[kept]);
                } else {
                    before[kept].set(o.drawn);
                    o.blend.clear();
                    bodies[nBodies++] = o;
                }
                listed[kept++] = o;
                o.sim.load(m.otherExact[k]);
                o.sim.view(o.cur);
                o.seq = m.otherSeq[k] - n;
                o.input = m.otherInput[k];
                o.cur.seq = m.otherSeq[k];
                o.cur.input = o.input;
                o.prev.set(o.cur);
                o.exact = null;
                o.drawn = null;
            }
            jointWaiting.clear();
            joining.clear();
            leaving.clear();
            joint = false;
            epoch = m.epoch;
            replayFrom(n, m.exact);
            for (int k = 0; k < kept; k++) {
                bodyView0(listed[k], bb);
                listed[k].blend.moved(before[k], bb);
            }
            sentSeq = Math.min(cur.seq, m.seq);          // our next report covers every step since
            forceSend = true;
            body(b);
            blend.moved(a, b);
            return;
        }
        // who is in it at this step: each one simulated here already, or waiting with its simulation from the caller
        boolean sameSet = m.others == nBodies;
        for (int k = 0; k < m.others; k++) {
            int at = find(m.other[k]);
            Body o = at >= 0 ? bodies[at] : null;
            for (int w = 0; o == null && w < jointWaiting.size(); w++) {
                o = jointWaiting.get(w).car == m.other[k] ? jointWaiting.get(w) : null;
            }
            if (o == null) {
                return;                                  // (the caller has no simulation for it: we stay as we are)
            }
            sameSet &= at >= 0;
            listed[k] = o;
        }
        // what the server knows of the others' inputs after this step
        int n = m.seq;
        for (int k = 0; k < m.others; k++) {
            Body o = listed[k];
            int to = n;
            o.hold = m.otherInput[k];
            for (int i = 0; i < m.runs[k]; i++) {
                for (int r = 0; r < m.runSteps[k][i] && to - n < HIST / 2; r++) {
                    o.plan[++to & HIST - 1] = m.runInputs[k][i];
                }
                o.hold = m.runInputs[k][i];
            }
            o.planTo = to;
        }
        if (sameSet && n <= cur.seq && !anchor) {
            lead += ((cur.seq - n) - lead) * (leadKnown ? 0.1 : 1);     // how far ahead of the server's word we run
            leadKnown = true;
        }
        if ((m.flags & Net.JOINT_FIRST) == 0) {
            for (int k = 0; k < m.others; k++) {
                unhold(listed[k]);                       // (the group's first real state: the guess is over)
            }
        }
        boolean same = sameSet && n <= cur.seq && n >= oldest && hashes[n & HIST - 1] == hash(m);
        for (int q = n + 1; same && q <= cur.seq; q++) {
            for (int k = 0; same && k < m.others; k++) {
                same = listed[k].held[q & HIST - 1] == planned(listed[k], q);
            }
        }
        if (same) {
            jointAgreed++;
            return;
        }
        // a member that is no longer named has left: its picture goes back to the snapshots
        for (int i = nBodies - 1; i >= 0; i--) {
            if (m.find(bodies[i].car) < 0) {
                drop(i);
            }
        }
        for (int k = 0; k < m.others; k++) {
            Body o = listed[k];
            if (before[k] == null) {
                before[k] = new CarView();
            }
            boolean had = o.drawn == null;
            if (had) {
                bodyView0(o, before[k]);                 // (the body itself: its blend's offset is carried on, not counted twice)
            } else {
                before[k].set(o.drawn);
                jointWaiting.remove(o);
                bodies[nBodies++] = o;
            }
            // (JOINT_FIRST: the other car's state holds at step otherAt of ours, not at n. Before n it is run on alone,
            // on the input it held, as the server's group runs a car from its report to the group's clock; after n it
            // comes into our replay at that step.)
            int at = m.otherAt[k];
            o.seq = m.otherSeq[k] - at;
            o.sim.load(m.otherExact[k]);
            o.joinAt = Integer.MIN_VALUE;
            for (int s = at + 1; s <= n; s++) {
                o.sim.step(m.otherInput[k]);
            }
            if (at > n) {
                o.joinAt = at + 1;
            }
            RemoteCar r = had ? null : picture(o.car);
            if (r != null && r.inPresent() && r.known()) {
                o.pictured = true;                       // (already where it is now: nothing to ease; see pictures)
                o.heldShown.set(o.drawn);
                o.heldSeen = true;
            } else if (at < n && (m.flags & Net.JOINT_FIRST) != 0 && !had) {
                if (r != null) {
                    r.held = true;
                }
                o.snapHeld = true;                       // (its inputs from at to now are a guess: drawn from the snapshots)
                o.heldSeen = false;
            }
            o.sim.view(o.cur);
            o.cur.seq = Math.max(n, at) + o.seq;
            o.cur.input = m.otherInput[k];
            o.prev.set(o.cur);
            o.exact = had ? null : NEW;                  // (marks a newcomer until its blend is set, below)
        }
        java.util.Arrays.sort(bodies, 0, nBodies, (x, y) -> Integer.compare(x.car, y.car));
        replayFrom(n, m.exact);
        jointReplays++;
        body(b);
        blend.moved(a, b);
        for (int k = 0; k < m.others; k++) {
            Body o = listed[k];
            bodyView0(o, bb);
            o.blend.moved(before[k], bb);
            if (o.exact == NEW) {
                // from a late picture to the present, gently: the further behind it was, the longer (the ease's hardest
                // frame stays under about half a m/s up to 2 blocks), but done before the look-ahead it came in with is
                // over: a car still easing when it hits is drawn short of what it hits
                o.blend.stretch(M.clamp(Math.sqrt(o.blend.size() / 4), 0.5, 0.75));
                o.exact = null;
                o.drawn = null;
            }
        }
    }

    private static final byte[] NEW = new byte[0];

    private void bodyView0(Body b, CarView out) {
        lerp(b.prev, b.cur, acc / Net.STEP, out, q);
    }

    private static int planned(Body o, int seq) {
        return seq <= o.planTo ? o.plan[seq & HIST - 1] : o.hold;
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
            hit(s, from + 1);
            sim.view(cur);
            cur.seq = s;
            cur.input = inputs[s & HIST - 1];
            states[s & HIST - 1].set(cur);
            noteJoint();
            replayedSteps++;
        }
    }

    /** Remember what we predicted for the step just run (every member, exactly), to compare with the server's word. */
    private void noteJoint() {
        if (joint && nBodies > 0) {
            long h = hash(0xcbf29ce484222325L, car, sim.save());
            for (int i = 0; i < nBodies; i++) {          // (in car id order, as they are kept)
                h = hash(h, bodies[i].car, bodies[i].sim.save());
            }
            hashes[cur.seq & HIST - 1] = h;
        }
    }

    /** The same over a state message: our car, then the others in car id order. */
    private long hash(CarCodec.Joint m) {
        long h = hash(0xcbf29ce484222325L, car, m.exact);
        int last = Integer.MIN_VALUE;
        for (int done = 0; done < m.others; done++) {
            int next = -1;
            for (int k = 0; k < m.others; k++) {
                if (m.other[k] > last && (next < 0 || m.other[k] < m.other[next])) {
                    next = k;
                }
            }
            if (next < 0) {
                return ~h;                               // (a car named twice: never equal)
            }
            h = hash(h, m.other[next], m.otherExact[next]);
            last = m.other[next];
        }
        return h;
    }

    private static long hash(long h, int id, byte[] x) {
        h = (h ^ id) * 0x100000001b3L;
        for (byte v : x) {
            h = (h ^ v & 0xff) * 0x100000001b3L;
        }
        return (h ^ 0x1ff) * 0x100000001b3L;
    }

    /** One step of our car and the cars it pushes. */
    private void stepGroup(int input) {
        modsStep(prev.seq + 1);
        if (joint && nBodies > 0) {                      // every member, the lower car id first (as on the server)
            int step = prev.seq + 1, k = 0;
            boolean placed = false;
            int first = 0;
            for (int i = 0; i <= nBodies; i++) {
                Body o = i < nBodies ? bodies[i] : null;
                if (!placed && (o == null || car < o.car)) {
                    gSims[k] = sim;
                    gSpecs[k] = spec;
                    gInputs[k] = input;
                    k++;
                    placed = true;
                }
                if (o != null && step < o.joinAt) {
                    continue;                            // (not in it yet: it stands where its state has it)
                }
                if (o != null) {
                    int theirs = planned(o, step);
                    o.held[step & HIST - 1] = theirs;
                    o.input = theirs;
                    o.prev.set(o.cur);
                    gSims[k] = o.sim;
                    gSpecs[k] = o.spec;
                    gInputs[k] = theirs;
                    k++;
                }
            }
            first = gInputs[0];
            push.clear();
            push.step(gSims, gSpecs, gInputs, k, first);
            for (int i = 0; i < nBodies; i++) {
                Body o = bodies[i];
                if (step < o.joinAt) {
                    continue;
                }
                o.sim.view(o.cur);
                o.cur.seq = step + o.seq;
                o.cur.input = o.input;
            }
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
        if (refused) {
            return 0;
        }
        if (M.nan(last)) {
            last = now;
        }
        double dt = M.clamp(now - last, 0, MAX_STEPS_PER_FRAME * Net.STEP);
        last = now;
        acc += dt;
        frame = dt;
        if (anchor) {
            // back from a hang, restarted at the server's step: we belong as far ahead of its word as we always are
            // (its word is a trip old when it gets here, and our inputs take a trip back), not a hang ahead of it
            anchor = false;
            acc = (joint ? Math.max(0, Math.min(Net.STEP_HZ, M.round(lead))) : 0) * Net.STEP;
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
        // The line is silent (see heard): the car does what the server's own car does meanwhile. The server holds the
        // last controls it heard for half a second, then nothing pressed, and after 2.5 s it brakes the car to a
        // stop; so do we, by our own measure of the silence, and report the steps as run. When the line is back the
        // picture is near the truth. It cannot be exact: we know when we last heard the server, not when it last
        // heard us (its word comes every 250 ms, so the line died up to that long after; taken as the middle).
        double silence = M.nan(heardAt) || joint ? 0 : now - heardAt;
        // (Silent for longer than the server waits: it has taken the car, and its word of that is on its way behind
        // whatever else the line held. The car stays the server's until a beat says otherwise, see beat.)
        if (silence > TAKEN_AFTER + BEAT / 2 && !serverHas) {
            serverHas = true;
            yours = 0;
        }
        boolean taken = serverHas && !joint && !M.nan(heardAt);
        if (silence <= silent && !taken) {
            silentHeld = input;
        }
        while (acc >= Net.STEP) {
            acc -= Net.STEP;
            int in = hitch && n < owed - 2 ? n < HOLD ? held : CarInput.coast(held) : input;
            if (silence > silent || taken) {
                mirrored++;
                if (taken) {
                    M.unrotate(cur.qx, cur.qy, cur.qz, cur.qw, cur.vx, cur.vy, cur.vz, q);
                    in = CarInput.stop(silentHeld, q[2], cur.gear);
                } else {
                    in = CarInput.coast(silentHeld);
                }
            }
            step(in);
            n++;
        }
        pictures(dt);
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
        hit(cur.seq, FIRST_RUN);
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
    /** m/s: driving at a car, rather than standing at it. */
    private static final double CREEP = 0.5;
    /**
     * Blocks: put aside by more than this in one step, the drawn car eases there. A touch moves it by less (10 m/s into
     * another car: 0.04 a step). More comes when a joint simulation ends with the cars touching: the other car is a picture
     * again from one step to the next, a little inside ours, and our car was drawn a quarter of a block aside in one frame.
     */
    private static final double ASIDE = 0.05;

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
            if (r.lost()) {
                continue;                                // (no word of it for too long: nobody knows where it is)
            }
            boolean present = r.contactPose(last - acc, cur.speed(), other);
            if (!Collide.overlap(cur, spec, other, r.spec, contact)) {
                continue;
            }
            double ox = other.px - cur.px, oy = other.py - cur.py, oz = other.pz - cur.pz;
            if (present && cur.vx * ox + cur.vy * oy + cur.vz * oz <= CREEP * M.len(ox, oy, oz)) {
                continue;                                // (it can stand in our way but does not push us: see contactPose)
            }
            double bvx = other.vx, bvy = other.vy, bvz = other.vz;
            Collide.resolve(cur, spec, other, r.spec, contact, true, true, 1);
            if (contact.closing > 1) {                   // a real hit (not leaning on it): show the other car taking it
                r.kick(other.vx - bvx, other.vy - bvy, other.vz - bvz);
            }
            double share = M.infinite(r.spec.mass) ? 1 : Math.max(0.5, r.spec.mass / (spec.mass + r.spec.mass));
            double wasX = cur.px, wasY = cur.py, wasZ = cur.pz;
            Collide.separate(cur, contact, -1, share);
            aside(cur.px - wasX, cur.py - wasY, cur.pz - wasZ);
            contactCar = r.id;
            hit = true;
        }
        if (hit) {
            sim.motion(cur);
            sim.view(cur);
        }
    }

    /** Our car was just put aside by this much: far, and only the simulated car is there at once (see ASIDE). */
    private void aside(double dx, double dy, double dz) {
        if (M.len(dx, dy, dz) <= ASIDE) {
            return;
        }
        a.set(cur);
        a.px -= dx;
        a.py -= dy;
        a.pz -= dz;
        blend.moved(a, cur);
        prev.px += dx;                                   // (the picture runs from prev to cur: both are over there now)
        prev.py += dy;
        prev.pz += dz;
    }

    /** The next STATE message to send, or null when none is due. */
    public byte[] poll() {
        if (refused) {
            boolean first = !exitSent;
            exitSent = true;
            return first ? CarCodec.exit() : null;
        }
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
        // (... and every frame for its first third of a second: 20 reports, shoveReports, are what the server needs
        // before this car can be in a joint simulation, and a driver may floor it into another car at once)
        boolean due = owed >= (cur.seq - firstSeq <= Net.STEP_HZ / 3 ? 2 : idle && !joint && cur.seq - firstSeq > Net.STEP_HZ ? Net.SEND_EVERY_IDLE : Net.SEND_EVERY) || change;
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
        msg.pushed = joint ? 0 : nBodies;               // (in a joint simulation only inputs are sent)
        for (int i = 0; i < msg.pushed; i++) {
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
        if (m.car != car || m.epoch != epoch || refused) {
            return;
        }
        try {
            corrected(m);
        } catch (IllegalArgumentException e) {               // a state the simulation refuses: see {@link #refused}
            refused = true;
            refusedWhy = String.valueOf(e.getMessage());
            refusedExact = m.exact.clone();
        }
    }

    private void corrected(CarCodec.Correct m) {
        body(a);
        // (the server's word of the car: a takeover, and it is the server's until a beat says it has our answer;
        // anything else, and it is ours from that state on)
        serverHas = told = m.why == Net.WHY_TAKEOVER;
        yours = 0;
        ack = m.id;
        forceSend = true;
        // (the server's state holds every record from its step or before; later ones are taken at their steps)
        // A takeover from before the step at which we already took one: the same braking, an earlier (or the same)
        // state of it, which we ran on to that step as the server did. It says nothing new; it is answered (ack) and
        // changes nothing. (A line that was dead gives back the takeover and every time it was sent again, one after
        // the other; meanwhile the driver's keys are driving again from the step we took the first at.)
        // (The last word of that braking can be of the very step we took it at or just after: the car has settled.
        // It too is the state we have for that step.)
        boolean same = false;
        if (m.why == Net.WHY_TAKEOVER && m.pushed == 0 && nBodies == 0 && tookAt != Integer.MIN_VALUE && m.seq >= tookAt && m.seq <= cur.seq
                && m.seq > oldest) {
            byte[] ours = sim.save();
            sim.load(m.exact);
            sim.view(b);
            sim.load(ours);
            CarView had = states[m.seq & HIST - 1];
            same = M.len(had.px - b.px, had.py - b.py, had.pz - b.pz) < 0.01 && M.len(had.vx - b.vx, had.vy - b.vy, had.vz - b.vz) < 0.05;
        }
        if (same || m.why == Net.WHY_TAKEOVER && m.pushed == 0 && nBodies == 0 && tookAt != Integer.MIN_VALUE && m.seq < tookAt && cur.seq >= tookAt) {
            confirmed++;
            sentSeq = Math.min(sentSeq, same ? m.seq : tookAt);   // (what we reported since went unread: it answered an older sending)
            return;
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
                join(next[i], m.pushedExact[i], m.pushedSeq[i], m.seq, null);
            }
        }
        int target = cur.seq, from = m.seq, inputNow = cur.input;
        if (from >= target || m.why == Net.WHY_RATE) {
            // the server is ahead of us: start there. Or we were ahead of what its clock allows (the reports of a
            // stall came at once and it credits 1.5 s of them): our clock is its step from here, and the time we
            // were ahead by is gone. (Replayed to our own step we stayed ahead, and were corrected again for every
            // report until the 2 % a second had made it up: 55 corrections after a 2 s stall.)
            restart(from, cur.input, m.exact);
        } else if (from < oldest || m.why == Net.WHY_TAKEOVER && target - from > Net.STEP_HZ || target - from >= HIST) {
            // The server took the car while our line was dead, and this is where it parked it, over a second ago by
            // our clock (while the car still moves a takeover is sent again every half second), or longer ago than
            // our history reaches. The steps since were the server's, stopping the car: our keys of that time
            // drove nothing. The car is there, now, and our clock goes on: the server re-simulates our next report
            // over the steps it carries (CarServer.report, a clock jump).
            // (Replayed, a pedal held through a 10 s dead line carried the car 76 blocks on from where it was parked;
            // and a clock set back to the server's step ran seconds behind real time from then on.)
            // A takeover is a state of the server's braking, and the server has braked on since: the steps up to our
            // present are run as it ran them (CarInput.stop), so every sending of one takeover ends on the same
            // state, wherever in the braking it was taken. (Put at the present step as it stood, the first of a
            // burst showed the car still at speed and short of where it was parked, until the next one came.)
            int keep = oldest;
            sim.load(m.exact);
            sim.view(cur);
            if (m.why == Net.WHY_TAKEOVER) {
                for (int s = from, still = 0; s < target && still < REST_STEPS; s++) {
                    M.unrotate(cur.qx, cur.qy, cur.qz, cur.qw, cur.vx, cur.vy, cur.vz, q);
                    stepGroup(CarInput.stop(cur.input, q[2], cur.gear));
                    sim.view(cur);
                    // (where the server's stepping ends: CarServer.simulate, Tuning.restSteps and CarSim.settling)
                    still = !cur.atRest() ? 0 : still + 1 < REST_STEPS || !sim.settling() ? still + 1 : still;
                    replayedSteps++;
                }
            }
            restart(target, inputNow, sim.save());
            tookAt = m.why == Net.WHY_TAKEOVER ? target : tookAt;
            oldest = Math.min(keep, target);                 // (our inputs since are still ours: a newer word of the
            jumped++;                                        // server's in the same burst is replayed from, as ever)
        } else {
            CarView base = states[from & HIST - 1];
            sim.load(m.exact);
            sim.view(base);
            cur.set(base);
            for (int s = from + 1; s <= target; s++) {
                prev.set(cur);
                if (m.why == Net.WHY_TAKEOVER) {
                    // The server had the car for these steps and was stopping it (CarServer.simulate): they are
                    // replayed as it ran them, and reported so. Our keys of that time drove nothing: the line was
                    // dead, or we said nothing for 2.5 s. (Replayed with them, a pedal held through a dead line put
                    // up to a second of full throttle on the car when the line came back: 8.5 blocks from rest.)
                    M.unrotate(cur.qx, cur.qy, cur.qz, cur.qw, cur.vx, cur.vy, cur.vz, q);
                    inputs[s & HIST - 1] = CarInput.stop(cur.input, q[2], cur.gear);
                }
                stepGroup(inputs[s & HIST - 1]);
                hit(s, from + 1);
                sim.view(cur);
                cur.seq = s;
                cur.input = inputs[s & HIST - 1];
                states[s & HIST - 1].set(cur);
                replayedSteps++;
            }
            sentSeq = from;                                  // the next report carries every replayed input
            tookAt = m.why == Net.WHY_TAKEOVER ? target : tookAt;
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
        lastCorrection = M.len(a.px - b.px, a.py - b.py, a.pz - b.pz);
        // (nothing to see: under a hundredth of a block and under the 0.5 m/s in a frame every picture is held to)
        if (lastCorrection < 0.01 && M.len(a.vx - b.vx, a.vy - b.vy, a.vz - b.vz) < 0.5) {
            confirmed++;
        } else {
            corrections++;
        }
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
            if (!r.inPresent()) {
                return false;
            }
            double dx = out.px - cur.px, dy = out.py - cur.py, dz = out.pz - cur.pz, far = spec.hz + r.spec.hz + 4;
            if (dx * dx + dy * dy + dz * dz > far * far) {
                return false;
            }
            view(a);
            return r.standOff(a, spec, out, contact);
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
