package fun.cuzzilla.smp.cars.physics;

/**
 * The launch cars' default specs, by the ids of {@code client/cars.json}. The body dimensions here are PLACEHOLDERS
 * (the off-roaders' near the pack's): players drive {@link CarGeometry#forCar}, the pack's real geometry over these
 * tunings, calibrated on the final body. The numbers are the survival table of
 * docs/CARS-PLAN.md § The launch cars (top speeds, 0→top, tanks, drive layout, climb class), on a generic body
 * built from a few dimensions. At runtime the server overlays each car's real geometry from the private pack
 * (wheel positions, radii, body boxes: {@link CarSpec#load}) and sends the final spec to the clients as exact bits.
 */
public final class Cars {
    private Cars() {}

    /** Every launch car id, in the order of the table. */
    public static final String[] IDS = {"quad", "cagouille", "crocodile", "prospector", "diplomat", "diplomat_estate",
            "hippo", "highwayman", "thunderclap", "vandal", "longhauler"};

    /** Drive layouts. */
    static final int FWD = 0, RWD = 1, AWD = 2;

    private static final java.util.Map<String, byte[]> CALIBRATED = new java.util.HashMap<>();

    /**
     * The default spec for a launch car id, its torque scale solved for its 0→top target on this body
     * ({@link CarGeometry#calibrate}; computed once, then copied: callers may modify their copy).
     */
    public static CarSpec spec(String id) {
        byte[] b = CALIBRATED.get(id);
        if (b == null) {
            b = CarGeometry.calibrate(raw(id), zeroToTop(id)).encode();
            CALIBRATED.put(id, b);
        }
        return CarSpec.decode(b);
    }

    /** The spec for an id as tabled, before calibration (its torque scale is only a starting point). */
    public static CarSpec raw(String id) {
        switch (id) {
            //            id, tier, road, grass, 0→top s, tank, kg, wheelbase, track, wheel r, CoM h, clearance, front/rear
            //            overhang, width, roof, drive, tcs, mu, torque scale (calibrated to 0→top), front weight share
            case "quad": return car(id, 1, 18, 17, 6.0, 16, 380, 1.45, 1.15, 0.33, 0.38, 0.30, 0.30, 0.30, 1.15, 1.20,
                    AWD, 0, 1.25, 0.39, 0.58);   // the rider leans in: weight forward
            case "cagouille": return car(id, 1, 22, 16, 6.0, 16, 1000, 2.45, 1.40, 0.32, 0.52, 0.18, 0.80, 0.80, 1.70,
                    1.45, RWD, 0.25, 1.05, 0.76, 0.52);
            case "crocodile": return car(id, 1, 20, 18, 6.0, 16, 1350, 3.00, 1.90, 0.50, 0.65, 0.56, 0.45, 0.55, 1.75,
                    1.85, AWD, 0.25, 1.25, 0.76, 0.50);
            case "prospector": return car(id, 2, 25, 22, 4.5, 24, 1900, 2.80, 1.90, 0.49, 0.70, 0.50, 0.65, 0.95, 1.95,
                    1.90, AWD, 0.25, 1.25, 1.89, 0.52);
            case "diplomat": return car(id, 2, 27, 19, 4.5, 24, 1450, 2.80, 1.55, 0.33, 0.50, 0.16, 0.90, 1.00, 1.85,
                    1.45, RWD, 0.25, 1.15, 1.99, 0.52);
            case "diplomat_estate": return car(id, 2, 25, 18, 4.5, 24, 1550, 2.80, 1.55, 0.33, 0.52, 0.16, 0.90, 1.15,
                    1.85, 1.50, RWD, 0.25, 1.15, 1.77, 0.50);
            case "hippo": return car(id, 2, 23, 18, 4.5, 24, 2000, 3.00, 1.60, 0.36, 0.75, 0.20, 0.55, 0.85, 1.90, 2.20,
                    RWD, 0.25, 1.05, 1.91, 0.52);
            case "highwayman": return car(id, 2, 27, 18, 4.5, 24, 1400, 2.70, 1.50, 0.33, 0.46, 0.15, 0.90, 0.90, 1.80,
                    1.30, RWD, 0.40, 1.15, 1.91, 0.50);
            case "thunderclap": return car(id, 3, 30, 17, 3.0, 32, 1600, 2.80, 1.55, 0.35, 0.50, 0.15, 1.00, 1.05, 1.90,
                    1.35, RWD, 0.40, 1.35, 6.76, 0.42);
            case "vandal": return car(id, 3, 30, 16, 3.5, 32, 1350, 2.50, 1.60, 0.33, 0.42, 0.11, 0.95, 0.85, 1.95,
                    1.20, RWD, 0.50, 1.30, 3.10, 0.45);
            case "longhauler": return longhauler();
            default: throw new IllegalArgumentException("unknown car id " + id);
        }
    }

