package fun.cuzzilla.smp.cars.physics;

/**
 * The car simulation: a rigid body on four raycast wheels with spring-damper suspension, a combined-slip tyre model,
 * an engine with an automatic gearbox, brakes with ABS, a handbrake, a speed governor (roads allow more), fuel, tyre
 * wear and body collisions with the block world.
 *
 * <p>Deterministic: {@link #tick} advances one game tick (1/20 s) in {@link #SUBSTEPS} fixed substeps, using only
 * IEEE-exact arithmetic (+ - * / sqrt, no trigonometry or exp), so the driver's client (TeaVM) and the server (HotSpot)
 * reach bit-identical states from the same state, inputs and world (docs/CARS-PLAN.md § Determinism).
 *
 * <p>Written from the textbook models (raycast vehicle, slip ratio / slip angle tyre, friction ellipse); Kuruma (GPL-3)
 * and Automobility (MIT) were read only as references, no code taken.
 *
 * <p>Not thread-safe (scratch objects): one instance per thread. Cheap: per car per tick 6 × (20 short rays + 15
 * point queries).
 */
public final class CarSim {
    public static final int TICK_HZ = 20, SUBSTEPS = 6;
    public static final double TICK = 1.0 / TICK_HZ, DT = 1.0 / (TICK_HZ * SUBSTEPS);
    private static final double RAD_TO_RPM = 60 / 6.283185307179586;

    private final CarSpec spec;
    private final Surfaces surfaces;
    private final Vec3[] bodyPoints;
    private final double wheelbase;
    private final World.Hit hit = new World.Hit();
    private final World.Box box = new World.Box();

    // per-substep scratch, per wheel
    private final boolean[] contact = new boolean[4];
    private final double[] dist = new double[4], load = new double[4], wheelTorque = new double[4], brakeTorque = new double[4];
    private final Vec3[] normal = new Vec3[4], mountW = new Vec3[4];
    private final int[] surf = new int[4];

    public CarSim(CarSpec spec, Surfaces surfaces) {
        spec.validate();
        this.spec = spec;
        this.surfaces = surfaces;
        this.bodyPoints = bodyPoints(spec.bodyMin, spec.bodyMax, spec.bumperLift);
        this.wheelbase = spec.mounts[CarSpec.FL].z - spec.mounts[CarSpec.RL].z;
    }

    public CarSpec spec() { return spec; }

    public Surfaces surfaces() { return surfaces; }

    /**
     * Where the body touches the world: corners (the bumpers' lower edge raised by `lift`: a car's nose and tail angle
     * up), bumper middles, the sills under the doors, the sides and the roof.
     */
    static Vec3[] bodyPoints(Vec3 a, Vec3 b, double lift) {
        double mx = (a.x + b.x) / 2, my = (a.y + b.y) / 2, mz = (a.z + b.z) / 2, ly = a.y + lift;
        return new Vec3[]{
                new Vec3(a.x, ly, a.z), new Vec3(b.x, ly, a.z), new Vec3(a.x, b.y, a.z), new Vec3(b.x, b.y, a.z),
                new Vec3(a.x, ly, b.z), new Vec3(b.x, ly, b.z), new Vec3(a.x, b.y, b.z), new Vec3(b.x, b.y, b.z),
                new Vec3(mx, ly, b.z), new Vec3(mx, my, b.z), new Vec3(mx, ly, a.z), new Vec3(mx, my, a.z),
                new Vec3(a.x, a.y, mz), new Vec3(b.x, a.y, mz), new Vec3(a.x, my, mz), new Vec3(b.x, my, mz),
                new Vec3(mx, b.y, mz)};
    }

    /** Advances one game tick. */
    public void tick(CarState s, CarInput in, World world) {
        s.impact = 0;
        for (int k = 0; k < SUBSTEPS; k++) substep(s, in, world);
        s.ticks++;
    }

