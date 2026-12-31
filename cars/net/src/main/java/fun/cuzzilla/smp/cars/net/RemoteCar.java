package fun.cuzzilla.smp.cars.net;

/**
 * A car someone else simulates, as this client shows it (docs/CARS-PLAN.md § Netcode, "Everyone else").
 *
 * Snapshots carry the car's own clock (seq). They are played back a little in the past, between two snapshots that
 * have both arrived: position on a cubic through both positions and velocities, rotation along the short arc. How far
 * in the past adapts to how unevenly the snapshots arrive. When the next snapshot is late the car runs on along its
 * last velocity and turn rate for a short while, then eases to a stop; when the snapshots are back, the difference
 * between the guess and the truth is blended away ({@link Blend}) instead of jumping.
 *
 * Use, once per rendered frame: {@code view(now, out)}. Passengers' cameras and the bodies of everyone sitting in the
 * car hang on that same pose, so they cannot shake against it.
 */
public final class RemoteCar {
    private static final int CAP = 64;
    /** Playback delay limits, seconds. */
    public static final double MIN_DELAY = 0.075, MAX_DELAY = 0.250;
    /** Run on along the last motion for this long when snapshots stop ... */
    public static final double RUN_ON = 0.25;
    /** ... then ease to a standstill over this long. */
    public static final double EASE_OUT = 0.4;

    /** The blocks as this client sees them, for the guesses (the renderer provides it; null = guesses ignore blocks). */
    public interface Way {
        /**
         * How far a ray from (x, y, z) along the unit direction (dx, dy, dz) gets before it meets a block's collision
         * shape, at most {@code dist}; {@code dist} when nothing is in the way. Unloaded = a block.
         */
        double free(double x, double y, double z, double dx, double dy, double dz, double dist);
    }

    /** The ray runs this far above the centre of mass: over a one-block step (cars climb those), into anything taller. */
    public static final double SHOULDER = 0.6;
    public Way way;

    public final int id;
    public CarSpec spec;
    public final Blend blend = new Blend();
    /** Wheel rotation angles in radians, integrated here from the spin speeds (never interpolated: they wrap). */
    public final double[] wheelAngle = new double[Net.MAX_WHEELS];

    private final CarView[] buf = new CarView[CAP];
    private final boolean[] standIn = new boolean[CAP]; // buf[i] is the server's stand-in for a silent driver
    private final boolean[] cut = new boolean[CAP];     // buf[i] does not follow from buf[i-1]: the server moved the car
    private boolean falling;                            // after a handover: playback is still falling back to its delay
    private boolean seeded;                             // buf[0] is our own last prediction (we just stopped driving)
    private int n;                                       // snapshots held, oldest first
    private int track;
    private double base = Double.NaN;                    // the smallest "arrival − car clock" seen lately
    private double shift = Double.NaN;                   // base + delay as the playback follows them (eased)
    private double late = 0.02;                          // how late snapshots have been arriving, decayed
    private double rate = 1;                             // playback speed (1 = real time), eased
    private double lastKick = -9;
    private int aboveN;                                  // snapshots in a row well above base, and the least of them
    private double aboveMin;
    private double lastArrival = Double.NaN;
    private double play = Double.NaN;                    // the car-clock time being shown
    private double lastView = Double.NaN;
    private boolean ranOn;                               // the last frame was a guess past the newest snapshot
    private double over;                                 // ... by this long
    private final CarView raw = new CarView(), before = new CarView(), shown = new CarView();
    /** A driver's snapshot older than the picture by more than this, while the server's stand-in line still has snapshots to draw, is passed over (see snap). */
    private static final double HOLD_BACK = 0.25;
    private final double[] q = new double[4], t3 = new double[3];
    private double fSteer = Double.NaN, fRpm;
    private final double[] fComp = new double[Net.MAX_WHEELS];

    /** For the debug line and the tests. */
    public int snaps, guessedFrames, jumps;

    public RemoteCar(int id, CarSpec spec, CarView first, int track, double now) {
        this.id = id;
        this.spec = spec;
        for (int i = 0; i < CAP; i++) {
            buf[i] = new CarView();
        }
        this.track = track;
        buf[0].set(first);
        n = 1;
        base = now - first.seq * Net.STEP;
        lastArrival = now;
        play = first.seq * Net.STEP;
        shown.set(first);
    }

