package fun.cuzzilla.smp.cars.physics;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

/** Cornering, rollover only from real causes, drifting, worn tyres, rest and crawl, the truck. */
class HandlingTest {
    static final int[] SURFACES = {Surfaces.ROAD, Surfaces.GRASS, Surfaces.SAND, Surfaces.ICE, Surfaces.GRAVEL};

    @Test
    void noFlipOnFlatGroundWhateverTheDriverDoes() {
        for (CarSpec spec : new CarSpec[]{CarSpec.tier(1), CarSpec.tier(2), CarSpec.tier(3), Rig.truck()}) {
            for (int surface : SURFACES) {
                for (double v = 6; v <= spec.topSpeed; v += 6) {
                    for (int manoeuvre = 0; manoeuvre < 4; manoeuvre++) {
                        Rig r = new Rig(spec, new GridWorld(surface), new Vec3(0.5, 0, 0.5), 0);
                        final double target = v;
                        r.until(600, t -> Rig.throttle(1), s -> s.speed() >= target - 0.5);
                        r.reset();
                        final int m = manoeuvre;
                        r.run(80, t -> switch (m) {
                            case 0 -> CarInput.of(0.6, 0, 1, false);                         // full lock, on power
                            case 1 -> t < 20 ? CarInput.of(0.6, 0, 1, false) : CarInput.of(0, 0, 1, false); // lift-off
                            case 2 -> t < 20 ? CarInput.of(0.6, 0, 1, false) : CarInput.of(0, 1, 1, false); // brake mid-corner
                            default -> CarInput.of(0.5, 0, t < 30 ? 1 : -1, t < 15);         // handbrake flick
                        });
                        String what = spec.id + " surface " + surface + " at " + v + " manoeuvre " + m;
                        assertTrue(r.minUp > 0.75, what + ": rolled to up " + r.minUp);
                        assertFalse(r.nan, what);
                        r.run(60, CarInput.NONE);
                        boolean all = true;
                        for (int i = 0; i < r.s.wheels; i++) all &= r.s.grounded[i];
                        assertTrue(all, what + ": all wheels back on the ground");
                    }
                }
            }
        }
    }

    @Test
    void rollsOverOnASteepSideSlopeButNotOnAGentleOne() {
        // (the test world is 1-block-wide terraces, not a plane: only the clear cases are asserted)
        assertTrue(parkedAcross(15) > Math.cos(Math.toRadians(15)) - 0.1, "15° stays upright");
        assertTrue(parkedAcross(25) > Math.cos(Math.toRadians(25)) - 0.1, "25° stays upright");
        assertTrue(parkedAcross(65) < 0.3, "across a 65° slope it tips over");
    }

    /** Parked across a smooth slope (a test world plane, not blocks), its min up after 4 s. */
    static double parkedAcross(double deg) {
        double tan = Math.tan(Math.toRadians(deg));
        World plane = new World() {
            public int shape(int x, int y, int z, double[] out) {
                // the slope rises toward +x: cells whose floor is below the plane are solid, stepped at 1/8 block
                double top = (x + 0.5) * tan;
                if (y + 1 <= top) { System.arraycopy(Shapes.FULL, 0, out, 0, 6); return 1; }
                if (y >= top) return 0;
                double h = Math.floor((top - y) * 8) / 8;
                if (h <= 0) return 0;
                out[0] = 0; out[1] = 0; out[2] = 0; out[3] = 1; out[4] = h; out[5] = 1;
                return 1;
            }
            public int surface(int x, int y, int z) { return Surfaces.ROAD; }
            public int fluid(int x, int y, int z) { return World.FLUID_NONE; }
            public double fluidHeight(int x, int y, int z) { return 0; }
        };
        CarSpec spec = CarSpec.sedan();
        Rig r = new Rig(spec, plane, new Vec3(0.5, 0, 0.5), 0);
        Quat q = Quat.axisAngle(new Vec3(0, 0, 1), Math.toRadians(deg)).mul(r.s.rotation());
        r.s.setRotation(q);
        Vec3 ground = new Vec3(0.5, 0.5 * tan + 0.02, 0.5);           // the model origin on the slope
        r.s.setPosition(ground.add(q.rotate(spec.comOffset())));
        r.run(80, CarInput.NONE);
        return r.minUp;
    }