    // ------------------------------------------------------------------------------------------------- the step
    private void substep(CarState s, CarInput in, World world) {
        Quat q = s.rotation();
        Vec3 pos = s.position(), vel = s.velocity(), ang = s.angularVelocity();
        Vec3 up = q.rotate(Vec3.UP), fwd = q.rotate(Vec3.FORWARD), down = up.scale(-1);
        double fwdSpeed = vel.dot(fwd), speed = vel.length();
        double m = spec.mass, g = spec.gravity, R = spec.wheelRadius, Iw = spec.wheelInertia;

        // --- controls: automatic gearbox; in reverse the brake pedal drives and the throttle brakes
        double thr = in.throttle01(), brk = in.brake01();
        gearbox(s, thr, brk, fwdSpeed);
        double drive = s.gear < 0 ? brk : thr, brake = s.gear < 0 ? thr : brk;
        boolean hand = in.handbrake || (in.idle() && speed < 0.5);   // a stopped car nobody drives parks itself

        // --- steering (speed-sensitive lock, rate-limited)
        double tmax = spec.maxSteerTan * spec.steerSpeedRef / (spec.steerSpeedRef + Math.abs(fwdSpeed));
        double ds = spec.steerRate * DT;
        s.steer += clamp(in.steer11() * tmax - s.steer, -ds, ds);

        // --- pass 1: suspension rays (with the step-climb probe)
        double L = spec.restLength + R;
        double speedFactor = 0;
        int grounded = 0;
        for (int i = 0; i < 4; i++) {
            mountW[i] = pos.add(q.rotate(spec.mounts[i]));
            contact[i] = probe(world, mountW[i], down, up, fwd, L, i);
            if (contact[i]) {
                grounded++;
                speedFactor += surfaces.get(surf[i]).topSpeedFactor;
            }
        }
        speedFactor = grounded > 0 ? speedFactor / grounded : 1;

        // --- pass 2: spring + damper → wheel loads
        for (int i = 0; i < 4; i++) {
            if (!contact[i]) {
                load[i] = 0;
                s.compression[i] = 0;
                continue;
            }
            double comp = L - dist[i];
            double fs = spec.springRate * comp + spec.damperRate * (comp - s.compression[i]) / DT;
            if (comp > spec.maxCompression) fs += spec.bumpStopRate * (comp - spec.maxCompression);
            load[i] = Math.max(0, fs);
            s.compression[i] = comp;
        }

        antiRoll(0, 1, spec.antiRollFront, s);
        antiRoll(2, 3, spec.antiRollRear, s);

        // --- drivetrain: governor, engine, fuel, torque split, brakes
        double vcap = s.gear < 0 ? spec.reverseTopSpeed : spec.topSpeed * speedFactor;
        double over = Math.abs(fwdSpeed) - (vcap - spec.governorBand);
        if (over > 0) drive *= Math.max(0, 1 - over / spec.governorBand);
        drivetrain(s, drive, in.idle() && speed < 0.5);
        for (int i = 0; i < 4; i++) {
            brakeTorque[i] = brake * (spec.front(i) ? spec.brakeFrontNm : spec.brakeRearNm)
                    + (hand && !spec.front(i) ? spec.handbrakeNm : 0);
        }

        // --- pass 3: tyres
        Vec3 force = new Vec3(0, -m * g, 0), torque = Vec3.ZERO;
        double nominal = m * g / 4, totalLoad = 0;
        for (int i = 0; i < 4; i++) totalLoad += load[i];
        for (int i = 0; i < 4; i++) {
            boolean handWheel = hand && !spec.front(i);
            if (!contact[i] || load[i] <= 0) {
                double w = brakeSpin(s.spin[i] + wheelTorque[i] * DT / Iw, brakeTorque[i], 0, false);
                s.spin[i] = w * (1 - 0.5 * DT);                      // bearings
                s.grounded[i] = contact[i];
                s.slip[i] = 0;
                continue;
            }
            double N = load[i];
            Vec3 n = normal[i];
            double tw = spec.front(i) ? ackermann(s.steer, -spec.mounts[i].x) : 0;
            Vec3 wf = q.rotate(new Vec3(-tw, 0, 1).normalize());       // steering right turns the wheel toward -x
            Vec3 f = wf.addScaled(n, -wf.dot(n)).normalize();
            Vec3 sd = n.cross(f);                                         // the wheel's left, along the ground
            Vec3 cp = mountW[i].addScaled(down, dist[i]);
            Vec3 r = cp.sub(pos);
            Vec3 vp = vel.add(ang.cross(r));
            double vlong = vp.dot(f), vlat = vp.dot(sd);
            Surfaces.Surface surface = surfaces.get(surf[i]);
            double mu = spec.mu * surface.grip * (1 - spec.wearGripLoss * s.wear[i]);
            double D = Math.max(Math.abs(vlong), spec.lowSpeed);

            // wheel spin: implicit in the tyre's linear region (stable at any load), then the brake
            double w0 = s.spin[i], Td = wheelTorque[i];
            double kx = 2 * mu * N / (spec.kappaPeak * D);
            double wLin = (Iw * w0 / DT + Td + kx * R * vlong) / (Iw / DT + kx * R * R);
            double wB = brakeSpin(wLin, brakeTorque[i], vlong, spec.abs && !handWheel);

            // combined slip on the friction ellipse
            double sx = (wB * R - vlong) / D / spec.kappaPeak, sy = vlat / D / spec.alphaPeak;
            double rho = Math.sqrt(sx * sx + sy * sy);
            double F = mu * N * curve(rho, spec.slideRatio);
            double fx = rho > 1e-9 ? F * sx / rho : 0, fy = rho > 1e-9 ? -F * sy / rho : 0;
            double wNew = rho > 1 ? brakeSpin(w0 + (Td - fx * R) * DT / Iw, brakeTorque[i], vlong, spec.abs && !handWheel) : wB;

            // never push the contact past zero slip within one substep (no jitter at low speed, holds on slopes)
            // (the force that would bring the slip exactly to zero, given the drive and brake torque on the wheel)
            double mEff = m * N / totalLoad;                 // this wheel's share of the car's mass
            double wFree = brakeSpin(w0 + Td * DT / Iw, brakeTorque[i], vlong, false);
            double fxMax = Math.abs(wFree * R - vlong) / (DT * (1 / mEff + R * R / Iw));
            fx = clamp(fx, -fxMax, fxMax);
            fy = clamp(fy, -Math.abs(vlat) * mEff / DT, Math.abs(vlat) * mEff / DT);
            // static friction at a standstill: cancel this wheel's share of the motion and of gravity's pull (≤ μN);
            // longitudinally only while the brake/handbrake holds the wheel (a free wheel rolls, as it should)
            double b = clamp(1 - Math.sqrt(vlong * vlong + vlat * vlat) / spec.lowSpeed, 0, 1);
            if (b > 0) {
                double hold = mu * N;
                fy = b * clamp(-(vlat / DT - g * sd.y) * mEff, -hold, hold) + (1 - b) * fy;
                if (brakeTorque[i] > 0 && wFree == 0) {
                    fx = b * clamp(-(vlong / DT - g * f.y) * mEff, -hold, hold) + (1 - b) * fx;
                    wNew = 0;
                }
            }
            double frr = Math.min(surface.rolling * N, Math.abs(vlong) * mEff / DT) * Math.signum(vlong);

            Vec3 fn = n.scale(N), fh = f.scale(fx - frr).addScaled(sd, fy);
            force = force.add(fn).add(fh);
            torque = torque.add(r.cross(fn)).add(r.addScaled(n, spec.rollCenterHeight).cross(fh));
            s.spin[i] = wNew;
            double slipSpeed = Math.sqrt((wNew * R - vlong) * (wNew * R - vlong) + vlat * vlat);
            s.grounded[i] = true;
            s.slip[i] = slipSpeed;
            s.wear[i] = Math.min(1, s.wear[i]
                    + (spec.wearPerMeter * Math.abs(vlong) + spec.wearPerSlipMeter * slipSpeed) * (N / nominal) * DT);
        }

        // --- air, downhill overspeed, damping
        force = force.addScaled(vel, -spec.drag * speed);
        double allowed = vcap * 1.08;
        if (grounded > 0 && speed > allowed) force = force.addScaled(vel, -spec.overspeedDrag * (speed - allowed) / speed);
        torque = torque.addScaled(ang, -spec.angularDamping);

        // --- integrate (semi-implicit Euler)
        vel = vel.addScaled(force, DT / m);
        Vec3 alpha = q.rotate(q.unrotate(torque).div(spec.inertia));
        ang = ang.addScaled(alpha, DT);
        double angLen = ang.length();
        if (angLen > spec.maxAngularSpeed) ang = ang.scale(spec.maxAngularSpeed / angLen);
        pos = pos.addScaled(vel, DT);
        q = q.integrate(ang, DT);
        s.setPosition(pos);
        s.setRotation(q);
        s.setVelocity(vel);
        s.setAngularVelocity(ang);

        collide(s, world);
    }