    /** The 0→top target (seconds, C0's table) for a launch car. */
    public static double zeroToTop(String id) {
        switch (id) {
            case "quad": case "cagouille": case "crocodile": return 6.0;
            case "thunderclap": return 3.0;
            case "vandal": return 3.5;
            case "longhauler": return 7.0;
            default: return 4.5;
        }
    }

    /** Climb classes (C0): 3 best (steps and 45° slopes), 2 good (1-block steps), 1 normal (slab roads, 30°), 0 poor. */
    /** Seats per launch car (the pack's seat lists). */
    public static int seats(String id) {
        switch (id) {
            case "quad": return 1;
            case "vandal": return 4;
            case "cagouille": case "diplomat": return 5;
            case "diplomat_estate": case "hippo": return 6;
            default: return 2;
        }
    }

    public static int climbClass(String id) {
        switch (id) {
            case "quad": case "prospector": return 3;
            case "crocodile": return 3;              // owner 2026-12-21: the three 4×4s climb stair flights
            case "longhauler": return 2;
            case "thunderclap": case "vandal": return 0;
            default: return 1;
        }
    }

    static CarSpec car(String id, int tier, double road, double grass, double zeroToTop, double tank, double mass,
                       double wheelbase, double track, double radius, double comH, double clearance, double frontOh,
                       double rearOh, double width, double roof, int drive, double tcs, double mu, double torqueScale,
                       double frontShare) {
        CarSpec s = new CarSpec();
        s.id = id;
        s.seats = seats(id);
        // climb class 0 (low sports cars): a full block is a wall at any speed, never a crawl ramp (their raised
        // bumper would otherwise be lifted over it by the front wheels' smoothed profile before it reached the face)
        if (climbClass(id) == 0) s.climbMax = 0.6;
        s.mass = mass;
        s.topSpeed = road;
        s.offRoadTopSpeed = grass;
        s.fuelCapacity = tank;
        s.tcsSlip = tcs;
        s.mu = mu;
        s.torqueScale = torqueScale;
        // shift time by class (the kick-down's rev match and the box's rest between shifts; an upshift under power
        // keeps its drive, see CarSim.drivetrain): sports cars quick, the quad's sequential box quick, the rest 0.2 s
        s.shiftTime = id.equals("thunderclap") || id.equals("vandal") ? 0.12 : id.equals("quad") ? 0.15 : 0.2;
        // the model origin is the rear axle on the ground; the centre of mass sits frontShare of the way forward
        double zc = wheelbase * frontShare;
        s.comX = 0;
        s.comY = comH;
        s.comZ = zc;
        double corner = mass * s.gravity / 4, sag = 0.15;
        double spring = corner / sag, damper = 2 * 0.55 * Math.sqrt(spring * mass / 4);
        double rest = Math.max(0.3, Math.min(0.5, clearance + 0.15));
        double mountY = radius + rest - sag - comH;                 // the mount's height in the car frame
        double fz = wheelbase - zc, rz = M.neg(zc), hx = track / 2;
        double frontBrake = mass * 2.2, rearBrake = mass * 1.4;
        double fd = drive == FWD ? 0.5 : drive == AWD ? 0.25 : 0, rd = drive == RWD ? 0.5 : drive == AWD ? 0.25 : 0;
        s.wheels = new CarSpec.Wheel[]{
                new CarSpec.Wheel(hx, mountY, fz, 1, fd, frontBrake, false),
                new CarSpec.Wheel(M.neg(hx), mountY, fz, 1, fd, frontBrake, false),
                new CarSpec.Wheel(hx, mountY, rz, 0, rd, rearBrake, true),
                new CarSpec.Wheel(M.neg(hx), mountY, rz, 0, rd, rearBrake, true)};
        for (CarSpec.Wheel w : s.wheels) {
            w.radius = radius;
            w.inertia = 1.2 * (radius / 0.35) * (radius / 0.35) * (mass / 1200);
            w.spring = spring;
            w.damper = damper;
            w.restLength = rest;
            w.maxCompression = rest * 0.9;
        }
        double ar = mass * 10;
        s.axles = new CarSpec.Axle[]{new CarSpec.Axle(0, 1, ar, drive == FWD || drive == AWD ? 30 : 0),
                new CarSpec.Axle(2, 3, ar * 0.67, drive == RWD || drive == AWD ? 40 : 0)};
        // body, in the car frame: the hull between the axles at the ground clearance, the overhangs (bumpers) higher
        // (a car's approach and departure angles: a half-slab step passes under them), a cabin over the middle
        double front = fz + frontOh, back = rz - rearOh, hw = width / 2;
        double bumper = Math.max(clearance + 0.25, 0.55), waist = clearance + (roof - clearance) * 0.5;
        s.body = hull(hw, clearance, bumper, waist, roof, rz, fz, back, front, back + (front - back) * 0.12,
                back + (front - back) * 0.62, 0, M.neg(comH), 0);
        // gearing: the same spread for every car, the final drive scaled so top speed falls in the upper gears
        s.finalDrive = 3.9 * 27 / road * (radius / 0.35);
        // the 4×4s have a crawler first gear (a low range): enough torque to pull up a 45° slope at walking pace. Their
        // small engines (calibrated to their 0→top: the quad's is 0.14 of the saloon curve) need all of it: fitted to
        // a 45° start with every seat full the first gear comes out lower still (quad 14.8, crocodile 13.1; only the
        // prospector's would be higher, 8.7), so 11 stays, and the box closes the gaps above it: eight speeds about
        // 1.45 apart instead of jumps of 2.1 and 2.0 (11 → 5.2 → 2.6), which dropped a weak engine to 2800 rpm after
        // each of its first two shifts
        if (drive == AWD) s.driveLock = 1;
        if (drive == AWD) s.gears = new double[]{11.0, 7.4, 5.0, 3.4, 2.3, 1.55, 1.1, 0.82};
        if (drive == AWD) s.edgeGrip = 0.95;                         // off-road tread bites stair noses
        // the off-roaders and the van turn tightly at walking pace (35°, a real ATV's or SUV's lock), and keep more of
        // it as they speed up (their circles at 3 b/s were 8-10 blocks: the lock had shrunk to 80 % by then)
        if (id.equals("quad") || id.equals("crocodile") || id.equals("hippo")) { s.maxSteerTan = 0.70; s.steerSpeedRef = 18; }
        s.finish();
        return s;
    }