    @Test
    void steadyCorneringPullsAboutOneGAndUndersteersAtTheLimit() {
        Rig r = Rig.flat(Surfaces.ROAD);
        r.until(400, t -> Rig.throttle(1), s -> s.speed() >= 15);
        r.run(120, t -> CarInput.of(r.fwdSpeed() < 15 ? 0.6 : 0.2, 0, 0.5, false));
        double v = r.s.speed(), w = Math.abs(r.s.wy), lat = v * w;
        assertTrue(lat > 0.7 * r.spec.gravity && lat < 1.3 * r.spec.gravity, "lateral " + lat + " b/s² (g " + r.spec.gravity + ")");
        // more lock at the limit doesn't tighten the turn much: understeer
        Rig more = Rig.flat(Surfaces.ROAD);
        more.until(400, t -> Rig.throttle(1), s -> s.speed() >= 15);
        more.run(120, t -> CarInput.of(more.fwdSpeed() < 15 ? 0.6 : 0.2, 0, 1, false));
        assertTrue(Math.abs(more.s.wy) < w * 1.6, "understeer: yaw rate " + w + " → " + more.s.wy);
    }

    @Test
    void aHandbrakeTurnStartsADriftThatCountersteeringHolds() {
        // rear-drive sedan with traction control off (as the sports/muscle cars): handbrake entry, then a scripted
        // driver countersteers and modulates throttle to hold a slip angle of 20-40° for 3 s
        CarSpec spec = CarSpec.sedan();
        spec.tcsSlip = 0;
        Rig r = new Rig(spec, new GridWorld(Surfaces.ROAD), new Vec3(0.5, 0, 0.5), 0);
        r.until(400, t -> Rig.throttle(1), s -> s.speed() >= 16);
        r.run(6, CarInput.of(0.3, 0, 0.7, true));
        int held = 0, best = 0;
        for (int t = 0; t < 140; t++) {
            double a = r.driftAngle();
            // sign of the slide: the velocity's side relative to the nose
            Vec3 f = r.fwd(), v = r.s.velocity();
            double side = f.x * v.z - f.z * v.x;
            // countersteer ∝ angle past 10°; throttle on the angle, firmly (below 30° more power, above lift fully):
            // the earlier driver (from 5°, half this throttle gain, never fully off) let the slide die or spin out
            // within 0.4 s on either core; this one settles at 29° for the whole window (6 of 162 drivers tried hold
            // over 2 s, CARS-PLAN § Physics "Drift")
            double steer = Math.signum(side) * Math.max(0, Math.min(1, (a - 10) / 35));
            double thr = Math.max(0, Math.min(1, 0.5 + (30 - a) / 8));
            r.run(1, CarInput.of(thr, 0, steer, false));
            if (a >= 20 && a <= 40) best = Math.max(best, ++held); else held = 0;
        }
        assertTrue(best >= 40, "held 20-40° for " + best / 20.0 + " s");
        assertTrue(r.minUp > 0.8);
    }

    @Test
    void wornTyresSlideMore() {
        double fresh = cornerGrip(0), worn = cornerGrip(0.95);
        assertTrue(worn < fresh * 0.85, "lateral grip fresh " + fresh + " worn " + worn);
        assertEquals(cornerGrip(0.5), fresh, fresh * 0.03, "full grip until 60 % wear");
    }

    static double cornerGrip(double wear) {
        Rig r = Rig.flat(Surfaces.ROAD);
        java.util.Arrays.fill(r.s.wear, wear);
        r.until(400, t -> Rig.throttle(1), s -> s.speed() >= 15);
        r.run(100, t -> CarInput.of(r.fwdSpeed() < 15 ? 0.6 : 0.2, 0, 1, false));
        return r.s.speed() * Math.abs(r.s.wy);
    }

