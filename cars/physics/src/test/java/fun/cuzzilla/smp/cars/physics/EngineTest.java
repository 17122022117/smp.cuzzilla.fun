package fun.cuzzilla.smp.cars.physics;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

/** The engine behaves like an engine (sound and gauges follow rpm), and the survival units (fuel, tyres) hold. */
class EngineTest {
    @Test
    void revsRiseAheadOfTheWheelsAtALaunchThenTheClutchLocks() {
        Rig r = Rig.flat(Surfaces.ROAD);
        r.run(3, Rig.throttle(1));
        double wheelRpm = (r.s.spin[2] + r.s.spin[3]) / 2 * r.spec.gears[0] * r.spec.finalDrive * 60 / (2 * Math.PI);
        assertTrue(r.s.rpm() > wheelRpm + 300 && r.s.clutchSlip > 0.2, "slipping launch: engine " + r.s.rpm() + " wheels " + wheelRpm);
        r.run(17, Rig.throttle(1));                        // (before the 1-2 shift)
        assertTrue(r.s.clutchLocked && r.s.clutchSlip == 0, "locked once moving");
    }

    @Test
    void fullThrottleNeverShudders() {
        // traction control is a feedback (slip up, torque down): it must never become a limit cycle a driver feels as a
        // shudder. Tier-2 sedan, diplomat, truck: flat out from rest on road, grass and sand and out of a tight corner;
        // away from gear shifts (0.3 s either side), what is left of the car's longitudinal acceleration after its
        // 100 ms moving average stays under 1 m/s² peak to peak (measured: at most 0.68, the diplomat on sand, 0.45 on
        // the core before the tyre fix). And the full-throttle slalom of the netcode's honest drive stays composed: the
        // cars with traction control keep going forward (it spun the tier-2 sedan before the grip estimate knew the
        // friction ellipse)
        for (String id : new String[]{"tier2", "diplomat", "longhauler"}) {
            CarSpec spec = id.equals("tier2") ? CarSpec.tier(2) : Cars.spec(id);
            for (String sc : new String[]{"road", "grass", "sand", "corner"}) {
                World world = new GridWorld(sc.equals("grass") ? Surfaces.GRASS : sc.equals("sand") ? Surfaces.SAND : Surfaces.ROAD);
                CarSim sim = new CarSim(spec, Surfaces.standard());
                CarState s = CarState.spawn(spec, new Vec3(0.5, 0, 0.5), 0, spec.fuelCapacity);
                int n = 12 * 120;
                double[] ax = new double[n];
                boolean[] event = new boolean[n];
                double prev = 0;
                int gear = s.gear;
                for (int k = 0; k < n; k++) {
                    double t = k / 120.0;
                    CarInput in = !sc.equals("corner") ? CarInput.of(1, 0, 0, false)
                            : t < 4 ? CarInput.of(s.speed() < 7 ? 0.5 : 0, 0, 1, false) : CarInput.of(1, 0, Math.max(0, 1 - (t - 4) / 2), false);
                    sim.substep(s, in, world);
                    double v = s.velocity().dot(s.rotation().rotate(Vec3.FORWARD));
                    ax[k] = (v - prev) * 120;
                    prev = v;
                    event[k] = s.gear != gear || s.shiftTimer > 0 || (sc.equals("corner") && Math.abs(t - 4) < 0.01);
                    gear = s.gear;
                }
                double worst = 0;
                // the corner's lead-in holds 7 m/s by blipping the throttle: only the steady full throttle out of it counts
                for (int k0 = sc.equals("corner") ? 4 * 120 : 120; k0 + 60 <= n - 6; k0 += 6) {
                    boolean skip = false;
                    for (int k = Math.max(0, k0 - 42); k < Math.min(n, k0 + 102) && !skip; k++) skip = event[k];
                    if (skip) continue;
                    double lo = 1e9, hi = -1e9;
                    for (int k = k0; k < k0 + 60; k++) {
                        double m = 0;
                        for (int j = k - 6; j < k + 6; j++) m += ax[j] / 12;
                        lo = Math.min(lo, ax[k] - m);
                        hi = Math.max(hi, ax[k] - m);
                    }
                    worst = Math.max(worst, hi - lo);
                }
                assertTrue(worst < 1.0, id + " " + sc + ": a shudder of " + worst + " m/s² peak to peak");
            }
            if (spec.tcsSlip > 0) {
                CarSim sim = new CarSim(spec, Surfaces.standard());
                CarState s = CarState.spawn(spec, new Vec3(0.5, 0, 0.5), 0, spec.fuelCapacity);
                double least = 99, entry = 0;
                for (int k = 0; k < 9 * 120; k++) {
                    double t = k / 120.0;
                    sim.substep(s, t < 1 ? CarInput.NONE : CarInput.of(1, 0, t > 3 ? 0.8 * Math.sin(2 * Math.PI * (t - 3) / 3) : 0, false), new GridWorld(Surfaces.ROAD));
                    if (t <= 3) entry = s.speed();
                    if (t > 3) least = Math.min(least, s.velocity().dot(s.rotation().rotate(Vec3.FORWARD)));
                }
                assertTrue(least > Math.min(8, 0.95 * entry), id + " (in at " + entry + ")" + " spun in the full-throttle slalom: forward speed down to " + least);
            }
        }
    }