    /**
     * A body of boxes from a car's dimensions (heights above the ground, lengths along the model z): the floor between
     * the axles at the clearance; each overhang in two halves, the inner at bumper height and the outer higher (a
     * car's nose and tail rise toward the tip: its approach and departure angles); a cabin over the middle. Returned in
     * the car frame: x − cx, height + gy (the ground's y in the car frame), z − cz.
     */
    static double[] hull(double hw, double clear, double bumper, double waist, double roof, double rearAxle,
                         double frontAxle, double back, double front, double cabBack, double cabFront,
                         double cx, double gy, double cz) {
        double fMid = (frontAxle + front) / 2, bMid = (rearAxle + back) / 2;
        double tipF = Math.min(waist - 0.05, bumper + 0.3 * (front - frontAxle));
        double tipB = Math.min(waist - 0.05, bumper + 0.3 * (rearAxle - back));
        double[][] b = {
                {M.neg(hw), clear, rearAxle, hw, waist, frontAxle},
                {M.neg(hw), bumper, frontAxle, hw, waist, fMid}, {M.neg(hw), tipF, fMid, hw, waist, front},
                {M.neg(hw), bumper, bMid, hw, waist, rearAxle}, {M.neg(hw), tipB, back, hw, waist, bMid},
                {M.neg(hw) * 0.95, waist, cabBack, hw * 0.95, roof, cabFront}};
        double[] out = new double[b.length * 6];
        for (int i = 0; i < b.length; i++) {
            out[i * 6] = b[i][0] - cx; out[i * 6 + 1] = b[i][1] + gy; out[i * 6 + 2] = b[i][2] - cz;
            out[i * 6 + 3] = b[i][3] - cx; out[i * 6 + 4] = b[i][4] + gy; out[i * 6 + 5] = b[i][5] - cz;
        }
        return out;
    }