    @Test
    void parkedOnFlatSlabEdgeAndASlopeItDoesNotCreep() {
        GridWorld edge = new GridWorld(Surfaces.ROAD).fill(-6, 0, 2, 6, 0, 30, Shapes.BOTTOM_SLAB, Surfaces.ROAD);
        GridWorld slope = new GridWorld(Surfaces.ROAD);
        for (int k = 1; k <= 12; k++) {
            if (k >= 2) slope.fill(-6, 0, k, 6, k / 2 - 1, k, Shapes.FULL, Surfaces.ROAD);
            if (k % 2 == 1) slope.fill(-6, k / 2, k, 6, k / 2, k, Shapes.BOTTOM_SLAB, Surfaces.ROAD);
        }
        Object[][] cases = {{new GridWorld(Surfaces.ROAD), new Vec3(0.5, 0, 0.5)}, {edge, new Vec3(0.5, 0, 0.6)},
                {slope, new Vec3(0.5, 4.2, 6.5)}};
        for (Object[] c : cases) {
            Rig r = new Rig(CarSpec.sedan(), (World) c[0], (Vec3) c[1], 0);
            r.s.running = false;                             // parked: engine off, nobody at the controls
            r.run(100, CarInput.NONE);                       // settle
            Vec3 p0 = r.s.position();
            double maxV = 0;
            for (int t = 0; t < 1200; t++) {                 // 60 s
                r.run(1, CarInput.NONE);
                maxV = Math.max(maxV, r.s.speed());
            }
            double drift = r.s.position().sub(p0).length();
            assertTrue(drift < 0.001, c[1] + ": crept " + drift);
            assertTrue(maxV < 0.01, c[1] + ": velocity noise " + maxV);
        }
    }

    @Test
    void crawlsSmoothlyWithoutOscillating() {
        for (double target : new double[]{0.2, 0.5, 1, 2}) {
            Rig r = Rig.flat(Surfaces.ROAD);
            r.s.occupied = true;                                   // a driver crawls it (an empty car is parked)
            double integ = 0, prevV = 0, prevA = 0, maxJerk = 0, minV = 1e9, maxV = 0, maxPitch = 0;
            for (int t = 0; t < 400; t++) {
                double v = r.fwdSpeed();
                integ += (target - v) * 0.05;
                double thr = Math.max(0, Math.min(1, (target - v) * 0.8 + integ));
                double brk = v > target + 0.3 ? 0.2 : 0;
                r.run(1, CarInput.of(thr, brk, 0, false));
                double a = (r.fwdSpeed() - prevV) * 20;
                if (t > 200) {
                    maxJerk = Math.max(maxJerk, Math.abs(a - prevA) * 20);
                    minV = Math.min(minV, r.fwdSpeed());
                    maxV = Math.max(maxV, r.fwdSpeed());
                    maxPitch = Math.max(maxPitch, Math.abs(r.fwd().y));
                }
                prevA = a;
                prevV = r.fwdSpeed();
            }
            assertTrue(maxV - minV < Math.max(0.1, target * 0.3), "crawl " + target + ": speed " + minV + ".." + maxV);
            assertTrue(maxJerk < 30, "crawl " + target + ": jerk " + maxJerk);
            assertTrue(maxPitch < 0.01, "crawl " + target + ": pitch " + maxPitch);
        }
    }

    @Test
    void theSixWheelTruckDrivesClimbsAndBrakes() {
        CarSpec t = Rig.truck();
        Rig r = new Rig(t, new GridWorld(Surfaces.ROAD).fill(-8, 0, 40, 8, 0, 600, Shapes.FULL, Surfaces.ROAD),
                new Vec3(0.5, 0, 0.5), 0);
        // up to the block step at a crawl (at speed a whole block is a wall: a crash), then flat out along the platform
        r.until(600, k -> TerrainTest.drive(r, 6), st -> st.pz > 50);
        r.run(300, k -> { CarInput d = TerrainTest.drive(r, 100); return d; });
        assertTrue(r.groundY() > 0.9 && r.s.pz > 50, "climbed the step: z " + r.s.pz);
        assertTrue(r.s.speed() > 14 && r.maxSpeed <= t.topSpeed * 1.08, "speed " + r.s.speed());
        int stop = r.until(400, k -> Rig.brake(1), s -> s.speed() < 0.3);
        assertTrue(stop > 0 && r.minUp > 0.9);
    }