    /** A snapshot arrived at {@code now} (seconds, the same clock as {@link #view}). */
    public void snap(CarCodec.Snap m, double now) {
        snaps++;
        CarView s = m.state;
        boolean hadPose = !M.nan(lastView);
        boolean guessed = false;
        if (hadPose) {
            sample(play, before);
            // (a car standing still past its newest snapshot is a guess too: the news may be that it was hit meanwhile)
            guessed = ranOn || n > 0 && play >= buf[n - 1].seq * Net.STEP;
        }
        boolean rewrites = false, isCut = false, landing = false;
        if (seeded) {
            landing = land;
            land = false;
            // the server's line for the car we just left: it starts a little before our own last step, so take it as
            // it comes and run on from it to where we are (the blend covers the small difference)
            seeded = false;
            n = 0;
            track = m.track;
            base = Double.NaN;
            rewrites = true;
        } else if ((m.flags & Net.SNAP_JUMP) != 0) {
            n = 0;
            track = m.track;
            base = Double.NaN;
            rewrites = true;
        } else if (m.track != track && hadPose && n > 0 && standIn[n - 1] && (m.flags & (Net.SNAP_SERVER | Net.SNAP_GUESS)) == 0
                && s.seq * Net.STEP < (ahead ? buf[n - 1].seq * Net.STEP : play) - HOLD_BACK
                && (ahead ? now - lastArrival < 0.3 : play <= buf[n - 1].seq * Net.STEP)) {
            // The driver speaks again after the server stood in for it, and begins with what its line held back: the
            // reports of the whole silence, oldest first, over a frame or two. They are of a past the picture went
            // through on the server's stand-in line; the picture stays on that line until the driver's own reaches
            // it. (Taken as they came, the first of them left the car where the silence began until the rest were
            // in: after a stall of 1.6 s at speed the car was drawn 40 blocks back for one frame.)
            // Only while that line still has something to draw: the picture runs `delay()` behind the newest
            // snapshot, so for that long passing costs nothing. A driver's line that has not come up by then never
            // will, because its clock is behind the stand-in's for good: a new driver's (it starts a round trip
            // after the step it was handed), or a browser that froze for longer than a second (the client makes up
            // one second at most). Waited for, the car stood still on a watcher's screen for as long as the
            // playback's clock took to slew over to it: 0.4 s at a handover at ping 250 (1.97 to 2.63 m/s in a
            // frame on 3 draws of 10), and from 0.6 s after a 2 s freeze for good, while the car drove on.
            return;
        } else if (m.track != track) {
            // the car's timeline changed hands (driver ↔ server): what we hold from this step on is superseded
            track = m.track;
            // the driver spoke: the server's stand-in line never happened. (The server's own word, a takeover or a
            // correction, goes on from its stand-in line: dropped then, the picture fell back on the last the driver
            // had said, 2.5 s ago, until the playback reached the new state: 52 blocks back for a frame.)
            while (n > 1 && standIn[n - 1] && (m.flags & Net.SNAP_SERVER) == 0) {
                n--;
            }
            while (n > 0 && buf[n - 1].seq >= s.seq) {
                n--;
            }
            // the server put the car somewhere its line so far does not lead (a correction, a shove): playback must
            // not draw a path between the two; it runs on along the old line and blends over when it gets there
            isCut = n > 0 && (m.flags & Net.SNAP_SERVER) != 0 && (m.flags & Net.SNAP_GUESS) == 0;
            // ... unless the picture is already past the step it came for: the old line from there on is gone (the
            // loop above), so there is nothing to run on along and no cut ahead to cross. The news is blended over
            // at once, as any rewrite. (Taken as a cut, the picture went from the old line to a guess from the new
            // state in one frame: 2.0 blocks at 19 m/s, a watcher's frame after a driver's 2 s held sendings, cagouille.)
            if (isCut && hadPose && play >= s.seq * Net.STEP) {
                isCut = false;
            }
            rewrites = !isCut;
        } else if (n > 0 && s.seq <= buf[n - 1].seq) {
            return;                                      // old or twice
        }
        if (n == CAP) {
            CarView first = buf[0];
            System.arraycopy(buf, 1, buf, 0, CAP - 1);
            System.arraycopy(standIn, 1, standIn, 0, CAP - 1);
            System.arraycopy(cut, 1, cut, 0, CAP - 1);
            buf[CAP - 1] = first;
            n--;
        }
        standIn[n] = (m.flags & Net.SNAP_GUESS) != 0;
        if (!standIn[n]) {
            stopping = (m.flags & (Net.SNAP_SERVER | Net.SNAP_JUMP)) == Net.SNAP_SERVER
                    && (stopping || n > 0 && standIn[n - 1] && s.seq * Net.STEP > spoke + TAKEOVER - 0.1);
            spoke = s.seq * Net.STEP;
        }
        cut[n] = isCut;
        buf[n++].set(s);
        ranFrom = Integer.MIN_VALUE;
        if (trails != null && n > 0) {
            trails.note(buf[n - 1], id);
        }
        boolean resync = (m.flags & Net.SNAP_RESYNC) != 0;
        if (resync) {
            base = Double.NaN;
        }
        // the playback clock: follow the fastest path (the minimum), leak upwards slowly so a route change is noticed
        double d = now - s.seq * Net.STEP;
        if (M.nan(base) || d < base) {
            base = d;
            aboveN = 0;
        } else if (d - base > 0.06 && (++aboveN >= 20 || d - base > 1.5)) {
            // a second's worth in a row, all clearly later: the car's clock stood still for a while (its driver's
            // browser froze for longer than the catch-up covers). That is a new zero, not lateness. If this is ever
            // wrong, the next snapshot that is faster puts the zero back at once.
            aboveMin = aboveN == 1 ? d : Math.min(aboveMin, d);
            base = aboveMin;
            aboveN = 0;
        } else {
            if (d - base > 0.06) {
                aboveMin = aboveN == 1 ? d : Math.min(aboveMin, d);
            } else {
                aboveN = 0;
            }
            double dt = M.nan(lastArrival) ? 0 : now - lastArrival;
            base += Math.min(d - base, 0.002 * dt);
            late *= Math.exp(M.neg(dt) / 20.0);                // forget old lateness slowly: a steady delay beats a short one
            late = Math.max(late, Math.min(d - base, 0.190));
        }
        lastArrival = now;
        if (!M.nan(zero)) {
            usual = Math.max(0, base - zero) + Net.SEND_EVERY * Net.STEP;
        }
        if (resync && (m.flags & Net.SNAP_JUMP) == 0) {
            // the car's clock stood still while it slept and ours ran on: set ours by this snapshot now, while the car
            // still stands where it slept (later the picture would run ahead of everything known and jump)
            play = now - base - delay();
            shift = Double.NaN;
            rate = 1;
            rewrites = true;
        }
        if (landing && (m.flags & Net.SNAP_JUMP) == 0) {
            play = now - base - delay();
            shift = Double.NaN;
            rate = 1;
            falling = false;
            rewrites = true;
        }
        if ((m.flags & Net.SNAP_JUMP) != 0) {
            play = s.seq * Net.STEP;
            blend.clear();
            owed = false;
            off.clear();
            jumps++;
        } else if (hadPose && (guessed || rewrites)) {
            // the guess (or the superseded line) against the news: blended at the next frame, see settle
            if (!owed) {
                owed = true;
                owedLanding = false;
                owedFrom.set(before);
            }
            if (landing) {
                owedLanding = true;
            }
        }
    }