    @Test
    void withoutTractionControlTorqueBeyondTheTyresSpinsTheWheels() {
        // drive torque beyond the tyres' peak spins the wheel up by the excess (it used to be swallowed by the sub-peak
        // solve between one and two times the grip): the quad, flat out on ice, spins its wheels. On a road its 1-2
        // shift takes up without a chirp: the big chirp there (5.8 m/s of slip) was a saloon's flywheel, twelve quads
        // heavy through its raised first gear, dumping into the tyres; its own small engine's barely slips
        CarSpec q = Cars.spec("quad");
        double[] peak = new double[2];
        int k = 0;
        for (int surface : new int[]{Surfaces.ICE, Surfaces.ROAD}) {
            Rig r = CarsTest.at(q, new GridWorld(surface));
            for (int t = 0; t < 80; t++) {
                r.run(1, Rig.throttle(1));
                for (int i = 0; i < q.wheels.length; i++) if (q.wheels[i].drive > 0) peak[k] = Math.max(peak[k], r.s.slip[i]);
            }
            k++;
        }
        System.out.printf("quad flat out, peak drive slip in 4 s: ice %.2f m/s, road %.2f m/s%n", peak[0], peak[1]);
        assertTrue(q.tcsSlip <= 0 && peak[0] > 2, "quad on ice: its wheels spin, slip " + peak[0] + " m/s");
        assertTrue(peak[1] < 1, "quad on a road: no chirp at the shifts, slip " + peak[1] + " m/s");
    }

    @Test
    void revsInTheAirHitTheLimiterAndBlipOnDownshifts() {
        Rig r = new Rig(CarSpec.sedan(), new GridWorld(Surfaces.ROAD), new Vec3(0.5, 40, 0.5), 0);   // falling
        double max = 0;
        for (int t = 0; t < 30; t++) {
            r.run(1, Rig.throttle(1));
            max = Math.max(max, r.s.rpm());
        }
        assertTrue(max > r.spec.redlineRpm - 300 && max < r.spec.redlineRpm + 400, "limiter: " + max);
        // shifting down while coasting: the engine's revs rise to match (a blip), within the shift
        Rig c = Rig.flat(Surfaces.ROAD);
        c.until(400, t -> Rig.throttle(1), s -> s.gear >= 3);
        c.run(40, Rig.throttle(1));
        int gear = c.s.gear;
        boolean blip = false;
        double before = c.s.rpm();
        for (int t = 0; t < 300 && !blip && c.s.gear > 1; t++) {
            before = c.s.rpm();                                  // the revs just before the shift starts
            c.run(1, CarInput.of(0, 0.3, 0, false));
            if (c.s.gear > 0 && c.s.gear < gear) {
                gear = c.s.gear;
                c.run((int) Math.ceil(c.spec.shiftTime * 20) + 1, CarInput.of(0, 0.3, 0, false));
                if (c.s.gear != gear) continue;
                double wheels = (c.s.spin[2] + c.s.spin[3]) / 2 * c.spec.gears[gear - 1] * c.spec.finalDrive * 60 / (2 * Math.PI);
                double target = Math.max(wheels, c.spec.idleRpm);
                blip = c.s.rpm() > before && Math.abs(c.s.rpm() - target) < 0.1 * target;
            }
        }
        assertTrue(blip, "rev-matched downshift");
    }