    @Test
    void theRollCapNeverRollsACarOnFlatGroundAndNeverHunts() {
        rollPin(Cars::spec, "built-in");
    }

    /** A smooth slope rising toward +x at tan (a test world plane stepped at 1/8 block, not blocks), of one surface. */
    static World plane(double tan, int surface) {
        return new World() {
            public int shape(int x, int y, int z, double[] out) {
                double top = (x + 0.5) * tan;
                if (y + 1 <= top) { System.arraycopy(Shapes.FULL, 0, out, 0, 6); return 1; }
                if (y >= top) return 0;
                double h = Math.floor((top - y) * 8) / 8;
                if (h <= 0) return 0;
                out[0] = 0; out[1] = 0; out[2] = 0; out[3] = 1; out[4] = h; out[5] = 1;
                return 1;
            }
            public int surface(int x, int y, int z) { return surface; }
            public int fluid(int x, int y, int z) { return World.FLUID_NONE; }
            public double fluidHeight(int x, int y, int z) { return 0; }
        };
    }

    /** A rig across a slope rising toward +x at tan, sitting on it heading +z. */
    static Rig across(CarSpec spec, double tan, int surface) {
        Rig r = new Rig(spec, plane(tan, surface), new Vec3(0.5, 0, 0.5), 0);
        Quat q = Quat.axisAngle(new Vec3(0, 0, 1), Math.atan(tan)).mul(r.s.rotation());
        r.s.setRotation(q);
        r.s.setPosition(new Vec3(0.5, 0.5 * tan + 0.02, 0.5).add(q.rotate(spec.comOffset())));
        return r;
    }

