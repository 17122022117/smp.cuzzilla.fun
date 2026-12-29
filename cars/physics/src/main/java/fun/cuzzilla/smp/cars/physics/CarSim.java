package fun.cuzzilla.smp.cars.physics;

/**
 * The car simulation: a rigid body on N raycast wheels with spring-damper suspension, a combined-slip tyre model, an
 * engine with its own inertia behind an automatic clutch and gearbox, brakes with ABS, a handbrake, a speed governor
 * (roads allow more), fuel, tyre wear, fluids, and oriented-box collisions with the blocks' real shapes.
 *
 * <p>Deterministic: {@link #substep} advances 1/120 s with its own input; {@link #tick} is exactly {@link #SUBSTEPS}
 * substeps with one input (a convenience). Only IEEE-exact arithmetic (+ - * / sqrt, abs, min, max, floor; no trigonometry, exp or pow), so the driver's
 * client (TeaVM → Wasm) and the server (HotSpot) reach bit-identical states from the same spec, state, inputs and
 * world (docs/CARS-PLAN.md § Determinism).
 *
 * <p>Written from the textbook models (raycast vehicle, slip ratio / slip angle tyre, friction ellipse, separating
 * axis test). No other mod's source was read for it (only docs/CARS-RESEARCH.md's descriptions of them).
 *
 * <p>Not thread-safe (scratch buffers): one instance per thread; any number of cars of one spec.
 */
public final class CarSim {
    public static final int TICK_HZ = 20, SUBSTEPS = 6;
    public static final double TICK = 1.0 / TICK_HZ, DT = 1.0 / (TICK_HZ * SUBSTEPS);
    private static final double TWO_PI = 6.283185307179586, RAD_TO_RPM = 60 / TWO_PI;

    private final CarSpec spec;
    private final Surfaces surfaces;
    private final Terrain terrain = new Terrain();
    private final Terrain.Hit hit = new Terrain.Hit(), top = new Terrain.Hit();
    private final Terrain.Contact contactOut = new Terrain.Contact();
    private final int n;
    private final double wheelbase, bodyRadius, bodyHeight, driveRadius;
    /** The steered wheels' mean place along the car (from the centre of mass). */
    private final double frontZ, rearZ;
    /**
     * The crank and flywheel the drivetrain turns (kg·m²): the spec's, but never more than 0.4 of the car's mass
     * reflected through first gear. A small engine's first gear is raised for the start grade (the pack's quad:
     * 11 × 6.27), and a saloon's flywheel through it weighed twelve quads: it crawled off the line at 2 m/s².
     */
    private final double engineInertia;

    /** The crank and flywheel inertia the drivetrain uses (kg·m²; the spec's, bounded: see the field). */
    double engineInertia() { return engineInertia; }
    /** Its engine braking (N·m): the spec's, but never more than 0.3 g through first gear (the same small engine). */
    private final double engineBrake;
    /** Steady cornering acceleration the steering assist allows (m/s²): under the rollover limit, for cars that would
     * roll before their tyres slide (infinite for the others). */
    private final double cornerLimit;
    /** The handbrake's torque per wheel: the spec's, or enough to lock a wheel it carries at rest (1.3 × μ N r). */
    private final double handNm;
    /** The body's front (car frame, from the centre of mass), its half width, and the centre of mass's height at rest. */
    private final double noseZ, halfWidth, comHeight;

    /** The steering assist's cornering limit (m/s², infinite for a car whose tyres slide before it rolls). */
    double cornerLimit() { return cornerLimit; }
    /** The ground load (N) on wheel i in the last step (tests). */
    double load(int i) { return load[i]; }
    /** Per standing wheel: how much static friction it uses (0 = rolling), its grip, its brake's hold, its axes and arm. */
    private final double[] standing, grip, heldBy, sumF, sumS, invF, invS;
    /** Per wheel: held by an empty car's parking brake (a locked tyre that never turns: its grip is spec.parkGrip × μN). */
    private final boolean[] parkLock;
    private final Vec3[] forwardW, sideW, armW;
    /** Per wheel: how steep its ground rises along the car's path (rise per run). */
    private final double[] slope, riseAlong;
    /** Body contacts of one step: normal, point, arm, target speed, accumulated impulses. */
    private final Vec3[] cN = new Vec3[48], cP = new Vec3[48], cR = new Vec3[48], cJt = new Vec3[48];
    private final double[] cTarget = new double[48], cJn = new double[48], cEff = new double[48];
    /** Per wheel: the compression at the start of this step (encoded state). */
    private final double[] lastCompression;
    private final Vec3[] boxCentre, boxHalf;
    private final Vec3[] wheelCentre = new Vec3[16], wheelHalf = new Vec3[16];
    private final double[] wheelFloor = new double[16];
    private boolean touching;          // the body rests on or against blocks this step
    private boolean dead;              // the engine can't run (dry, flooded, disabled): not just switched off
    private double window;             // this step's profile half-width
    private final double bodyBottom;   // lowest body point, car frame y

    // per-substep scratch, per wheel
    private final boolean[] contact;
    private final double[] dist, load, upright, wheelTorque, brakeTorque, wheelInertia;
    private double idleHold;
    /** This step's governor share of the drive (1 = none cut; 0 = the governor cuts everything, idle creep too). */
    private double govern = 1;
    /** The throttle on an engine held at a top speed of 0 (racing's grid): it revs freely, nothing reaches the wheels. -1: not held. */
    private double heldThrottle;
    private double engineTe, engineFriction, clutchCap, clutchTorque, wgBefore, weBefore;
    private final Vec3[] normal, mountW;
    private final int[] surf;
    private final int[] fluidKind = new int[1];
    private double pushX, pushY, pushZ;

    public CarSim(CarSpec spec, Surfaces surfaces) {
        spec.validate();
        this.spec = spec;
        this.surfaces = surfaces;
        n = spec.wheelCount();
        contact = new boolean[n];
        dist = new double[n];
        load = new double[n];
        upright = new double[n];
        wheelTorque = new double[n];
        brakeTorque = new double[n];
        wheelInertia = new double[n];
        normal = new Vec3[n];
        mountW = new Vec3[n];
        surf = new int[n];
        lastCompression = new double[n];
        slope = new double[n];
        riseAlong = new double[n];
        standing = new double[n]; grip = new double[n]; heldBy = new double[n]; parkLock = new boolean[n];
        sumF = new double[n]; sumS = new double[n]; invF = new double[n]; invS = new double[n];
        forwardW = new Vec3[n]; sideW = new Vec3[n]; armW = new Vec3[n];
        double zf = 0, zr = 0;
        int nf = 0, nr = 0;
        for (CarSpec.Wheel w : spec.wheels) {
            if (w.steer > 0) { zf += w.z; nf++; } else { zr += w.z; nr++; }
        }
        frontZ = nf > 0 ? zf / nf : 0;
        rearZ = nr > 0 ? zr / nr : 0;
        double wb = nf > 0 && nr > 0 ? zf / nf - zr / nr : 0;
        double dr = 0;
        for (CarSpec.Wheel w : spec.wheels) dr += w.drive * w.radius;
        driveRadius = dr;
        double first = spec.gears.length > 0 ? spec.gears[0] * spec.finalDrive : 0;
        engineInertia = first > 0 && dr > 0
                ? Math.min(spec.engineInertia, 0.4 * (spec.mass + spec.seatMass) * dr * dr / (first * first * spec.efficiency))
                : spec.engineInertia;
        engineBrake = spec.engineBrake();
        wheelbase = wb > 0.5 ? wb : 2.6;
        // static stability: half the narrowest track over the centre of mass height above the ground; a narrow, tall
        // car (the quad) would roll before its tyres slide, so the assist keeps its steady cornering under that
        double halfTrack = Double.POSITIVE_INFINITY, comH = 0;
        for (CarSpec.Axle a : spec.axles) halfTrack = Math.min(halfTrack, Math.abs(spec.wheels[a.left].x - spec.wheels[a.right].x) / 2);
        for (CarSpec.Wheel w : spec.wheels) comH += (w.restLength - spec.mass * spec.gravity / n / w.spring + w.radius - w.y) / n;
        double ssf = halfTrack == Double.POSITIVE_INFINITY ? 2 : halfTrack / Math.max(0.2, comH);
        comHeight = comH;
        double nz = 0, hw = 0;
        for (int b = 0; b + 5 < spec.body.length; b += 6) {
            nz = Math.max(nz, spec.body[b + 5]);
            hw = Math.max(hw, Math.max(Math.abs(spec.body[b]), Math.abs(spec.body[b + 3])));
        }
        noseZ = nz;
        halfWidth = hw;
        cornerLimit = 0.85 * ssf < spec.mu * 1.1 ? 0.85 * ssf * spec.gravity : Double.POSITIVE_INFINITY;
        // the handbrake locks the wheels it acts on, whatever their size and load: a fixed 4000 N·m couldn't lock the
        // pack's heavier, bigger-wheeled cars (the thunderclap's rear tyres carry 6100 N·m at rest: it turned 37° on a
        // 0.6 s pull at 14 b/s, where the highwayman, its tyres just under 4000, turned 111°). Each wheel's static load
        // from the two-axle lever (the wheels sit in the centre-of-mass frame)
        double zHi = Double.NEGATIVE_INFINITY, zLo = Double.POSITIVE_INFINITY;
        for (CarSpec.Wheel w : spec.wheels) { zHi = Math.max(zHi, w.z); zLo = Math.min(zLo, w.z); }
        double hn = spec.handbrakeNm;
        if (zHi - zLo > 0.1) for (CarSpec.Wheel w : spec.wheels) {
            if (!w.handbrake) continue;
            int onAxle = 0;
            for (CarSpec.Wheel o : spec.wheels) if (Math.abs(o.z - w.z) < 0.05) onAxle++;
            double share = (w.z < (zHi + zLo) / 2 ? zHi : M.neg(zLo)) / (zHi - zLo);
            hn = Math.max(hn, 1.3 * spec.mu * spec.mass * spec.gravity * share / onAxle * w.radius);
        }
        handNm = hn;
        int nb = spec.body.length / 6;
        boxCentre = new Vec3[nb];
        boxHalf = new Vec3[nb];
        double r = 0, lo = Double.POSITIVE_INFINITY, hi = Double.NEGATIVE_INFINITY;
        for (int b = 0; b < nb; b++) {
            double[] a = spec.body;
            int o = b * 6;
            boxCentre[b] = new Vec3((a[o] + a[o + 3]) / 2, (a[o + 1] + a[o + 4]) / 2, (a[o + 2] + a[o + 5]) / 2);
            boxHalf[b] = new Vec3((a[o + 3] - a[o]) / 2, (a[o + 4] - a[o + 1]) / 2, (a[o + 5] - a[o + 2]) / 2);
            r = Math.max(r, boxCentre[b].length() + boxHalf[b].length());
            lo = Math.min(lo, a[o + 1]);
            hi = Math.max(hi, a[o + 4]);
        }
        bodyRadius = r;
        bodyBottom = lo;
        bodyHeight = hi - lo;
    }

    public CarSpec spec() { return spec; }

    public Surfaces surfaces() { return surfaces; }

    /** The geometry helper bound to a world (for the validator and the server's own queries). */
    public Terrain terrain(World world) {
        terrain.use(world);
        return terrain;
    }

    /** Advances one game tick (6 substeps, one input). The state must be at a tick boundary. */
    public void tick(CarState s, CarInput in, World world) { tick(s, in, world, Vec3.ZERO); }

    /**
     * Advances one game tick with an external force on the centre of mass (N, world frame): a player pushing a
     * driverless car. Server-side only (driverless cars aren't predicted by anyone).
     */
    public void tick(CarState s, CarInput in, World world, Vec3 push) {
        if (!s.atTick()) throw new IllegalStateException("not at a tick boundary");
        for (int k = 0; k < SUBSTEPS; k++) substep(s, in, world, push);
    }

    /**
     * One step (1/120 s), the primitive: each step may have its own input (the driver's client samples controls every
     * step and draws the newest state). Nothing in the step assumes the input stays constant over a tick.
     */
    public void substep(CarState s, CarInput in, World world) { substep(s, in, world, Vec3.ZERO); }

    public void substep(CarState s, CarInput in, World world, Vec3 push) {
        if (s.wheels != n) throw new IllegalArgumentException("state is for another wheel count");
        terrain.use(world);
        boolean pushOk = M.finite(push.x) && M.finite(push.y) && M.finite(push.z);   // the door: no NaN gets in
        pushX = pushOk ? push.x : 0;
        pushY = pushOk ? push.y : 0;
        pushZ = pushOk ? push.z : 0;
        finite(s);
        if (s.atTick()) s.impact = s.jolt = 0;
        if (s.occupied) s.parked = false;                        // a driver takes the seat: the parking brake is off
        boolean pushed = pushX != 0 || pushY != 0 || pushZ != 0;
        if (s.asleep && (pushed || !in.idle())) s.wake();
        if (!s.asleep) step(s, in);
        s.steps++;
    }