    /**
     * The picture moved under the news since the last frame: the drawn car stays where it was and eases over. Once
     * per frame, from the pose that was drawn to the pose the news leaves, however many snapshots came in between: a
     * line that was silent gives back all it held at one instant, and each of those snapshots in turn made a guess of
     * its own far past itself (half a second, the turn rate held: a car spinning off a wall, guessed a third of a turn
     * round). Blended one by one, such a pose nobody ever saw was taken for a teleport (over 1.6 rad: Blend.maxRot),
     * which drops the offset: the car jumped by what the blend had held, 1.7 to 1.9 blocks in a frame (frame Δv
     * excess 97 to 113 m/s at ping 250 with 5 % loss on 3 draws of 10).
     */
    private void settle() {
        if (!owed) {
            return;
        }
        owed = false;
        sample(play, raw);
        if (owedLanding) {
            // (its speed × up to a second of lag: a landing, not a teleport. The faster of the two: after a wait the
            // picture had almost stopped, and 16 blocks back went through as a jump)
            blend.expect(Math.max(owedFrom.speed(), raw.speed()) + 2);
        }
        if (ahead) {
            off.moved(owedFrom, raw);
            return;
        }
        blend.moved(owedFrom, raw);
        if (owedLanding) {
            // from the present back onto the playback's past: the gap is speed × delay; over five delays (a second
            // at least) the slip is about 0.3 m/s a frame at 25 m/s whatever the ping (over three it was up to 1.7)
            blend.stretch(M.clamp(5 * blend.size() / Math.max(1, Math.max(owedFrom.speed(), raw.speed())), 1.0, 3));
        }
    }

    private boolean owed, owedLanding;
    private final CarView owedFrom = new CarView();

    // ---- in the present (docs/CARS-PLAN.md § Netcode, "The others in the present")
    private double zero = Double.NaN, zeroAt, zeroNow = Double.NaN;   // our clock at this car's step 0, as told; as followed (eased)
    private boolean ahead;                               // the picture is of now, not of the past
    private final RunOn way1 = new RunOn();
    private int ranFrom = Integer.MIN_VALUE;             // the snapshot way1 runs on from
    private double usual;                                // how old the newest snapshot normally is
    /** Without word of its clock for this long the picture goes back to the past. */
    private static final double CLOCK_LOST = 3;
    /** Run on this long beyond the usual age of the news, then ease to a standstill over FADE. */
    static final double HOLD_ON = 0.9, FADE = 0.8;
    /** An error in the picture is worked off no faster than this (m/s): this much, or this share of the car's speed. */
    static final double WORK_OFF = 2.5, WORK_SHARE = 0.08;
    /** ... and this much for a car that stands: it braked, we saw it go on, and now it rolls back a little. */
    static final double STANDING = 1.8;
    /** 1/s: after a stall of a second it may be ten blocks. Out of place for five seconds is worse than a second of catching up. */
    static final double WORK_BIG = 0.6;
    /** From the past into the present (we just got in) it catches up at this share of its speed: no boost to be seen. */
    static final double HURRY = 0.15;

    /** We drive, and the server told us where this car's clock stands: its step 0 was at {@code zero} on our clock. */
    public void present(double zero, double now) {
        this.zero = zero;
        zeroAt = now;
    }

    /** We don't drive any more: this car is shown in the past again, as every watcher sees it. */
    public void past() {
        zero = Double.NaN;
    }

    /** A joint simulation has begun and eases this picture over to its own: it stays in the past until that is done. */
    boolean held;
    private boolean hurry;                               // on its way from the past into the present

    /** Is this car shown where it is now (true), or a playback delay behind the newest snapshot? */
    public boolean inPresent() {
        return ahead;
    }

    /** Can this car be shown where it is now (we drive and know its clock)? */
    boolean known() {
        return !M.nan(zero) && lastArrival - zeroAt < CLOCK_LOST && n > 0;
    }

    /** Its news is so late that nobody knows where it is: nothing may touch the picture. */
    boolean lost() {
        return ahead && ranOn && over > usual + 0.3;
    }

    /** The ways driven here before, for its guesses. */
    public void trails(Trails t) {
        trails = t;
        way1.trails(t, id);
    }

    private Trails trails;

    private double real = 1;

    /**
     * A driver unheard of for this long: the server brings the car to rest (CarServer.Tuning.takeoverMs). Until then its stand-in rolls
     * on, and everybody knows when that ends. Guessed on as if it went on for ever, the car was 10 blocks too far when the news of
     * the braking came (ping 300), and rolled back for four seconds.
     */
    static final double TAKEOVER = 2.5;
    /** How hard it brakes, as long as we have not seen it (m/s²). */
    static final double STOPS = 18;
    private double spoke = Double.NEGATIVE_INFINITY;     // car clock: the last word that was no stand-in's
    private boolean stopping;                            // ... and it was the server's, bringing the car to rest