    /**
     * The roll-stability cap acts on what the car pulls (speed × yaw rate) and on the understeer it learns, a feedback
     * that could lag: so beyond steady circles, every car on road and grass: a step to full lock at top speed,
     * full-lock flicks left-right (0.5 s each) at 8, 14 and top speed, the same flicks braking hard at 14 and top
     * speed, lift-off mid-corner at 14 and at top speed, the handbrake pulled mid-corner; and for the tall ones (hippo,
     * truck, crocodile) a step to full lock at 8 b/s on a 1-in-6 side slope, turning up it and down it. Never rolls:
     * the lighter side keeps more than 0.05 of half the weight (the margin; on the slope's terraces, over 0.15 s); and while the wheel is held still the
     * applied lock doesn't hunt (it reverses by more than 0.01 at most 3 times). Run on the built-in specs here and on
     * the pack's geometry in RealCarsTest (what players drive)
     */
    static void rollPin(java.util.function.Function<String, CarSpec> specOf, String label) {
        StringBuilder out = new StringBuilder("  roll pin, " + label + ":\n");
        java.util.List<String> bad = new java.util.ArrayList<>();
        for (String id : Cars.IDS) {
            CarSpec spec = specOf.apply(id);
            boolean tall = id.equals("hippo") || id.equals("longhauler") || id.equals("crocodile");
            double worst = 9, slopeWorst = 9, slopeRaw = 9;
            String where = "";
            int hunt = 0;
            for (int surf : new int[]{Surfaces.ROAD, Surfaces.GRASS}) {
                double top = (surf == Surfaces.ROAD ? spec.topSpeed : spec.offRoadTopSpeed) - 1;
                String[] names = {"step at top", "flick 8", "flick 14", "flick top", "braking flick 14", "braking flick top",
                        "lift-off 14", "lift-off top", "handbrake 14", "handbrake top", "slope up 8", "slope down 8"};
                double[] speeds = {top, 8, 14, top, 14, top, 14, top, 14, top, 8, 8};
                for (int c = 0; c < names.length; c++) {
                    boolean slope = names[c].startsWith("slope");
                    if (slope && !tall) continue;
                    double v = Math.min(speeds[c], top);
                    Rig r = slope ? across(spec, 1.0 / 6, surf) : new Rig(spec, new GridWorld(surf), new Vec3(0.5, 0, 0.5), 0);
                    r.s.occupied = true;
                    r.until(1600, t -> TerrainTest.hold(r, v), st -> st.speed() >= v - 0.3);
                    // braking flicks start at speed: the pedal goes from the hold to the brake with the first flick
                    double margin = 9, minUp = 1, ext = r.s.steer, raw = 9;
                    double[] mean = new double[3];
                    int flips = 0, dir = 0;
                    // the slope rises toward +x and positive steer turns this car toward -x: down it the turn throws the
                    // weight up hill; up it, down hill on top of the slope's own lean (the hard one)
                    double slopeSteer = names[c].equals("slope up 8") ? -1 : 1;
                    for (int t = 0; t < 100; t++) {
                        CarInput h = TerrainTest.hold(r, v);
                        CarInput in;
                        boolean held;
                        if (names[c].startsWith("braking flick")) {
                            in = CarInput.of(0, 1, (t / 10) % 2 == 0 ? 1 : -1, false);
                            held = false;
                        } else if (names[c].startsWith("flick")) {
                            in = CarInput.of(h.throttle01(), 0, (t / 10) % 2 == 0 ? 1 : -1, false);
                            held = false;
                        } else if (names[c].startsWith("step")) {
                            in = CarInput.of(1, 0, 1, false);
                            held = t >= 10;
                        } else if (slope) {
                            in = CarInput.of(h.throttle01(), h.brake01(), slopeSteer, false);
                            held = false;                        // (the hold's pedal moves the lock limit with speed)
                        } else {
                            boolean late = t >= 40;
                            in = CarInput.of(late ? 0 : h.throttle01(), 0, 1, late && names[c].startsWith("handbrake"));
                            held = t >= 10 && t != 40 && t != 41;
                        }
                        r.run(1, in);
                        double left = 0, right = 0;
                        for (int i = 0; i < r.s.wheels; i++) if (spec.wheels[i].x > 0) left += r.sim.load(i); else right += r.sim.load(i);
                        double half = (left + right) / 2;
                        // (on the slope, the test plane's 1-block terraces knock a wheel's load about at each crossing,
                        // an impact, not a roll: there the lighter side's share over 0.15 s, the raw minimum printed too)
                        double share = half > 0 ? Math.min(left, right) / half : 1;
                        raw = Math.min(raw, share);
                        mean[t % 3] = share;
                        if (half > 0) margin = Math.min(margin, slope ? (t < 2 ? 9 : (mean[0] + mean[1] + mean[2]) / 3) : share);
                        minUp = Math.min(minUp, r.s.rotation().rotate(Vec3.UP).y);
                        // a reversal of the lock by more than 0.01 (tan) from its last extreme, while the wheel is held
                        double st = r.s.steer;
                        if (dir >= 0 && st > ext) ext = st;
                        else if (dir <= 0 && st < ext) ext = st;
                        if (Math.abs(st - ext) > 0.01) {
                            if (held && dir != 0) flips++;
                            dir = st > ext ? 1 : -1;
                            ext = st;
                        }
                    }
                    String what = names[c] + (surf == Surfaces.ROAD ? " road" : " grass");
                    if (slope) { slopeWorst = Math.min(slopeWorst, margin); slopeRaw = Math.min(slopeRaw, raw); }
                    if (margin < worst) { worst = margin; where = what; }
                    hunt = Math.max(hunt, flips);
                    if (minUp < 0.5 || margin <= 0.05) bad.add(id + String.format(" margin %.2f: ", margin) + what);
                    if (flips > 3) bad.add(id + " hunts: " + what + " " + flips);
                }
            }
            out.append(String.format("  %-16s smallest wheel-load margin %.2f (%s)%s, lock reversals (> 0.01) at most %d%n", id, worst, where,
                    tall ? String.format(", side slope %.2f over 0.15 s (%.2f at an instant)", slopeWorst, slopeRaw) : "", hunt));
        }
        System.out.print(out);
        assertTrue(bad.isEmpty(), bad + "\n" + out);
    }

    @Test
    void parkingInReverseKeepsTheWholeLock() {
        reversePin(Cars::spec, "built-in");
    }