    @Test
    void upshiftsUnderPowerKeepTheDriveAndDownshiftsMatchTheRevs() {
        // an upshift at full throttle hands the torque from one gear to the next (a dual-clutch's or an automatic's
        // overlap): across the shift, the car's drive (its acceleration, 50 ms average, and what the air takes) never
        // drops under 0.4 of the mean of the gears either side: since the gearbox of 2026-12-27 a shift is felt, half
        // the engine's pull for its time ({@link CarSpec.Box#shiftPull}; before, all of it and a bound of 0.6). (The open clutch it had gave 0.2-0.25 s at zero or below on every car, -2 to -21 %), the
        // revs never overshoot the redline, and the driven tyres don't chirp (slip under 1 m/s, or no more than 1.1 × what the pull in the gears either side gives,
        // and always under the slip they grip best at). Kick-down from a
        // part-throttle cruise and the downshifts of a full stop from top speed keep the revs under the redline
        // too, and the kick-down (from third, where second fits under 85 % of the upshift point) pulls harder than
        // the cruise within half a second
        StringBuilder out = new StringBuilder();
        java.util.List<String> bad = new java.util.ArrayList<>();
        for (String id : new String[]{"cagouille", "diplomat", "thunderclap", "quad", "longhauler"}) {
            CarSpec spec = Cars.spec(id);
            CarSim sim = new CarSim(spec, Surfaces.standard());
            World road = new GridWorld(Surfaces.ROAD);
            CarState s = CarState.spawn(spec, new Vec3(0.5, 0, 0.5), 0, spec.fuelCapacity);
            int n = 16 * 120;
            double[] v = new double[n + 1];
            int[] gear = new int[n + 1];
            double[] rpm = new double[n + 1], slip = new double[n + 1];
            gear[0] = s.gear;
            for (int k = 1; k <= n; k++) {
                sim.substep(s, CarInput.of(1, 0, 0, false), road);
                v[k] = s.velocity().dot(s.rotation().rotate(Vec3.FORWARD));
                gear[k] = s.gear;
                rpm[k] = s.rpm();
                for (int i = 0; i < s.wheels; i++) if (spec.wheels[i].drive > 0) slip[k] = Math.max(slip[k], Math.abs(s.slip[i]));
            }
            int span = (int) Math.round(spec.shiftTime * 120), w = 36;
            out.append(String.format("  %-11s shift %.2f s:", id, spec.shiftTime));
            for (int k = w + 1; k + span + 12 + w <= n; k++) {
                if (gear[k] <= gear[k - 1] || gear[k - 1] < 1) continue;
                double air = spec.drag / (spec.mass + spec.seatMass);
                double before = (v[k - 1] - v[k - 1 - w]) * 120 / w + air * v[k - w / 2] * v[k - w / 2];
                double after = (v[k + span + 12 + w] - v[k + span + 12]) * 120 / w + air * v[k + span + 12 + w / 2] * v[k + span + 12 + w / 2];
                double mean = (before + after) / 2, low = 1e9, top = 0, chirp = 0, pre = 0;
                for (int j = k - w; j < k; j++) pre = Math.max(pre, slip[j]);
                for (int j = k + span + 12; j < k + span + 12 + w; j++) pre = Math.max(pre, slip[j]);
                double peak = spec.kappaPeak * v[k];             // (the slip the tyres grip best at: past it they'd break loose)
                for (int j = k; j <= k + span + 6; j++) {
                    low = Math.min(low, (v[j + 3] - v[j - 3]) * 20 + air * v[j] * v[j]);
                    top = Math.max(top, rpm[j]);
                    chirp = Math.max(chirp, slip[j]);
                }
                out.append(String.format(" %d>%d %.1f/%.1f min %.1f (%.0f%%) rpm %.0f slip %.2f (%.2f either side, peak %.2f);", gear[k - 1], gear[k], before, after, low, 100 * low / mean, top, chirp, pre, peak));
                if (low < 0.4 * mean || top > spec.redlineRpm || chirp > Math.max(1, 1.1 * pre) || chirp >= peak) bad.add(id + " " + gear[k - 1] + ">" + gear[k]);
            }
            // kick-down: cruise at a light throttle in a high gear, then floor it
            CarState c = CarState.spawn(spec, new Vec3(0.5, 0, 0.5), 0, spec.fuelCapacity);
            double radius = 0;
            for (CarSpec.Wheel wh : spec.wheels) if (wh.drive > 0) radius = wh.radius;
            // the speed second gear turns at 70 % of the upshift point (third at about 3000-3500 rpm)
            double cruise = 0.7 * spec.shiftUpRpm * 2 * Math.PI / 60 / (spec.gears[1] * spec.finalDrive) * radius;
            for (int k = 0; k < 40 * 120 && c.gear < 3; k++) sim.substep(c, CarInput.of(1, 0, 0, false), road);
            double vPrev = 0, aCruise = 0;
            for (int k = 0; k < 4 * 120; k++) {
                sim.substep(c, c.speed() > cruise + 0.3 ? CarInput.of(0, 0.3, 0, false) : CarInput.of(c.speed() > cruise ? 0.1 : 0.4, 0, 0, false), road);
                double vv = c.velocity().dot(c.rotation().rotate(Vec3.FORWARD));
                if (k >= 3 * 120) aCruise += (vv - vPrev) * 120 / 120;
                vPrev = vv;
            }
            int g0 = c.gear, low = g0;
            double v0 = vPrev, top = 0;
            boolean fits = g0 > 1 && v0 / radius * spec.gears[g0 - 2] * spec.finalDrive * 60 / (2 * Math.PI) < 0.85 * spec.shiftUpRpm;
            for (int k = 0; k < 60; k++) {
                sim.substep(c, CarInput.of(1, 0, 0, false), road);
                top = Math.max(top, c.rpm());
                if (c.gear > 0) low = Math.min(low, c.gear);
            }
            double aKick = (c.velocity().dot(c.rotation().rotate(Vec3.FORWARD)) - v0) * 2;
            out.append(String.format(" kick-down %d>%d %.1f -> %.1f m/s² rpm %.0f;", g0, low, aCruise, aKick, top));
            if ((fits && low >= g0) || aKick <= aCruise + 0.5 || top > spec.redlineRpm) bad.add(id + " kick-down");
            // a full stop from flat out: every downshift on the way matches the revs under the redline
            for (int k = 0; k < 20 * 120; k++) sim.substep(c, CarInput.of(1, 0, 0, false), road);
            top = 0;
            int shifts = 0, g = c.gear;
            for (int k = 0; k < 10 * 120 && c.speed() > 0.3; k++) {
                sim.substep(c, CarInput.of(0, 1, 0, false), road);
                top = Math.max(top, c.rpm());
                if (c.gear < g && c.gear > 0) shifts++;
                g = c.gear;
            }
            out.append(String.format(" braking: %d downshifts, rpm %.0f%n", shifts, top));
            if (top > spec.redlineRpm || shifts == 0) bad.add(id + " braking");
        }
        System.out.print(out);
        assertTrue(bad.isEmpty(), "shifts: " + bad + "\n" + out);
    }