    private void begin() {
        CarView s = buf[n - 1];
        ranFrom = s.seq;
        int a = n - 1, b;
        while (a > 0 && !cut[a] && s.seq - buf[a].seq < RunOn.SHORT * Net.STEP_HZ - 0.5) {
            a--;
        }
        b = a;
        while (b > 0 && !cut[b] && s.seq - buf[b].seq < RunOn.LONG * Net.STEP_HZ - 0.5) {
            b--;
        }
        CarView p = buf[a], l = buf[b];
        double dt = (s.seq - p.seq) * Net.STEP, dl = (s.seq - l.seq) * Net.STEP;
        double sp = Math.sqrt(s.vx * s.vx + s.vz * s.vz), was = Math.sqrt(p.vx * p.vx + p.vz * p.vz);
        double turn = s.wy, turnLong = 0, spin = s.wy, pull = 0;
        double dvx = s.vx - p.vx, dvz = s.vz - p.vz, most = (spec.maxAccel * dt + 1) * 1.5;
        if (dt > 0.04 && dt < 0.6 && dvx * dvx + dvz * dvz < most * most) {      // (no hit in between, and no gap)
            pull = M.clamp((sp - was) / dt, M.neg(spec.maxAccel), spec.maxAccel);
            spin = M.halfTurn(M.yaw(s.qx, s.qy, s.qz, s.qw) - M.yaw(p.qx, p.qy, p.qz, p.qw)) / dt;
            if (sp > 2 && was > 2) {
                turn = M.halfTurn(Math.atan2(s.vx, s.vz) - Math.atan2(p.vx, p.vz)) / dt;
                if (dl < 1.2 && l.vx * l.vx + l.vz * l.vz > 4) {
                    turnLong = M.halfTurn(Math.atan2(s.vx, s.vz) - Math.atan2(l.vx, l.vz)) / dl;
                }
            }
        } else if (sp < 2) {
            turn = 0;
        }
        // A car that pushes against something has a speed and gets nowhere (its state's speed is from before the contact):
        // what counts is the way it made.
        real = 1;
        if (dt > 0.04 && dt < 0.6) {
            double made = M.len(s.px - p.px, s.py - p.py, s.pz - p.pz), meant = (s.speed() + p.speed()) / 2 * dt;
            if (meant > 0.02 && made < 0.8 * meant) {
                real = made / meant;
                pull = 0;
            }
        }
        way1.begin(s, spec, way, turn, turnLong, spin, pull, real);
        if (stopping) {
            way1.stops(0, pull < -6 ? M.neg(pull) : STOPS);
        } else if (standIn[n - 1]) {
            way1.stops(Math.max(0, spoke + TAKEOVER - s.seq * Net.STEP), STOPS);
        }
    }

    /** Carried on from the newest snapshot by {@code by} seconds. */
    private void runOn(CarView s, double by, CarView out) {
        if (s.atRest()) {
            out.set(s);
            return;
        }
        if (ranFrom != s.seq) {
            begin();
        }
        double full = (ahead ? usual : leader.usual) + HOLD_ON, u = M.clamp((by - full) / FADE, 0, 1), scale = 1 - u * u * (3 - 2 * u);
        way1.at(Math.min(by, full) + FADE * (u - u * u * u + u * u * u * u / 2), out);
        out.vx *= scale;
        out.vy *= scale;
        out.vz *= scale;
        out.wy *= scale;
    }

    /** What the picture in the present is off by, worked off slowly enough that the car is never seen to surge or to brake. */
    private final Settle off = new Settle();

    private RemoteCar leader;
    private int leadOff;

    /**
     * This car is pushed by {@code by} (null = by nobody): it is shown at the same instant of that car's clock,
     * {@code seqOff} = this car's step − that car's step, so the two are drawn as they were together and cannot overlap.
     */
    public void follow(RemoteCar by, int seqOff) {
        leader = by == this ? null : by;
        leadOff = seqOff;
    }

    /** The car-clock time this car shows at {@code now} (whether or not its {@link #view} ran for this frame yet). */
    private double clock(double now) {
        return M.nan(lastView) || M.nan(play) ? Double.NaN : play + Math.max(0, now - lastView) * rate;
    }

    /** How far behind the newest snapshot we aim to play, seconds. */
    public double delay() {
        return M.clamp(Net.SEND_EVERY * Net.STEP + late + 0.015, MIN_DELAY, MAX_DELAY);
    }

    /** True while the picture is a guess (snapshots are late). */
    public boolean guessing() {
        return ranOn;
    }

    /** How far past the newest snapshot the picture is, seconds (0 = between two snapshots). */
    public double guessedFor() {
        return ranOn ? over : 0;
    }

    /** The car as it should be drawn at {@code now}. */
    public void view(double now, CarView out) {
        double dt = M.nan(lastView) ? 0 : Math.max(0, now - lastView);
        boolean fresh = false;                           // (an offset that began with this very frame stays for it)
        boolean told = !M.nan(zero) && now - zeroAt < CLOCK_LOST && leader == null && !seeded && n > 0 && !(held && !ahead);
        if (told != ahead) {                             // from the past into the present, or back: one long, gentle ease
            settle();
            sample(play + dt * (ahead ? 1 : rate), before);     // (this frame, had nothing changed)
            fresh = true;
            ahead = told;
            zeroNow = zero;
            lastView = now;
            play = told ? now - zero : now - base - delay();
            shift = Double.NaN;
            rate = 1;
            sample(play, raw);
            hurry = told;
            if (told) {
                blend.advance(dt);
                blend.apply(before);                     // (what was drawn, all of it, goes over)
                blend.clear();
                off.clear();
                off.moved(before, raw);
            } else {
                off.advance(dt, WORK_OFF, Settle.HARDEST);
                off.apply(before);
                off.clear();
                blend.clear();
                blend.expect(raw.speed() + 2);
                blend.moved(before, raw);
                blend.stretch(M.clamp(5 * blend.size() / Math.max(1, raw.speed()), 0.3, 3));
            }
        } else if (ahead) {
            settle();
            lastView = now;
            if (Math.abs(zero - zeroNow) > 0.1) {        // its clock was set anew
                sample(play + dt, before);
                fresh = true;
                zeroNow = zero;
                sample(now - zeroNow, raw);
                off.advance(dt, WORK_OFF, Settle.HARDEST);
                off.moved(before, raw);
            } else {
                zeroNow += (zero - zeroNow) * (1 - Math.exp(M.neg(dt) / 1.0));
            }
            play = now - zeroNow;
        } else {
            settle();
            lastView = now;
            follow(now, dt);
        }
        finish(dt, fresh, out);
    }