    /**
     * The roll cap's reverse share (0.4 of the limit near a car's top speed backing up) and its other parts must not
     * make parking feel like a locked wheel: a full-lock reverse U-turn at 3 and 4 b/s holds at least 90 % of the
     * lock on average (the saloon, the quad, the truck); the 6 b/s turn is printed
     */
    static void reversePin(java.util.function.Function<String, CarSpec> specOf, String label) {
        StringBuilder out = new StringBuilder("  reverse U-turns, " + label + ":\n");
        java.util.List<String> bad = new java.util.ArrayList<>();
        for (String id : new String[]{"diplomat", "quad", "longhauler"}) {
            CarSpec spec = specOf.apply(id);
            out.append(String.format("  %-11s", id));
            for (double v : new double[]{3, 4, 6}) {
                Rig r = new Rig(spec, new GridWorld(Surfaces.ROAD), new Vec3(0.5, 0, 0.5), 0);
                r.s.occupied = true;
                java.util.function.DoubleFunction<CarInput> ctl = st -> {
                    double e = v + r.s.velocity().dot(r.s.rotation().rotate(Vec3.FORWARD));      // the speed backing up short of v
                    return e > 0 ? CarInput.of(0, Math.min(1, 0.15 + e * 0.6), st, false) : CarInput.of(Math.min(1, -e * 0.6), 0, st, false);
                };
                r.until(1600, t -> ctl.apply(0), st -> -st.velocity().dot(st.rotation().rotate(Vec3.FORWARD)) >= v - 0.15);
                Vec3 f = r.s.rotation().rotate(Vec3.FORWARD);
                double h = Math.atan2(f.x, f.z), turned = 0, x0 = r.s.px, z0 = r.s.pz, time = -1, lock = 0, radius = 0;
                int n = 0;
                for (int t = 0; t < 600 && time < 0; t++) {
                    r.run(1, ctl.apply(1));
                    f = r.s.rotation().rotate(Vec3.FORWARD);
                    double hn = Math.atan2(f.x, f.z), d = hn - h;
                    turned += d > Math.PI ? d - 2 * Math.PI : d < -Math.PI ? d + 2 * Math.PI : d;
                    h = hn;
                    lock += Math.abs(r.s.steer) / spec.maxSteerTan;
                    n++;
                    if (Math.abs(turned) >= Math.PI) { time = (t + 1) / 20.0; radius = Math.hypot(r.s.px - x0, r.s.pz - z0) / 2; }
                }
                lock /= n;
                out.append(String.format(" | %.0f b/s: %.1f s, radius %.1f, lock %.0f %%", v, time, radius, 100 * lock));
                if (v <= 4 && (lock < 0.9 || time < 0)) bad.add(id + String.format(" at %.0f b/s: lock %.0f %%", v, 100 * lock));
            }
            out.append("\n");
        }
        System.out.print(out);
        assertTrue(bad.isEmpty(), bad + "\n" + out);
    }

    @Test
    void theRearHandbrakeTurnsAndRecovers() {
        handbrakePin(Cars::spec, "built-in", 14, 0.1);
    }

    /**
     * The guard to the test above, which counts a car that has come to rest as recovered: a weaker handbrake that just stops
     * dead must still show. Over 61 start speeds the turn is never weaker than before the gearbox (angle and release speed at most
     * 3 % less) nor much stronger (15 %; with more gears the engine turns faster when the lever is pulled and its braking helps the
     * rear round: the thunderclap's tap on road, 131 degrees for 117), and in all no more than 10 % more turns end standing. The count of a single car says little: at the edge between rolling on
     * and stopping any small change moves it (the highwayman's 0.6 s tap, 9 of 61 on road before: putting single old values
     * back, drag or gears, gave 8 to 21 while its turn stayed within 2 %). The real shapes hold every count (RealGearboxTest).
     */
    @Test
    void theHandbrakeTurnIsTheOneFromBeforeTheGearbox() {
        java.util.List<String> bad = new java.util.ArrayList<>();
        int before = 0, now = 0;
        for (String id : REAR) for (int surf : new int[]{Surfaces.ROAD, Surfaces.GRASS}) for (int pull : new int[]{16, 12}) {
            CarSpec spec = Cars.spec(id);
            double[] a = turns(CarGeometry.classic(spec), surf, pull, 201, 60), b = turns(spec, surf, pull, 201, 60);
            String what = String.format("%s %s %.1f s: ", id, surf == Surfaces.ROAD ? "road" : "grass", pull / 20.0);
            if (b[1] < 0.97 * a[1] || b[1] > 1.15 * a[1]) bad.add(what + String.format("turns %.1f°, before %.1f°", b[1], a[1]));
            if (b[2] < 0.97 * a[2] || b[2] > 1.15 * a[2]) bad.add(what + String.format("let go at %.2f b/s, before %.2f", b[2], a[2]));
            before += (int) a[0];
            now += (int) b[0];
        }
        System.out.printf("  handbrake turns that end standing: %d, before the gearbox %d%n", now, before);
        if (now > 1.1 * before) bad.add(now + " turns end standing, before " + before);
        assertTrue(bad.isEmpty(), bad.toString());
    }