    // ------------------------------------------------------------------------------------------------- the step
    private void step(CarState s, CarInput in) {
        bound(s);
        Quat q = s.rotation();
        Vec3 pos = s.position(), vel = s.velocity(), ang = s.angularVelocity();
        final Quat q0 = q;
        final Vec3 pos0 = pos;
        Vec3 up = q.rotate(Vec3.UP), fwd = q.rotate(Vec3.FORWARD), down = up.scale(-1);
        double fwdSpeed = vel.dot(fwd), speed = vel.length();
        double m = spec.mass, g = spec.gravity;

        // --- fluid at the car's lowest point
        Vec3 belly = pos.addScaled(up, bodyBottom);
        double depth = terrain.fluidDepth(belly.x, belly.y, belly.z, fluidKind);
        s.fluidKind = fluidKind[0];
        s.fluidDepth = depth;
        s.inLava = fluidKind[0] == World.FLUID_LAVA && depth > 0;
        Vec3 ground = pos.addScaled(up, M.neg(spec.comY));
        double groundDepth = terrain.fluidDepth(ground.x, ground.y, ground.z, fluidKind);
        boolean flooded = fluidKind[0] != World.FLUID_NONE && groundDepth > spec.stallDepth;

        // --- engine on/off: runs dry, stalls in deep fluid, restarts by cranking (throttle held) once it can run
        boolean canRun = s.engineEnabled && s.fuel > 0 && !flooded;
        dead = !canRun;
        double thr = in.throttle01(), brk = in.brake01();
        if (!canRun) {
            s.running = false;
            s.crankTimer = 0;
        } else if (!s.running) {
            if (thr > 0.1 || brk > 0.1) {
                s.crankTimer += DT;
                if (s.crankTimer >= spec.restartTime) {
                    s.running = true;
                    s.crankTimer = 0;
                }
            } else s.crankTimer = 0;
        }

        // --- controls: automatic gearbox; in reverse the brake pedal drives and the throttle brakes
        s.manual = in.manual || s.manualOnly;
        gearbox(s, in, thr, brk, fwdSpeed);
        double drive = s.gear < 0 ? brk : thr, brake = s.gear < 0 ? thr : brk;
        // an empty car that has stopped is parked: its parking brake locks the handbrake wheels (handNm each), so
        // it holds a push or a slope up to those tyres' grip (μN, the static-friction solve), and a stronger push slides
        // it on them (fading in below 1 m/s as an empty car rolls to a stop, no jump; latched once at rest). A rolling empty car
        // (engine off: the caller switches it off when the driver leaves) coasts like one in neutral with a gentle
        // brake. With a driver who touches nothing the brakes only hold the car against the slope it stands on (hill
        // hold: a driver reading the chat doesn't roll away), so any push moves it.
        boolean idle = in.idle();
        double still = idle ? clamp(2 - 2 * speed, 0, 1) : 0;
        // the parking brake latches once an empty car is at rest (where the fade above is full: no jump) and holds
        // until someone drives it: speed never releases it (it did, a shove past 1 m/s freed the car to roll on: one
        // pedal pushed a parked car 108 blocks from one start and not at all from another)
        if (s.occupied || !idle) s.parked = false;
        else if (still >= 1) s.parked = true;
        // a hand push (a player leaning on it: the push vector, server side) releases it while it lasts, as if the
        // pusher let the brake off: the car rolls at walking pace and, let go, is held again at once (the latch stays)
        boolean byHand = pushX != 0 || pushY != 0 || pushZ != 0;
        double park = s.occupied || byHand ? 0 : s.parked ? 1 : still;
        // hill hold (a driver aboard, below 1 m/s, no brake pedal, a forward gear): what the slope pulls, ×1.1.
        // Idle, the brakes hold it. With the throttle (nose up) it is a ratchet, like a hill holder: the car can't roll
        // back but nothing resists it going forward, so it pulls away as soon as the drive is strong enough and a
        // pedal too weak for the slope holds instead of rolling back
        boolean hand = in.handbrake || park > 0;
        // (faded in from 0.25 to 0.75 m/s, not a step at 0.5: a push that settled near the step either dropped through it
        // and stopped or caught on it and crawled on, 1 to 50 blocks by millimetres of gap)
        // The coast brake is a share of the weight (coastBrake × m·g over the wheels: the same deceleration for every car,
        // 0.175 ≈ 2.8 m/s², 3.1 with rolling and air) plus the slope's share of each wheel's brake, so it stops on slopes too. As a share of
        // brakeNm it only stopped cars through the brake's step-timing (the old explicit path, 2.1 to 6.2 m/s² by car)
        double coast = idle && !s.running && !s.occupied && !byHand ? clamp((speed - 0.25) / 0.5, 0, 1) : 0;
        if (!s.running) drive = 0;
        // idle creep: armed by the drive pedal, disarmed by the brake pedal (in the gear's sense), the handbrake, an
        // empty seat or a dead engine; armed, an automatic with nothing pressed creeps at walking pace
        if (!s.occupied || !s.running || brake > 0.05 || in.handbrake) s.creep = false;
        else if (drive > 0.05) s.creep = true;
        boolean creeping = s.creep && idle && s.gear != 0 && spec.creepSpeed > 0;

        // --- pass 1: suspension rays (the ground profile; a fast tyre bridges a small rise: the window widens)
        // (only near level: on a stair flight the steps must stay steps; and only slab-high steps are bridged: while the
        // window is widened a taller step is a wall, so a fast car never ramps up a full block)
        // The widening fades out from a pitch of 0.3 to 0.45, not at once at 0.3: cut at once, a car pitched up past 0.3
        // by a slab then a block at 14-17 m/s had its ground steepen under it in a step (the ramp it was climbing became
        // the narrow window's, a rise of a block over a block and a half), which pitched it up further: the rear axle
        // was kicked into its bump stop at the crest and the car flew 1.0-1.5 blocks above the plateau, nose first
        double widen = clamp((0.45 - Math.abs(fwd.y)) / 0.15, 0, 1);
        window = spec.stepWindow * Math.max(1, 1 + widen * (Math.abs(fwdSpeed) / spec.stepWindowSpeed - 1));
        double speedFactor = 0;
        int grounded = 0;
        boolean anyFlat = false;
        for (int i = 0; i < n; i++) {
            CarSpec.Wheel w = spec.wheels[i];
            mountW[i] = pos.add(q.rotate(w.mount()));
            lastCompression[i] = s.compression[i];
            contact[i] = probe(mountW[i], down, up, fwd, w.restLength + w.radius, w.radius, i);
            if (contact[i]) {
                grounded++;
                Surfaces.Surface sf = surfaces.get(surf[i]);
                speedFactor += sf.road ? spec.topSpeed : spec.offRoadTopSpeed * sf.topSpeedFactor;
            }
            if (flat(s, i)) anyFlat = true;
        }
        speedFactor = grounded > 0 ? speedFactor / grounded : spec.topSpeed;     // the surfaces' mean speed cap
        double groundSlope = groundSlope(down, fwd);
        if (fluidKind[0] != World.FLUID_NONE && groundDepth > 0.05) speedFactor *= spec.wadingTopSpeed;

        // --- pass 2: spring + damper → wheel loads; anti-roll bars
        for (int i = 0; i < n; i++) {
            CarSpec.Wheel w = spec.wheels[i];
            if (!contact[i]) {
                load[i] = 0;
                upright[i] = 0;
                s.compression[i] = 0;
                continue;
            }
            double comp = w.restLength + w.radius - dist[i];
            // the compression rate the body's motion can make: its speed into the ground plus riding up a slope as
            // steep as a step ramp; a ground level that jumps (a stair's riser coming into view) isn't a velocity, so
            // the damper and the bump stop never kick the car into the air for it
            Vec3 vm = vel.add(ang.cross(mountW[i].sub(pos)));
            double into = vm.dot(down), along = vm.sub(down.scale(into)).length();
            double reach = Math.abs(into) + along + 0.5;
            // the ground's level is smooth along the car's path but jumps when a wheel slides sideways past a block's
            // edge: the wheel then rises onto it gently (0.25 m/s) instead of loading the spring for nothing
            // (closing on the ground along its own normal: a car pitched down a slope meets the flat at the bottom)
            double approach = Math.max(Math.max(0, into), M.neg(vm.dot(normal[i])) / Math.max(0.5, M.neg(down.dot(normal[i]))));
            // riding up a rise: only moving toward it (a car rolling back off a wall doesn't climb the block it left)
            double vf = vm.dot(fwd);
            double toward = vf * riseAlong[i] < 0 ? 0 : Math.abs(vf);
            // and the gentle rise onto a ground that jumped never while the wheel leaves that ground: the spring kept
            // building compression as the car rolled away from it and pushed it on, more work out than in (a quad
            // resting on its side, its tyres brushing the floor, rocked for good, gaining 37 J a swing)
            double creep = Math.max(0, 0.5 - Math.max(0, vm.dot(normal[i])));
            comp = Math.min(comp, s.compression[i] + (approach + toward * (Math.abs(riseAlong[i]) + 0.3) + creep) * DT);
            double rate = clamp((comp - s.compression[i]) / DT, M.neg(reach), reach);
            double fs = w.spring * comp + w.damper * rate;
            if (comp > w.maxCompression) {
                // inelastic: stops the approach within a step and carries up to 3 g, never a catapult
                double mEff = m / n;
                fs += Math.min(spec.bumpStopRate * (comp - w.maxCompression),
                        mEff * Math.max(0, rate) / DT + 3 * mEff * g);
            }
            // the spring pushes along the axis, the ground along its normal: this is the normal load that does the
            // spring's work (so riding up a slope costs exactly the height gained)
            // and the probes stop finding ground at an axis 78° off the ground's normal: its load fades out over the
            // last 5° before that (far past any car's tip angle), not at once, or a car resting on its side or nose
            // near that angle rocked for good, the contact coming and going
            double axisOn = M.neg(down.dot(normal[i]));
            upright[i] = clamp((axisOn - 0.2) / 0.1, 0, 1);
            load[i] = Math.max(0, fs) / Math.max(0.5, axisOn) * upright[i];
            s.compression[i] = comp;
        }
        for (CarSpec.Axle a : spec.axles) {
            if (!contact[a.left] && !contact[a.right]) continue;
            double t = a.antiRoll * (s.compression[a.left] - s.compression[a.right]);
            // (faded like the springs: the bar loaded a tipped car's wheels with compression they carry nothing for)
            if (contact[a.left]) load[a.left] = Math.max(0, load[a.left] + t * upright[a.left]);
            if (contact[a.right]) load[a.right] = Math.max(0, load[a.right] - t * upright[a.right]);
        }

        // --- steering: the lock shrinks with speed (a keyboard assist), but a sliding car gets its full lock back
        // (countersteering a drift needs it), rate-limited
        double vLat = Math.abs(vel.dot(q.rotate(Vec3.LEFT)));
        double slide = clamp(3 * vLat / Math.max(speed, 1), 0, 1);
        double tmax = spec.maxSteerTan * spec.steerSpeedRef / (spec.steerSpeedRef + Math.abs(fwdSpeed) * (1 - slide));
        // and, for a car that would roll before its tyres slide, a roll-stability cap, as a real one works: (1) on the
        // lock's kinematic lateral (v² tan / L ≤ limit), divided by the understeer it has learnt in the turn it is making
        // (what it pulls, speed × yaw rate, over that kinematic lateral, learnt over about 1.5 s once the turn pulls
        // half the limit, forgotten when the wheel turns the other way: rollLearn, encoded); (2) on what it pulls: steering further into the turn slows as that
        // nears the limit, holds at it and eases back above it (a proportional cap on the steering rate, so it never
        // hunts). The kinematic cap alone was 40 % conservative (the quad pulled 0.48 g at a 0.81 g cap and needed an
        // 8-block circle at 8 b/s); what it pulls alone lags a quick flick (the tall van kept 0.03 of its lighter
        // side's load in a full-lock flick at 14 b/s, 0.12 now; 0.13 on the kinematic cap): learnt slowly and forgotten on
        // a reversal, a flick is still capped on the kinematic estimate
        double vv = fwdSpeed * fwdSpeed, ds = spec.steerRate * DT;
        double yawUp = ang.dot(up), aLat = Math.abs(fwdSpeed * yawUp);
        double target = in.steer11() * tmax;
        s.rollCapped = false;
        if (spec.drift != null) steerDrift(s, in, q, vel, ang, target, grounded);
        else {
        // (not on its side or roof: there is nothing left to roll, and steering is what scrubs it still)
        if (cornerLimit != Double.POSITIVE_INFINITY && vv > 1 && up.y >= 0.3) {
            boolean into = target * yawUp * fwdSpeed < 0;
            double aKin = vv * Math.abs(s.steer) / wheelbase;
            double seen = into && aLat > (fwdSpeed < 0 ? 0.25 : 0.5) * cornerLimit && aKin > 0 ? 1 - clamp(aLat / aKin, 0.4, 1) : 0;
            s.rollLearn = into ? s.rollLearn + (seen - s.rollLearn) * DT / 1.5 : 0;   // forgotten on a reversal
            // across a slope gravity leans the car too: the limit is the same share of the tip-over lateral as on the
            // flat, a rigid car's on that slope, (ssf cos φ − sin φ) / (cos φ + ssf sin φ) g, φ the ground's tilt
            // toward the turn's outside (turning right, the outside is the left: a raised left side unloads it). Taken
            // from where the wheels meet the ground this step, the left ones' mean height over the right ones' across
            // the car's heading (block tops are flat: the ground's normals never show a slope), not from the body: its
            // own lean in a turn is already in the limit
            double raised = 0;
            Vec3 side = q.rotate(Vec3.LEFT);
            double sx = side.x, sz = side.z, sl = Math.sqrt(sx * sx + sz * sz);
            double ly = 0, ry = 0, lh = 0, rh = 0;
            int nl = 0, nr = 0;
            for (int i = 0; i < n; i++) {
                if (!contact[i]) continue;
                Vec3 g0 = mountW[i].add(down.scale(dist[i]));
                double h = sl > 0.1 ? (g0.x * sx + g0.z * sz) / sl : 0;
                if (spec.wheels[i].x > 0) { ly += g0.y; lh += h; nl++; } else { ry += g0.y; rh += h; nr++; }
            }
            if (nl > 0 && nr > 0 && sl > 0.1) {
                double sep = lh / nl - rh / nr, rise = ly / nl - ry / nr;
                if (sep > 0.3) raised = clamp(rise / Math.sqrt(sep * sep + rise * rise), -0.7, 0.7);   // sin of the left side's rise
            }
            double sOut = target > 0 ? M.neg(raised) : raised, cOut = Math.sqrt(1 - sOut * sOut);
            double ssf = cornerLimit / (0.85 * spec.gravity);
            double limit = clamp(cornerLimit * (ssf * cOut - sOut) / (ssf * Math.max(0.05, cOut + ssf * sOut)), 0.1 * cornerLimit, 3 * cornerLimit);
            // backing up, the steered wheels trail and the car's swing overshoots the lock's lateral about twice (a
            // full-lock flick in reverse at 7.5 b/s pulled 14 b/s² on a lock good for 8): reversing, 0.4 of the limit
            // from 7.5 b/s (about any car's top in reverse), faded in from 5 (parking speeds keep the whole lock)
            double back = fwdSpeed < 0 ? 1 - 0.6 * clamp((M.neg(fwdSpeed) - 5) / 2.5, 0, 1) : 1;
            double cap = back * limit * wheelbase / (vv * (1 - s.rollLearn));
            if (into) {
                double k = clamp((limit - aLat) / (0.1 * cornerLimit), -1, 1);
                cap = Math.min(cap, Math.max(0, Math.abs(s.steer) + ds * k));
            }
            // (a slide gets its full lock back to countersteer it, against the turn; into the turn the cap holds: a
            // tall car sliding across a slope or out of a flick would otherwise steer itself over; and never backing up:
            // there is no drift to countersteer, and the full lock fed the swing)
            if (!into && fwdSpeed > 0) cap = Math.max(tmax * slide, cap);
            // (3) on the wheel loads themselves, this step's: steering that would turn the light side further inside
            // eases back while it carries under 0.3 of its half (holds at 0.3, free above 0.45), whatever the cause
            // (a slope, the body's sway, a soft car's lean); the rate cap again, never a jump
            double lsum = 0, rsum = 0;
            for (int i = 0; i < n; i++) if (spec.wheels[i].x > 0) lsum += load[i]; else rsum += load[i];
            double half = (lsum + rsum) / 2;
            if (half > 0 && target != 0) {
                double inside = (target > 0 ? rsum : lsum) / half;               // turning right, the right is inside
                double km = clamp((inside - 0.3) / 0.15, -1, 1);
                if (km < 1) cap = Math.min(cap, Math.max(0, (target * s.steer > 0 ? Math.abs(s.steer) : 0) + ds * km));
            }
            s.rollCapped = cap < Math.abs(target);
            target = target > 0 ? Math.min(target, cap) : Math.max(target, M.neg(cap));
        } else s.rollLearn = 0;
        s.steer += clamp(target - s.steer, M.neg(ds), ds);
        }

        // --- governor
        double vcap = (s.gear < 0 ? spec.reverseTopSpeed : speedFactor) * s.topSpeedScale;
        if (anyFlat) vcap = Math.min(vcap, spec.flatTopSpeed);
        // racing's grid (docs/GEARBOX-PLAN.md § The start): the engine revs, the car stands. Let go with too many revs, the
        // wheels spin and part of the drive is gone for a moment
        boolean onGrid = spec.box != null && s.topSpeedScale <= 0 && s.gear > 0;
        heldThrottle = onGrid ? drive : -1;
        s.launchTimer = Math.max(0, s.launchTimer - DT);
        if (s.held && !onGrid && drive > 0) s.launchTimer = SPIN_SECONDS * clamp((s.rpm() / spec.redlineRpm - SPIN_FROM) / 0.12, 0, 1);
        s.held = onGrid;
        if (spec.box != null && s.gear > 0) {
            // the pull fades over the whole way up to the speed allowed here (CarSpec.Box.fade). Where that is less than the
            // car's top speed (grass, water, damage) the engine pushes harder at it, by the speeds' ratio, and the air holds
            // it back less, by its square: what may be left there is the cube of it
            double full = spec.topSpeed * Math.max(1, s.topSpeedScale), r = Math.min(1, vcap / full);
            double x = vcap > 0 ? Math.abs(fwdSpeed) / vcap : 2, left = (1 - spec.box.fade) * r * r * r;
            govern = x < 1 ? CarSpec.Box.share(x, left) : left * clamp((spec.box.past - x) / (spec.box.past - 1), 0, 1);
            if (vcap <= 0) govern = 0;
            drive *= govern;
        } else {
            double over = Math.abs(fwdSpeed) - (vcap - spec.governorBand);
            govern = over > 0 ? Math.max(0, 1 - over / spec.governorBand) : 1;
            if (over > 0) drive *= govern;
        }
        // the governor caps the idle creep as well: the converter's walking-pace pull is drive too. Ungoverned, a car held
        // at a top speed of 0 (racing's grid hold) crept off the line after a throttle tap armed the creep (owner 12-24);
        // cut entirely, the car isn't creeping at all, so the idle hold keeps it standing
        if (govern == 0) creeping = false;
        // on its side the engine lets go: the one wheel that still touches pushed the car along like that for as long as the
        // throttle was down (the idle creep does it too), and a car that never rests is never righted (from 53° to 64° of roll: past where any car tips over)
        if (spec.box != null) {
            double upright = clamp((0.9 - Math.abs(s.rotation().rotate(Vec3.LEFT).y)) / 0.1, 0, 1);
            drive *= upright;
            if (upright == 0) creeping = false;
        }
        if (spec.drift != null) drive *= driftDrive;
        pullAwayGear(s, thr, Math.abs(fwdSpeed));
        stuckGear(s, thr, drive, Math.abs(fwdSpeed));
        s.appliedThrottle = drive;                                   // (fuel goes by the pedal, whatever share of it speeds the car up)
        paces = spec.box != null && spec.box.pace < 1 && s.gear > 0 && drive > 0 && heldThrottle < 0;
        if (paces) drive *= paced(s, spec.torqueAt(s.rpm()) * s.powerScale * drive, Math.abs(fwdSpeed));
        if (s.launchTimer > 0) drive *= SPIN_PULL;                   // (after the pace, or that would hand it back)
        s.appliedBrake = brake;
        s.against = s.against < 1 ? 0 : s.against * (1 - FOLLOW);

        // --- engine, clutch, fuel → drive torque per wheel; brakes
        drivetrain(s, drive, creeping);
        // the slope the car stands on: its pitch, or the steepest ground under a tyre (a wheel against a step pulls
        // harder than the body's tilt shows)
        double groundSin = Math.abs(fwd.y);
        for (int i = 0; i < n; i++) if (contact[i]) groundSin = Math.max(groundSin, slope[i] / Math.sqrt(1 + slope[i] * slope[i]));
        double holdNeed = s.occupied && brk == 0 && s.gear > 0
                ? clamp(2 - 2 * speed, 0, 1) * m * g * (groundSin * 1.1 + (idle ? 0.01 : 0)) : 0;
        // idle: the hold acts on the car after the static friction (idleHold); pulling away: a ratchet (after integration)
        // (creeping, the hold is the pulling-away ratchet: it can't roll back, and nothing stops it creeping on)
        double hillHold = 0, ratchet = (!idle || creeping) && fwd.y > 0.02 ? holdNeed : 0;
        idleHold = idle && !creeping ? holdNeed : 0;
        for (int i = 0; i < n; i++) {
            CarSpec.Wheel w = spec.wheels[i];
            brakeTorque[i] = Math.max(brake * w.brakeNm, coast * Math.min(w.brakeNm, spec.coastBrake * m * g * w.radius / n + groundSlope * w.brakeNm))
                    + (hand && w.handbrake ? (in.handbrake ? spec.drift != null && speed > 3 ? spec.drift.handBrake : 1 : park) * handNm : 0)
                    + hillHold * w.radius;
        }

        // --- pass 3: tyres
        Vec3 force = new Vec3(pushX, pushY - m * g, pushZ), torque = Vec3.ZERO;
        double nominal = m * g / n, totalLoad = 0, parkSpare = 0;
        for (int i = 0; i < n; i++) totalLoad += load[i];
        for (int i = 0; i < n; i++) {
            CarSpec.Wheel w = spec.wheels[i];
            double R = w.radius, Iw = wheelInertia[i];
            boolean locked = hand && w.handbrake;
            boolean driftRear = spec.drift != null && w.steer == 0;
            double tw = w.steer != 0 ? ackermann(s.steer * w.steer, M.neg(w.x)) : 0;
            s.steerTan[i] = tw;
            standing[i] = 0;
            parkLock[i] = false;
            if (!contact[i] || load[i] <= 0) {
                double sp = brakeSpin(s.spin[i] + wheelTorque[i] * DT / Iw, brakeTorque[i], 0, false, Iw, w);
                s.spin[i] = behindEngine(s, i, sp, 0) * (1 - 0.5 * DT);                      // bearings
                s.grounded[i] = contact[i];
                s.slip[i] = 0;
                advanceAngle(s, i);
                continue;
            }
            double N = load[i];
            Vec3 nrm = normal[i];
            Vec3 wf = q.rotate(new Vec3(M.neg(tw), 0, 1).normalize());       // steering right turns the wheel toward -x
            Vec3 f = wf.addScaled(nrm, M.neg(wf.dot(nrm))).normalize();
            Vec3 sd = nrm.cross(f);                                       // the wheel's left, along the ground
            Vec3 cp = mountW[i].addScaled(down, dist[i]);
            Vec3 r = cp.sub(pos);
            Vec3 vp = vel.add(ang.cross(r));
            double vlong = vp.dot(f), vlat = vp.dot(sd);
            Surfaces.Surface surface = surfaces.get(surf[i]);
            // on stepped ground steeper than a slab road the patch sits on step noses: road tread skates (edgeGrip)
            double edge = clamp((Math.abs(slope[i]) - 0.6) / 0.3, 0, 1);
            double mu = spec.mu * surface.grip * wearGrip(s, i) * (1 - (1 - spec.edgeGrip) * edge);
            double D = Math.max(Math.abs(vlong), spec.lowSpeed);
            double stiff = w.tyres > 1 ? 1.3 : 1;
            double vside = vlat;                       // what the solve below counts as sliding sideways
            if (spec.drift != null) {
                mu *= driftRear ? spec.drift.rear : driftFront;
                if (driftRear) vside = 0;              // a drift car's rear: drive and side apart (driftSide, below)
            }

            // wheel spin: implicit in the tyre's linear region (stable at any load), then the brake
            double w0 = s.spin[i], Td = wheelTorque[i];
            double kx = 2 * mu * N * stiff / (spec.kappaPeak * D);
            double wLin = (Iw * w0 / DT + Td + kx * R * vlong) / (Iw / DT + kx * R * R);
            // a brake weaker than the torque the road puts through a locked tyre can't lock the wheel: it is a Coulomb
            // torque inside the implicit solve (the wheel stops only if the brake can hold it). Applied after the solve,
            // its whole step's spin went at once and a light wheel at a few rad/s stopped dead: the coast brake's 0.15
            // locked a parked quad's front wheels into a slide that came and went (two steady speeds for one pedal).
            // A brake as strong as the locked tyre takes the explicit path, as before (ABS, handbrake, a hard stop), and so
            // does every brake of a car with a driver: its pedal braking is tuned on that path (half a pedal stopped
            // 25-75 % shorter there than its torque alone would; owner decision before that changes)
            double sy0 = vside / D / spec.alphaPeak * stiff, sx0 = M.neg(vlong) / D / spec.kappaPeak * stiff, rho0 = Math.sqrt(sx0 * sx0 + sy0 * sy0);
            double lockNm = rho0 > 1e-9 ? mu * N * curve(rho0, spec.slideRatio) * Math.abs(sx0) / rho0 * R : 0;
            boolean weak = !s.occupied && brakeTorque[i] > 0 && brakeTorque[i] < lockNm;
            // an empty car's parking brake holding its wheels (not the driver's handbrake): along the car its locked tyres
            // give one constant resistance, spec.parkGrip × μN, from a standstill through a slide (no static peak, no
            // fall to slideRatio, and the wheel can't spin up, so only the car's own mass bounds the force). A resistance
            // that fell with speed made a marginal push knife-edge: the pair either stopped or broke away, 1 to 50 blocks
            // by millimetres of gap. Sideways the tyre is as before
            boolean parkHold = locked && !in.handbrake && !weak;
            parkLock[i] = parkHold;
            double parkF = parkHold ? spec.parkGrip * mu * N : 0;
            if (parkHold) parkSpare += (1 - spec.parkGrip) * mu * N;
            double wB = weak ? implicitBrake(Iw * w0 / DT + Td + kx * R * vlong, Iw / DT + kx * R * R, brakeTorque[i])
                    : brakeSpin(wLin, brakeTorque[i], vlong, spec.abs && !locked, Iw, w);

            // combined slip on the friction ellipse
            double sx = (wB * R - vlong) / D / spec.kappaPeak * stiff, sy = vside / D / spec.alphaPeak * stiff;
            double rho = Math.sqrt(sx * sx + sy * sy);
            // the linear solve balances the torque against 2·ρ (the curve's slope at zero) but the tyre gives ρ(2 − ρ):
            // re-solve with the curve's secant stiffness, (2 − ρ)/2, so the wheel spins up until the real force balances
            // the torque (otherwise a fifth of the drive vanishes at ρ 0.4: a loaded car stalls on a grade it can climb)
            boolean past = false;                      // the torque beats the curve's peak: the wheel breaks loose
            for (int it = 0; it < 3 && rho > 1e-9 && rho < 1; it++) {
                double ks = kx * (2 - rho) / 2;
                double wS = weak ? implicitBrake(Iw * w0 / DT + Td + ks * R * vlong, Iw / DT + ks * R * R, brakeTorque[i])
                        : brakeSpin((Iw * w0 / DT + Td + ks * R * vlong) / (Iw / DT + ks * R * R), brakeTorque[i], vlong,
                        spec.abs && !locked, Iw, w);
                double sxS = (wS * R - vlong) / D / spec.kappaPeak * stiff, rhoS = Math.sqrt(sxS * sxS + sy * sy);
                if (rhoS >= 1) { past = true; break; } // past the peak: the saturated branch below takes it from here
                wB = wS;
                sx = sxS;
                rho = rhoS;
            }
            double F = mu * N * curve(rho, spec.slideRatio);
            double fx = parkHold ? M.neg(parkF) * Math.signum(vlong) : rho > 1e-9 ? F * sx / rho : 0, fy = rho > 1e-9 ? M.neg(F) * sy / rho : 0;
            // saturated: the spin follows the torque balance explicitly, but never past the linear-region solution
            // (that would flip the slip within one step: the wheel would oscillate, even spin backwards)
            double wNew = wB;
            if (rho > 1) {
                double wExp = brakeSpin(w0 + (Td - fx * R) * DT / Iw, brakeTorque[i], vlong, spec.abs && !locked, Iw, w);
                double sxNew = (wExp * R - vlong) / D / spec.kappaPeak * stiff;
                if (sxNew * sx > 0 && Math.abs(sxNew) >= 1) wNew = wExp;
            } else if (past) {
                // more torque than the tyre carries at its peak: the wheel spins up by the excess (the sub-peak
                // solution would hold it below the peak and swallow the rest of the torque)
                double wExp = brakeSpin(w0 + (Td - fx * R) * DT / Iw, brakeTorque[i], vlong, spec.abs && !locked, Iw, w);
                if ((wExp - wB) * sx > 0) wNew = wExp;
            }

            if (driftRear) fy = M.neg(Math.signum(vlat)) * driftSide(Math.abs(vlat) / D, Math.abs(fx) / (mu * N)) * driftLoose * mu * N;
            // never push the contact past zero slip within one substep (no jitter at low speed)
            double mEff = m * N / totalLoad;                 // this wheel's share of the car's mass
            double wFree = brakeSpin(w0 + Td * DT / Iw, brakeTorque[i], vlong, false, Iw, w);
            double fxMax = parkHold ? Math.abs(vlong) * mEff / DT : Math.abs(wFree * R - vlong) / (DT * (1 / mEff + R * R / Iw));
            fx = clamp(fx, M.neg(fxMax), fxMax);
            // sideways with the mass the contact really feels (a light, narrow car rolls instead of stopping: the plain
            // share of its mass would overshoot and shake it)
            double mSide = N / totalLoad / effective(q, r, sd, r.addScaled(nrm, spec.rollCenterHeight));
            fy = clamp(fy, M.neg(Math.abs(vlat)) * mSide / DT, Math.abs(vlat) * mSide / DT);
            // standing (almost): static friction takes over, solved for all wheels together after the integration;
            // sideways always, along the car only while the brake/handbrake holds the wheel (a free wheel rolls)
            Vec3 at = r.addScaled(nrm, spec.rollCenterHeight);
            double b = clamp(1 - Math.sqrt(vlong * vlong + vlat * vlat) / spec.lowSpeed, 0, 1);
            boolean held = b > 0 && brakeTorque[i] > 0 && wFree == 0 && !weak;
            standing[i] = b;
            heldBy[i] = held ? (parkHold ? parkF : brakeTorque[i] / R) : 0;
            if (b > 0) {
                grip[i] = b * mu * N * DT;
                forwardW[i] = f;
                sideW[i] = sd;
                armW[i] = at;
                fy *= 1 - b;
                if (held) fx *= 1 - b;
            }
            double rollCoeff = surface.rolling + (flat(s, i) ? spec.flatRolling : 0);
            double frr = Math.min(rollCoeff * N, Math.abs(vlong) * mEff / DT) * Math.signum(vlong) * (held ? 1 - b : 1);

            Vec3 fn = nrm.scale(N), fh = f.scale(fx - frr).addScaled(sd, fy);
            if (driftRear && driftGlide > 0) {
                // a slide keeps its speed: with the throttle down, part of what the sideways force takes off it is given
                // back along the way the car goes (never more than it took)
                double vh = Math.sqrt(vp.x * vp.x + vp.y * vp.y + vp.z * vp.z);
                double drag = vh > 1 ? fy * sd.dot(vp) / vh : 0;
                if (drag < 0) fh = fh.addScaled(vp, M.neg(drag) * driftGlide / vh);
            }
            double wet = terrain.fluidDepth(cp.x, cp.y + 0.01, cp.z, fluidKind);
            if (wet > 0) fh = fh.addScaled(vp, M.neg(spec.fluidDrag) * 0.5 * Math.min(wet, 2 * R));   // wading
            force = force.add(fn).add(fh);
            torque = torque.add(r.cross(fn)).add(at.cross(fh));
            wNew = held ? 0 : behindEngine(s, i, wNew, vlong / R);
            s.spin[i] = wNew;
            double slipSpeed = Math.sqrt((wNew * R - vlong) * (wNew * R - vlong) + vlat * vlat);
            s.grounded[i] = true;
            s.slip[i] = slipSpeed;
            s.wear[i] = Math.min(1, s.wear[i] + (spec.wearPerMeter * Math.abs(vlong) + spec.wearPerSlipMeter * slipSpeed)
                    * surface.wear * (N / nominal) / w.tyres * DT);
            advanceAngle(s, i);
        }
        s.airborne = grounded == 0;
        // a parked car on a slope: the locked tyres' grip beyond parkGrip (up to their full μN, what they held before the
        // parking brake became one constant resistance) holds what the slope pulls ×1.1, as the idle hill hold does. The
        // slope is the ground's (0 on the flat whatever the body's pitch), so a push on level ground meets parkGrip × μN alone
        if (parkSpare > 0) idleHold = Math.min(parkSpare, m * g * groundSlope * 1.1);
        finishEngine(s, fwdSpeed);

        // --- fluid: buoyancy and drag by depth over the body
        if (depth > 0) {
            double sub = Math.min(1, depth / bodyHeight);
            force = force.add(new Vec3(0, spec.buoyancy * m * g * sub, 0)).addScaled(vel, M.neg(spec.fluidDrag) * Math.min(depth, bodyHeight));
            torque = torque.addScaled(ang, M.neg(spec.fluidDrag) * sub * 4);
        }

        // --- air, downhill overspeed, damping
        // (a slipstream is less air to push: the drag at the raised top speed is what the engine carries there, power over speed)
        double air = spec.box != null && s.topSpeedScale > 1 ? spec.drag / (s.topSpeedScale * s.topSpeedScale * s.topSpeedScale) : spec.drag;
        force = force.addScaled(vel, M.neg(air) * speed);
        double allowed = vcap * 1.08;
        if (grounded > 0 && speed > allowed) force = force.addScaled(vel, M.neg(spec.overspeedDrag) * (speed - allowed) / speed);
        torque = torque.addScaled(ang, M.neg(spec.angularDamping));
        if (spec.drift != null) torque = torque.addScaled(up, M.neg(driftTurn) * spec.inertiaY);
        if (spec.spinCatch != null) s.pulled = in.handbrake || s.pulled && !settled(q.unrotate(vel), ang.dot(up));
        if (spec.spinCatch != null && s.pulled && grounded > 0 && s.gear >= 0) {
            double hold = 0;                                            // each wheel on the ground its part, less on loose ground
            for (int i = 0; i < n; i++) if (load[i] > 0) hold += clamp(1 - (1 - surfaces.get(surf[i]).grip) * spec.spinCatch.loose, 0, 1);
            torque = torque.addScaled(up, catchSpin(q.unrotate(vel), ang.dot(up)) * hold / n * spec.inertiaY);
        }

        // --- integrate (semi-implicit Euler)
        Vec3 prev = pos;
        vel = vel.addScaled(force, DT / m);
        Vec3 alpha = q.rotate(q.unrotate(torque).div(spec.inertia()));
        ang = ang.addScaled(alpha, DT);
        double angLen = ang.length();
        if (angLen > spec.maxAngularSpeed) ang = ang.scale(spec.maxAngularSpeed / angLen);
        boolean stands = false;
        for (int i = 0; i < n; i++) stands |= standing[i] > 0;
        if (stands) {
            Vec3[] va = {vel, ang};
            stand(s, q, va);
            vel = va[0];
            ang = va[1];
        }
        if (ratchet > 0) {
            double back = M.neg(vel.dot(fwd));
            if (back > 0) vel = vel.addScaled(fwd, Math.min(back, ratchet * DT / m));
        }
        if (idleHold > 0) {
            // idle hill hold, completing the brakes' static friction: stops the roll along the car with at most what
            // the slope pulls ×1.1 (+1 % of the weight), so it stands on any slope it can, and a push still moves it
            double along = vel.dot(fwd), h = idleHold * DT / m;
            vel = vel.addScaled(fwd, M.neg(clamp(along, M.neg(h), h)));
        }
        pos = pos.addScaled(vel, DT);
        q = q.integrate(ang, DT);
        if (spec.box != null && spec.box.slideHold) holdGear(s, s.velocity(), vel, up, fwd, ang.dot(up));
        s.setPosition(pos);
        s.setRotation(q);
        s.setVelocity(vel);
        s.setAngularVelocity(ang);

        touching = false;
        terrainCount = 0;
        collide(s, prev);
        // a climb it can't make (the "too steep for this car" hint): stalled flat out with the nose up on a grade, or
        // against a step or high-centred on one; not against a wall: something solid 1.5 blocks above the ground the
        // car stands on, just ahead of its nose (a block and a slab: no car climbs that), is a wall, not a climb
        boolean stalled = s.running && s.gear > 0 && in.throttle01() >= 0.8 && Math.abs(fwdSpeed) < 1.0;
        s.climbBlocked = stalled && (fwd.y > 0.25 || (s.impact > 0 || touching) && !wallAhead(s));
        sleepCheck(s, in, pos0, q0);
    }