    /** The playback clock, a little in the past. */
    private void follow(double now, double dt) {
        // The clock's zero and the delay move in steps (a snapshot later than any before raises the delay by its
        // lateness at once); the playback follows them through a short ease, so the slew below starts without a kink
        // (a step of 15 ms put 0.07 m/s into one frame of a car at 30 m/s; nothing to see, but it was half the drawn
        // jerk of a clean ping-250 link). Big moves (a new zero, a handover) go through as they are.
        double late0 = base + delay();
        if (M.nan(shift) || M.nan(play) || Math.abs(late0 - shift) > 0.08) {
            shift = late0;
        } else {
            shift += (late0 - shift) * (1 - Math.exp(M.neg(dt) / 0.3));
        }
        double target = now - shift;
        double lead = leader == null ? Double.NaN : leader.clock(now) + leadOff * Net.STEP;
        if (!M.nan(lead) && !M.nan(play)) {
            // pushed: on the pushing car's clock. Coming onto it (or it re-timing itself) is blended, never a jump
            if (Math.abs(lead - (play + dt)) > 0.02) {
                sample(play + dt, before);
                sample(lead, raw);
                blend.moved(before, raw);
            }
            double was = play;
            play = lead;
            crossCuts(was);
        } else if (M.nan(play) || Math.abs(target - play) > 0.5) {
            sample(play, before);
            play = target;
            sample(play, raw);
            blend.moved(before, raw);
        } else {
            // slew, never jump: up to 10 % fast or slow is invisible on a moving car, as long as the speed-up itself
            // comes on gently
            // (after a handover the picture starts with no delay at all and has to fall back by all of it while every
            // frame is a guess: twice the slew then, so that lasts half as long)
            double off = target - play - dt;
            if (falling && off > -0.02) {
                falling = false;
            }
            double want = 1 + M.clamp(off * 2.5, falling ? -0.2 : -0.1, 0.1);
            rate += (want - rate) * (1 - Math.exp(M.neg(dt) / 0.25));
            double was = play;
            play += dt * rate;
            crossCuts(was);
        }
    }

    private void finish(double dt, boolean fresh, CarView out) {
        sample(play, raw);
        if (ranOn) {
            guessedFrames++;
        }
        out.set(raw);
        if (ahead) {
            hurry &= off.size() > 0.5;
            double go = Math.sqrt(raw.vx * raw.vx + raw.vz * raw.vz);
            boolean goes = go > 5;
            off.advance(fresh ? 0 : dt, Math.max(Math.max(Math.min(WORK_OFF, STANDING + 0.1 * raw.speed()), WORK_SHARE * raw.speed()), hurry ? Math.min(2 * off.size(), Math.max(WORK_OFF, HURRY * raw.speed())) : WORK_BIG * off.size()), hurry ? Settle.GENTLE : Settle.HARDEST,
                    goes ? raw.vx / go : 0, goes ? raw.vz / go : 0);
            off.apply(out);
        }
        blend.advance(fresh ? 0 : dt);                   // (in the present: only a shove we predicted, see kick)
        blend.apply(out);
        // the small parts: a light low-pass rounds the corners of the 20 Hz samples
        double k = M.nan(fSteer) ? 1 : 1 - Math.exp(M.neg(dt) / 0.035);
        if (M.nan(fSteer)) {
            fSteer = out.steer;
            fRpm = out.rpm;
        }
        fSteer += (out.steer - fSteer) * k;
        fRpm += (out.rpm - fRpm) * k;
        out.steer = fSteer;
        out.rpm = fRpm;
        for (int i = 0; i < out.wheels; i++) {
            fComp[i] += (out.compression[i] - fComp[i]) * k;
            out.compression[i] = fComp[i];
            wheelAngle[i] += out.spin[i] * dt;
            if (wheelAngle[i] > 1e4 || wheelAngle[i] < -1e4) {
                wheelAngle[i] %= 2 * Math.PI;
            }
        }
        shown.set(out);
    }

    /** Crossing a cut between {@code was} and play: from the old line onto the new one. */
    private void crossCuts(double was) {
        for (int i = 1; i < n; i++) {
            double tc = buf[i].seq * Net.STEP;
            if (cut[i] && tc > was && tc <= play) {
                guess(buf[i - 1], play - buf[i - 1].seq * Net.STEP, before);
                sample(play, raw);
                blend.moved(before, raw);
            }
        }
    }

    /** Below this (m/s, both cars) a contact is with the car as it was a moment ago, above with where it is by now. */
    private static final double WALK = 5;

    /**
     * Where our own car meets this one, at the instant {@code t}; true: it is in the present, and then it can stand in
     * our way but not push us. Pushing is for the joint simulation, which there always is by then (both clocks are
     * known), and for the server's word. At speed it has to be the
     * present: the late picture is blocks behind the car, and whoever followed one closely ran into it (up to 45
     * corrections a minute at a ping of 300). At walking pace the late picture is within a block, and it is what
     * happened: a guess knows nothing of us, so a car leaning on ours would be reckoned on into it and push it away.
     */
    boolean contactPose(double t, double own, CarView out) {
        pose(out);
        if (!ahead || n == 0) {
            return false;
        }
        if (own < WALK && buf[n - 1].speed() < WALK) {
            CarView last = buf[n - 1];
            if (ranFrom != last.seq) {
                begin();
            }
            out.set(last);                               // (what we were told, at the speed it really makes)
            out.vx *= real;
            out.vy *= real;
            out.vz *= real;
            blend.apply(out);                            // (with the shoves we have given it: hit once, not at every step)
            return true;
        }
        double dt = M.clamp(t - lastView, 0, 0.1);       // (the pose is the last frame's: at racing speed a frame is half a block)
        out.px += out.vx * dt;
        out.py += out.vy * dt;
        out.pz += out.vz * dt;
        return true;
    }

    /** The pose of the last {@link #view} (what the driver's own car bumps into, where riders sit). */
    public void pose(CarView out) {
        out.set(shown);
    }

    /**
     * We drove this car until now and the server has it from here (we got out while it rolled): keep showing it where
     * our prediction drew it at the last frame ({@code now} = that frame's time) and blend into the delayed playback,
     * instead of jumping back by the playback delay.
     */
    public void handedOver(CarView drawn, double now) {
        land = false;
        ahead = false;
        ranFrom = Integer.MIN_VALUE;
        n = 0;
        standIn[0] = false;
        cut[0] = false;
        seeded = true;
        falling = true;
        buf[n++].set(drawn);
        base = now - drawn.seq * Net.STEP;
        late = Math.max(late, 0.05);
        lastArrival = now;
        play = drawn.seq * Net.STEP;
        shift = Double.NaN;
        // (from here the playback runs at real time and falls back by the slew below: a rate left over from the
        // playback before, often 0.9 or so, made the first frame after a hand-back lose a tenth of its way, 1.5 m/s
        // in one frame at 20 m/s: NetSimLeanTest "idle driver pushed", the pusher's car on the pushed driver's screen)
        rate = 1;
        lastView = now;
        shown.set(drawn);
        blend.clear();
        owed = false;
        fSteer = Double.NaN;
    }