    /**
     * The wheel's ground: its own ray, plus a step probe ahead and behind. A low horizontal ray finds a step's face
     * within climbReach; a ray down from above finds its height H (up to climbMax). The wheel then rides a constant
     * ramp onto it, lifted by H - d·climbMax/climbReach at distance d from the face (~24°), so Minecraft's 1-block
     * terrain is drivable and the car's belly clears the edge. Going down a step the backward probe gives the same ramp.
     */
    private boolean probe(World world, Vec3 mount, Vec3 down, Vec3 up, Vec3 fwd, double L, int i) {
        double level = Double.NEGATIVE_INFINITY;      // ground height along `up`, relative to the mount
        Vec3 n = Vec3.UP;
        int sid = 0;
        if (world.raycast(mount.x, mount.y, mount.z, down.x, down.y, down.z, L, hit)) {
            level = -hit.distance;
            n = new Vec3(hit.nx, hit.ny, hit.nz);
            sid = hit.surface;
        }
        double base = level == Double.NEGATIVE_INFINITY ? -L : level;
        double reach = spec.climbReach, cmax = spec.climbMax, slope = cmax / reach;
        Vec3 ground = mount.addScaled(up, base + 0.05);          // just above the ground the wheel stands on
        for (int k = 0; k < 2; k++) {
            Vec3 dir = k == 0 ? fwd : fwd.scale(-1);
            if (!world.raycast(ground.x, ground.y, ground.z, dir.x, dir.y, dir.z, reach, hit) || hit.distance <= 0) continue;
            if (hit.nx * dir.x + hit.ny * dir.y + hit.nz * dir.z > -0.7) continue;     // not a face turned toward us
            double d = hit.distance;
            Vec3 top = ground.addScaled(dir, d + 0.05).addScaled(up, cmax);
            if (!world.raycast(top.x, top.y, top.z, down.x, down.y, down.z, cmax + 0.05, hit) || hit.distance <= 0) continue;
            if (hit.ny < 0.7) continue;
            double h = cmax + 0.05 - hit.distance;                 // the step's height above this wheel's ground
            if (h < 0.02 || h > cmax) continue;
            double ramped = base + h - d * slope;
            if (ramped > level) {
                level = ramped;
                n = Vec3.UP;
                sid = hit.surface;
            }
        }
        if (level == Double.NEGATIVE_INFINITY || -level > L) return false;
        dist[i] = Math.max(0, -level);
        normal[i] = n;
        surf[i] = sid;
        return true;
    }