    // ------------------------------------------------------------------------------------------------- drift handling
    /** This step: how much of the slide's drag is given back, how loose the rear is (CarSpec.Drift). */
    private double driftGlide, driftLoose = 1, driftDrive = 1, driftTurn, driftFront, driftTarget, driftRate;

    private double driftCurve(double tan) {
        CarSpec.Drift d = spec.drift;
        double x = tan / d.edge;
        return x < 1 ? d.bite * x * (2 - x) : Math.min(1, d.bite + (1 - d.bite) * (tan - d.edge) / (d.rearPeak - d.edge));
    }

    /** A drift car's rear tyre sideways, as a share of its grip: full at rearPeak and past it, less the drive's share. */
    private double driftSide(double tan, double drive) {
        double d = Math.min(1, drive);
        return driftCurve(tan) * (1 - spec.drift.couple * d * d * 0.5);
    }

    /**
     * A drift car's steering (docs/DRIFT-PLAN.md § How it works). Not sliding, the wheels turn as every car's do. In a
     * slide the driver's key and throttle ask for an angle, the angle asks for a turn rate, and the front tyres are
     * pointed at the slip that gives it, never past their peak: they steer against the slide by themselves, and the key
     * only says more or less. From the encoded state and this step's input alone, so a corrected client goes on the same.
     */
    private void steerDrift(CarState s, CarInput in, Quat q, Vec3 vel, Vec3 ang, double plain, int grounded) {
        CarSpec.Free e = spec.drift.free;
        double free = 1;                                                  // how much of the steering is the free swing's
        if (e == null) {
            s.rollLearn = 0;
            free = 0;
        } else {
            double want = in.steer11(), hands = (want - s.rollLearn) * s.rollLearn < 0 ? e.home : e.hands;   // letting go is quicker than turning in
            s.rollLearn += clamp(want - s.rollLearn, M.neg(hands * DT), hands * DT);
            if (e.start > 0) free = sliding(s, in, q.unrotate(vel), M.neg(q.unrotate(ang).y), grounded);
        }
        if (free < 1) heldSlide(s, in, q, vel, ang, plain, grounded);
        if (free > 0) {
            double glide = driftGlide, drive = driftDrive, loose = driftLoose, turn = driftTurn, front = driftFront, target = driftTarget, rate = driftRate;
            freeSlide(s, in, q, vel, ang, plain, grounded);
            if (free < 1) {
                driftGlide = glide + (driftGlide - glide) * free;
                driftDrive = drive + (driftDrive - drive) * free;
                driftLoose = loose + (driftLoose - loose) * free;
                driftTurn = turn + (driftTurn - turn) * free;
                driftFront = front + (driftFront - front) * free;
                driftTarget = target + (driftTarget - target) * free;
                driftRate = rate + (driftRate - rate) * free;
            }
        }
        // in a slide, slow, off the throttle: the help may hold the turning back but not drive it, and with nobody steering the wheels go straight.
        // Each fed the other, and a car circled at 6 b/s for ever with nobody touching a key (the owner's drive of 2026-12-27).
        // Faster than that nothing changes, so letting go in a slide feels as it did; nor with the throttle down
        if (e != null && e.rest > 0 && s.slide > 0 && !in.handbrake) {
            Vec3 vl = q.unrotate(vel);
            double thr = in.throttle01(), slow = clamp((e.rest - Math.sqrt(vl.x * vl.x + vl.z * vl.z)) / (0.4 * e.rest), 0, 1) * (1 - thr) * Math.min(1, s.slide);
            if (slow > 0) {
                if (driftTurn * M.neg(q.unrotate(ang).y) > 0) driftTurn *= 1 - slow;
                driftTarget += (plain - driftTarget) * slow * (1 - Math.max(Math.abs(s.rollLearn), Math.abs(in.steer11())));
            }
        }
        s.steer += clamp(driftTarget - s.steer, M.neg(driftRate * DT), driftRate * DT);
    }

    /**
     * Is a slide going on? The car drives with the first handling (the owner, 2026-12-27: its driving is right) until the
     * handbrake or an angle past {@code start}, then swings freely until it has gone straight for {@code over} seconds: a swing through
     * straight ahead never gets there. {@link CarState#slide} counts up to 1 while it is handed over, stands above 1 in the
     * slide (the calm time), and runs down again. Returns how much of the free handling is on, 0 to 1.
     */
    private double sliding(CarState s, CarInput in, Vec3 vl, double turn, int grounded) {
        CarSpec.Free e = spec.drift.free;
        if (grounded > 0) {
            double v = Math.sqrt(vl.x * vl.x + vl.z * vl.z), size = v > 0.5 ? Math.abs(vl.x) / v : 0;
            // the foot brake on a slide that is dying: it is over at once (the free swing under braking turns the car round). Swung
            // through straight ahead by a held key it isn't dying, and no slide begins under braking without the handbrake
            boolean foot = in.brake01() > 0.2, over = foot && s.slide > 0 && size <= e.end && (s.slide < 1 || Math.abs(s.rollLearn) < 0.5 || swinging(s, vl, turn) * (s.rollLearn < 0 ? -1 : 1) < e.dying);
            boolean on = v > 3 && s.gear > 0 && (in.handbrake || vl.z < 0 || size > (s.slide > 0 ? e.end : e.start) && (s.slide >= 1 || !foot));
            if (over) s.slide = Math.max(0, Math.min(1, s.slide) - DT / e.brake);
            else if (!on) s.slide = Math.max(0, s.slide - DT / e.fall);
            else s.slide = s.slide < 1 ? Math.min(1, s.slide + DT / e.rise) : 1 + e.over / e.fall;
        }
        return Math.min(1, s.slide);
    }

    /** How fast the slide's angle changes (rad/s): the car's turning less that of the way it goes, which both axles' pull turns. */
    private double swinging(CarState s, Vec3 vl, double turn) {
        CarSpec.Drift d = spec.drift;
        double fz = Math.max(Math.abs(vl.z), 1), rear = (vl.x - turn * rearZ) / fz, u = (vl.x - turn * frontZ) / fz;
        double held = (rear < 0 ? M.neg(driftCurve(M.neg(rear))) : driftCurve(rear)) * d.rear;
        double fs = clamp((s.steer + u) / Math.max(0.1, 1 - s.steer * u) / spec.alphaPeak, -1, 1), front = fs * (2 - Math.abs(fs)) * d.front;
        double share = frontZ / (frontZ - rearZ), v = Math.sqrt(vl.x * vl.x + vl.z * vl.z);
        return turn - (held * share + front * (1 - share)) * spec.mu * spec.gravity / Math.max(v, 4);
    }

    /** The first handling: a slide has a side, and the key asks for an angle on it. */
    private void heldSlide(CarState s, CarInput in, Quat q, Vec3 vel, Vec3 ang, double plain, int grounded) {
        CarSpec.Drift d = spec.drift;
        Vec3 vl = q.unrotate(vel), wl = q.unrotate(ang);
        double side = vl.x, along = vl.z, v = Math.sqrt(side * side + along * along);
        double turn = M.neg(wl.y), key = in.steer11();                    // turn: the yaw rate, right positive
        double thr = in.throttle01();
        double sin = v > 0.5 ? side / v : 0;                              // the slide's angle: right-hand slides positive
        if (along < 0) sin = (sin < 0 ? -2 : 2) - sin;                    // past 90 degrees it goes on growing
        double size = Math.abs(sin), way = sin < 0 ? -1 : 1;
        double fast = clamp((v - 3) / 3, 0, 1) * (s.gear > 0 && grounded > 0 ? 1 : 0) * clamp((1.5 - size) / 0.2, 0, 1);
        double w = clamp((size - 0.06) / 0.12, 0, 1) * fast;              // how much of the steering is the slide's
        double pace = d.pace * (1 - d.tight * clamp((size - d.hold) / (d.most - d.hold), -1, 1));
        double room = clamp((pace + 3 - v) / 3, 0, 1);
        driftGlide = w * d.glide * thr * room;
        driftDrive = 1 - w * (1 - room);
        driftLoose = in.handbrake ? d.handGrip : thr < 0.05 && in.brake < 13 && key != 0 && size < 0.35
                ? 1 - (1 - d.liftGrip) * Math.abs(key) * fast : 1;
        double early = in.handbrake ? 1 : Math.abs(key) * (d.liftIn + (d.powerIn - d.liftIn) * thr);
        driftFront = d.rear + (d.front - d.rear) * Math.max(w, early * fast);
        double target = in.handbrake ? plain : plain * (1 - (1 - d.turnIn) * fast), rate = spec.steerRate;
        driftTurn = 0;
        if (w > 0) {
            double into = key * way, base = d.hold * thr * clamp((size - 0.10) / 0.08, 0, 1), top = d.lifted + (d.most - d.lifted) * thr;
            double want = into >= 0 ? base + (top - base) * into : base + (base + d.against) * into;
            if (in.handbrake) want = Math.max(want, d.most);
            // the way the car goes turns at (sideways force / mass) / speed: that much turning only keeps the angle
            double fz = Math.max(Math.abs(along), 1), rear = way * (side - turn * rearZ) / fz;
            double held = (rear < 0 ? M.neg(driftCurve(M.neg(rear))) : driftCurve(rear)) * driftLoose;
            double path = way * held * spec.mu * d.rear * spec.gravity / Math.max(v, 4);
            double back = into < 0 && thr > 0 ? d.back * (1 - (1 - d.linger) * clamp((0.32 - size) / 0.08, 0, 1) * clamp((size - 0.12) / 0.04, 0, 1)) : d.back;
            double ask = path + way * clamp(d.follow * (want - size), M.neg(back), d.swing);
            driftTurn = w * clamp(d.help * (ask - turn), M.neg(d.helpMost), d.helpMost) * grounded / n;
            // the front's force: what balances the rear's, and more or less of it for the turn rate that is missing
            double f = clamp(way * held * d.rear / d.front + d.firm * (ask - turn), -1, 1);
            double slip = Math.signum(f) * (1 - Math.sqrt(1 - Math.abs(f))) * spec.alphaPeak;
            double u = (side - turn * frontZ) / fz;
            double den = 1 + slip * u;
            double hold = den > 0.1 ? (slip - u) / den : M.neg(way) * d.lock;
            target += (clamp(hold, M.neg(d.lock), d.lock) - target) * w;
            rate += (d.rate - rate) * w;
        }
        driftTarget = target;
        driftRate = rate;
    }