    static final String[] REAR = {"thunderclap", "vandal", "highwayman"};

    /** {@link #handbrakePin}'s turn from 61 start speeds, 13 to 15 b/s: how many end standing, the mean angle turned (°), the mean speed when the lever is let go. */
    static double[] turns(CarSpec spec, int surf, int pull) { return turns(spec, surf, pull, 61, 0); }

    /**
     * From this many start speeds, held for {@code settle} ticks first: without it the turn began on the first tick past the speed, and a
     * strong engine was up to 0.2 b/s faster there than a calm one, which looked like a weaker turn (seen 2026-12-27).
     */
    static double[] turns(CarSpec spec, int surf, int pull, int speeds, int settle) {
        double[] out = new double[3];
        for (int i = 0; i < speeds; i++) {
            double from = 13 + 2.0 * i / (speeds - 1);
            Rig r = new Rig(spec, new GridWorld(surf), new Vec3(0.5, 0, 0.5), 0);
            r.s.occupied = true;
            r.until(1600, t -> TerrainTest.hold(r, from), st -> st.speed() >= from - 0.3);
            r.run(settle, t -> TerrainTest.hold(r, from));
            double h = headingOf(r), turned = 0, last = Math.abs(slipAngle(r));
            boolean over = false;
            for (int t = 0; t < 100 && !over; t++) {
                if (t == pull) out[2] += r.s.speed() / speeds;
                double b = slipAngle(r), fall = Math.abs(b) - last;
                last = Math.abs(b);
                r.run(1, t < pull ? CarInput.of(0, 0, 1, true)
                        : CarInput.of(0, 0, Math.abs(b) > Math.toRadians(10) && fall > -0.015 ? -Math.signum(b) : 0, false));
                double hn = headingOf(r), d = hn - h;
                turned += d > Math.PI ? d - 2 * Math.PI : d < -Math.PI ? d + 2 * Math.PI : d;
                h = hn;
                if (t < pull || yawRate(r) >= 0.3) continue;
                boolean stands = r.s.speed() < 0.1;
                if (stands) out[0]++;
                over = stands || Math.abs(slipAngle(r)) < Math.toRadians(5);
            }
            out[1] += Math.abs(Math.toDegrees(turned)) / speeds;
        }
        return out;
    }

    /** The slip angle at the centre of mass (rad; positive: moving toward the car's left of its nose). */
    static double slipAngle(Rig r) {
        Vec3 v = r.s.velocity();
        return Math.atan2(v.dot(r.s.rotation().rotate(Vec3.LEFT)), Math.abs(v.dot(r.s.rotation().rotate(Vec3.FORWARD))));
    }

    static double headingOf(Rig r) {
        Vec3 f = r.s.rotation().rotate(Vec3.FORWARD);
        return Math.atan2(f.x, f.z);
    }

    static double yawRate(Rig r) { return Math.abs(r.s.angularVelocity().dot(r.s.rotation().rotate(Vec3.UP))); }

    static double unit(double x) { return Math.max(-1, Math.min(1, x)); }

    /**
     * Handbrake turns, the rear-drive cars (thunderclap, vandal, highwayman) on road and grass, at 14 b/s: full lock
     * with the handbrake held 0.8 s (a driver holds the lever until the car has turned) or tapped 0.6 s, then a
     * keyboard recovery (full opposite lock while the slip is over 10° and not falling fast, centred otherwise, no
     * throttle): at least 90° of yaw within 2 s for the pull, 75° for the tap, and back (slip under 5°, yaw rate
     * under 0.3) within 2.5 s of letting go; and full throttle in a straight line from rest never slides (under 3°)
     */
    static void handbrakePin(java.util.function.Function<String, CarSpec> specOf, String label) { handbrakePin(specOf, label, 14, 0); }