    /** What first gear puts down at the wheels as its clutch takes up, N. */
    private static double crawl(CarSpec s) {
        double radius = 0;
        for (CarSpec.Wheel w : s.wheels) radius += w.drive * w.radius;
        return s.torqueAt(s.clutchEngageRpm) * s.gears[0] * s.finalDrive * s.efficiency / radius;
    }

    @Test
    void theFourByFoursKeepTheirCrawlerGearAndPullThroughEveryShift() {
        // the 4×4s need the push of their old 11:1 first gear for a 45° flight (the engines are stronger since the
        // gearbox of 2026-12-27, so the ratio itself is a longer one now); the box above it closes the gaps
        // (no step over 1.5: it was 11 → 5.2 → 2.6, a weak engine dropped to 2800 rpm after each of the first two shifts): flat out on a road, every upshift lands at 60 % of the upshift point or more, and 10 b/s
        // comes no later than with the old box (quad 2.00, crocodile 1.80, prospector 0.95 s; now 1.85, 1.65, 0.90): at the
        // engine's full strength, before the owner's calmer acceleration (Pull, 2026-12-27) takes its share
        double[] old = {1.80, 0.95, 2.00};
        for (int c = 0; c < CarsTest.OFF_ROADERS.length; c++) {
            String id = CarsTest.OFF_ROADERS[c];
            CarSpec spec = Cars.spec(id);
            double crawl = crawl(spec), was = crawl(CarGeometry.classic(spec));
            assertTrue(crawl >= 0.9 * was, id + ": the crawler first gear pushes as before (" + crawl + " N, was " + was + ")");
            for (int g = 1; g < spec.gears.length; g++)
                assertTrue(spec.gears[g - 1] / spec.gears[g] <= 1.5, id + ": gear " + g + "-" + (g + 1) + " step " + spec.gears[g - 1] / spec.gears[g]);
            Rig r = new Rig(spec, new GridWorld(Surfaces.ROAD), new Vec3(0.5, 0, 0.5), 0);
            int gear = r.s.gear, t10 = -1;
            Rig strong = new Rig(Pull.FULL.on(Cars.spec(id), false), new GridWorld(Surfaces.ROAD), new Vec3(0.5, 0, 0.5), 0);
            t10 = strong.until(200, k -> Rig.throttle(1), s -> s.speed() >= 10);
            double low = 1e9;
            for (int t = 1; t <= 200; t++) {
                r.run(1, Rig.throttle(1));
                if (r.s.gear > gear && gear >= 1 && r.s.speed() > 1) {      // (standing, it takes second without a shift)
                    r.run((int) Math.ceil(spec.shiftTime * 20), Rig.throttle(1));       // the handover's end
                    t += (int) Math.ceil(spec.shiftTime * 20);
                    low = Math.min(low, r.s.rpm());
                }
                gear = r.s.gear;
            }
            System.out.printf("  %-10s 10 b/s in %.2f s (old box %.2f), lowest rpm after an upshift %.0f, first gear %.0f N (was %.0f)%n", id, t10 / 20.0, old[c], low, crawl, was);
            assertTrue(t10 > 0 && t10 / 20.0 <= old[c], id + ": 10 b/s in " + t10 / 20.0 + " s");
            assertTrue(low >= 0.6 * spec.shiftUpRpm, id + ": " + low + " rpm after an upshift");
        }
    }