    /**
     * A free drift car's steering ({@link CarSpec.Free}). The key asks how fast the slide's angle changes; the way the car
     * goes turns as both axles pull now; the two together are the turning the front wheels and a bounded moment bring. All
     * of it runs smoothly through straight ahead. The only thing remembered is where the driver's hands are
     * ({@link CarState#rollLearn}, encoded, -1..1), so a corrected client goes on the same.
     */
    private void freeSlide(CarState s, CarInput in, Quat q, Vec3 vel, Vec3 ang, double plain, int grounded) {
        CarSpec.Drift d = spec.drift;
        CarSpec.Free e = d.free;
        Vec3 vl = q.unrotate(vel), wl = q.unrotate(ang);
        double side = vl.x, along = vl.z, v = Math.sqrt(side * side + along * along);
        double turn = M.neg(wl.y), thr = in.throttle01();
        double push = Math.abs(s.rollLearn), key = s.rollLearn * (1 + e.curve * (1 - push));   // half a stick is more than half the swing
        double b = v > 0.5 ? side / v : 0;
        if (along < 0) b = (b < 0 ? -2 : 2) - b;
        double size = Math.abs(b);
        double fast = clamp((v - 3) / 3, 0, 1) * (s.gear > 0 && grounded > 0 ? 1 : 0) * clamp((1.5 - size) / 0.2, 0, 1);
        double against = clamp(M.neg(key) * b / 0.3, 0, 1);                                  // the key is against the slide: the handbrake doesn't widen it
        driftLoose = in.handbrake ? d.handGrip + (1 - d.handGrip) * against
                : thr < 0.05 && in.brake < 13 ? 1 - (1 - d.liftGrip) * push * fast * clamp((0.45 - size) / 0.2, 0, 1) : 1;
        double fz = Math.max(Math.abs(along), 1), rear = (side - turn * rearZ) / fz, u = (side - turn * frontZ) / fz;
        double held = (rear < 0 ? M.neg(driftCurve(M.neg(rear))) : driftCurve(rear)) * driftLoose;
        // how fast the way the car goes turns: what both axles pull now
        double fs = clamp((s.steer + u) / Math.max(0.1, 1 - s.steer * u) / spec.alphaPeak, -1, 1), front = fs * (2 - Math.abs(fs));
        double share = frontZ / (frontZ - rearZ), gv = spec.mu * spec.gravity / Math.max(v, 4);
        double steady = held * d.rear * gv, path = steady + e.front * ((1 - share) * (front * d.front - held * d.rear)) * gv, own = turn - path;
        double w = clamp((Math.sqrt(size * size + own * own * e.near * e.near) - 0.06) / 0.12, 0, 1) * fast;
        double pace = d.pace * (1 - d.tight * clamp((size - d.hold) / (d.most - d.hold), -1, 1));
        double room = clamp((pace + 3 - v) / 3, 0, 1);
        double ws = clamp((size - 0.06) / 0.12, 0, 1) * fast;
        driftGlide = ws * d.glide * thr * room;
        driftDrive = 1 - ws * (1 - room);
        double early = in.handbrake ? 1 : push * (d.liftIn + (d.powerIn - d.liftIn) * thr);
        driftFront = d.rear + (d.front - d.rear) * Math.max(w, early * fast);
        double target = in.handbrake ? plain : plain * (1 - (1 - d.turnIn) * fast), rate = spec.steerRate;
        driftTurn = 0;
        // nobody steers: the help stays on down to straight ahead (a short car starts to slide by itself with its wheels straight)
        double free = (1 - push) * (1 - push), aid = Math.max(w, free * fast * clamp(size / 0.03, 0, 1));
        if (aid > 0) {
            double top = in.handbrake ? e.wide : d.lifted + (e.wide - d.lifted) * thr, wide = b / top;
            // one line from full lock one way to full lock the other: slower only as the slide nears its widest that way
            double r = e.swing * (1 + e.lift * (1 - thr) * against + (in.handbrake ? e.hand : 0));
            double swing = r * (key - push * (key * b < 0 ? 0 : wide * Math.abs(wide)));
            swing /= Math.sqrt(1 + swing * swing / (e.cap * e.cap) * 0.25);
            // nobody steers: a small angle settles straight, a slide on the throttle stays one, a wide one comes in a little
            swing += free * (e.carry * own - e.calm * (1 - thr) * b - thr * (e.settle * b * clamp((e.zone - size) / 0.08, 0, 1) - e.keep * b * clamp((size - e.zone) / 0.05, 0, 1) * (1 - size * size / (e.stay * e.stay))));
            if (in.handbrake) swing += 2 * free * b / (size + 0.15) * clamp((top - size) / 0.2, 0, 1);
            if (size > top) swing -= e.wall * (b < 0 ? b + top : b - top);
            // the rear's pull a moment ahead on this swing: near straight it changes sides within a tenth of a second
            double next = rear + swing * e.ahead, then = (next < 0 ? M.neg(driftCurve(M.neg(next))) : driftCurve(next)) * driftLoose;
            double ask = path + (then - held) * d.rear * gv + swing;
            driftTurn = aid * clamp(e.help * (ask - turn), M.neg(e.most), e.most) * grounded / n;
            double f = clamp(held * d.rear / d.front + e.firm * (ask - turn), -1, 1);
            double slip = Math.signum(f) * (1 - Math.sqrt(1 - Math.abs(f))) * spec.alphaPeak;
            double den = 1 + slip * u;
            double hold = den > 0.1 ? (slip - u) / den : (b < 0 ? 1 : -1) * d.lock;
            target += (clamp(hold, M.neg(d.lock), d.lock) - target) * w;
            rate += (d.rate - rate) * w;
        }
        driftTarget = target;
        driftRate = rate;
    }

    /**
     * The handbrake let go, is the slide it started over? Slow, or going where it points (10 degrees) and no longer
     * turning in: a short pull is let go before the slide has grown, and the car is turning by then.
     */
    private boolean settled(Vec3 v, double yaw) {
        double pace = Math.sqrt(v.x * v.x + v.z * v.z);
        return pace <= spec.spinCatch.slow || v.z > 0 && Math.abs(v.x) < 0.17 * pace && Math.abs(yaw) < 0.3;
    }

    /**
     * The spin catcher ({@link CarSpec.SpinCatch}), only after a pull of the handbrake ({@link CarState#pulled}): the angular acceleration about the car's up axis (left positive, like
     * {@code yaw}) against a slide that is wide already and still growing; 0 for everything else, so it holds a turn
     * back and never makes one. From this step's motion and that one bit, which every exact state carries: a corrected client goes on the same.
     */
    private double catchSpin(Vec3 v, double yaw) {
        CarSpec.SpinCatch c = spec.spinCatch;
        double pace = Math.sqrt(v.x * v.x + v.z * v.z);
        if (pace <= c.slow) return 0;
        double sin = v.x / pace, size = v.z < 0 ? 2 - Math.abs(sin) : Math.abs(sin);     // past 90 degrees it goes on growing
        double growing = v.x > 0 ? M.neg(yaw) : yaw;                    // the nose turns further away from where the car goes
        if (size <= c.from || growing <= 0) return 0;
        double most = c.most * clamp((size - c.from) / (c.full - c.from), 0, 1) * clamp((pace - c.slow) / (c.fast - c.slow), 0, 1)
                * clamp((1.7 - size) / 0.2, 0, 1);                      // (nearly backwards: let go, it rolls backwards)
        double hold = Math.min(growing / DT, most);
        return v.x > 0 ? hold : M.neg(hold);
    }

    /** Something solid 1.5 blocks above the car's ground, 0.3 ahead of its nose (middle or either side)? */
    private boolean wallAhead(CarState s) {
        Quat q = s.rotation();
        Vec3 at = s.position().addScaled(q.rotate(Vec3.UP), 1.5 - comHeight).addScaled(q.rotate(Vec3.FORWARD), noseZ + 0.3);
        Vec3 side = q.rotate(Vec3.LEFT).scale(0.6 * halfWidth);
        for (int k = -1; k <= 1; k++) {
            Vec3 p = at.addScaled(side, k);
            if (terrain.solidCell(p.x, p.y, p.z)) return true;
        }
        return false;
    }

    /** How much faster the driven wheels on the ground turn than the car moves (slip ratio, their drive-weighted mean). */
    private double driveSlip(CarState s, double fwdSpeed) {
        double k = 0, share = 0;
        for (int i = 0; i < n; i++) {
            CarSpec.Wheel w = spec.wheels[i];
            if (w.drive <= 0 || !contact[i]) continue;
            k += w.drive * (s.spin[i] * w.radius - fwdSpeed) / Math.max(Math.abs(fwdSpeed), spec.lowSpeed);
            share += w.drive;
        }
        return share <= 0 ? 0 : Math.abs(k / share);
    }

    /** 1 / the mass a push along dir at arm (from the centre of mass) feels, measured at the point `at`. */
    private double effective(Quat q, Vec3 at, Vec3 dir, Vec3 arm) {
        Vec3 iw = q.rotate(q.unrotate(arm.cross(dir)).div(spec.inertia()));
        return Math.max(1 / spec.mass, 1 / spec.mass + dir.dot(iw.cross(at)));
    }

    /**
     * Static friction of the standing wheels: impulses that bring their contact points to rest, solved together
     * (projected Gauss-Seidel with each contact's true effective mass), each at most its grip, and along the car at
     * most what its brake can hold (beyond that the wheel turns). It only ever takes speed out, so it can't shake a car
     * whatever its inertia, and the braked wheels hold the whole car between them, on a slope too.
     */
    private void stand(CarState s, Quat q, Vec3[] v) {
        Vec3 vel = v[0], ang = v[1], inertia = spec.inertia();
        for (int i = 0; i < n; i++) {
            sumF[i] = sumS[i] = 0;
            if (standing[i] <= 0) continue;
            invF[i] = heldBy[i] > 0 ? 1 / effective(q, armW[i], forwardW[i], armW[i]) : 0;
            invS[i] = 1 / effective(q, armW[i], sideW[i], armW[i]);
        }
        for (int round = 0; round < 12; round++) {
            for (int i = 0; i < n; i++) {
                if (standing[i] <= 0) continue;
                Vec3 at = armW[i], f = forwardW[i], sd = sideW[i];
                double oldF = sumF[i], oldS = sumS[i];
                Vec3 vp = vel.add(ang.cross(at));
                double cap = Math.min(grip[i], heldBy[i] * DT * standing[i]);
                double jf = heldBy[i] > 0 ? clamp(oldF - vp.dot(f) * invF[i], M.neg(cap), cap) : 0;
                double js = oldS - vp.dot(sd) * invS[i], len = Math.sqrt(jf * jf + js * js);
                if (len > grip[i]) {
                    jf *= grip[i] / len;
                    js *= grip[i] / len;
                }
                sumF[i] = jf;
                sumS[i] = js;
                Vec3 j = f.scale(jf - oldF).addScaled(sd, js - oldS);
                vel = vel.addScaled(j, 1 / spec.mass);
                ang = ang.add(q.rotate(q.unrotate(at.cross(j)).div(inertia)));
            }
        }
        // a brake too weak to hold: the wheel turns with the car
        for (int i = 0; i < n; i++) {
            if (standing[i] <= 0 || heldBy[i] <= 0 || parkLock[i]) continue;   // a parked tyre is locked: it slides
            double cap = heldBy[i] * DT * standing[i];
            if (cap < grip[i] && Math.abs(sumF[i]) >= cap * 0.999)
                s.spin[i] = vel.add(ang.cross(armW[i])).dot(forwardW[i]) / spec.wheels[i].radius;
        }
        v[0] = vel;
        v[1] = ang;
    }

    private boolean flat(CarState s, int i) { return s.wear[i] >= 1 || (s.flatMask >>> i & 1) != 0; }

    /** Grip left on a tyre: full until wearGripStart, then linear down to wornGrip at fully worn; flat = wornGrip. */
    private double wearGrip(CarState s, int i) {
        if (flat(s, i)) return spec.wornGrip;
        double w = s.wear[i];
        if (w <= spec.wearGripStart) return 1;
        return 1 - (1 - spec.wornGrip) * (w - spec.wearGripStart) / (1 - spec.wearGripStart);
    }

    private void advanceAngle(CarState s, int i) {
        double a = s.spinAngle[i] + s.spin[i] * DT;
        s.spinAngle[i] = a - TWO_PI * Math.floor(a / TWO_PI);
    }

    /** This long rocking on the spot, and a car left alone sleeps. */
    static final double ROCK_SECONDS = 3;
    /** ... and this long, and any car counts as staying where it is. */
    private static final double ROCK_OFF = 1;
    /** Leaning further than this to the side (the sine of 33°) at rest, it is jammed, whatever its wheels touch. */
    private static final double LEANS = 0.55;

    /**
     * A car left alone that keeps moving but gets nowhere. Wedged between two walls or hanging over an edge, a contact that
     * comes and goes gives it a kick of a few mm now and then, for good, and one such step a second kept it awake (sleepTimer
     * asks for a whole second of rest in every step). How far it has moved and turned in all since rockTimer began, in s.rock
     * (blocks; radians about its own axes), may be no more than sleepSpeed would take it in one sleepTime. Never in water,
     * and touching another car starts it anew (CarPair: that one may be moving it).
     *
     * <p>With someone in it or its engine on it is only timed up to {@link #ROCK_OFF}, never to sleep: that it stays where
     * it is, for {@link CarState#offWheels}.
     */
    private void rocks(CarState s, boolean alone, boolean pushed, Vec3 pos0, Quat dq) {
        double[] r = s.rock;
        if (s.fluidDepth > 0) pushed = true;                     // afloat it bobs by less than that
        if (pushed || s.rockTimer == 0) java.util.Arrays.fill(r, 0);
        if (pushed) {
            s.rockTimer = 0;
            return;
        }
        double side = dq.w < 0 ? -2 : 2, most = spec.sleepSpeed * spec.sleepTime;
        r[0] += s.px - pos0.x;
        r[1] += s.py - pos0.y;
        r[2] += s.pz - pos0.z;
        r[3] += side * dq.x;
        r[4] += side * dq.y;
        r[5] += side * dq.z;
        boolean near = r[0] * r[0] + r[1] * r[1] + r[2] * r[2] < most * most && r[3] * r[3] + r[4] * r[4] + r[5] * r[5] < most * most;
        s.rockTimer = !near ? 0 : alone ? s.rockTimer + DT : Math.min(s.rockTimer + DT, ROCK_OFF);
        if (!near) java.util.Arrays.fill(r, 0);
    }

    private void sleepCheck(CarState s, CarInput in, Vec3 pos0, Quat q0) {
        // still: its velocity says so, or the step's actual motion does. Resting on contacts the solver can leave a
        // velocity the push-out undoes every step (a quad hanging its front wheels into a trench, its nose on the far
        // edge: 0.17 m/s 'falling' for good while it never moved), and that car must sleep too
        Quat dq = q0.conj().mul(s.rotation());
        double turned = 2 * Math.sqrt(dq.x * dq.x + dq.y * dq.y + dq.z * dq.z) / DT;
        boolean resting = s.speed() < spec.sleepSpeed && s.angularVelocity().length() < spec.sleepSpeed
                || s.position().sub(pos0).length() / DT < spec.sleepSpeed && turned < spec.sleepSpeed;
        // off its wheels: resting (driven or not: floored on its side it spins its wheels in the air) without a wheel
        // carrying ground load on each side. On one side's wheels it leans on its body: on its side, or jammed on it
        // at 70° against a wall, its lower wheels on the floor. Counted to a minute; asleep it keeps what it had
        boolean left = false, right = false;
        for (int i = 0; i < n; i++) {
            // (a wheel whose axis lies 72° or more off the ground's normal is fading out, not standing: a car nose down
            // in a ravine at 77°, its front tyres brushing the floor, is off its wheels)
            if (load[i] <= 0 || upright[i] < 1) continue;
            if (spec.wheels[i].x > 0) left = true;
            else right = true;
        }
        // Nor does it stand on them jammed across a gap at 45°, one front wheel on one side's ground and a rear one on
        // the other's (the truck: they carried 0.8 of it): it can't drive out and has to be righted too
        boolean stands = left && right && Math.abs(s.rotation().rotate(Vec3.LEFT).y) < LEANS;
        boolean pushed = pushX != 0 || pushY != 0 || pushZ != 0, alone = !s.running && !s.occupied && in.idle() && !pushed, still = alone && resting;
        rocks(s, alone, pushed, pos0, dq);
        s.offWheels = (resting || s.rockTimer >= ROCK_OFF) && !stands ? Math.min(60, s.offWheels + DT) : 0;
        // standing on anything (wheels, body, three wheels on uneven ground): a car in free fall gains speed far too
        // fast to stay under sleepSpeed for sleepTime, so no contact test is needed
        s.sleepTimer = still ? s.sleepTimer + DT : 0;
        if (s.sleepTimer >= spec.sleepTime || s.rockTimer >= ROCK_SECONDS) {
            // (off its wheels all that time, though one step in a hundred it moved)
            if (s.rockTimer >= ROCK_SECONDS && !stands) s.offWheels = Math.max(s.offWheels, s.rockTimer);
            s.asleep = true;
            s.rockTimer = 0;
            java.util.Arrays.fill(s.rock, 0);
            s.setVelocity(Vec3.ZERO);
            s.setAngularVelocity(Vec3.ZERO);
            for (int i = 0; i < n; i++) s.spin[i] = 0;
        }
    }

    // ------------------------------------------------------------------------------------------------- wheels
    /**
     * Keeps every state field inside what a car can physically reach, so no state (a decoded claim included) can make
     * a step slow or blow up: speeds, spins and revs are clamped to generous physical limits, the position to the
     * world border, the quaternion renormalised. A no-op for any state the simulation itself produces.
     */
    private static double fin(double v, double instead) { return M.finite(v) ? v : instead; }

    /**
     * The door for state: every NaN or infinite field back to a safe value, with == and != only (a browser build
     * compares NaN differently from the JVM, so no NaN may reach a comparison: CARS-PLAN § Physics "Determinism").
     * A no-op for any state the simulation produces; {@link #bound} then clamps finite numbers.
     */
    private void finite(CarState s) {
        s.px = fin(s.px, 0); s.py = fin(s.py, 0); s.pz = fin(s.pz, 0);
        s.vx = fin(s.vx, 0); s.vy = fin(s.vy, 0); s.vz = fin(s.vz, 0);
        s.wx = fin(s.wx, 0); s.wy = fin(s.wy, 0); s.wz = fin(s.wz, 0);
        if (!(M.finite(s.qw) && M.finite(s.qx) && M.finite(s.qy) && M.finite(s.qz))) { s.qw = 1; s.qx = s.qy = s.qz = 0; }
        for (int i = 0; i < n; i++) {
            s.spin[i] = fin(s.spin[i], 0);
            s.compression[i] = fin(s.compression[i], 0);
            s.wear[i] = fin(s.wear[i], 0);
        }
        s.steer = fin(s.steer, 0); s.engineSpeed = fin(s.engineSpeed, 0); s.shiftTimer = fin(s.shiftTimer, 0);
        s.reverseTimer = fin(s.reverseTimer, 0); s.fuel = fin(s.fuel, 0); s.crankTimer = fin(s.crankTimer, 0);
        s.powerScale = fin(s.powerScale, 1); s.topSpeedScale = fin(s.topSpeedScale, 1); s.sleepTimer = fin(s.sleepTimer, 0);
        s.offWheels = fin(s.offWheels, 0); s.rockTimer = fin(s.rockTimer, 0);
        for (int i = 0; i < s.rock.length; i++) s.rock[i] = fin(s.rock[i], 0);
        s.askTimer = fin(s.askTimer, 0); s.cutTimer = fin(s.cutTimer, 0); s.holdTimer = fin(s.holdTimer, 0); s.launchTimer = fin(s.launchTimer, 0); s.against = fin(s.against, 0);
        s.rollLearn = fin(s.rollLearn, 0);
    }