    /** The same from another speed; a car slower than {@code still} b/s has also recovered (sideways to a stop: no slip angle left). */
    static void handbrakePin(java.util.function.Function<String, CarSpec> specOf, String label, double from, double still) {
        StringBuilder out = new StringBuilder("  handbrake turns, " + label + ":\n");
        java.util.List<String> bad = new java.util.ArrayList<>();
        for (String id : new String[]{"thunderclap", "vandal", "highwayman"}) {
            CarSpec spec = specOf.apply(id);
            for (int surf : new int[]{Surfaces.ROAD, Surfaces.GRASS}) {
                String what = id + (surf == Surfaces.ROAD ? " road" : " grass");
                double[] yaw = new double[2], back = new double[2];
                for (int k = 0; k < 2; k++) {
                    int pull = k == 0 ? 16 : 12;
                    Rig r = new Rig(spec, new GridWorld(surf), new Vec3(0.5, 0, 0.5), 0);
                    r.s.occupied = true;
                    r.until(1600, t -> TerrainTest.hold(r, from), st -> st.speed() >= from - 0.3);
                    r.run(60, t -> TerrainTest.hold(r, from));      // (exactly that fast, whatever the engine: see turns)
                    double h = headingOf(r), turned = 0, last = Math.abs(slipAngle(r));
                    back[k] = -1;
                    for (int t = 0; t < 100 && back[k] < 0; t++) {
                        CarInput in;
                        if (t < pull) in = CarInput.of(0, 0, 1, true);
                        else {
                            double b = slipAngle(r), fall = Math.abs(b) - last;
                            in = CarInput.of(0, 0, Math.abs(b) > Math.toRadians(10) && fall > -0.015 ? -Math.signum(b) : 0, false);
                        }
                        last = Math.abs(slipAngle(r));
                        r.run(1, in);
                        double hn = headingOf(r), d = hn - h;
                        turned += d > Math.PI ? d - 2 * Math.PI : d < -Math.PI ? d + 2 * Math.PI : d;
                        h = hn;
                        if (t < 40) yaw[k] = Math.max(yaw[k], Math.abs(turned));
                        if (t >= pull && (Math.abs(slipAngle(r)) < Math.toRadians(5) || r.s.speed() < still) && yawRate(r) < 0.3) back[k] = (t + 1 - pull) / 20.0;
                    }
                }
                if (Math.toDegrees(yaw[0]) < 90 || Math.toDegrees(yaw[1]) < 75 || back[0] < 0 || back[0] > 2.5 || back[1] < 0 || back[1] > 2.5)
                    bad.add(String.format("%s handbrake: %.0f° (0.8 s) / %.0f° (0.6 s) in 2 s, recovered %.2f / %.2f s", what,
                            Math.toDegrees(yaw[0]), Math.toDegrees(yaw[1]), back[0], back[1]));
                Rig g = new Rig(spec, new GridWorld(surf), new Vec3(0.5, 0, 0.5), 0);
                g.s.occupied = true;
                double straight = 0;
                for (int t = 0; t < 160; t++) {
                    g.run(1, CarInput.of(1, 0, 0, false));
                    if (g.s.speed() > 1) straight = Math.max(straight, Math.abs(slipAngle(g)));
                }
                if (Math.toDegrees(straight) >= 3) bad.add(String.format("%s straight full throttle slides %.1f°", what, Math.toDegrees(straight)));
                out.append(String.format("  %-18s %3.0f° (0.8 s pull) / %3.0f° (0.6 s tap) in 2 s, back %4.2f / %4.2f s | straight %.1f°%n",
                        what, Math.toDegrees(yaw[0]), Math.toDegrees(yaw[1]), back[0], back[1], Math.toDegrees(straight)));
            }
        }
        System.out.print(out);
        assertTrue(bad.isEmpty(), bad + "\n" + out);
    }
}