    @Test
    void oneFuelUnitCruisesAbout600To720Blocks() {
        Rig r = Rig.flat(Surfaces.ROAD);
        r.s.fuel = 1;
        r.until(400, t -> Rig.throttle(1), s -> s.speed() > 20);
        double z0 = r.s.pz, f0 = r.s.fuel;
        r.until(20000, t -> CarInput.of(r.fwdSpeed() < 22 ? 0.5 : 0.1, 0, 0, false), s -> !s.running);
        double perUnit = (r.s.pz - z0) / f0;
        assertTrue(perUnit > 540 && perUnit < 760, "blocks per unit: " + perUnit);
    }

    @Test
    void idlingBurnsOneUnitInFiveMinutesAndHardAccelerationAtMostHalfMore() {
        Rig r = Rig.flat(Surfaces.ROAD);
        r.s.fuel = 2;
        r.run(20 * 60, CarInput.of(0, 0, 0, true));             // 1 minute, handbrake, engine idling
        assertEquals(2 - 1 / 5.0, r.s.fuel, 0.01, "idle");
        CarSpec spec = CarSpec.sedan();
        double perBlockFull = spec.fuelPerBlock * (1 + spec.fuelThrottle), perBlock = spec.fuelPerBlock;
        assertTrue(perBlockFull / perBlock <= 1.5 + 1e-9);
    }

    @Test
    void runningDryCoastsToAStop() {
        Rig r = Rig.flat(Surfaces.ROAD);
        r.run(160, Rig.throttle(1));
        r.s.fuel = 0.0005;
        r.run(10, Rig.throttle(1));
        assertFalse(r.s.running);
        double v = r.s.speed();
        r.run(40, Rig.throttle(1));
        assertTrue(r.s.speed() < v && r.s.speed() > 0.5, "coasting: " + v + " → " + r.s.speed());
        r.run(1200, Rig.throttle(1));
        assertTrue(r.s.speed() < 0.5, "stops");
        assertFalse(r.s.running, "can't restart without fuel");
    }