    private void bound(CarState s) {
        double vMax = 150, v2 = s.vx * s.vx + s.vy * s.vy + s.vz * s.vz;
        if (!(v2 <= vMax * vMax)) {
            double k = v2 > 0 && v2 < Double.POSITIVE_INFINITY ? vMax / Math.sqrt(v2) : 0;
            s.vx *= k; s.vy *= k; s.vz *= k;
        }
        double wMax = 4 * spec.maxAngularSpeed, w2 = s.wx * s.wx + s.wy * s.wy + s.wz * s.wz;
        if (!(w2 <= wMax * wMax)) {
            double k = w2 > 0 && w2 < Double.POSITIVE_INFINITY ? wMax / Math.sqrt(w2) : 0;
            s.wx *= k; s.wy *= k; s.wz *= k;
        }
        s.px = clamp(s.px, -3e7, 3e7); s.py = clamp(s.py, -1e4, 1e4); s.pz = clamp(s.pz, -3e7, 3e7);
        double qn = s.qw * s.qw + s.qx * s.qx + s.qy * s.qy + s.qz * s.qz;
        if (!(qn > 0.98 && qn < 1.02)) {
            if (qn > 0 && qn < Double.POSITIVE_INFINITY) {
                double k = 1 / Math.sqrt(qn);
                s.qw *= k; s.qx *= k; s.qy *= k; s.qz *= k;
            } else { s.qw = 1; s.qx = s.qy = s.qz = 0; }
        }
        for (int i = 0; i < n; i++) {
            s.spin[i] = clamp(s.spin[i], -600, 600);
            s.compression[i] = clamp(s.compression[i], 0, spec.wheels[i].restLength + spec.wheels[i].radius);
            s.wear[i] = clamp(s.wear[i], 0, 1);
        }
        s.engineSpeed = clamp(s.engineSpeed, 0, 2 * spec.redlineRpm / RAD_TO_RPM);
        double lock = spec.drift != null ? Math.max(spec.maxSteerTan, spec.drift.lock) : spec.maxSteerTan;
        s.steer = clamp(s.steer, M.neg(lock), lock);
        s.fuel = clamp(s.fuel, 0, Math.max(spec.fuelCapacity * 4, 1000));
        s.gear = Math.max(-1, Math.min(spec.gears.length, s.gear));
        if (s.gear == 0) s.gear = 1;
        s.shiftTimer = clamp(s.shiftTimer, 0, spec.shiftTime);
        s.offWheels = clamp(s.offWheels, 0, 60);
        s.askTimer = clamp(s.askTimer, M.neg(ASK_SECONDS), ASK_SECONDS);
        s.cutTimer = clamp(s.cutTimer, 0, CUT_SECONDS);
        s.against = clamp(s.against, 0, AGAINST * spec.mass * spec.gravity);
        s.holdTimer = clamp(s.holdTimer, 0, HOLD_SECONDS);
        s.launchTimer = clamp(s.launchTimer, 0, SPIN_SECONDS);
        s.rollLearn = spec.drift != null ? clamp(s.rollLearn, -1, 1) : clamp(s.rollLearn, 0, 0.6);
        s.powerScale = clamp(s.powerScale, 0, 4);
        s.topSpeedScale = clamp(s.topSpeedScale, 0, 4);
    }

    /**
     * One wheel's ground: how far down the suspension axis it is (dist), its normal and surface; false = in the air.
     * The ground is the smoothed profile of the block tops along the wheel's path ({@link Terrain#profile}), taken at
     * the wheel's own foot: continuous as the car moves, with the normal of its real slope.
     */
    private boolean probe(Vec3 mount, Vec3 down, Vec3 up, Vec3 fwd, double L, double radius, int i) {
        if (down.y > -0.2) return probeRay(mount, down, L, i);       // on its side: just what the axis touches
        // where the wheel stands: the foot of the suspension axis at the last step's compression
        double foot = L - lastCompression[i];
        double cx = mount.x + down.x * foot, cz = mount.z + down.z * foot;
        // the vertical ray starts at the mount's height over the foot: inside a block there (a car stood on its nose,
        // its wheels against a wall) it found that block's own top, a ground under the wheel that isn't there, and the
        // spring chattered against it for good (compression ramping up and dropping every few steps)
        if (terrain.solidCell(cx, mount.y, cz)) return probeRay(mount, down, L, i);
        if (!terrain.raycast(cx, mount.y, cz, 0, -1, 0, L + spec.climbMax, hit) || hit.ny < 0.5)
            return probeRay(mount, down, L, i);
        double hl = Math.sqrt(fwd.x * fwd.x + fwd.z * fwd.z);
        double ground = mount.y - hit.distance, dx = fwd.x / hl, dz = fwd.z / hl;
        surf[i] = hit.surface;
        terrain.profile(cx, ground, cz, dx, dz, window, spec.stepReach, window > spec.stepWindow ? Math.min(spec.climbMax, 0.55) : spec.climbMax);
        double level = ground + terrain.profileMean, rise = terrain.profileSlope;
        Vec3 nrm = new Vec3(M.neg(dx) * rise, 1, M.neg(dz) * rise).normalize();
        // the axis meets the smoothed ground's tangent plane through the foot
        double along = M.neg(down.dot(nrm));
        if (along < 0.2) return false;
        double d = new Vec3(mount.x - cx, mount.y - level, mount.z - cz).dot(nrm) / along;
        if (d > L) return false;
        dist[i] = Math.max(0, d);
        normal[i] = nrm;
        slope[i] = Math.abs(rise);
        riseAlong[i] = rise;
        return true;
    }

    /** The plain ground under the axis (a car on its side, a wheel over nothing it can stand on). */
    private boolean probeRay(Vec3 mount, Vec3 down, double L, int i) {
        if (!terrain.raycast(mount.x, mount.y, mount.z, down.x, down.y, down.z, L, hit) || hit.ny < 0.5) return false;
        // an axis that only grazes the ground (a car on its side: the axis level, a few degrees down) stands on nothing,
        // as in probe(): the spring pushed sideways for a doubled load and rocked the car for good, the contact coming
        // and going as it rocked
        if (M.neg(down.x * hit.nx + down.y * hit.ny + down.z * hit.nz) < 0.2) return false;
        dist[i] = hit.distance;
        normal[i] = new Vec3(hit.nx, hit.ny, hit.nz);
        slope[i] = Math.sqrt(Math.max(0, 1 - hit.ny * hit.ny)) / Math.max(hit.ny, 0.5);
        riseAlong[i] = slope[i];
        surf[i] = hit.surface;
        return true;
    }

    /**
     * tan of one steered wheel's angle for the car's steer tan, right positive (Ackermann: the inner wheel turns more).
     * wheelRight = the wheel's offset to the car's right (-x).
     */
    private double ackermann(double t, double wheelRight) {
        if (t == 0) return 0;
        return wheelbase * t / (wheelbase - t * wheelRight);
    }

    /** Tyre force (fraction of μN) over the normalised combined slip: rises to the peak at 1, falls to slideRatio by 3. */
    static double curve(double rho, double slide) {
        if (rho <= 1) return rho * (2 - rho);
        double k = Math.min(1, (rho - 1) / 2);
        return 1 - (1 - slide) * k * k;
    }

    /**
     * The slope of the ground the car stands on along its length (sine, ≥ 0): the front tyres' contacts against the rear
     * tyres' (not the body's pitch: a car that sits nose-down on the flat, like the quad with its rider leaning in, stands
     * on level ground). With an axle off the ground, the body's pitch.
     */
    private double groundSlope(Vec3 down, Vec3 fwd) {
        double fx = 0, fy = 0, fz = 0, rx = 0, ry = 0, rz = 0;
        int fronts = 0, rears = 0;
        for (int i = 0; i < n; i++) {
            if (!contact[i]) continue;
            Vec3 cp = mountW[i].addScaled(down, dist[i]);
            if (spec.wheels[i].z >= 0) {
                fx += cp.x;
                fy += cp.y;
                fz += cp.z;
                fronts++;
            } else {
                rx += cp.x;
                ry += cp.y;
                rz += cp.z;
                rears++;
            }
        }
        if (fronts == 0 || rears == 0) return Math.abs(fwd.y);      // (one axle off the ground: the body's pitch)
        double dx = fx / fronts - rx / rears, rise = fy / fronts - ry / rears, dz = fz / fronts - rz / rears;
        return Math.abs(rise) / Math.sqrt(dx * dx + rise * rise + dz * dz);
    }

    /** A brake weaker than the locked tyre inside the implicit wheel solve: a = the solve's numerator, b its denominator. */
    private static double implicitBrake(double a, double b, double tb) {
        return Math.abs(a) <= tb ? 0 : (a - Math.signum(a) * tb) / b;
    }

    /** Brake torque on a spinning wheel (never reverses it); ABS holds the wheel at the peak braking slip. */
    private double brakeSpin(double w, double tb, double vlong, boolean abs, double inertia, CarSpec.Wheel wh) {
        if (tb <= 0) return w;
        double d = tb * DT / inertia;
        double out = Math.abs(w) <= d ? 0 : w - Math.signum(w) * d;
        if (abs && Math.abs(vlong) > 1) {
            double floor = vlong * (1 - spec.kappaPeak) / wh.radius;
            if (vlong > 0 && out < floor) out = Math.max(Math.min(w, floor), out);
            else if (vlong < 0 && out > floor) out = Math.min(Math.max(w, floor), out);
        }
        return out;
    }

    // ------------------------------------------------------------------------------------------------- drivetrain
    /**
     * A slipping clutch drives a wheel at most up to the engine's speed through the open differentials (a light wheel
     * would otherwise jump past it within one step and drag the engine over its limiter when the clutch locks).
     */
    private double behindEngine(CarState s, int i, double spin, double rolling) {
        double share = spec.wheels[i].drive, total = ratio(s.gear);
        if (s.clutchLocked || share <= 0) return spin;
        double limit = weBefore / (total * share);
        return total > 0 ? Math.min(spin, Math.max(limit, Math.max(s.spin[i], rolling)))
                : Math.max(spin, Math.min(limit, Math.min(s.spin[i], rolling)));
    }

    private double ratio(int gear) {
        return (gear > 0 ? spec.gears[gear - 1] : M.neg(spec.reverseRatio)) * spec.finalDrive;
    }

    /** Drive-share weighted wheel spin (rad/s): the gearbox output shaft over the final ratio. */
    private double drivenSpin(CarState s) {
        double a = 0;
        for (int i = 0; i < n; i++) a += spec.wheels[i].drive * s.spin[i];
        return a;
    }

    /** Manual: how long a press waits for its moment (a downshift until the revs fit, a second press until the first is done). */
    static final double ASK_SECONDS = 0.25;
    /** Manual: how long the limiter cuts the fuel at a time: it bounces, and that costs pull. */
    static final double CUT_SECONDS = 0.05;
    /** The automatic stays in its gear this long after a slide or a swing ({@link CarSpec.Box#slideHold}). */
    static final double HOLD_SECONDS = 0.5;
    /** A start with the revs over this share of the limiter spins the wheels, at most so long, and this much of the drive is left meanwhile. */
    private static final double SPIN_FROM = 0.75, SPIN_PULL = 0.30;
    static final double SPIN_SECONDS = 0.28;
    /** A manual upshift between these shares of the limiter is a good one and takes half the time. */
    private static final double GOOD_FROM = 0.88, GOOD_TO = 0.985;

    /**
     * Sliding (more than 10 degrees) or swinging round (turning 0.35 rad/s more than its path bends): the cars that keep
     * their gear then ({@link CarSpec.Box#slideHold}) hold it from here on for a moment. {@code before}: the velocity the step began with.
     */
    private void holdGear(CarState s, Vec3 before, Vec3 vel, Vec3 up, Vec3 fwd, double turn) {
        double ahead = vel.dot(fwd), v2 = vel.dot(vel);
        if (ahead < 3) return;
        double side = vel.dot(up.cross(fwd)), bend = before.cross(vel).dot(up) / (v2 * DT);
        if (Math.abs(side) > 0.176 * ahead || Math.abs(turn - bend) > 0.35) s.holdTimer = HOLD_SECONDS;
    }

    private void gearbox(CarState s, CarInput in, double thr, double brk, double fwdSpeed) {
        s.shiftTimer = Math.max(0, s.shiftTimer - DT);
        s.shifting = s.shiftTimer > 0;
        s.cutTimer = Math.max(0, s.cutTimer - DT);
        s.holdTimer = Math.max(0, s.holdTimer - DT);
        asked(s, in);
        if (s.gear == 0) s.gear = 1;
        double rpm = s.rpm();
        if (s.gear > 0) {
            if (fwdSpeed < 0.5 && brk > 0.1 && thr < 0.05) {
                s.reverseTimer += DT;
                if (s.reverseTimer >= 0.3) {
                    s.gear = -1;
                    s.reverseTimer = 0;
                    return;
                }
            } else s.reverseTimer = 0;
            if (s.shiftTimer > 0) return;
            // decide on the rpm the road speed gives in a gear (not the wheels' spin: wheelspin would flap the box)
            double roll = Math.abs(fwdSpeed) / driveRadius;
            double shaft = roll * ratio(s.gear) * RAD_TO_RPM;
            if (s.manual) {
                shiftByHand(s, roll, shaft, fwdSpeed);
                s.shifting = s.shiftTimer > 0;
                return;
            }
            double up = spec.shiftUpRpm;
            // at a light foot it changes up earlier (from 80 % throttle: at the full point)
            if (spec.box != null) up *= spec.box.partShift + (1 - spec.box.partShift) * clamp(thr / 0.8, 0, 1);
            // (wheels slipping a little on a hill bring the engine to its limiter before the road speed says so)
            boolean atLimit = spec.box != null && rpm > 0.95 * spec.redlineRpm && shaft > 0.9 * up;
            if ((shaft > up && rpm > up * 0.95 || atLimit) && s.gear < spec.forwardGears() && thr > 0.05 && s.holdTimer <= 0 && carries(s, thr, fwdSpeed)) {
                s.gear++;
                s.shiftTimer = spec.shiftTime;
                s.clutchLocked = false;          // a new ratio: its clutch takes up slipping (locked, the engine's revs
                                                 // snapped to the new gear's in a step and fell below them, the drive lost)
            } else if (s.gear > lowest(s) && roll * ratio(s.gear - 1) * RAD_TO_RPM < spec.shiftUpRpm * 0.85
                    && (s.holdTimer > 0 ? shaft < spec.clutchEngageRpm : shaft < spec.shiftDownRpm || thr > 0.9)) {
                // coasting down, or kick-down under full throttle: down to the lowest gear whose revs stay under 85 %
                // of the upshift point, one gear per shift (only below half that point before: flooring a car at
                // 3000 rpm in third, second's 4500 rpm went unused and it pulled from third)
                s.gear--;
                s.shiftTimer = spec.shiftTime * 0.6;
            }
        } else {
            if (fwdSpeed > -0.5 && thr > 0.1 && brk < 0.05) {
                s.reverseTimer += DT;
                if (s.reverseTimer >= 0.3) {
                    s.gear = 1;
                    s.reverseTimer = 0;
                }
            } else s.reverseTimer = 0;
        }
        s.shifting = s.shiftTimer > 0;
    }

    /**
     * Would the car keep the next gear on this slope, at this throttle? Asked at the speed where the automatic would come
     * back down, or a little under this one: a gear that can't hold the car there is changed up into and back out of for as
     * long as the hill goes on, or the engine labours in it.
     * Asked only where the slope is one (over 1:20): on the flat every gear is worth taking.
     */
    private boolean carries(CarState s, double thr, double fwdSpeed) {
        if (spec.box == null) return true;
        double climb = s.rotation().rotate(Vec3.FORWARD).y;
        if (!s.manual && lowest(s) > 1 && s.gear == 1) climb += s.against / (spec.mass * spec.gravity);       // (shoving a car it keeps its crawler)
        if (climb < 0.05) return true;
        double next = ratio(s.gear + 1), back = spec.shiftDownRpm / next;
        if (thr > 0.9) back = Math.max(back, 0.85 * spec.shiftUpRpm / ratio(s.gear));
        double now = Math.abs(fwdSpeed), v = Math.min(now, Math.max(0.93 * now, 1.03 * back / RAD_TO_RPM * driveRadius));
        double x = v / (spec.topSpeed * Math.max(0.1, s.topSpeedScale)), fades = Math.max(0, CarSpec.Box.share(x, 1 - spec.box.fade));
        return push(s, s.gear + 1, thr * fades, v) > (climb + 0.01) * spec.mass * spec.gravity + spec.drag * v * v;
    }

    /** What the engine pushes the car with in this gear at this share of its torque and this speed, its own friction taken off (N). */
    private double push(CarState s, int gear, double share, double v) {
        double total = ratio(gear), rpm = v / driveRadius * total * RAD_TO_RPM;
        double friction = engineBrake * (0.15 + 0.85 * clamp((rpm - spec.idleRpm) / (spec.redlineRpm - spec.idleRpm), 0, 1));
        return (spec.torqueAt(rpm) * s.powerScale * share - friction) * total * spec.efficiency / driveRadius;
    }

    /** The gear the car pulls away in on level ground, and the lowest the automatic takes by itself; the crawler under it comes in by {@link #pullAwayGear}. */
    private int lowest(CarState s) { return s.manual && spec.drift != null ? spec.drift.handLow : spec.box != null && spec.box.low > 1 && spec.forwardGears() > 2 ? 2 : 1; }

    /** Standing on level ground the second gear of a car with a crawler is in, by hand too; where the ground or another car holds it back, the crawler at once (by hand only as good as standing: rolling, the driver changes). */
    private void pullAwayGear(CarState s, double thr, double v) {
        if (spec.drift != null || lowest(s) < 2 || s.gear < 1 || s.gear > 2 || s.shiftTimer > 0) return;
        double steep = Math.abs(s.rotation().rotate(Vec3.FORWARD).y), rolling = 0, weight = spec.mass * spec.gravity;
        for (int i = 0; i < n; i++) {
            if (!contact[i]) continue;
            steep = Math.max(steep, slope[i] / Math.sqrt(1 + slope[i] * slope[i]));
            rolling += surfaces.get(surf[i]).rolling * load[i];
        }
        double hard = steep + s.against / weight + rolling / weight;
        if (s.gear == 1) {
            if (v < 0.5 && hard < 0.08) {
                s.gear = 2;
                s.clutchLocked = false;
            }
            return;
        }
        double roll = v / driveRadius * RAD_TO_RPM;
        if (hard > 0.12 && thr > 0.05 && roll * ratio(1) < 0.85 * spec.shiftUpRpm && (v < 1 || !s.manual && (roll * ratio(2) < spec.shiftDownRpm || thr > 0.9))) {
            s.gear = 1;
            if (v >= 1) s.shiftTimer = spec.shiftTime * 0.6;
            else s.clutchLocked = false;
        }
    }

    /**
     * On grass or a hill the car may settle just short of the automatic's upshift (the quad on grass, 5 % under what the next gear
     * does): as good as done gaining speed near that point, up it goes if the next gear pulls harder. On a road that never happens.
     */
    private void stuckGear(CarState s, double thr, double drive, double v) {
        if (spec.box == null || s.manual || s.gear < 1 || s.gear >= spec.forwardGears() || s.shiftTimer > 0 || s.holdTimer > 0 || thr < 0.8) return;
        if (v / driveRadius * ratio(s.gear) * RAD_TO_RPM < 0.9 * spec.shiftUpRpm) return;
        double rolling = 0;
        for (int i = 0; i < n; i++) if (contact[i]) rolling += surfaces.get(surf[i]).rolling * load[i];
        // (the ground's slope, not the body's pitch: the quad sits nose-down on the flat)
        Vec3 ahead = s.rotation().rotate(Vec3.FORWARD);
        double steep = groundSlope(s.rotation().rotate(Vec3.UP).scale(-1), ahead), climb = ahead.y < 0 && steep > 0.05 ? M.neg(steep) : steep;
        double now = push(s, s.gear, drive, v), need = rolling + climb * spec.mass * spec.gravity + spec.drag * v * v + s.against;
        if (now - need > STUCK * spec.mass || push(s, s.gear + 1, drive, v) < 1.01 * now || !carries(s, thr, v)) return;
        s.gear++;
        s.shiftTimer = spec.shiftTime;
        s.clutchLocked = false;
    }

    /** Gaining less than this (blocks/s²) the car is as fast as its gear lets it be. */
    private static final double STUCK = 0.25;