    /** An anti-roll bar moves load from the less to the more compressed wheel of an axle. */
    private void antiRoll(int l, int r, double rate, CarState s) {
        if (!contact[l] && !contact[r]) return;
        double t = rate * (s.compression[l] - s.compression[r]);
        if (contact[l]) load[l] = Math.max(0, load[l] + t);
        if (contact[r]) load[r] = Math.max(0, load[r] - t);
    }

    /**
     * tan of one front wheel's angle for the car's steer tan, right positive (Ackermann: the inner wheel turns more).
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

    /** Brake torque on a spinning wheel (never reverses it); ABS holds the wheel at the peak braking slip. */
    private double brakeSpin(double w, double tb, double vlong, boolean abs) {
        if (tb <= 0) return w;
        double d = tb * DT / spec.wheelInertia;
        double out = Math.abs(w) <= d ? 0 : w - Math.signum(w) * d;
        if (abs && Math.abs(vlong) > 1) {
            double floor = vlong * (1 - spec.kappaPeak) / spec.wheelRadius;
            if (vlong > 0 && out < floor) out = Math.max(Math.min(w, floor), out);
            else if (vlong < 0 && out > floor) out = Math.min(Math.max(w, floor), out);
        }
        return out;
    }

    // ------------------------------------------------------------------------------------------------- drivetrain
    private void gearbox(CarState s, double thr, double brk, double fwdSpeed) {
        s.shiftTimer = Math.max(0, s.shiftTimer - DT);
        if (s.gear == 0) s.gear = 1;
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
            if (s.rpm > spec.shiftUpRpm && s.gear < spec.forwardGears() && thr > 0.05) {
                s.gear++;
                s.shiftTimer = spec.shiftTime;
            } else if (s.rpm < spec.shiftDownRpm && s.gear > 1) {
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
    }

    /** Engine rpm, torque, fuel, and the drive torque per wheel (front/rear split, limited-slip per axle). */
    private void drivetrain(CarState s, double drive, boolean parked) {
        double ratio = s.gear > 0 ? spec.gears[s.gear - 1] : s.gear < 0 ? -spec.reverseRatio : 0;
        double total = ratio * spec.finalDrive;
        double fd = spec.frontDrive;
        double avgSpin = fd <= 0 ? (s.spin[2] + s.spin[3]) / 2 : fd >= 1 ? (s.spin[0] + s.spin[1]) / 2
                : (s.spin[0] + s.spin[1] + s.spin[2] + s.spin[3]) / 4;
        double engineRad = Math.abs(avgSpin * total);
        double rpm = Math.max(spec.idleRpm, engineRad * RAD_TO_RPM);
        s.rpm = rpm;
        double te = 0;
        boolean running = s.fuel > 0;
        if (running && s.gear != 0 && s.shiftTimer <= 0) {
            if (drive >= 0.02) te = rpm >= spec.redlineRpm ? 0 : spec.torqueAt(rpm) * drive;
            else te = -spec.engineBrakeNm * clamp((rpm - spec.idleRpm) / (spec.redlineRpm - spec.idleRpm), 0, 1);
        }
        if (running && !parked) {
            double work = Math.max(0, te) * rpm / RAD_TO_RPM / 1000 * DT;      // kJ this substep
            s.fuel = Math.max(0, s.fuel - spec.fuelIdle * DT - spec.fuelPerKj * work);
        }
        double wheelTotal = te * total * spec.efficiency;
        double front = wheelTotal * fd / 2, rear = wheelTotal * (1 - fd) / 2;
        wheelTorque[0] = wheelTorque[1] = front;
        wheelTorque[2] = wheelTorque[3] = rear;
        if (fd > 0) lsd(s, 0, 1);
        if (fd < 1) lsd(s, 2, 3);
    }

    private void lsd(CarState s, int l, int r) {
        double t = spec.lsd * (s.spin[l] - s.spin[r]);
        wheelTorque[l] -= t;
        wheelTorque[r] += t;
    }

    // ------------------------------------------------------------------------------------------------- collisions
    private void collide(CarState s, World world) {
        double invM = 1 / spec.mass, impulse = 0;
        for (int iter = 0; iter < 2; iter++) {
            for (Vec3 pl : bodyPoints) {
                Quat q = s.rotation();
                Vec3 r = q.rotate(pl);
                Vec3 pos = s.position();
                Vec3 p = pos.add(r);
                if (!world.solidBox(p.x, p.y, p.z, box)) continue;
                Vec3 n = pushOut(world, p);
                double pen = penetration(p, n);
                s.setPosition(pos.addScaled(n, pen + 1e-4));
                Vec3 vel = s.velocity(), ang = s.angularVelocity();
                double vn = vel.add(ang.cross(r)).dot(n);
                if (vn >= 0) continue;
                Vec3 iw = invInertiaWorld(q, r.cross(n));
                double j = -(1 + spec.restitution) * vn / (invM + n.dot(iw.cross(r)));
                vel = vel.addScaled(n, j * invM);
                ang = ang.addScaled(iw, j);
                Vec3 vp = vel.add(ang.cross(r));
                Vec3 vt = vp.addScaled(n, -vp.dot(n));
                double vtl = vt.length();
                if (vtl > 1e-6) {
                    Vec3 t = vt.scale(1 / vtl);
                    Vec3 iwt = invInertiaWorld(q, r.cross(t));
                    double jt = Math.min(vtl / (invM + t.dot(iwt.cross(r))), spec.contactFriction * j);
                    vel = vel.addScaled(t, -jt * invM);
                    ang = ang.addScaled(iwt, -jt);
                }
                s.setVelocity(vel);
                s.setAngularVelocity(ang);
                impulse += j;
            }
        }
        if (impulse > s.impact) s.impact = impulse;           // the hardest substep of the tick
    }

    /** The way out of the block {@link #box} holds for point p: up for a kerb, else the shortest way to open air. */
    private Vec3 pushOut(World world, Vec3 p) {
        double bx0 = box.minX, by0 = box.minY, bz0 = box.minZ, bx1 = box.maxX, by1 = box.maxY, bz1 = box.maxZ;
        double upPen = by1 - p.y;
        if (upPen <= spec.stepUp && !world.solidBox(p.x, by1 + 1e-3, p.z, box)) return Vec3.UP;
        Vec3[] dirs = {Vec3.UP, new Vec3(0, -1, 0), new Vec3(1, 0, 0), new Vec3(-1, 0, 0), new Vec3(0, 0, 1), new Vec3(0, 0, -1)};
        double[] pens = {by1 - p.y, p.y - by0, bx1 - p.x, p.x - bx0, bz1 - p.z, p.z - bz0};
        int best = -1;
        for (int k = 0; k < 6; k++) {
            Vec3 out = p.addScaled(dirs[k], pens[k] + 1e-3);
            if (world.solidBox(out.x, out.y, out.z, box)) continue;
            if (best < 0 || pens[k] < pens[best]) best = k;
        }
        box.set(bx0, by0, bz0, bx1, by1, bz1);
        return best < 0 ? Vec3.UP : dirs[best];
    }

    private double penetration(Vec3 p, Vec3 n) {
        if (n.y > 0.5) return box.maxY - p.y;
        if (n.y < -0.5) return p.y - box.minY;
        if (n.x > 0.5) return box.maxX - p.x;
        if (n.x < -0.5) return p.x - box.minX;
        if (n.z > 0.5) return box.maxZ - p.z;
        return p.z - box.minZ;
    }

    private Vec3 invInertiaWorld(Quat q, Vec3 v) { return q.rotate(q.unrotate(v).div(spec.inertia)); }

    /**
     * Deepest body penetration into solid blocks that isn't a climbable kerb (validator: a claimed state inside a wall).
     */
    public double maxPenetration(CarState s, World world) {
        Quat q = s.rotation();
        Vec3 pos = s.position();
        double worst = 0;
        for (Vec3 pl : bodyPoints) {
            Vec3 p = pos.add(q.rotate(pl));
            if (!world.solidBox(p.x, p.y, p.z, box)) continue;
            double upPen = box.maxY - p.y;
            if (upPen <= spec.stepUp) continue;
            double pen = Math.min(Math.min(p.x - box.minX, box.maxX - p.x), Math.min(p.z - box.minZ, box.maxZ - p.z));
            pen = Math.min(pen, Math.min(upPen, p.y - box.minY));
            if (pen > worst) worst = pen;
        }
        return worst;
    }

    static double clamp(double v, double lo, double hi) { return v < lo ? lo : v > hi ? hi : v; }
}