    @Test
    void aTyreSetLastsAbout25KmAndSlidingWearsFaster() {
        CarSpec spec = CarSpec.sedan();
        // wear per block at nominal load rolling on a road (0.8×), and the life that gives
        double life = 1 / (spec.wearPerMeter * Surfaces.standard().get(Surfaces.ROAD).wear);
        assertTrue(life > 25000 && life < 35000, "road life " + life);
        double ground = 1 / (spec.wearPerMeter * Surfaces.standard().get(Surfaces.GRASS).wear);
        assertEquals(25000, ground, 1);
        assertEquals(4, spec.wearPerSlipMeter / spec.wearPerMeter, 1e-9);
        // measured: 1 km of road cruising
        Rig r = Rig.flat(Surfaces.ROAD);
        double z0 = r.s.pz;
        r.until(4000, t -> CarInput.of(r.fwdSpeed() < 20 ? 0.6 : 0.1, 0, 0, false), s -> s.pz > 1000);
        double per1k = r.s.wear[0] * 1000 / (r.s.pz - z0);
        assertTrue(per1k > 0.02 && per1k < 0.05, "front wear per km " + per1k);
    }

    @Test
    void aFlatTyreCapsTheCar() {
        Rig r = Rig.flat(Surfaces.ROAD);
        r.s.flatMask = 1;
        r.run(400, Rig.throttle(1));
        assertTrue(r.s.speed() < r.spec.flatTopSpeed + 0.5, "flat: " + r.s.speed());
        Rig m = Rig.flat(Surfaces.ROAD);
        CarModifiers mods = CarModifiers.of(m.s);
        mods.topSpeedScale = 0.8;
        mods.applyTo(m.s);
        m.run(500, Rig.throttle(1));
        assertTrue(m.s.speed() < m.spec.topSpeed * 0.8 + 0.3, "damaged: " + m.s.speed());
        Rig off = Rig.flat(Surfaces.ROAD);
        off.s.engineEnabled = false;
        off.run(100, Rig.throttle(1));
        assertTrue(off.s.speed() < 0.1 && !off.s.running, "wrecked engine");
    }

    @Test
    void tractionControlLimitsWheelspinAndWithoutItTheWheelsSpin() {
        double with = launchSlip(CarSpec.tier(3)), without;
        CarSpec loose = CarSpec.tier(3);
        loose.tcsSlip = 0;
        loose.torqueScale = 3.5;
        without = launchSlip(loose);
        assertTrue(with < 3, "tcs launch slip " + with);
        assertTrue(without > 4, "no tcs, big power: wheelspin " + without);
    }

    @Test
    void everyCarWithTractionControlHoldsItsSlipOnAFullThrottleLaunchAndThroughItsShifts() {
        StringBuilder out = new StringBuilder();
        java.util.List<String> bad = new java.util.ArrayList<>();
        for (String id : Cars.IDS) {
            CarSpec spec = Cars.spec(id);
            if (spec.tcsSlip <= 0) continue;
            double slip = launchSlip(spec);
            out.append(String.format("  %-16s tcs %.2f: launch slip %.2f m/s%n", id, spec.tcsSlip, slip));
            if (slip >= 3) bad.add(id + String.format(" %.2f", slip));
        }
        System.out.print(out);
        assertTrue(bad.isEmpty(), "traction control lets the wheels spin: " + bad);
    }

    static double launchSlip(CarSpec spec) {
        Rig r = new Rig(spec, new GridWorld(Surfaces.ROAD), new Vec3(0.5, 0, 0.5), 0);
        double max = 0;
        for (int t = 0; t < 120; t++) {                    // 6 s: the launch and the first shifts
            r.run(1, Rig.throttle(1));
            for (int i = 0; i < r.s.wheels; i++) if (spec.wheels[i].drive > 0) max = Math.max(max, r.s.slip[i]);
        }
        return max;
    }
}