    /** What the driver's shift controls ask for: one gear per press, remembered for a moment. Both at once is nothing. */
    private void asked(CarState s, CarInput in) {
        boolean up = s.manual && in.up && !in.down, down = s.manual && in.down && !in.up;
        if (s.askTimer < 0) s.askTimer = Math.min(0, s.askTimer + DT);
        if (up && !s.heldUp || down && !s.heldDown) {
            s.ask = up ? 1 : -1;
            s.askTimer = ASK_SECONDS;
        } else if (s.ask != 0) {
            s.askTimer -= DT;
            if (s.askTimer <= 0) {
                s.askTimer = s.ask < 0 && s.gear > (spec.drift != null ? spec.drift.handLow : 1) ? M.neg(ASK_SECONDS) : 0;      // refused, and said so
                s.ask = 0;
            }
        }
        s.heldUp = s.manual && in.up;
        s.heldDown = s.manual && in.down;
        if (!s.manual || s.gear < 0) {
            s.ask = 0;
            s.askTimer = 0;
        }
    }

    /**
     * The driver's own gearbox: the clutch still works by itself and the engine never stalls. It changes only when asked,
     * never at the limiter by itself; a downshift that would turn the engine over its limiter waits for the revs and is
     * refused after a moment; standing still it is in the gear to pull away in (nobody is left in fifth at a red light).
     */
    private void shiftByHand(CarState s, double roll, double shaft, double fwdSpeed) {
        double handShift = spec.box != null ? spec.box.handShift : 0.5;
        int first = 1, last = spec.forwardGears();
        if (spec.drift != null) {                                          // a drift car by hand has only its tall gears
            first = spec.drift.handLow;
            last = spec.drift.handTop;
            if (s.gear < first) {
                s.gear = first;
                s.clutchLocked = false;
            }
        }
        if (fwdSpeed < 0.5) {
            if (s.gear > lowest(s)) {
                s.gear = lowest(s);
                s.clutchLocked = false;
            }
            if (s.ask != 0) s.ask = 0;
            if (s.askTimer > 0) s.askTimer = 0;
            return;
        }
        if (s.ask > 0) {
            if (s.gear < last) {
                boolean good = shaft >= GOOD_FROM * spec.redlineRpm && shaft <= GOOD_TO * spec.redlineRpm;
                s.gear++;
                s.shiftTimer = good ? spec.shiftTime * handShift : spec.shiftTime;
                s.clutchLocked = false;
            }
            s.ask = 0;
            s.askTimer = 0;
        } else if (s.ask < 0) {
            if (s.gear > first && roll * ratio(s.gear - 1) * RAD_TO_RPM > 0.985 * spec.redlineRpm) return;     // not yet
            if (s.gear > first) {
                s.gear--;
                s.shiftTimer = spec.shiftTime * handShift;
                s.clutchLocked = false;
            }
            s.ask = 0;
            s.askTimer = 0;
        }
    }

    /** The most another car counts for ({@link CarState#against}), as a share of this car's weight. */
    static final double AGAINST = 2;
    /** How fast it follows, per step. */
    static final double FOLLOW = 0.25;

    /** After a contact was solved: the forward part of what it took off this car's speed is met in full from the next step on. */
    static void against(CarSpec spec, CarState s, double dvx, double dvy, double dvz) {
        if (spec.box == null || spec.box.pace >= 1) return;
        Vec3 ahead = s.rotation().rotate(Vec3.FORWARD);
        double force = M.neg(dvx * ahead.x + dvy * ahead.y + dvz * ahead.z) * spec.mass / DT;
        // nearly standing with a car leaning on its side, that counts too: its tyres have the shove to carry as well
        double slow = clamp((3 - s.velocity().dot(ahead)) / 2, 0, 1), up = dvx * s.rotation().rotate(Vec3.LEFT).x + dvz * s.rotation().rotate(Vec3.LEFT).z;
        force = Math.max(0, force) + slow * Math.abs(up) * spec.mass / DT;
        s.against = clamp(s.against + FOLLOW * force, 0, AGAINST * spec.mass * spec.gravity);
    }

    /** This step's drive is under {@link CarSpec.Box#pace}. */
    private boolean paces;

    /** Acceleration the pace never takes (blocks/s²). */
    private static final double SETTLE = 0.3;

    /**
     * The share of this torque (N·m at the crank) that the wheels get under {@link CarSpec.Box#pace}: what rolling, air, slope, a car it
     * shoves and the engine's own friction take is met in full, and of the push beyond that only the pace speeds the car up. So hills,
     * shoving and the speeds the car settles at stay as the engine makes them; only getting there takes longer.
     */
    private double paced(CarState s, double torque, double v) {
        Vec3 ahead = s.rotation().rotate(Vec3.FORWARD);
        double per = ratio(s.gear) * spec.efficiency / driveRadius, rpm = s.rpm();
        double friction = per * engineBrake * (0.15 + 0.85 * clamp((rpm - spec.idleRpm) / (spec.redlineRpm - spec.idleRpm), 0, 1));
        double full = torque * per;
        double steep = Math.abs(ahead.y), rolling = 0, on = 0;
        for (int i = 0; i < n; i++) {
            if (!contact[i]) continue;
            steep = Math.max(steep, slope[i] / Math.sqrt(1 + slope[i] * slope[i]));
            rolling += (surfaces.get(surf[i]).rolling + (flat(s, i) ? spec.flatRolling : 0)) * load[i];
            on += load[i];
        }
        double weight = spec.mass * spec.gravity;
        double need = friction + weight * (ahead.y + (on > 0 ? rolling / on : 0)) + spec.drag * v * v
                - (pushX * ahead.x + pushY * ahead.y + pushZ * ahead.z) + s.against;
        need = Math.max(need, friction);                         // downhill: it turns at least itself, so never slower than rolling
        if (full <= need) return 1;
        // all of it at a crawl: against a step, up a slope or against another car to 2.5 b/s (a group shoving at a share of its
        // pull lifted a car over the one it held against a wall); on flat ground only out of a standstill (longer was a lurch)
        double crawl = Math.max(clamp((0.6 - v) / 0.4, 0, 1), clamp((2.5 - v) / 1.5, 0, 1) * clamp((steep + s.against / weight - 0.05) / 0.15, 0, 1));
        double x = v / spec.topSpeed, pace = Math.min(1, spec.box.pace * (1 + spec.box.rise * x * x));
        pace += (1 - pace) * crawl;
        // the last of it isn't held back: the car settles where the engine lets it, not seconds later and short of it
        return Math.min(1, (need + pace * (full - need) + SETTLE * spec.mass) / full);
    }

    /**
     * Where the engine is cut. A car given more than its top speed (racing's slipstream) may turn its last gear that much
     * further: the limiter is 8 % above the top speed, and in a tow it held the car back at 5 %, by hand with the fuel
     * cut pulsing.
     */
    private double limitRpm(CarState s) {
        return spec.box != null && s.topSpeedScale > 1 && s.gear == spec.forwardGears() ? spec.redlineRpm * Math.min(1.25, s.topSpeedScale) : spec.redlineRpm;
    }

    /**
     * The engine has its own inertia behind an automatic clutch. Slipping, the clutch passes its capacity (which grows
     * with engine revs above idle, so revs rise at a launch and the car moves off smoothly, or with the wheels' speed,
     * so a rolling car stays coupled): the engine and the wheels each get that torque. Locked, the engine is part of
     * the driven wheels (its inertia reflected through the gear onto them, its torque straight through), solved
     * implicitly with the tyres, and its speed follows the wheels. It unlocks when holding would need more than the
     * capacity, and locks again when the slip speed crosses zero. An upshift under power hands the drive over (below);
     * other shifts open the clutch and the engine matches the new gear's revs (a blip on downshifts). A rev limiter cuts fuel at the redline.
     */
    private void drivetrain(CarState s, double drive, boolean creeping) {
        double total = ratio(s.gear);
        double we = s.engineSpeed, rpm = we * RAD_TO_RPM;
        double wg = drivenSpin(s) * total;                       // drivetrain side, at the crank
        double maxT = spec.torqueAt(rpm) * s.powerScale;
        double te = 0, limit = limitRpm(s);
        double friction = we <= 0 ? 0
                  : engineBrake * (0.15 + 0.85 * clamp((rpm - spec.idleRpm) / (spec.redlineRpm - spec.idleRpm), 0, 1));
        // an upshift under power hands the torque over, as a dual-clutch or an automatic does: the next gear's clutch
        // takes up while the last lets go, carrying what the engine makes (the wheels keep their drive), and the
        // engine's own torque is cut back just enough that its revs fall to the new gear's by the end of the shift
        // (the inertia phase: the flywheel's speed never dumps into the tyres as a kick or a chirp). An open clutch
        // for the whole shift time left 0.2-0.25 s of no drive at every upshift (slightly negative: rolling and drag),
        // a flat spot a keyboard driver felt as a bog. Downshifts and lifts still open the clutch and match the revs
        boolean handover = s.shiftTimer > 0 && drive > 0.02 && (s.clutchLocked || we > wg);
        double handoverT = handover ? maxT * drive : 0;
        // (climbing it keeps all of it: what a shift lost on a steep hill brought the automatic straight back down)
        if (spec.box != null) handoverT *= spec.box.shiftPull + (1 - spec.box.shiftPull) * clamp(s.rotation().rotate(Vec3.FORWARD).y / 0.2, 0, 1);
        if (s.running) {
            if (handover && !s.clutchLocked) {
                te = clamp(handoverT + friction - engineInertia * (we - wg) / Math.max(s.shiftTimer, DT * 3), M.neg(engineBrake), maxT);
            } else if (s.shiftTimer > 0 && !handover) {
                double target = Math.max(spec.idleRpm / RAD_TO_RPM, wg);
                te = clamp(engineInertia * (target - we) / (DT * 3), M.neg(engineBrake), maxT);
            } else {
                te = rpm >= limit ? 0 : maxT * drive;
                // the automatic held in its gear at the limiter (a slide, a long hill): it eases off there, no pulsing
                if (spec.box != null && !s.manual) te = maxT * drive * clamp((limit - rpm) / 200, 0, 1);
                if (s.manual && rpm >= limit && s.cutTimer <= 0) s.cutTimer = CUT_SECONDS;
                if (s.cutTimer > 0) te = 0;
                if (heldThrottle >= 0) {
                    // on the grid the revs follow the pedal at a pace a tapped key can hold them with: up in 1.2 s, down in 1.6
                    double full = spec.redlineRpm / RAD_TO_RPM, idle = spec.idleRpm / RAD_TO_RPM, want = idle + (0.97 * full - idle) * heldThrottle;
                    te = friction + engineInertia * clamp((want - we) / DT, M.neg(full / 1.6), full / 1.2);
                    s.cutTimer = 0;
                }
            }
            if (rpm < spec.idleRpm) te = Math.max(te, spec.torqueAt(spec.idleRpm) * clamp((spec.idleRpm - rpm) / 150, 0, 1));
            if (rpm >= limit) te = Math.min(te, 0);       // rev limiter, also during a shift
        }

        double engage = 0;
        // an engine that isn't running is never taken up: the car rolls as in neutral (a dead engine taken up by the
        // wheels when they slowed into first gear's range spun it from 0 to 3500 rpm in a step: a coasting empty
        // quad lost 2 m/s in 0.1 s at 4.4 m/s)
        if (s.running && (s.shiftTimer <= 0 || handover)) {
            double idleW = spec.idleRpm / RAD_TO_RPM, fullW = spec.clutchEngageRpm / RAD_TO_RPM;
            double byEngine = drive > 0.02 ? clamp((we - idleW) / (fullW - idleW), 0, 1) : 0;
            double byWheels = clamp((wg - idleW) / (fullW - idleW), 0, 1);
            // wheels spinning faster than the engine may turn in this gear never drag it past the limiter
            engage = wg > 1.1 * spec.redlineRpm / RAD_TO_RPM ? 0 : Math.max(byEngine * byEngine, byWheels);
        }
        // idle creep, an automatic's converter at walking pace: a pull of creepGrade of the weight at the wheels from
        // the idling engine (its governor holds the revs), tapering to nothing at creepSpeed, so it settles just under
        // it on any ground and a slope it can't climb holds it (the ratchet stops it rolling back). A converter at
        // walking pace carries next to no engine braking, so the wheels' coupling fades in only above creepSpeed (the
        // start-grade first gears turn an idling engine at 0.4-1.4 b/s: coupled, they held the car there)
        double creepWheel = 0;
        if (creeping && total != 0) {
            double v = s.velocity().dot(s.rotation().rotate(Vec3.FORWARD)) * (s.gear < 0 ? -1 : 1);
            creepWheel = (spec.mass + spec.seatMass) * spec.gravity * spec.creepGrade * driveRadius
                    * clamp((spec.creepSpeed - v) / 0.4, 0, 1) * (s.gear < 0 ? -1 : 1) * govern;
            engage *= clamp((v - spec.creepSpeed) / 0.4, 0, 1);
        }
        // an automated clutch is modulated to just above what the engine makes (no dump into wheelspin at a launch)
        double takeUp = 1.25 * spec.torqueAt(rpm) * s.powerScale + engineBrake;
        // (slipping, it hands over the flywheel as well: by the pace too, or a start with the revs up was as strong as ever)
        if (paces && !handover && !s.clutchLocked && (s.gear == 1 || s.gear <= lowest(s) && Math.abs(wg) < s.engineSpeed * 0.7)) {
            double most = Math.max(takeUp, 0.5 * spec.clutchNm);
            takeUp = Math.min(takeUp, most * paced(s, most, Math.abs(s.velocity().dot(s.rotation().rotate(Vec3.FORWARD)))));
        }
        double cap = engage * Math.min(spec.clutchNm, handover ? handoverT : takeUp);

        // coasting, wheels slower than the road (the handbrake has just let them go) are taken up gently, by twice the engine's
        // braking: by what the engine could make, a stronger engine held them, and with them the rear, and the car turned less
        if (spec.box != null && drive <= 0.02 && s.shiftTimer <= 0) {
            double way = s.gear < 0 ? -1 : 1, road = s.velocity().dot(s.rotation().rotate(Vec3.FORWARD)) * way;
            if (drivenSpin(s) * driveRadius * way < 0.95 * road) cap = Math.min(cap, engage * 2 * engineBrake);
            // far sideways (30 to 45 degrees) it lets go: the engine's braking brought more handbrake turns to a stop halfway
            Vec3 v = s.rotation().unrotate(s.velocity());
            double pace = Math.sqrt(v.x * v.x + v.z * v.z);
            if (pace > 0.5) cap *= 1 - clamp((Math.abs(v.x) / pace - 0.5) / 0.2, 0, 1);
        }
        if (cap <= 0) s.clutchLocked = false;
        engineTe = te;
        engineFriction = friction;
        clutchCap = cap;
        weBefore = we;
        wgBefore = wg;
        // slipping: the torque that brings engine and drivetrain to one speed this step (both inertias: wheels in the
        // air are light, wheels on the ground carry the car), capped by the capacity
        double side = 0;
        boolean onGround = false;
        for (int i = 0; i < n; i++) {
            if (spec.wheels[i].drive <= 0) continue;
            side += spec.wheels[i].inertia;
            onGround |= contact[i];
        }
        // the car's mass is behind the driven wheels only while their tyres grip: past the peak slip they turn free
        // (faded out between one and two peak slips, no threshold), so the take-up torque never flings a sliding
        // wheel past the engine's own speed
        double fwd = s.velocity().dot(s.rotation().rotate(Vec3.FORWARD));
        double gripping = clamp(2 - driveSlip(s, fwd) / spec.kappaPeak, 0, 1);
        if (onGround) side += spec.mass * driveRadius * driveRadius * gripping;
        double sideAtCrank = side / (total * total * spec.efficiency);
        double ieq = engineInertia * sideAtCrank / (engineInertia + sideAtCrank);
        double slipCap = cap;
        if (spec.tcsSlip > 0 && onGround && total != 0 && drive > 0.02) {
            // traction control holds the drive to what the driven tyres carry at their peak (its grip estimate, from the
            // encoded state only, so a corrected client computes the same), so a wheel doesn't break loose under it
            // Each tyre's share is what is left along the car after what it carries sideways (the friction ellipse:
            // √(1 − sy²) of its peak, sy its lateral slip over the peak slip, as the tyre computes it, faded out below
            // lowSpeed like the tyre's own static blend, never under 0.2): full drive on tyres already cornering broke
            // the rear loose (a full-throttle slalom spun the tier-2 sedan round, the torque sink had hidden it)
            double grip = 0;
            Quat q = s.rotation();
            Vec3 vl = q.unrotate(s.velocity()), wl = q.unrotate(s.angularVelocity());
            for (int i = 0; i < n; i++) {
                CarSpec.Wheel w = spec.wheels[i];
                if (w.drive <= 0 || !contact[i]) continue;
                Vec3 vp = vl.add(wl.cross(new Vec3(w.x, 0, w.z)));
                double tw = w.steer != 0 ? ackermann(s.steer * w.steer, M.neg(w.x)) : 0, nn = Math.sqrt(1 + tw * tw);
                double vlong = (vp.z - tw * vp.x) / nn, vlat = (vp.x + tw * vp.z) / nn;
                double b = clamp(1 - Math.sqrt(vlong * vlong + vlat * vlat) / spec.lowSpeed, 0, 1);
                double sy = vlat / Math.max(Math.abs(vlong), spec.lowSpeed) / spec.alphaPeak * (w.tyres > 1 ? 1.3 : 1) * (1 - b);
                double along = spec.drift != null ? 1 : Math.sqrt(Math.max(0.04, 1 - sy * sy));
                grip += spec.mu * surfaces.get(surf[i]).grip * wearGrip(s, i) * load[i] * w.radius * along;
            }
            // ... and once they slip past tcsSlip, down to half the peak at 2 × tcsSlip: a continuous cap, not a cut to
            // nothing (that snapped the wheel loose again within a step: a car shoved sideways into its door stood still
            // for seconds, the cut chattering), and below what a sliding tyre carries (slideRatio), so a spinning wheel
            // always comes back into grip (capped at the sliding level it spun on for good: two cars crashing nose to
            // nose from 3 blocks stood off, both spinning, 1.3-2.3 blocks in 8 s instead of the stronger one winning)
            double over = clamp((driveSlip(s, fwd) - spec.tcsSlip) / spec.tcsSlip, 0, 1);
            double gripT = grip * (1 - over * 0.5) / Math.abs(total * spec.efficiency);
            slipCap = Math.min(cap, gripT);
            if (s.clutchLocked || engage >= 1) {
                // engaged: it cuts the engine's torque (the clutch still closes on time; capping the clutch instead
                // held engine and wheels a few % apart for good, a second regime one step of pedal timing picked)
                if (te - friction > gripT) {
                    te = gripT + friction;
                    engineTe = te;
                }
            }
        }
        // a dead engine left in gear (ran dry, flooded, disabled) is turned over by the wheels: its friction at the revs
        // they turn it drags through the drive line, faded in from idle revs to the clutch's take-up revs as a coupled
        // engine was (so it never turns a wheel round), without the engine's inertia (spun up from rest in a step, it
        // took 2 m/s off a coasting quad in 0.1 s). An engine only switched off (an empty car) is not taken up at all:
        // the car rolls as in neutral. Rolling as in neutral after running dry, a sedan from 26 m/s went 1214 blocks
        // (95 s); with the drag, about 400, as before the neutral coast
        double deadDrag = 0;
        if (dead && total != 0 && s.shiftTimer <= 0) {
            double idleW = spec.idleRpm / RAD_TO_RPM, fullW = spec.clutchEngageRpm / RAD_TO_RPM, turned = Math.abs(wg);
            double drag = engineBrake * (0.15 + 0.85 * clamp((turned * RAD_TO_RPM - spec.idleRpm) / (spec.redlineRpm - spec.idleRpm), 0, 1));
            deadDrag = M.neg(Math.signum(wg)) * drag * clamp((turned - idleW) / (fullW - idleW), 0, 1);
        }
        if (s.launchTimer > 0) slipCap *= SPIN_PULL;                     // (what spinning tyres still carry)
        clutchTorque = clamp((te - friction) * sideAtCrank / (engineInertia + sideAtCrank) + ieq * (we - wg) / DT, M.neg(slipCap), slipCap);
        double ie = engineInertia * total * total * spec.efficiency;
        double loaded = 0;
        for (int i = 0; i < n; i++) loaded += spec.wheels[i].drive * load[i];
        for (int i = 0; i < n; i++) {
            CarSpec.Wheel w = spec.wheels[i];
            // a locked drive line: each wheel's share follows its load (the shares still add up to the whole)
            double share = loaded > 0 ? w.drive * (1 - spec.driveLock + spec.driveLock * load[i] / loaded) : w.drive;
            if (s.clutchLocked) {
                wheelInertia[i] = w.inertia + ie * share;
                wheelTorque[i] = (te - friction) * total * spec.efficiency * share;
            } else {
                wheelInertia[i] = w.inertia;
                wheelTorque[i] = clutchTorque * total * spec.efficiency * share;
            }
            wheelTorque[i] += creepWheel * share;
            wheelTorque[i] += deadDrag * total * spec.efficiency * share;
        }
        for (CarSpec.Axle a : spec.axles) {
            if (a.lsd <= 0) continue;
            double diff = s.spin[a.left] - s.spin[a.right];
            // never more in a step than what brings the two wheels to one speed: as a plain torque, a coupling
            // stiffer than the wheels are heavy (lsd × DT / inertia over 1; a pack car's lsd grows with its mass, its
            // wheels' inertia with their radius) turned the difference round and made it larger every step, a
            // wheel at −2245 rad/s two steps after −203 (the test geometry's quad, 2026-12-22)
            double most = Math.abs(diff) / (DT * (1 / wheelInertia[a.left] + 1 / wheelInertia[a.right]));
            double t = clamp(a.lsd * diff, M.neg(most), most);
            wheelTorque[a.left] -= t;
            wheelTorque[a.right] += t;
        }
    }