    /** The heavy truck: 3 axles, dual rear tyres, 6×4. */
    static CarSpec longhauler() {
        CarSpec t = new CarSpec();
        t.id = "longhauler";
        t.mass = 5200;
        t.comY = 0.95;
        t.comZ = 2.0;
        t.body = new double[]{-1.25, -0.05, -3.6, 1.25, 1.9, 2.2, -1.25, 0.15, 2.2, 1.25, 1.5, 3.4};
        double y = -0.135, r = 0.5;                                  // centre of mass 0.95 above the ground at rest
        t.wheels = new CarSpec.Wheel[]{
                new CarSpec.Wheel(1.05, y, 2.3, 1, 0, 9000, false), new CarSpec.Wheel(-1.05, y, 2.3, 1, 0, 9000, false),
                new CarSpec.Wheel(1.05, y, -1.2, 0, 0.25, 7000, true), new CarSpec.Wheel(-1.05, y, -1.2, 0, 0.25, 7000, true),
                new CarSpec.Wheel(1.05, y, -2.6, 0, 0.25, 7000, true), new CarSpec.Wheel(-1.05, y, -2.6, 0, 0.25, 7000, true)};
        for (CarSpec.Wheel w : t.wheels) {
            w.radius = r;
            w.inertia = 6;
            w.spring = 75000;
            w.damper = 7500;
            w.restLength = 0.5;
            w.maxCompression = 0.45;
            if (w.z < 0) w.tyres = 2;
        }
        t.axles = new CarSpec.Axle[]{new CarSpec.Axle(0, 1, 40000, 0), new CarSpec.Axle(2, 3, 30000, 150),
                new CarSpec.Axle(4, 5, 30000, 150)};
        t.torqueScale = 3.80;
        t.driveLock = 1;                                // its two rear axles are locked together: one lifts over a crest
        t.gears = new double[]{7.0, 4.2, 2.7, 1.8, 1.3, 1.0, 0.8};      // a truck's low first gear: climbs a block step
        t.engineInertia = 0.8;
        t.shiftTime = 0.35;                             // a truck's box: slower shifts
        t.maxSteerTan = 0.70;                           // a truck's lock (its long wheelbase still needs room)
        t.steerSpeedRef = 18;
        t.clutchNm = 2600;
        t.finalDrive = 4.6;
        t.redlineRpm = 4200;
        t.shiftUpRpm = 3800;
        t.shiftDownRpm = 1500;
        t.torqueRpm = new double[]{800, 1400, 2200, 3200, 4200};
        t.idleRpm = 700;
        t.clutchEngageRpm = 1300;
        t.topSpeed = 22;
        t.offRoadTopSpeed = 19;
        t.fuelCapacity = 32;
        t.handbrakeNm = 9000;
        t.drag = 1.2;
        t.angularDamping = 600;
        return t.finish();
    }
}