    /**
     * We simulated this car while we pushed it and someone else has it from here (its own driver put a pedal down, or
     * we left it behind): like {@link #handedOver}, but its new line may start well behind ours and it may be
     * accelerating, so a long run of guesses would be wrong. With the first snapshot the playback goes onto the real
     * line at once and the whole difference becomes one long, gentle blend (the picture never slows by more than half).
     */
    public void handedBack(CarView drawn, double now) {
        if (!M.nan(zero) && now - zeroAt < CLOCK_LOST && n > 0) {
            // our simulation of it was of the present and so is this picture: the snapshots went on coming all along
            zeroNow = zero;
            ahead = true;
            owed = false;
            play = now - zeroNow;
            lastView = now;
            blend.clear();
            before.set(drawn);
            sample(play, raw);
            off.clear();
            off.moved(before, raw);
            shown.set(drawn);
            clearing = false;
            return;
        }
        handedOver(drawn, now);
        land = true;
        clearing = true;
        sided = false;
        heldAt = lastHeldView = thisHeldView = heldVx = Double.NaN;   // (nothing held over from an earlier hand-back)
    }

    private boolean land, clearing, sided;
    private double heldAt = Double.NaN, lastHeldView = Double.NaN, thisHeldView = Double.NaN, heldX, heldZ, heldVx = Double.NaN, heldVz;
    private final double[] side = new double[3];

    /**
     * After {@link #handedBack}: we stood bumper to bumper with this car in the present, and its picture now falls
     * back into the past, which is inside our own car. Until the picture itself has come clear of us, our car does not
     * collide with it (the car is not there: it is ahead of its picture; a real hit is the server's to judge, from the
     * two cars' true states) and it is drawn no deeper than touching us ({@link #keepOff}).
     */
    public boolean clearing() {
        return clearing;
    }