    /** After the tyres: the engine's new speed, the clutch's lock state, fuel. */
    private void finishEngine(CarState s, double fwdSpeed) {
        double total = ratio(s.gear), ie = engineInertia;
        double wg = drivenSpin(s) * total, we = weBefore;
        // a running engine is never locked to a drive line turning slower than its idle (an automated clutch slips
        // there: locked, the wheels would drag it toward a stall and the clutch would chatter)
        double lockMin = s.running ? 0.95 * spec.idleRpm / RAD_TO_RPM : 0;
        if (s.clutchLocked) {
            double weNew = Math.max(0, wg);
            double tc = engineTe - engineFriction - ie * (weNew - we) / DT;   // what the clutch had to hold
            if (Math.abs(tc) > clutchCap || wg < 0 || (s.running && wg < 0.9 * spec.idleRpm / RAD_TO_RPM)) s.clutchLocked = false;
            s.engineSpeed = weNew;
        } else {
            double tc = clutchTorque;
            double weNew = Math.max(0, we + (engineTe - engineFriction - tc) * DT / ie);
            if (clutchCap > 0 && ((we - wgBefore) * (weNew - wg) <= 0 || Math.abs(weNew - wg) < 0.5)) s.clutchLocked = wg > 0 && wg >= lockMin;
            s.engineSpeed = weNew;
        }
        s.clutchSlip = clutchCap <= 0 ? 1 : s.clutchLocked ? 0 : Math.min(1, Math.abs(s.engineSpeed - wg) / Math.max(s.engineSpeed, 1));
        if (s.running) {
            s.fuel = Math.max(0, s.fuel - spec.fuelIdle * DT
                    - spec.fuelPerBlock * (1 + spec.fuelThrottle * s.appliedThrottle) * Math.abs(fwdSpeed) * DT);
            if (s.fuel <= 0) s.running = false;
        }
    }

    // ------------------------------------------------------------------------------------------------- collisions
    /**
     * Oriented body boxes against the blocks' real boxes. A swept guard first: if the body moved further this substep
     * than 0.1 (thinner than a pane), the move is checked in steps and the car stops at the first pose that touches,
     * so it never tunnels. Then up to 3 rounds: push out along the least-depth axis, and an impulse (restitution,
     * friction) at the contact point.
     */
    private void collide(CarState s, Vec3 prev) {
        Quat q = s.rotation();
        Vec3 pos = s.position();
        Vec3 u0 = q.rotate(Vec3.LEFT), u1 = q.rotate(Vec3.UP), u2 = q.rotate(Vec3.FORWARD);
        double travel = pos.sub(prev).length() + s.angularVelocity().length() * bodyRadius * DT;
        double ground = groundLine(s);
        // the tyres are solid against what their suspension can't climb: a box per wheel at its hub (0.6 r below it to
        // r above, 0.9 r fore and aft) meets only blocks taller than the wheel's ground + the current step limit, so a
        // wall is hit at hub height (below a low car's centre of mass: it pitches forward, not up), while steps, slabs
        // and stair flights the suspension rides are never touched by it
        double wallStep = window > spec.stepWindow ? Math.min(spec.climbMax, 0.55) : spec.climbMax;
        for (int i = 0; i < n; i++) {
            CarSpec.Wheel w = spec.wheels[i];
            double hub = w.y - (w.restLength - s.compression[i]);
            wheelCentre[i] = new Vec3(w.x, hub + 0.2 * w.radius, w.z);
            wheelHalf[i] = new Vec3(Math.min(0.15, 0.4 * w.radius) * w.tyres, 0.8 * w.radius, 0.9 * w.radius);
            wheelFloor[i] = pos.add(q.rotate(new Vec3(w.x, hub, w.z))).y - w.radius + wallStep;
        }
        if (gatherBody(prev, pos, q, u0, u1, u2) == 0) return;
        int steps = (int) Math.min(16, Math.floor(travel / 0.1) + 1);
        if (steps > 1) {
            for (int k = 1; k < steps; k++) {
                Vec3 p = prev.addScaled(pos.sub(prev), (double) k / steps);
                if (touches(p, q, u0, u1, u2, ground)) {
                    s.setPosition(p);
                    break;
                }
            }
        }
        // push out of every block first (to a 5 mm overlap: a resting contact stays a contact), collecting the points.
        // A block no higher than a step (0.52) above the wheels' ground is never a wall: the wheels mount it, and the
        // body only rests on it from above (bellying out on a crest) and is lifted onto it, never stopped or thrown
        int count = 0;
        double lifted = 0, sinking = Math.max(0, M.neg(s.velocity().y)) * DT;
        int nBody = boxCentre.length;
        boolean deep = true;
        Vec3 seen = s.position();                         // where the car stood when the blocks were gathered
        for (int iter = 0; iter < 6 && (iter < 3 || deep); iter++) {
            boolean any = false;
            if (s.position().sub(seen).length() > GATHER) {
                // pushed further than the blocks around it reach: the wall behind it has to be seen too
                seen = s.position();
                gatherBody(seen, seen, q, u0, u1, u2);
            }
            deep = false;                                // more rounds (up to 6) only while one still pushes deep
            // the tyres first: a wall the front wheels and the bumper reach together is met by the wheels
            for (int bb = 0; bb < n + nBody; bb++) {
                boolean tyre = bb < n;
                int b = tyre ? bb + nBody : bb - n;
                Vec3 h = tyre ? wheelHalf[b - nBody] : boxHalf[b], rel = q.rotate(tyre ? wheelCentre[b - nBody] : boxCentre[b]);
                pos = s.position();
                Vec3 c = pos.add(rel);
                Vec3 first = null;                          // this box's first push this round
                for (int k = 0; k < terrain.boxCount; k++) {
                    double top = terrain.boxes[k * 6 + 4];
                    if (tyre && top <= wheelFloor[b - nBody]) continue;      // the suspension rides this one
                    if (!terrain.overlap(c, u0, u1, u2, h.x, h.y, h.z, k, contactOut)) continue;
                    Vec3 nrm = new Vec3(contactOut.nx, contactOut.ny, contactOut.nz);
                    if (nrm.y < 0.7 && nrm.y > -0.7) {
                        // a ghost edge: pushed out through a side face that another block covers (two ground blocks
                        // side by side) is no surface. A body box is met by the open top instead (as deep as its
                        // deepest corner over this block), a tyre not at all; otherwise a car whose bumper dips into
                        // the ground is pinned by the seam between two blocks
                        int p6 = k * 6;
                        boolean alongX = Math.abs(nrm.x) >= Math.abs(nrm.z);
                        double fx = alongX ? (nrm.x > 0 ? terrain.boxes[p6 + 3] + 0.01 : terrain.boxes[p6] - 0.01)
                                : clamp(contactOut.px, terrain.boxes[p6] + 0.01, terrain.boxes[p6 + 3] - 0.01);
                        double fz = alongX ? clamp(contactOut.pz, terrain.boxes[p6 + 2] + 0.01, terrain.boxes[p6 + 5] - 0.01)
                                : (nrm.z > 0 ? terrain.boxes[p6 + 5] + 0.01 : terrain.boxes[p6 + 2] - 0.01);
                        double fy = clamp(contactOut.py, terrain.boxes[p6 + 1] + 0.01, top - 0.01);
                        if (terrain.solidCell(fx, fy, fz)) {
                            if (tyre) continue;
                            if (terrain.solidCell(clamp(contactOut.px, terrain.boxes[p6] + 0.01, terrain.boxes[p6 + 3] - 0.01),
                                    top + 0.01, clamp(contactOut.pz, terrain.boxes[p6 + 2] + 0.01, terrain.boxes[p6 + 5] - 0.01))) {
                                // the top is covered too: a block inside a wall. Out through the nearest of its faces
                                // that opens onto air (by the body's extent along it), or not at all if none does: a
                                // body pressed into a wall at the seam between two of its blocks used to be let in
                                // (a car wedged nose down in a trench rested 0.1-0.3 deep in its wall). Never far the way it
                                // already moves: at a wall of steps, one block thick, the nearest open face is the wall's
                                // back, and the car was thrown through it and on top (StairWallTest)
                                Vec3 way = openWay(k, c, h, u0, u1, u2, false);
                                if (way == null || way.dot(s.velocity()) > 0 && openDepth > FAR_OUT) continue;
                                nrm = way;
                                contactOut.depth = openDepth;
                            } else {
                            double deepest = 0, dx = 0, dz = 0;
                            for (int cc = 0; cc < 8; cc++) {
                                Vec3 w = c.addScaled(u0, (cc & 1) == 0 ? M.neg(h.x) : h.x).addScaled(u1, (cc & 2) == 0 ? M.neg(h.y) : h.y)
                                        .addScaled(u2, (cc & 4) == 0 ? M.neg(h.z) : h.z);
                                if (w.x < terrain.boxes[p6] || w.x > terrain.boxes[p6 + 3] || w.z < terrain.boxes[p6 + 2]
                                        || w.z > terrain.boxes[p6 + 5] || top - w.y <= deepest) continue;
                                deepest = top - w.y;
                                dx = w.x;
                                dz = w.z;
                            }
                            // (nor is a wall it only grazes one to be lifted on top of: a corner of two walls set tall cars on it)
                            if (deepest <= 0 || deepest > FAR_OUT && contactOut.depth <= FAR_OUT) continue;    // the neighbour's own contact takes it
                            nrm = Vec3.UP;
                            contactOut.depth = deepest;
                            contactOut.px = dx;
                            contactOut.py = top;
                            contactOut.pz = dz;
                            }
                        }
                    }
                    if (!tyre && nrm.y < 0.7 && nrm.y > -0.7) {
                        // a body box out through a block's side when its top is open and nearly as shallow: up instead.
                        // At a block's top corner the shallower way flips between up and sideways as the box sinks
                        // and rises, and the two pushes took turns every step (a truck hung over a 1-wide trench, its
                        // body on the rim, bobbed for good). A real wall or kerb is far deeper over its top
                        int p6 = k * 6;
                        if (!terrain.solidCell(clamp(contactOut.px, terrain.boxes[p6] + 0.01, terrain.boxes[p6 + 3] - 0.01),
                                top + 0.01, clamp(contactOut.pz, terrain.boxes[p6 + 2] + 0.01, terrain.boxes[p6 + 5] - 0.01))) {
                            double deepest = 0, dx = 0, dz = 0;
                            for (int cc = 0; cc < 8; cc++) {
                                Vec3 w = c.addScaled(u0, (cc & 1) == 0 ? M.neg(h.x) : h.x).addScaled(u1, (cc & 2) == 0 ? M.neg(h.y) : h.y)
                                        .addScaled(u2, (cc & 4) == 0 ? M.neg(h.z) : h.z);
                                if (w.x < terrain.boxes[p6] || w.x > terrain.boxes[p6 + 3] || w.z < terrain.boxes[p6 + 2]
                                        || w.z > terrain.boxes[p6 + 5] || top - w.y <= deepest) continue;
                                deepest = top - w.y;
                                dx = w.x;
                                dz = w.z;
                            }
                            // and a block's top edge can reach further into the box between its corners: a truck jammed
                            // across a gap rested with its corner 5 mm under the rim and the rim 11 mm in its floor
                            if (deepest > 0 && !s.occupied && !s.running) {
                                double edge = edgeUnder(k, c, h, u0, u1, u2);
                                if (edge > deepest) {
                                    deepest = edge;
                                    dx = rimX;
                                    dz = rimZ;
                                }
                            }
                            // Nearly as shallow counts both ways: a tilted car's bumper lay across a wall's top edge, its
                            // corners 5 mm below the top and the edge 0.2 deep in its middle. Up those 5 mm was all it got,
                            // every step, and it stayed that deep while the gas was held (12-28, a rally track's steps)
                            if (deepest > 0 && deepest < contactOut.depth + 0.1 && contactOut.depth < deepest + 0.1) {
                                nrm = Vec3.UP;
                                contactOut.depth = deepest;
                                contactOut.px = dx;
                                contactOut.py = top;
                                contactOut.pz = dz;
                            }
                        }
                    }
                    if (nrm.y <= -0.7) {
                        // pushed down (out through a block's bottom, or a diagonal edge axis mostly down): when the
                        // cell under that face is solid this is a block inside a wall or the ground, no surface. A tyre
                        // doesn't meet it; a body goes out through its nearest face that opens onto air. A truck
                        // wedged nose down in a trench was pushed down into its floor by its tyre against the wall,
                        // and rested 0.07 deep for good
                        int p6 = k * 6;
                        if (terrain.solidCell(clamp(contactOut.px, terrain.boxes[p6] + 0.01, terrain.boxes[p6 + 3] - 0.01),
                                terrain.boxes[p6 + 1] - 0.01, clamp(contactOut.pz, terrain.boxes[p6 + 2] + 0.01, terrain.boxes[p6 + 5] - 0.01))) {
                            if (tyre) continue;
                            Vec3 way = openWay(k, c, h, u0, u1, u2, true);
                            if (way == null) continue;
                            nrm = way;
                            contactOut.depth = openDepth;
                        }
                    }
                    // (nearly straight back: pushes from two faces that lean apart by more than 37° settle by themselves, up
                    // and out of the narrowing, and a truck jammed across a gap sank 2 cm into the one that was left out)
                    if (first != null && nrm.dot(first) < -0.8) {
                        // pushed back the way the first face pushed it: squeezed between two faces, in a slot it
                        // doesn't fit (a truck's tyre hanging in a 1-wide trench, the walls pushing it to and fro every
                        // step for good). It rides out over the open top, as deep as it sits below it, or not at all
                        int p6 = k * 6;
                        if (terrain.solidCell(clamp(contactOut.px, terrain.boxes[p6] + 0.01, terrain.boxes[p6 + 3] - 0.01),
                                top + 0.01, clamp(contactOut.pz, terrain.boxes[p6 + 2] + 0.01, terrain.boxes[p6 + 5] - 0.01))) continue;
                        double deepest = 0, dx = 0, dz = 0;
                        for (int cc = 0; cc < 8; cc++) {
                            Vec3 w = c.addScaled(u0, (cc & 1) == 0 ? M.neg(h.x) : h.x).addScaled(u1, (cc & 2) == 0 ? M.neg(h.y) : h.y)
                                    .addScaled(u2, (cc & 4) == 0 ? M.neg(h.z) : h.z);
                            if (w.x < terrain.boxes[p6] || w.x > terrain.boxes[p6 + 3] || w.z < terrain.boxes[p6 + 2]
                                    || w.z > terrain.boxes[p6 + 5] || top - w.y <= deepest) continue;
                            deepest = top - w.y;
                            dx = w.x;
                            dz = w.z;
                        }
                        if (deepest <= 0 || deepest > FAR_OUT && contactOut.depth <= FAR_OUT) continue;
                        nrm = Vec3.UP;
                        contactOut.depth = deepest;
                        contactOut.px = dx;
                        contactOut.py = top;
                        contactOut.pz = dz;
                    } else if (tyre && nrm.y > 0.7) continue;                // a tyre only meets faces (it rolls on tops)
                    if (first == null) first = nrm;
                    double over = new Vec3(contactOut.px, top, contactOut.pz).sub(pos).dot(u1);
                    if (!tyre && stepHigh(over, ground, u1)) {
                        boolean face = nrm.y < 0.7;                           // it would hit this, not slide on it
                        // as deep as the block's top goes anywhere under the box, not only at the contact point: with a
                        // car leaning over a trench's rim the point was a corner 5 mm deep while the rim was 6 cm deep
                        // where it left the box, nothing held that end, and past stepHigh's angle it came out at once.
                        // Only a car left alone: driven up a road of slabs, a low nose met every slab harder for it
                        boolean rim = !s.occupied && !s.running;
                        if (rim) over = Math.max(over, rimOver(k, c, h, u0, u1, u2, pos));
                        // straight up: along the car's own up a pitched car moving forward would 'approach' it
                        double under = (over - skidBottom(b, ground)) / u1.y;    // skid bottom below the top, vertically
                        if (under <= 0.005) continue;
                        nrm = Vec3.UP;
                        s.setPosition(pos.addScaled(Vec3.UP, under - 0.005));
                        pos = s.position();
                        c = pos.add(rel);
                        if (face) lifted = Math.max(lifted, under - 0.005 - sinking);
                        if (rim && rimFound) {
                            contactOut.px = rimX;
                            contactOut.pz = rimZ;
                        }
                        contactOut.py = top;
                    } else {
                        if (nrm.y < 0.7 && nrm.y > -0.7) {
                            // a face pressed on a face: the push acts at the middle of the overlap's height, not at
                            // whichever corner is deepest (a top corner would pitch a car up off every wall)
                            double ey = h.x * Math.abs(u0.y) + h.y * Math.abs(u1.y) + h.z * Math.abs(u2.y);
                            double y0 = Math.max(c.y - ey, terrain.boxes[k * 6 + 1]), y1 = Math.min(c.y + ey, top);
                            if (y1 > y0) contactOut.py = (y0 + y1) / 2;
                        }
                        double push = Math.max(0, contactOut.depth - 0.005);
                        // a tyre is a wall's only while the block is too high to climb, and that changes from one step to
                        // the next as the car tips: it can find itself deep in a block it never ran into. Out no further
                        // than it can have come in this step, and a little: the whole way at once shoved a car nose down
                        // in a trench 0.3 across it, into the other wall
                        if (tyre) push = Math.min(push, travel + 0.02);
                        if (push > 0.003) deep = true;
                        if (iter > 0 && push > 0.003) {
                            // still this deep after a round of pushes: wedged between faces that push it back and forth
                            // (a car nose down between a trench's walls, longer than the gap is wide). A push along
                            // the normal alone can't satisfy both, so this one turns the car too: the correction an
                            // impulse at the contact point would make (its share of moving and turning by the car's
                            // mass and inertia), at most 3° a round. The truck rested 0.4 deep in a trench's wall
                            Vec3 arm = new Vec3(contactOut.px, contactOut.py, contactOut.pz).sub(pos);
                            double lam = push / effective(q, arm, nrm, arm);
                            Vec3 turn = q.rotate(q.unrotate(arm.cross(nrm)).div(spec.inertia())).scale(lam);
                            double ta = turn.length();
                            if (ta > 0.05) turn = turn.scale(0.05 / ta);
                            s.setPosition(pos.addScaled(nrm, lam / spec.mass));
                            q = q.integrate(turn, 1);
                            s.setRotation(q);
                            u0 = q.rotate(Vec3.LEFT);
                            u1 = q.rotate(Vec3.UP);
                            u2 = q.rotate(Vec3.FORWARD);
                            rel = q.rotate(tyre ? wheelCentre[b - nBody] : boxCentre[b]);
                        } else {
                            s.setPosition(pos.addScaled(nrm, push));
                        }
                        pos = s.position();
                        c = pos.add(rel);
                    }
                    any = true;
                    if (count < cN.length) {
                        cN[count] = nrm;
                        cP[count] = new Vec3(contactOut.px, contactOut.py, contactOut.pz);
                        count++;
                    }
                }
            }
            if (!any) break;
        }
        if (count == 0) return;
        touching = true;
        if (lifted > 0) {
            // the lift is paid for from the speed along the ground: the height gained, and a jolt through the
            // suspension that grows with speed and with the height (low cars are lifted most); a jolt, not a crash
            Vec3 v = s.velocity(), flat = new Vec3(v.x, 0, v.z);
            double sp = flat.length(), jolt = 0.6 * lifted * sp;
            double keep = sp * sp - 2 * spec.gravity * lifted - jolt * jolt;
            double k = sp > 1e-9 ? Math.sqrt(Math.max(0, keep)) / sp : 0;
            s.setVelocity(v.addScaled(flat, k - 1));
            s.jolt = Math.max(s.jolt, jolt);
        }
        // then the impulses, all points together: accumulated and clamped (never pulls), friction within the cone;
        // slow contacts don't bounce. Resting on a roof or a side, the car comes to rest instead of rattling.
        pos = s.position();
        Vec3 vel = s.velocity(), ang = s.angularVelocity(), inertia = spec.inertia();
        double invM = 1 / spec.mass;
        for (int k = 0; k < count; k++) {
            cR[k] = cP[k].sub(pos);
            Vec3 vpt = vel.add(ang.cross(cR[k]));
            double vn = vpt.dot(cN[k]);
            cTarget[k] = M.neg(vn) > 1.5 ? M.neg(spec.restitution) * vn : 0;
            cJn[k] = 0;
            cJt[k] = Vec3.ZERO;
            cEff[k] = effective(q, cR[k], cN[k], cR[k]);
            if (M.neg(vn) > s.impact) {
                s.impact = M.neg(vn);
                s.impactNx = cN[k].x; s.impactNy = cN[k].y; s.impactNz = cN[k].z;
                s.impactPx = cP[k].x; s.impactPy = cP[k].y; s.impactPz = cP[k].z;
                s.impactVx = vpt.x; s.impactVy = vpt.y; s.impactVz = vpt.z;
            }
        }
        for (int round = 0; round < 10; round++) {
            for (int k = 0; k < count; k++) {
                Vec3 n = cN[k], r = cR[k];
                Vec3 vp = vel.add(ang.cross(r)), slide = vp.addScaled(n, M.neg(vp.dot(n)));
                double sl = slide.length();
                if (sl > 1e-9 && cJn[k] > 0) {
                    Vec3 t = slide.scale(1 / sl);
                    Vec3 want = cJt[k].addScaled(t, M.neg(sl) / effective(q, r, t, r));
                    double mu = n.dot(q.rotate(Vec3.UP)) > 0.7 ? spec.floorFriction : spec.contactFriction;
                    double len = want.length(), max = mu * cJn[k];
                    if (len > max) want = want.scale(max / len);
                    Vec3 dj = want.sub(cJt[k]);
                    vel = vel.addScaled(dj, invM);
                    ang = ang.add(q.rotate(q.unrotate(r.cross(dj)).div(inertia)));
                    cJt[k] = want;
                }
                double vn = vel.add(ang.cross(r)).dot(n), old = cJn[k];
                cJn[k] = Math.max(0, old + (cTarget[k] - vn) / cEff[k]);
                Vec3 dj = n.scale(cJn[k] - old);
                vel = vel.addScaled(dj, invM);
                ang = ang.add(q.rotate(q.unrotate(r.cross(dj)).div(inertia)));
            }
        }
        s.setVelocity(vel);
        s.setAngularVelocity(ang);
        terrainCount = count;
    }