    /**
     * While {@link #clearing}: {@code out} (this car as {@link #view} just gave it) is moved out of {@code our} car,
     * the one this client drives, as it is drawn: out on the side it was on when it was handed back, as far as it
     * takes. Returns true if it had to be.
     */
    public boolean keepOff(CarView our, CarSpec ourSpec, CarView out, Collide.Contact c) {
        if (!clearing) {
            return false;
        }
        double prevView = thisHeldView;
        thisHeldView = lastView;
        lastHeldView = prevView;                         // (the frame before this one)
        if (!sided) {                                    // which side of us it is on, in our car's own frame
            M.unrotate(our.qx, our.qy, our.qz, our.qw, out.px - our.px, 0, out.pz - our.pz, side);
            double l = Math.sqrt(side[0] * side[0] + side[2] * side[2]);
            if (l < 1e-6) {
                clearing = false;
                return false;
            }
            side[0] /= l;
            side[1] = 0;
            side[2] /= l;
            sided = true;
        }
        if (!Collide.overlap(our, ourSpec, out, spec, c)) {
            if (heldAt == lastHeldView && !M.nan(heldVx)) {
                // it was held on our bumper until the last frame, at our speed; from here it has its own: ease over
                before.set(out);
                before.px = heldX + heldVx * (lastView - heldAt);
                before.pz = heldZ + heldVz * (lastView - heldAt);
                before.vx = heldVx;
                before.vz = heldVz;
                blend.moved(before, out);
                out.set(before);
                shown.set(out);
            } else if (!seeded && !blend.active()) {
                clearing = false;                        // its real line is clear of us: an ordinary picture again
            }
            heldAt = Double.NaN;
            return false;
        }
        M.rotate(our.qx, our.qy, our.qz, our.qw, side[0], 0, side[2], t3);
        double ux = t3[0], uz = t3[2], ul = Math.sqrt(ux * ux + uz * uz);
        ux /= ul;
        uz /= ul;
        double lo = 0, hi = 0.25, x = out.px, z = out.pz;
        for (int i = 0; i < 6; i++) {                    // (up to 16 blocks: more than any car is long)
            out.px = x + ux * hi;
            out.pz = z + uz * hi;
            if (!Collide.overlap(our, ourSpec, out, spec, c)) {
                break;
            }
            lo = hi;
            hi *= 2;
        }
        for (int i = 0; i < 10; i++) {
            double mid = (lo + hi) / 2;
            out.px = x + ux * mid;
            out.pz = z + uz * mid;
            if (Collide.overlap(our, ourSpec, out, spec, c)) {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        out.px = x + ux * hi;
        out.pz = z + uz * hi;
        if (heldAt == lastHeldView && lastView > heldAt) {
            heldVx = (out.px - heldX) / (lastView - heldAt);
            heldVz = (out.pz - heldZ) / (lastView - heldAt);
        } else {
            heldVx = Double.NaN;
        }
        heldX = out.px;
        heldZ = out.pz;
        heldAt = lastView;
        shown.set(out);
        return true;
    }

    /**
     * In the present: a guess never stands inside our own car. {@code out} (as {@link #view} just gave it) is moved out
     * of {@code our} car, sideways only, and what it was moved by goes into the offset, so it comes back as gently as
     * any other error. Real contact is drawn from the joint simulation. Returns true if it had to be.
     */
    private static final double STAND_OFF = 2.5;
    /** Blocks a frame: one that got deep into us (it changed sides, or came past) is let out, not thrown out. */
    static final double OUT_MOST = 0.12;

    boolean standOff(CarView our, CarSpec ourSpec, CarView out, Collide.Contact c) {
        if (off.size() > STAND_OFF || !Collide.overlap(our, ourSpec, out, spec, c)) {
            return false;                                // (far from where it is, it has to get past us, or it is held behind us)
        }
        double h = Math.sqrt(c.nx * c.nx + c.nz * c.nz);
        if (h < 0.3) {
            return false;                                // (one above the other)
        }
        double ux = c.nx / h, uz = c.nz / h, by = Math.min(OUT_MOST, c.depth / h), in = Math.max(0, (our.vx - out.vx) * ux + (our.vz - out.vz) * uz);
        if ((out.px - off.x - our.px) * ux + (out.pz - off.z - our.pz) * uz < 0) {
            return false;                                // (where we think it is lies on our other side)
        }
        off.x += ux * by;
        off.z += uz * by;
        off.vx += ux * in;
        off.vz += uz * in;
        out.px += ux * by;
        out.pz += uz * by;
        out.vx += ux * in;
        out.vz += uz * in;
        shown.set(out);
        return true;
    }

    /** A predicted shove: our car just hit this one; show it yielding before its simulator says so. */
    public void kick(double dvx, double dvy, double dvz) {
        if (lastView - lastKick < 0.5) {
            return;                                      // one shove per hit
        }
        lastKick = lastView;
        blend.kick(dvx, dvy, dvz);
    }

    /** The raw playback pose at car-clock time t. */
    private void sample(double t, CarView out) {
        ranOn = false;
        if (n == 0) {
            out.set(shown);
            return;
        }
        CarView newest = buf[n - 1];
        double tn = newest.seq * Net.STEP;
        if (t >= tn) {
            if (ahead || leader != null && leader.ahead) {
                runOn(newest, t - tn, out);
            } else {
                guess(newest, t - tn, out);
            }
            ranOn = t - tn > 1e-9 && !newest.atRest();
            over = t - tn;
            return;
        }
        int i = n - 2;
        while (i > 0 && buf[i].seq * Net.STEP > t) {
            i--;
        }
        if (i < 0 || buf[i].seq * Net.STEP > t) {
            out.set(buf[0]);                             // before everything we hold: where it came from at this speed
            double back = Math.min(0.5, buf[0].seq * Net.STEP - t);
            out.px -= out.vx * back;
            out.py -= out.vy * back;
            out.pz -= out.vz * back;
            return;
        }
        CarView a = buf[i], b = buf[i + 1];
        if (cut[i + 1]) {
            guess(a, t - a.seq * Net.STEP, out);         // (not a guess in the "snapshots are late" sense)
            return;
        }
        double ta = a.seq * Net.STEP, span = b.seq * Net.STEP - ta, s = (t - ta) / span;
        if (impulse(a, b, span, t - ta, out)) {
            return;
        }
        double s2 = s * s, s3 = s2 * s;
        double h00 = 2 * s3 - 3 * s2 + 1, h10 = (s3 - 2 * s2 + s) * span, h01 = -2 * s3 + 3 * s2, h11 = (s3 - s2) * span;
        out.set(s < 0.5 ? a : b);
        // a tangent longer than three times the way actually covered would overshoot and come back (a car that hit a
        // wall or braked hard between the two snapshots): shorten it, so the drawn car never passes where it stopped
        double chord = M.len(b.px - a.px, b.py - a.py, b.pz - a.pz);
        double la = a.speed() * span, lb = b.speed() * span;
        double ka = la > 3 * chord ? 3 * chord / la : 1, kb = lb > 3 * chord ? 3 * chord / lb : 1;
        h10 *= ka;
        h11 *= kb;
        // The core moves a car by the velocity it has after the step: a snapshot's velocity is the one half a step
        // before its position. As tangents they need that half step added, or every join shows as a ripple in the
        // drawn speed (0.07 m/s under full throttle: 1.7 mm that the curve had to make up every 50 ms).
        double half = 0.5 * Net.STEP / span;
        double hx = half * (b.vx - a.vx), hy = half * (b.vy - a.vy), hz = half * (b.vz - a.vz);
        out.px = h00 * a.px + h10 * (a.vx + hx) + h01 * b.px + h11 * (b.vx + hx);
        out.py = h00 * a.py + h10 * (a.vy + hy) + h01 * b.py + h11 * (b.vy + hy);
        out.pz = h00 * a.pz + h10 * (a.vz + hz) + h01 * b.pz + h11 * (b.vz + hz);
        // the velocity the eye sees: the curve's own slope
        double d00 = (6 * s2 - 6 * s) / span, d10 = (3 * s2 - 4 * s + 1) * ka, d01 = M.neg(d00), d11 = (3 * s2 - 2 * s) * kb;
        out.vx = d00 * a.px + d10 * (a.vx + hx) + d01 * b.px + d11 * (b.vx + hx);
        out.vy = d00 * a.py + d10 * (a.vy + hy) + d01 * b.py + d11 * (b.vy + hy);
        out.vz = d00 * a.pz + d10 * (a.vz + hz) + d01 * b.pz + d11 * (b.vz + hz);
        M.nlerp(a.qx, a.qy, a.qz, a.qw, b.qx, b.qy, b.qz, b.qw, s, q);
        out.qx = q[0];
        out.qy = q[1];
        out.qz = q[2];
        out.qw = q[3];
        out.wx = a.wx + (b.wx - a.wx) * s;
        out.wy = a.wy + (b.wy - a.wy) * s;
        out.wz = a.wz + (b.wz - a.wz) * s;
        out.steer = a.steer + (b.steer - a.steer) * s;
        out.rpm = a.rpm + (b.rpm - a.rpm) * s;
        for (int w = 0; w < b.wheels; w++) {
            out.compression[w] = a.compression[w] + (b.compression[w] - a.compression[w]) * s;
            out.spin[w] = a.spin[w] + (b.spin[w] - a.spin[w]) * s;
        }
    }

    /**
     * A velocity change between two snapshots that no tyre could make is a hit (a wall, another car): an instant, not a
     * curve. Draw what happened: the car runs on at its old velocity up to the instant the two straight lines meet, then
     * leaves at its new one. A smooth curve through the two would brake the car gently into the wall it slammed into.
     */
    private boolean impulse(CarView a, CarView b, double span, double t, CarView out) {
        double dvx = a.vx - b.vx, dvy = a.vy - b.vy, dvz = a.vz - b.vz, dv2 = dvx * dvx + dvy * dvy + dvz * dvz;
        double most = spec.maxAccel * span * 1.5 + 1.5;
        if (dv2 <= most * most) {
            return false;
        }
        // the instant the line from a and the line back from b are closest
        double ex = b.px - b.vx * span - a.px, ey = b.py - b.vy * span - a.py, ez = b.pz - b.vz * span - a.pz;
        double tau = M.clamp((ex * dvx + ey * dvy + ez * dvz) / dv2, 0, span);
        // what is left between them there (the hit was not quite an instant) is spread evenly over the span
        double gx = ex - dvx * tau, gy = ey - dvy * tau, gz = ez - dvz * tau;
        double s = t / span;
        boolean pre = t < tau;
        out.set(pre ? a : b);
        if (pre) {
            out.px = a.px + a.vx * t + gx * s;
            out.py = a.py + a.vy * t + gy * s;
            out.pz = a.pz + a.vz * t + gz * s;
        } else {
            out.px = b.px + b.vx * (t - span) - gx * (1 - s);
            out.py = b.py + b.vy * (t - span) - gy * (1 - s);
            out.pz = b.pz + b.vz * (t - span) - gz * (1 - s);
        }
        out.vx = (pre ? a.vx : b.vx) + gx / span;
        out.vy = (pre ? a.vy : b.vy) + gy / span;
        out.vz = (pre ? a.vz : b.vz) + gz / span;
        // the turn is the hit's doing too: hold the old heading up to it, then turn into the new one
        double r = pre || span - tau < 1e-9 ? 0 : (t - tau) / (span - tau);
        M.nlerp(a.qx, a.qy, a.qz, a.qw, b.qx, b.qy, b.qz, b.qw, r, q);
        out.qx = q[0];
        out.qy = q[1];
        out.qz = q[2];
        out.qw = q[3];
        return true;
    }

    /** Past the newest snapshot: carry on along its velocity and turn rate, then ease to a stop. */
    private void guess(CarView s, double over, CarView out) {
        out.set(s);
        // full speed for RUN_ON, then the speed eases to zero over EASE_OUT (an S-curve: no sudden braking either)
        double u = M.clamp((over - RUN_ON) / EASE_OUT, 0, 1);
        double eff = Math.min(over, RUN_ON) + EASE_OUT * (u - u * u * u + u * u * u * u / 2);
        double scale = 1 - u * u * (3 - 2 * u);
        if (eff <= 0) {
            return;
        }
        // rotate the heading (and the velocity with it) by the turn rate, in small arcs
        int steps = Math.max(1, (int) Math.ceil(eff / (2 * Net.STEP)));
        double h = eff / steps;
        double vx = s.vx, vy = s.vy, vz = s.vz;
        double qx = s.qx, qy = s.qy, qz = s.qz, qw = s.qw;
        M.fromRotVec(s.wx * h, s.wy * h, s.wz * h, q);
        double rx = q[0], ry = q[1], rz = q[2], rw = q[3];
        double[] m = new double[4];
        double nose = spec.hz + spec.cz;
        for (int i = 0; i < steps; i++) {
            if (way != null) {
                // a guess never drives into a block this client can see: stop at it (the news will say what happened)
                double sp = M.len(vx, 0, vz), d = sp * h;    // level: the ray must not find the road on a bounce
                if (sp > 0.5) {
                    double free = way.free(out.px, out.py + SHOULDER, out.pz, vx / sp, 0, vz / sp, d + nose);
                    if (free < d + nose - 1e-6) {
                        // Blocks are square to the axes: along a wall the car slides on (the true car does, after a
                        // glancing hit; stopping it dead for the length of a stall and starting it again read as a
                        // freeze, 5 m/s in a frame). Each axis on its own: the one that is blocked ends, the other goes on.
                        double ax = Math.abs(vx), az = Math.abs(vz);
                        boolean xFree = ax > 0.5 && way.free(out.px, out.py + SHOULDER, out.pz, vx / ax, 0, 0, ax * h + nose) >= ax * h + nose - 1e-6;
                        boolean zFree = az > 0.5 && way.free(out.px, out.py + SHOULDER, out.pz, 0, 0, vz / az, az * h + nose) >= az * h + nose - 1e-6;
                        if (xFree == zFree) {                // a wall across the way (or a corner): stop at it
                            free -= nose;
                            double k = Math.max(0, free) / d;
                            out.px += vx * h * k;
                            out.py += vy * h * k;
                            out.pz += vz * h * k;
                            vx = 0;
                            vy = 0;
                            vz = 0;
                            break;
                        }
                        // The blocked axis ends where the nose meets the wall, in this arc, and not where the arc
                        // happened to begin: the arcs' length changes from frame to frame (see GuessTest), and the
                        // car was drawn up to an arc's way (0.28 block at 17 m/s) nearer or further for a frame.
                        double k = M.clamp((free - nose) / d, 0, 1);
                        if (xFree) {
                            out.pz += vz * h * k;
                            vz = 0;
                        } else {
                            out.px += vx * h * k;
                            vx = 0;
                        }
                    }
                }
            }
            out.px += vx * h;
            out.py += vy * h;
            out.pz += vz * h;
            M.rotate(rx, ry, rz, rw, vx, 0, vz, t3);     // the turn carries the horizontal velocity round
            vx = t3[0];
            vz = t3[2];
            M.mul(rx, ry, rz, rw, qx, qy, qz, qw, m);
            qx = m[0];
            qy = m[1];
            qz = m[2];
            qw = m[3];
        }
        m[0] = qx;
        m[1] = qy;
        m[2] = qz;
        m[3] = qw;
        M.normalize(m);
        out.qx = m[0];
        out.qy = m[1];
        out.qz = m[2];
        out.qw = m[3];
        out.vx = vx * scale;
        out.vy = vy * scale;
        out.vz = vz * scale;
    }
}