    /**
     * How deep the car's body boxes reach into the world's blocks where it stands now (blocks, 0 = clear): a caller that
     * moves the car (the car-car push-out) checks it never moves a car into terrain.
     */
    public double terrainDepth(CarState s, World world) {
        terrain.use(world);
        Quat q = s.rotation();
        Vec3 pos = s.position();
        Vec3 u0 = q.rotate(Vec3.LEFT), u1 = q.rotate(Vec3.UP), u2 = q.rotate(Vec3.FORWARD);
        // only the blocks in the body boxes' world bounds: the others can't overlap one, and every cell asked is a block
        // looked up in the world (a cube of the body's radius was some 250 of them, this is about a third)
        double lx = Double.POSITIVE_INFINITY, ly = lx, lz = lx, hx = M.neg(lx), hy = M.neg(lx), hz = M.neg(lx);
        for (int b = 0; b < boxCentre.length; b++) {
            Vec3 c = q.rotate(boxCentre[b]), h = boxHalf[b];
            double ex = h.x * Math.abs(u0.x) + h.y * Math.abs(u1.x) + h.z * Math.abs(u2.x);
            double ey = h.x * Math.abs(u0.y) + h.y * Math.abs(u1.y) + h.z * Math.abs(u2.y);
            double ez = h.x * Math.abs(u0.z) + h.y * Math.abs(u1.z) + h.z * Math.abs(u2.z);
            lx = Math.min(lx, c.x - ex); ly = Math.min(ly, c.y - ey); lz = Math.min(lz, c.z - ez);
            hx = Math.max(hx, c.x + ex); hy = Math.max(hy, c.y + ey); hz = Math.max(hz, c.z + ez);
        }
        double r = 0.05;
        if (terrain.gather(pos.x + lx - r, pos.y + ly - r, pos.z + lz - r, pos.x + hx + r, pos.y + hy + r, pos.z + hz + r) == 0) return 0;
        double deepest = 0;
        for (int b = 0; b < boxCentre.length; b++) {
            Vec3 c = pos.add(q.rotate(boxCentre[b]));
            Vec3 h = boxHalf[b];
            for (int k = 0; k < terrain.boxCount; k++) {
                if (terrain.overlap(c, u0, u1, u2, h.x, h.y, h.z, k, contactOut)) deepest = Math.max(deepest, contactOut.depth);
            }
        }
        return deepest;
    }

    /** How many terrain contacts the last step solved (kept for {@link #resolveTerrain}). */
    private int terrainCount;

    /**
     * The last step's terrain contacts solved again at the car's present velocity (after other cars pushed it), their
     * impulses accumulated on from that step: car-car and car-wall contacts solved together, a round at a time.
     */
    public void resolveTerrain(CarState s) {
        if (terrainCount == 0) return;
        Quat q = s.rotation();
        Vec3 vel = s.velocity(), ang = s.angularVelocity(), inertia = spec.inertia();
        double invM = 1 / spec.mass;
        for (int k = 0; k < terrainCount; k++) {
            Vec3 n = cN[k], r = cR[k];
            Vec3 vp = vel.add(ang.cross(r)), slide = vp.addScaled(n, M.neg(vp.dot(n)));
            double sl = slide.length();
            if (sl > 1e-9 && cJn[k] > 0) {
                Vec3 t = slide.scale(1 / sl);
                Vec3 want = cJt[k].addScaled(t, M.neg(sl) / effective(q, r, t, r));
                double mu = n.dot(q.rotate(Vec3.UP)) > 0.7 ? spec.floorFriction : spec.contactFriction;
                double len = want.length(), max = mu * cJn[k];
                if (len > max) want = want.scale(max / len);
                Vec3 dj = want.sub(cJt[k]);
                vel = vel.addScaled(dj, invM);
                ang = ang.add(q.rotate(q.unrotate(r.cross(dj)).div(inertia)));
                cJt[k] = want;
            }
            double vn = vel.add(ang.cross(r)).dot(n), old = cJn[k];
            cJn[k] = Math.max(0, old + (cTarget[k] - vn) / cEff[k]);
            Vec3 dj = n.scale(cJn[k] - old);
            vel = vel.addScaled(dj, invM);
            ang = ang.add(q.rotate(q.unrotate(r.cross(dj)).div(inertia)));
        }
        s.setVelocity(vel);
        s.setAngularVelocity(ang);
    }

    private double rimX, rimZ;
    private boolean rimFound;

    /** How far block k's top reaches up the car (along u1 from pos) inside an oriented box: the highest point of its four top edges in the box, in {@link #rimX}, {@link #rimZ}. */
    private double rimOver(int k, Vec3 c, Vec3 h, Vec3 u0, Vec3 u1, Vec3 u2, Vec3 pos) {
        int p6 = k * 6;
        double[] bx = terrain.boxes;
        double x0 = bx[p6], x1 = bx[p6 + 3], z0 = bx[p6 + 2], z1 = bx[p6 + 5], best = Double.NEGATIVE_INFINITY;
        rimFound = false;
        for (int e = 0; e < 4; e++) {
            boolean alongX = e < 2;
            Vec3 a = new Vec3(e == 3 ? x1 : x0, bx[p6 + 4], e == 1 ? z1 : z0).sub(c);
            double len = alongX ? x1 - x0 : z1 - z0, from = 0, to = len;
            for (int ax = 0; ax < 3; ax++) {
                Vec3 u = ax == 0 ? u0 : ax == 1 ? u1 : u2;
                double half = ax == 0 ? h.x : ax == 1 ? h.y : h.z, at = a.dot(u), d = alongX ? u.x : u.z;
                if (Math.abs(d) < 1e-12) {
                    if (Math.abs(at) > half) to = -1;
                    continue;
                }
                double t0 = (M.neg(half) - at) / d, t1 = (half - at) / d;
                from = Math.max(from, Math.min(t0, t1));
                to = Math.min(to, Math.max(t0, t1));
            }
            if (to <= from) continue;
            double slope = alongX ? u1.x : u1.z, t = slope > 0 ? to : slope < 0 ? from : (from + to) / 2;
            Vec3 p = a.add(alongX ? new Vec3(t, 0, 0) : new Vec3(0, 0, t)).add(c);
            double over = p.sub(pos).dot(u1);
            if (over <= best) continue;
            best = over;
            rimX = p.x;
            rimZ = p.z;
            rimFound = true;
        }
        return best;
    }

    /** How far block k's top edges are above an oriented box's underside, at the most: where the box's own edges cross the block's sides, in {@link #rimX}, {@link #rimZ}. */
    private double edgeUnder(int k, Vec3 c, Vec3 h, Vec3 u0, Vec3 u1, Vec3 u2) {
        int p6 = k * 6;
        double[] bx = terrain.boxes;
        double most = 0;
        for (int e = 0; e < 12; e++) {
            int axis = e >> 2, m = e & 1, o = e >> 1 & 1;
            Vec3 along = axis == 0 ? u0 : axis == 1 ? u1 : u2, p = axis == 0 ? u1 : u0, r = axis == 2 ? u1 : u2;
            double ha = axis == 0 ? h.x : axis == 1 ? h.y : h.z, hp = axis == 0 ? h.y : h.x, hr = axis == 2 ? h.y : h.z;
            Vec3 mid = c.addScaled(p, m == 0 ? M.neg(hp) : hp).addScaled(r, o == 0 ? M.neg(hr) : hr);
            for (int side = 0; side < 4; side++) {
                boolean x = side < 2;
                double d = x ? along.x : along.z;
                if (Math.abs(d) < 1e-9) continue;
                double t = (bx[p6 + (side == 0 ? 0 : side == 1 ? 3 : side == 2 ? 2 : 5)] - (x ? mid.x : mid.z)) / d;
                if (Math.abs(t) > ha) continue;
                Vec3 at = mid.addScaled(along, t);
                if (x ? at.z < bx[p6 + 2] || at.z > bx[p6 + 5] : at.x < bx[p6] || at.x > bx[p6 + 3]) continue;
                double under = bx[p6 + 4] - at.y;
                if (under <= most) continue;
                most = under;
                rimX = at.x;
                rimZ = at.z;
            }
        }
        return most;
    }

    private double openDepth;

    /** Gathers the blocks around the body boxes' and the tyres' world bounds at both ends of a move (the swept guard's poses lie between them). */
    private int gatherBody(Vec3 from, Vec3 to, Quat q, Vec3 u0, Vec3 u1, Vec3 u2) {
        double lx = Double.POSITIVE_INFINITY, ly = lx, lz = lx, hx = M.neg(lx), hy = M.neg(lx), hz = M.neg(lx);
        int nBody = boxCentre.length;
        for (int b = 0; b < nBody + n; b++) {
            // (the tyres stick out below the body: nose down in a trench they were in a wall that wasn't here until the
            // body came near it too, and then 0.2 deep at once)
            Vec3 c = q.rotate(b < nBody ? boxCentre[b] : wheelCentre[b - nBody]), h = b < nBody ? boxHalf[b] : wheelHalf[b - nBody];
            double ex = h.x * Math.abs(u0.x) + h.y * Math.abs(u1.x) + h.z * Math.abs(u2.x);
            double ey = h.x * Math.abs(u0.y) + h.y * Math.abs(u1.y) + h.z * Math.abs(u2.y);
            double ez = h.x * Math.abs(u0.z) + h.y * Math.abs(u1.z) + h.z * Math.abs(u2.z);
            lx = Math.min(lx, c.x - ex); ly = Math.min(ly, c.y - ey); lz = Math.min(lz, c.z - ez);
            hx = Math.max(hx, c.x + ex); hy = Math.max(hy, c.y + ey); hz = Math.max(hz, c.z + ez);
        }
        return terrain.gather(Math.min(from.x, to.x) + lx - GATHER, Math.min(from.y, to.y) + ly - GATHER, Math.min(from.z, to.z) + lz - GATHER,
                Math.max(from.x, to.x) + hx + GATHER, Math.max(from.y, to.y) + hy + GATHER, Math.max(from.z, to.z) + hz + GATHER);
    }

    /** Further than this out of a block (openWay) is no way out for a car that only touches it. */
    private static final double FAR_OUT = 0.35;

    /** How far around the body blocks are gathered. */
    private static final double GATHER = 0.05;

    /**
     * The way out of gathered block k for an oriented box (centre c, half extents h, axes u) whose push by least
     * depth goes into another block: the face of k that opens onto air with the least depth by the box's extent along
     * it (its top too when top is true), its depth in {@link #openDepth}; null when every face is covered.
     */
    private Vec3 openWay(int k, Vec3 c, Vec3 h, Vec3 u0, Vec3 u1, Vec3 u2, boolean top) {
        int p6 = k * 6;
        double[] bx = terrain.boxes;
        double ex = h.x * Math.abs(u0.x) + h.y * Math.abs(u1.x) + h.z * Math.abs(u2.x);
        double ey = h.x * Math.abs(u0.y) + h.y * Math.abs(u1.y) + h.z * Math.abs(u2.y);
        double ez = h.x * Math.abs(u0.z) + h.y * Math.abs(u1.z) + h.z * Math.abs(u2.z);
        double px = clamp(contactOut.px, bx[p6] + 0.01, bx[p6 + 3] - 0.01);
        double py = clamp(contactOut.py, bx[p6 + 1] + 0.01, bx[p6 + 4] - 0.01);
        double pz = clamp(contactOut.pz, bx[p6 + 2] + 0.01, bx[p6 + 5] - 0.01);
        double best = Double.POSITIVE_INFINITY;
        Vec3 way = null;
        for (int f = 0; f < (top ? 6 : 5); f++) {
            double d, ox = px, oy = py, oz = pz;
            Vec3 dir;
            if (f == 0) { d = bx[p6 + 3] - (c.x - ex); ox = bx[p6 + 3] + 0.01; dir = Vec3.LEFT; }
            else if (f == 1) { d = c.x + ex - bx[p6]; ox = bx[p6] - 0.01; dir = Vec3.RIGHT; }
            else if (f == 2) { d = bx[p6 + 5] - (c.z - ez); oz = bx[p6 + 5] + 0.01; dir = Vec3.FORWARD; }
            else if (f == 3) { d = c.z + ez - bx[p6 + 2]; oz = bx[p6 + 2] - 0.01; dir = Vec3.FORWARD.scale(-1); }
            else if (f == 4) { d = c.y + ey - bx[p6 + 1]; oy = bx[p6 + 1] - 0.01; dir = Vec3.UP.scale(-1); }
            else { d = bx[p6 + 4] - (c.y - ey); oy = bx[p6 + 4] + 0.01; dir = Vec3.UP; }
            if (d <= 0 || d >= best || terrain.solidCell(ox, oy, oz)) continue;
            // only grazed, and that face is on the far side of the block, the box's middle on this one: no way out but right
            // through it. In the corner of a barrier with a step in it the block behind the corner is met by a hair, its
            // one open face is the barrier's back, and cars were set down 3.4 blocks to the side, behind it
            if (d > FAR_OUT && contactOut.depth <= FAR_OUT && (f == 0 ? c.x < bx[p6] : f == 1 ? c.x > bx[p6 + 3] : f == 2 ? c.z < bx[p6 + 2]
                    : f == 3 ? c.z > bx[p6 + 5] : f == 4 ? c.y > bx[p6 + 4] : c.y < bx[p6 + 1])) continue;
            best = d;
            way = dir;
        }
        openDepth = best;
        return way;
    }

    private boolean touches(Vec3 pos, Quat q, Vec3 u0, Vec3 u1, Vec3 u2, double ground) {
        for (int b = 0; b < boxCentre.length; b++) {
            Vec3 c = pos.add(q.rotate(boxCentre[b]));
            Vec3 h = boxHalf[b];
            for (int k = 0; k < terrain.boxCount; k++) {
                if (!terrain.overlap(c, u0, u1, u2, h.x, h.y, h.z, k, contactOut) || contactOut.depth <= 0.01) continue;
                double over = new Vec3(contactOut.px, terrain.boxes[k * 6 + 4], contactOut.pz).sub(pos).dot(u1);
                if (!stepHigh(over, ground, u1)) return true;            // a step-high block is ridden over
            }
        }
        return false;
    }

    /**
     * A block whose top is at most a slab (0.52) above the wheels' ground, met by a car pitched less than 32° (slab
     * roads are 26.6°): the wheels mount it and the body only collides with it above the skid height. Steeper (a 45°
     * stair flight) the body collides with everything: road cars ground out on stairs (owner: keep it real).
     */
    private static boolean stepHigh(double over, double ground, Vec3 up) {
        return over - ground <= 0.52 && up.y > 0.85;
    }

    /** The wheels' ground plane in the car frame (where the tyres stand now). */
    private double groundLine(CarState s) {
        double ground = 0;
        for (int i = 0; i < n; i++) {
            CarSpec.Wheel w = spec.wheels[i];
            ground += w.y - (w.restLength + w.radius) + s.compression[i];
        }
        return ground / n;
    }

    /**
     * Against a step-high block (top at most 0.52 above the wheels' ground) a body box collides only above the skid
     * height: the wheels mount the step and a low car straddling a slab edge doesn't sit on it (docs/CARS-PLAN.md).
     */
    private double skidBottom(int b, double ground) {
        return Math.max(boxCentre[b].y - boxHalf[b].y, ground + spec.skidHeight);
    }

    /** Deepest overlap of the body with the blocks (validator: a claimed state inside a wall). */
    public double maxPenetration(CarState s, World world) {
        terrain.use(world);
        Quat q = s.rotation();
        Vec3 pos = s.position();
        Vec3 u0 = q.rotate(Vec3.LEFT), u1 = q.rotate(Vec3.UP), u2 = q.rotate(Vec3.FORWARD);
        double rr = bodyRadius + 0.05;
        terrain.gather(pos.x - rr, pos.y - rr, pos.z - rr, pos.x + rr, pos.y + rr, pos.z + rr);
        double worst = 0, ground = groundLine(s);
        for (int b = 0; b < boxCentre.length; b++) {
            Vec3 c = pos.add(q.rotate(boxCentre[b]));
            Vec3 h = boxHalf[b];
            for (int k = 0; k < terrain.boxCount; k++) {
                if (!terrain.overlap(c, u0, u1, u2, h.x, h.y, h.z, k, contactOut)) continue;
                double over = new Vec3(contactOut.px, terrain.boxes[k * 6 + 4], contactOut.pz).sub(pos).dot(u1);
                double depth = contactOut.depth;
                if (stepHigh(over, ground, u1)) depth = Math.min(depth, Math.max(0, over - skidBottom(b, ground)));
                worst = Math.max(worst, depth);
            }
        }
        return worst;
    }

    static double clamp(double v, double lo, double hi) { return v < lo ? lo : v > hi ? hi : v; }
}
