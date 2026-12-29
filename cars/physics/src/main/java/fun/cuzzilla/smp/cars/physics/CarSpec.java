package fun.cuzzilla.smp.cars.physics;

import java.util.Map;

/**
 * Everything that makes one car model drive the way it does. Units: blocks = metres, kg, seconds, N, N·m, rad.
 *
 * <p>Car-local frame (Minecraft's handedness): z = forward, y = up, x = LEFT; origin = centre of mass. The model space
 * (+z forward, +y up, +x left; for the pack: origin at the rear axle's centre at hub height, {@link #originHeight}
 * above the ground; for the generic {@link Cars} specs: on the ground) maps to it by subtracting {@link #comOffset}:
 * local = model - comOffset (docs/CARS-PLAN.md § Frames).
 *
 * <p>One spec per car model: geometry (wheels, body boxes, mass) generated from the pack, tuning (engine, grip, tier)
 * from the car config ({@link #load}). The server sends the final spec to clients as exact bits ({@link #encode}), so
 * both sides hold identical specs by construction. Treat as immutable once a {@link CarSim} uses it.
 */
public final class CarSpec {
    /** One wheel (a dual-tyre hub is one wheel with tyres = 2). */
    public static final class Wheel {
        /** Top of the suspension travel, car frame. */
        public double x, y, z;
        public double radius = 0.35, inertia = 1.2;
        /** Steering: 1 = follows the steering, 0 = fixed, negative = rear steer (ratio). */
        public double steer;
        /** Share of the engine's drive torque (all wheels' shares sum to 1; 0 = not driven). */
        public double drive;
        public double brakeNm = 2000;
        public boolean handbrake;
        /** Mount to wheel centre at full extension; spring N/m; damper N/(m/s); compression where the bump stop starts. */
        public double restLength = 0.45, spring = 26600, damper = 3200, maxCompression = 0.42;
        /** Tyres on the hub: 2 = dual rear tyres (stiffer, wear shared). */
        public int tyres = 1;

        public Wheel() {}

        public Wheel(double x, double y, double z, double steer, double drive, double brakeNm, boolean handbrake) {
            this.x = x; this.y = y; this.z = z;
            this.steer = steer; this.drive = drive; this.brakeNm = brakeNm; this.handbrake = handbrake;
        }

        public Vec3 mount() { return new Vec3(x, y, z); }

        void fields(Fields f) {
            x = f.d("x", x); y = f.d("y", y); z = f.d("z", z);
            radius = f.d("radius", radius); inertia = f.d("inertia", inertia);
            steer = f.d("steer", steer); drive = f.d("drive", drive);
            brakeNm = f.d("brakeNm", brakeNm); handbrake = f.b("handbrake", handbrake);
            restLength = f.d("restLength", restLength); spring = f.d("spring", spring); damper = f.d("damper", damper);
            maxCompression = f.d("maxCompression", maxCompression); tyres = f.i("tyres", tyres);
        }
    }

    /** Two wheels sharing an anti-roll bar and a limited-slip differential. */
    public static final class Axle {
        public int left, right;
        /** Anti-roll bar: N per m of compression difference. */
        public double antiRoll;
        /** Limited-slip coupling: N·m per rad/s of spin difference. */
        public double lsd;

        public Axle() {}

        public Axle(int left, int right, double antiRoll, double lsd) {
            this.left = left; this.right = right; this.antiRoll = antiRoll; this.lsd = lsd;
        }

        void fields(Fields f) {
            left = f.i("left", left); right = f.i("right", right);
            antiRoll = f.d("antiRoll", antiRoll); lsd = f.d("lsd", lsd);
        }
    }

    /**
     * A drift car's handling (docs/DRIFT-PLAN.md), only on cars the racing server spawns for its drift mode. The step
     * reads it behind {@link CarSpec#drift} {@code != null} alone, so a car without it is simulated by exactly the
     * arithmetic it always was, and its spec's bytes are the ones they always were ({@link #encode}).
     *
     * <p>The idea: a slide is held by the front wheels, as a real drift car's are, but the simulation points them, 120
     * times a second, at whatever keeps the slide at the angle the driver asks for. The keys ask for an angle, not for a
     * wheel position: that is what a whole key and a human's reaction time can steer. The tyres do most of the turning;
     * a bounded turning moment ({@link #help}) does the rest, so a heavy or a long car answers like a light one.
     */
    public static final class Drift {
        /** Grip of the front and the rear tyres (× {@link CarSpec#mu}): the rear lets go first, the front can always hold it. */
        public double front = 1.15, rear = 0.85;
        /**
         * The rear's sideways grip over tan(slip angle): up to {@code bite} of it by {@code edge}, as a gripping tyre
         * (straight on it is a stable car), then slowly up to all of it at {@code rearPeak} and never less after that:
         * more angle pulls harder, so the angle steers the line, and there is no fall-off, so no snap.
         */
        public double bite = 0.6, edge = 0.15, rearPeak = 0.9;
        /** How much of the rear's sideways grip full wheel drive costs (0 none .. 1 the friction ellipse). */
        public double couple = 0.5;
        /** The angle asked for (sine) with the throttle on: no key, the key into the slide, how far past straight against it. */
        public double hold = 0.45, most = 0.68, against = 0.30;
        /** The same with the throttle off: no key straightens; the key in holds this much. */
        public double lifted = 0.62;
        /** How fast the angle is brought there (1/s), and how hard the front is worked for a turn rate that is off (s). */
        public double follow = 3.5, firm = 0.8;
        /** The fastest the angle is swung (rad/s): a key held a moment too long moves it a little, not all the way round. */
        public double swing = 2.0, back = 1.0;
        /** Steering against the slide lingers between about 9 and 17 degrees (× back): time to let go before it swings over. */
        public double linger = 0.4;
        /** The speed (b/s) a slide settles at with the throttle down: above it, it only slows. Set per car (DriftSpec). */
        public double pace = 20;
        /** How much slower than that at the widest angle, and faster at a shallow one: the key in tightens the line, a tap against it opens it. */
        public double tight = 0.25;
        /** Share of the slide's own drag taken away with the throttle down (a slide keeps its speed). */
        public double glide = 0.85;
        /** The handbrake: the rear's sideways grip while pulled (×), and its brake as a share of what locks the wheels. */
        public double handGrip = 0.45, handBrake = 0.15;
        /** Lifting off with the wheel turned: the rear's sideways grip (×). */
        public double liftGrip = 0.75;
        /** The helping moment: how hard it follows the turn rate asked for (1/s) and the most of it (rad/s²). */
        public double help = 5, helpMost = 6;
        /**
         * How much of the front's extra grip the wheel has before a slide: 0 = none (the car turns in like a gripping one), with
         * the throttle down and the key held, and lifted off. The handbrake and the slide itself have all of it.
         */
        public double powerIn = 0.35, liftIn = 0.8;
        /** The lock before a slide without the handbrake (× the car's own at that speed): a tap corrects, only a held key slides. */
        public double turnIn = 0.6;
        /** Lock (tan) and how fast the wheels turn while the simulation holds a slide. */
        public double lock = 1.6, rate = 8;
        /** By hand: the gear it pulls away in and the last one there is. Its few tall ones, shown as 1, 2, 3 ({@link CarSpec#shownGear}); the automatic has all. */
        public int handLow = 1, handTop = 1;

        void fields(Fields f) {
            front = f.d("front", front); rear = f.d("rear", rear); rearPeak = f.d("rearPeak", rearPeak);
            couple = f.d("couple", couple); hold = f.d("hold", hold); most = f.d("most", most);
            against = f.d("against", against); lifted = f.d("lifted", lifted); follow = f.d("follow", follow);
            firm = f.d("firm", firm); glide = f.d("glide", glide); handGrip = f.d("handGrip", handGrip);
            handBrake = f.d("handBrake", handBrake); liftGrip = f.d("liftGrip", liftGrip); lock = f.d("lock", lock);
            rate = f.d("rate", rate); swing = f.d("swing", swing); back = f.d("back", back);
            powerIn = f.d("powerIn", powerIn); liftIn = f.d("liftIn", liftIn);
            turnIn = f.d("turnIn", turnIn);
            help = f.d("help", help); helpMost = f.d("helpMost", helpMost);
            bite = f.d("bite", bite); edge = f.d("edge", edge); pace = f.d("pace", pace); tight = f.d("tight", tight); linger = f.d("linger", linger);
            handLow = f.i("handLow", handLow); handTop = f.i("handTop", handTop);
            boolean on = f.b("free", free != null);
            if (!on) free = null;
            else {
                if (free == null) free = new Free();
                free.fields(f);
            }
        }

        /** The free handling instead of {@link CarSim}'s first one (which had a side it held on to); null: the first one. */
        public Free free;
    }

    /**
     * A drift car that swings freely (owner 2026-12-27: "like there's a magnet holding me, and then it goes suddenly"). A whole
     * key asks for a swing, one line from full lock one way to full lock the other: no side is remembered, nothing is
     * switched at straight ahead, and the wider the slide is the way the key points, the slower it widens. Without a key a
     * slide on the throttle stays about as wide as it is, and a small angle settles straight.
     */
    public static final class Free {
        /** How fast the driver's hands turn the wheel, and let it go back (1/s). */
        public double hands = 8, home = 24;
        /** The swing a whole key asks for (rad/s) and where that is limited softly. */
        public double swing = 1.2, cap = 1.6;
        /** The widest angle (sine) with the throttle down, and how hard the car is kept from going past it (1/s). */
        public double wide = 0.68, wall = 5;
        /** How much quicker it swings to the other side with the throttle let go, and with the handbrake (share). */
        public double lift = 0.5, hand = 1;
        /** How hard the turning follows the swing asked for: the helping moment (1/s), its most (rad/s²), the front wheels (s). */
        public double help = 10, most = 12, firm = 0.8;
        /** No key: under {@code zone} (sine) the angle goes to straight ({@code settle}, 1/s); over it the throttle leads it to {@code stay} ({@code keep}). */
        public double zone = 0.26, settle = 3, stay = 0.5, keep = 0.6;
        /** No key, no throttle: straight again (1/s). */
        public double calm = 2.5;
        /** The share of its own swing the car keeps when the key is let go. */
        public double carry = 0;
        /** Seconds: how far ahead the rear's pull is looked at, and how much a swing counts as a slide. */
        public double ahead = 0.08, near = 0.35;
        /** How much of the front's pull counts for the way the car goes; how much more than half a half key is. */
        public double front = 0.7, curve = 0.5;
        /** Off the throttle and slower than this (b/s; wholly from 0.6 of it) the help only holds the turning back and wheels nobody steers go straight: no car circles by itself. 0 = off. */
        public double rest = 10;
        /**
         * When it is on at all: 0 = always. Otherwise the car drives with the first handling until the handbrake is pulled or the
         * angle (sine) passes {@code start}; the change takes {@code rise} seconds. Under {@code end} for {@code over} seconds the slide is over, and
         * the change back takes {@code fall}. The foot brake ends it at once ({@code brake} seconds) unless a held key swings it faster than {@code dying} (rad/s).
         */
        public double start = 0, end = 0.10, rise = 0.15, over = 0.5, fall = 0.3, brake = 0.02, dying = 0.3;

        void fields(Fields f) {
            hands = f.d("hands", hands); home = f.d("home", home); swing = f.d("freeSwing", swing); cap = f.d("cap", cap);
            wide = f.d("wide", wide); wall = f.d("wall", wall); lift = f.d("lift", lift); hand = f.d("hand", hand);
            help = f.d("freeHelp", help); most = f.d("freeMost", most); firm = f.d("freeFirm", firm);
            zone = f.d("zone", zone); settle = f.d("settle", settle); stay = f.d("stay", stay); keep = f.d("keep", keep);
            calm = f.d("calm", calm); carry = f.d("carry", carry); ahead = f.d("ahead", ahead); near = f.d("near", near);
            front = f.d("freeFront", front); curve = f.d("curve", curve); rest = f.d("rest", rest);
            start = f.d("start", start); end = f.d("end", end); rise = f.d("rise", rise); over = f.d("over", over); fall = f.d("fall", fall); brake = f.d("brake", brake); dying = f.d("dying", dying);
        }
    }

    /** The drift handling, or null: every car but the racing server's drift cars. */
    public Drift drift;

    /** The number the driver sees for this gear. */
    public int shownGear(int gear, boolean manual) { return manual && drift != null && gear > 0 ? Math.max(1, gear - drift.handLow + 1) : gear; }

    /** The last gear there is to change up into. */
    public int lastGear(boolean manual) { return manual && drift != null ? drift.handTop : gears.length; }

    /**
     * The spin catcher, only on the racing server's cars (docs/DECISIONS.md § Race cars: the spin catcher). A handbrake
     * pull bites as on any car; once the slide it started ({@link CarState#pulled}) is wider than {@code from}, the car resists turning further, with at most
     * {@code most}. It never turns the car back and never pushes it along: a turn that comes round too far just stops
     * coming round. Without a pull it does nothing, on any ground. The step reads it behind {@link CarSpec#spinCatch} {@code != null} alone, so a car without it is
     * simulated by exactly the arithmetic it always was, and its spec's bytes are the ones they always were.
     */
    public static final class SpinCatch {
        /** The slide's angle (its sine: 35 and 55 degrees) where it starts, and where it is at its strongest. */
        public double from = 0.57, full = 0.82;
        /** The most it slows the turning (rad/s²). */
        public double most = 16;
        /** Under {@code slow} blocks a second it does nothing (turning round on the spot stays easy), from {@code fast} all. */
        public double slow = 5, fast = 8;
        /** How much less it holds on loose ground: a wheel on ground of grip g counts 1 - (1 - g) × loose, at least 0 (ice). */
        public double loose = 1.5;

        void fields(Fields f) {
            from = f.d("from", from); full = f.d("full", full); most = f.d("most", most);
            slow = f.d("slow", slow); fast = f.d("fast", fast); loose = f.d("loose", loose);
        }
    }

    /** The spin catcher, or null: every car but the racing server's. */
    public SpinCatch spinCatch;

    /**
     * Gears spread to the car's own top speed, and a pull that fades toward it (docs/GEARBOX-PLAN.md). A car without it
     * (null) is simulated by exactly the arithmetic from before it: the governor over {@link #governorBand}, an upshift
     * that keeps all of its drive. The drift cars are such cars.
     */
    public static final class Box {
        /**
         * The share of the engine's push that is gone at the allowed speed ({@link CarSpec#balance} solves it): push ×
         * (1 − fade × x³), x = speed over the speed allowed on this ground. What is left there equals drag and rolling, so the
         * car settles at its top speed without an edge. Past the allowed speed the rest fades out up to {@code past} times
         * it: the governor, which nobody feels.
         */
        public double fade, past = 1.05;

        /**
         * How much of the push beyond what the road, the air, the slope and a car it shoves take speeds the car up, 0..1 ({@link Pull}):
         * 1 = all of it. At a crawl against a step or up a slope it is always all.
         */
        public double pace = 1;
        /** How much larger {@link #pace} is at the top speed, growing with the square of the speed: the push left over dies away there by itself. */
        public double rise;

        /** The share of the push left at x (speed over the speed allowed here), {@code left} of it at 1. */
        static double share(double x, double left) {
            return 1 - (1 - left) * x * x * x;
        }

        /** The share of the push an upshift under power keeps while it lasts. */
        public double shiftPull = 0.5;
        /** A well-timed shift by hand takes this share of {@link CarSpec#shiftTime}. */
        public double handShift = 0.5;
        /**
         * What lifting off at top speed costs, air drag alone (blocks/s²): {@link CarSpec#balance} gives the drag that does it.
         * Little on the smp (racing has more): real drag slowed a car in a handbrake turn so soon that it turned less.
         */
        public double lift = 0.6;
        /** At a part throttle the automatic changes up from this share of {@link CarSpec#shiftUpRpm} (from 80 % throttle: all of it). */
        public double partShift = 0.75;
        /** The gear the car pulls away in on level ground, by itself or by hand: 2 leaves the first, a crawler, to hills, block steps and shoving. */
        public double low = 1;
        /** The automatic stays in its gear while the car slides or swings round (the drift cars': docs/GEARBOX-PLAN.md). */
        public boolean slideHold;

        void fields(Fields f) {
            fade = f.d("fade", fade); past = f.d("past", past); shiftPull = f.d("shiftPull", shiftPull);
            lift = f.d("lift", lift); partShift = f.d("partShift", partShift); slideHold = f.b("slideHold", slideHold);
            handShift = f.d("handShift", handShift); pace = f.d("pace", pace); rise = f.d("rise", rise); low = f.d("low", low);
        }
    }

    /** The gearbox's own numbers, or null: a car that shifts and is governed as before them. */
    public Box box;

    public String id = "sedan";

    /**
     * How far the drive torque follows the wheels' loads, 0..1: 0 = open centre differential (fixed shares, a road
     * car), 1 = locked like a 4×4's low range (an axle that goes light on a steep slope hands its torque to the other).
     */
    public double driveLock = 0;

    // --- body
    public double mass = 1200;
    /**
     * Gravity (blocks/s²). Real g is 9.81 but Minecraft drops players at ~32 blocks/s², so a car at 9.81 looks floaty
     * next to them; 16 is the feel compromise (tune on the test server).
     */
    public double gravity = 16;
    /**
     * Collision boxes in the car frame (6 doubles each: min xyz, max xyz): what touches the world, from the pack's
     * collision boxes. The default sedan: the cabin (belly 0.37 above the road at rest: a ~32° breakover clears the
     * crest of a climbed block step), a nose and a tail raised for ~30° approach/departure angles.
     */
    public double[] body = {
            -0.9, -0.15, -1.45, 0.9, 0.85, 1.45,
            -0.9, 0.12, 1.45, 0.9, 0.55, 2.1,
            -0.9, 0.12, -2.1, 0.9, 0.65, -1.45};
    /** Model origin to the centre of mass, in model space. */
    public double comX, comY = 0.52, comZ;
    /**
     * How high the model origin sits above the ground with the car at rest: 0 for an origin on the ground (the generic
     * specs), the wheel radius for the pack's origin at hub height. {@link CarState#spawn} takes the ground point.
     */
    public double originHeight;
    /** Principal moments of inertia about the car's x (pitch), y (yaw), z (roll) axes; 0 = from the body boxes. */
    public double inertiaX, inertiaY, inertiaZ;
    /** Angular velocity safety bound (rad/s) and a small angular damping (N·m per rad/s). */
    public double maxAngularSpeed = 25, angularDamping = 150;

    // --- wheels
    public Wheel[] wheels = {
            new Wheel(0.85, 0.1, 1.3, 1, 0, 2600, false),
            new Wheel(-0.85, 0.1, 1.3, 1, 0, 2600, false),
            new Wheel(0.85, 0.1, -1.3, 0, 0.5, 1700, true),
            new Wheel(-0.85, 0.1, -1.3, 0, 0.5, 1700, true)};
    public Axle[] axles = {new Axle(0, 1, 12000, 0), new Axle(2, 3, 8000, 40)};
    public double bumpStopRate = 250000;
    /**
     * Height (along the ground normal) where the tyres' horizontal forces act on the body: the suspension's roll centre.
     * Applying them at the road (0) overstates body roll and jacking compared with a real car's linkage.
     */
    public double rollCenterHeight = 0.1;

    // --- tyres
    /** Peak friction coefficient on a grip-1 surface with new tyres. */
    public double mu = 1.15;
    /** Slip ratio and tan(slip angle) at the friction peak; the force falls to slideRatio × peak when sliding. */
    public double kappaPeak = 0.12, alphaPeak = 0.15, slideRatio = 0.72;
    /**
     * Below this speed slips are measured against it (no division blow-up, no jitter), and the tyre hands over to a
     * static-friction hold, so a car parked on a slope or a bank stays exactly where it is (up to μN).
     */
    public double lowSpeed = 2.0;
    /** tan(max steering angle) at a standstill; halves at steerSpeedRef m/s; steering speed in tan units per second. */
    public double maxSteerTan = 0.62, steerSpeedRef = 12, steerRate = 2.2;

    // --- engine, clutch, gearbox
    public double[] torqueRpm = {1000, 2500, 4500, 6000, 6800};
    public double[] torqueNm = {220, 280, 300, 270, 220};
    /** Multiplies the torque table (the tier's power; tier 2 = 1.7, see {@link #tier}). */
    public double torqueScale = 1.7;
    public double idleRpm = 900, redlineRpm = 6800, engineBrakeNm = 60;
    /** Crank + flywheel inertia (kg·m²): how fast revs rise and fall. */
    public double engineInertia = 0.18;
    /** Automatic clutch: torque it can pass when fully engaged, and the rpm where it's fully engaged (slips below). */
    public double clutchNm = 3000, clutchEngageRpm = 1800;
    /** Six speeds with a short first gear: Minecraft hills are 1-block steps every few blocks (see stepWindow). */
    public double[] gears = {4.4, 2.6, 1.75, 1.3, 1.0, 0.82};
    public double reverseRatio = 3.2, finalDrive = 3.9, efficiency = 0.85;
    public double shiftUpRpm = 6000, shiftDownRpm = 2400, shiftTime = 0.25;
    /**
     * Idle creep, as an automatic's converter does with no pedal: up to {@code creepSpeed} (b/s; 0 = none) with a pull of
     * {@code creepGrade} of the car's weight (it climbs a slope that gentle at walking pace and holds on a steeper one),
     * once the drive pedal has been pressed and until the brake is (see CarState.creep).
     */
    public double creepSpeed = 1.3, creepGrade = 0.12;

    // --- brakes
    public double handbrakeNm = 4000;
    /** The gentle brake on a driverless car with its engine off, as a share of its weight (0.175: with rolling and air about 3.1 m/s² in all): it coasts to a stop, then parks. */
    public double coastBrake = 0.175;
    /**
     * An empty car's parking brake: along the car its locked tyres resist with this share of their grip (× μN), the same
     * from a standstill through a slide (no static peak: a resistance that fell with speed made a marginal push knife-edge).
     * 0.71 keeps every car's flat-out shove of a parked twin within 20 % of what it was; on a slope the rest of the grip
     * holds what the slope pulls.
     */
    public double parkGrip = 0.71;
    public boolean abs = true;
    /** Traction control: drive is cut above this driven-wheel slip ratio (0 = off). Off-road and drifts still slide. */
    public double tcsSlip = 0.25;

    // --- speed (owner 2026-12-21: top speed near elytra cruise; roads make cars faster)
    /**
     * Governor speed on a road (blocks/s); off the road the car's own {@link #offRoadTopSpeed} (× the surface's factor).
     * Tiers 22 / 27 / 30: the fastest stays at rocket-boosted elytra cruise (~30-34 blocks/s), so a car never
     * outruns chunk generation faster than an elytra already does.
     */
    public double topSpeed = 27, reverseTopSpeed = 8, governorBand = 2;
    /** Governor speed on grass/dirt (blocks/s; 0 = 82 % of {@link #topSpeed}); off-roaders lose little off the road. */
    public double offRoadTopSpeed;
    /** Top speed factor with the wheels in shallow water (C0: ×0.5). */
    public double wadingTopSpeed = 0.5;
    /** Aerodynamic drag (N per (m/s)²) and the extra drag beyond 108 % of the allowed speed (N per m/s), for downhills. */
    public double drag = 0.42, overspeedDrag = 600;

    // --- fuel + wear (owner 2026-12-21: simple fuel; tyre wear + repairs). Units: docs/CARS-PLAN.md § Survival units
    /** Tank size in fuel units (1 unit = 1 coal ≈ 600 blocks of cruising). */
    public double fuelCapacity = 8;
    /**
     * Simple fuel (owner): units per second idling (1 per 5 min), per block driven, and how much more a block costs
     * at full throttle (+50 %: hard acceleration up to 1.5×).
     */
    public double fuelIdle = 1 / 300.0, fuelPerBlock = 1 / 720.0, fuelThrottle = 0.5;
    /** Wear per metre rolled at nominal load (a set lasts ~25 km), per metre of sliding (4×). */
    public double wearPerMeter = 1 / 25000.0, wearPerSlipMeter = 4 / 25000.0;
    /** Grip is full until wearGripStart, then falls linearly to wornGrip at 1 (flat). */
    public double wearGripStart = 0.6, wornGrip = 0.6;
    /** A flat tyre (wear 1 or flagged by the server): extra rolling drag (× load) and the car's top speed. */
    public double flatRolling = 0.15, flatTopSpeed = 8;

    // --- fluids
    /** Drag in fluid (N per m/s per metre of depth), the share of the car's weight fluid carries when fully under. */
    public double fluidDrag = 900, buoyancy = 0.92;
    /** The engine stalls when water reaches this high above the ground under the car (the wheel hub). */
    public double stallDepth = 0.35;
    /** Seconds of cranking (throttle held, out of deep fluid) to restart a stalled engine. */
    public double restartTime = 1.5;

    // --- collisions
    public double restitution = 0.15, contactFriction = 0.4;
    /** The underbody's friction: it slides over a crest's slab corners (the wheels ride the smoothed road below them). */
    public double floorFriction = 0.1;
    /**
     * The ground a wheel rides is the block tops along its path averaged over ±stepWindow blocks (docs/CARS-PLAN.md
     * § Steps, {@link Terrain#profile}): Minecraft terrain is made of steps a real car couldn't take, so a 1-block step
     * is a 2-block ramp, a slab road a smooth 1:2 slope and a stair flight a smooth 45° one. Steps taller than climbMax
     * are walls (up) or edges (down). Above stepWindowSpeed (m/s) the window widens in proportion: a fast tyre bridges a
     * small rise instead of kicking its corner up (a half-block kerb under one wheel at 30 b/s doesn't roll the car).
     */
    public double stepWindow = 1.0, stepReach = 0.5, climbMax = 1.05, stepWindowSpeed = 8;
    /** Against a step-high block the body collides only above this height over the wheels' ground (a skid). */
    public double skidHeight = 0.3;
    /**
     * The tyre class (supervisor 2026-12-22): how much of its grip a tyre keeps on stepped ground steeper than a slab
     * road, where its patch sits on step noses. Full grip up to the slope of a 1:2 slab road (0.5, every car drives
     * them); from 0.6 it falls linearly to this fraction at 0.9 and steeper (a 45° stair flight is 1.0). Road tread
     * skates on noses: 0.3. Off-road tread bites edges: 0.9.
     */
    public double edgeGrip = 0.3;
    /** Seats (the pack's seat list) and the mass each carries when full: the design load for {@link #startGrade}. */
    public int seats = 2;
    public double seatMass = 80;
    /**
     * The steepest grade (rise over run) the car pulls away on from a standstill with every seat full: a 1:2 slab road
     * is 0.5. {@link #finish} lowers the first gear (raises its ratio) until the drive at the clutch's take-up speed
     * (70 % of the torque there: the automated clutch's balance with the engine) lifts the laden car up it, plus 3 %
     * rolling drag. 0: the gears as given.
     */
    public double startGrade = 0.5;
    /** The first gear as designed, before {@link #fitStartGear} (0: not fitted yet; set from gears[0] then). */
    public double designFirst = 0;

    // --- sleeping (driverless cars cost nothing when at rest)
    public double sleepSpeed = 0.05, sleepTime = 1.0;

    /** The tuning baseline: a 1.2 t rear-wheel-drive sedan, tier 2. */
    public static CarSpec sedan() {
        CarSpec s = new CarSpec();
        s.finish();
        return s;
    }

    /** A sedan tuned to a tier: 1 = 22 b/s (0→top ≈ 4.9 s), 2 = 27 (3.6 s), 3 = 30 (3.5 s). */
    public static CarSpec tier(int tier) {
        CarSpec s = new CarSpec();
        s.id = "sedan-t" + tier;
        if (tier == 1) { s.topSpeed = 22; s.torqueScale = 0.85; }
        else if (tier == 3) { s.topSpeed = 30; s.torqueScale = 2.5; s.mu = 1.2; }
        s.finish();
        return s;
    }

    /** Fills derived values (inertia from the body boxes) and validates. */
    public CarSpec finish() {
        if (offRoadTopSpeed <= 0) offRoadTopSpeed = topSpeed * 0.82;
        if (inertiaX <= 0 || inertiaY <= 0 || inertiaZ <= 0) {
            double x0 = Double.POSITIVE_INFINITY, y0 = x0, z0 = x0, x1 = Double.NEGATIVE_INFINITY, y1 = x1, z1 = x1;
            for (int b = 0; b < body.length; b += 6) {
                x0 = Math.min(x0, body[b]); y0 = Math.min(y0, body[b + 1]); z0 = Math.min(z0, body[b + 2]);
                x1 = Math.max(x1, body[b + 3]); y1 = Math.max(y1, body[b + 4]); z1 = Math.max(z1, body[b + 5]);
            }
            double w = x1 - x0, h = y1 - y0, l = z1 - z0, k = mass / 12 * 0.8;   // mass concentrated toward the middle
            inertiaX = k * (h * h + l * l);
            inertiaY = k * (w * w + l * l);
            inertiaZ = k * (w * w + h * h);
        }
        fitStartGear();
        validate();
        return this;
    }

    /** Raises the first gear's ratio to what {@link #startGrade} needs (never lowers it). */
    public void fitStartGear() {
        if (gears.length == 0) return;
        if (startGrade <= 0) { if (designFirst > 0) gears[0] = designFirst; return; }
        double r = 0;
        for (Wheel w : wheels) if (w.drive > 0) r = Math.max(r, w.radius);
        double crank = 0.7 * torqueAt(clutchEngageRpm);
        if (r <= 0 || !(crank > 0) || !(finalDrive > 0)) return;
        double sin = startGrade / Math.sqrt(1 + startGrade * startGrade);
        double need = (mass + seats * seatMass) * gravity * (sin + 0.03) * r / (finalDrive * efficiency * crank);
        if (designFirst <= 0) designFirst = gears[0];
        gears[0] = Math.max(designFirst, need);
    }

    /** Drive-share weighted radius of the driven wheels. */
    double driveRadius() {
        double r = 0;
        for (Wheel w : wheels) r += w.drive * w.radius;
        return r;
    }

    /** The engine's braking torque (N·m at the crank): a light car's is limited to what 0.3 g at its wheels takes in first gear. */
    double engineBrake() {
        double first = gears.length > 0 ? gears[0] * finalDrive : 0, dr = driveRadius();
        return first > 0 && dr > 0 ? Math.min(engineBrakeNm, 0.3 * (mass + seatMass) * gravity * dr / (first * efficiency)) : engineBrakeNm;
    }

    /** In the last gear the limiter comes at this many times the top speed: room for the slipstream's 8 % and a descent. */
    static final double OVER_TOP = 1.10;

    /**
     * Spreads the gears to this car's top speed: {@code shares} are the upshifts at full throttle as shares of it, one
     * gear more than shares. The first gear is fitted to the start grade again.
     */
    public void gearTo(double[] shares) {
        double up = shiftUpRpm / redlineRpm;
        gears = new double[shares.length + 1];
        for (int i = 0; i < shares.length; i++) gears[i] = OVER_TOP * up / shares[i];
        gears[shares.length] = 1;
        finalDrive = redlineRpm * 6.283185307179586 / 60 * driveRadius() / (OVER_TOP * topSpeed);
        designFirst = 0;
        fitStartGear();
    }

    /**
     * Solves the air drag and the fade ({@link Box}) for this engine, so that at top speed on a road, in the last gear, the
     * push left is exactly drag and rolling: drag as {@link Box#lift} says, the fade takes the rest. An engine too weak
     * for that much drag gets what it can carry, and no fade.
     */
    public void balance() {
        if (box == null) return;
        double r = driveRadius(), total = gears[gears.length - 1] * finalDrive, rpm = topSpeed / r * total * 60 / 6.283185307179586;
        double friction = engineBrake() * (0.15 + 0.85 * Math.max(0, Math.min(1, (rpm - idleRpm) / (redlineRpm - idleRpm))));
        double perNm = total * efficiency / r, roll = Surfaces.standard().get(Surfaces.ROAD).rolling * mass * gravity;
        double push = torqueAt(rpm) * perNm, air = Math.min(box.lift * mass, push - friction * perNm - roll);
        air = Math.max(air, 0.1 * box.lift * mass);
        drag = air / (topSpeed * topSpeed);
        box.fade = Math.max(0, Math.min(0.95, 1 - (air + roll + friction * perNm) / push));
    }

    // --- limits for the server's cheap envelope check (the validator's re-simulation is the real check)
    /** Highest speed a car can reach on its own power (blocks/s): the road governor's cap. */
    public double maxSpeed() { return topSpeed; }

    /** Highest acceleration from its own engine on flat ground (blocks/s²): the friction limit μ·g, with margin. */
    public double maxAccel() { return mu * 1.2 * gravity * 1.1; }

    /** Highest angular speed the simulation allows (rad/s). */
    public double maxAngular() { return maxAngularSpeed; }

    public Vec3 inertia() { return new Vec3(inertiaX, inertiaY, inertiaZ); }

    public Vec3 comOffset() { return new Vec3(comX, comY, comZ); }

    public int wheelCount() { return wheels.length; }

    public int forwardGears() { return gears.length; }

    /** Engine torque at an rpm (piecewise linear, flat beyond the table's ends), times the tier's scale. */
    public double torqueAt(double rpm) {
        double[] r = torqueRpm, t = torqueNm;
        if (rpm <= r[0]) return t[0] * torqueScale;
        for (int i = 1; i < r.length; i++) {
            if (rpm <= r[i]) return (t[i - 1] + (t[i] - t[i - 1]) * (rpm - r[i - 1]) / (r[i] - r[i - 1])) * torqueScale;
        }
        return t[t.length - 1] * torqueScale;
    }

    /** Rejects a spec that would make the simulation misbehave. */
    public void validate() {
        // the door for specs: no NaN or infinity anywhere (the browser build compares NaN differently, CARS-PLAN
        // § Physics "Determinism"), checked with == only, before any other test compares a field
        Fields finite = new Fields() {
            public double d(String name, double v) {
                if (!M.finite(v)) throw new IllegalStateException("not a finite number: " + name);
                return v;
            }
            public int i(String name, int v) { return v; }
            public boolean b(String name, boolean v) { return v; }
            public double[] da(String name, double[] v) { for (double x : v) d(name, x); return v; }
            public String s(String name, String v) { return v; }
            public int list(String name, int size) { return size; }
            public void enter(int index) { }
            public void exit() { }
        };
        fields(finite);
        if (drift != null) {
            drift.fields(finite);
            if (!(drift.front > 0) || !(drift.rear > 0) || !(drift.rearPeak > 0) || !(drift.lock > 0) || !(drift.rate > 0)
                    || !(drift.rear <= drift.front) || drift.handLow < 1 || drift.handTop < drift.handLow || drift.handTop > gears.length
                    || drift.free != null && (!(drift.free.wide > 0) || !(drift.free.cap > 0) || !(drift.free.stay > 0)))
                throw new IllegalStateException("bad drift handling");
        }
        if (spinCatch != null) {
            SpinCatch c = spinCatch;
            c.fields(finite);
            if (!(c.from > 0) || !(c.full > c.from) || !(c.most > 0) || !(c.slow >= 0) || !(c.fast > c.slow))
                throw new IllegalStateException("bad spin catcher");
        }
        if (drift != null && spinCatch != null) throw new IllegalStateException("a drift car catches its own slides");
        if (box != null) {
            box.fields(finite);
            if (!(box.fade >= 0) || !(box.fade < 1) || !(box.pace > 0) || !(box.pace <= 1) || !(box.rise >= 0) || !(box.rise <= 100) || box.low != 1 && box.low != 2 || !(box.past > 1) || !(box.shiftPull > 0) || !(box.shiftPull <= 1)
                    || !(box.lift >= 0) || !(box.partShift > 0) || !(box.partShift <= 1)) throw new IllegalStateException("bad gearbox");
        }
        if (wheels.length < 2 || wheels.length > 16) throw new IllegalStateException("2..16 wheels");
        if (torqueRpm.length != torqueNm.length || torqueRpm.length < 2) throw new IllegalStateException("torque table");
        if (gears.length < 1) throw new IllegalStateException("gears");
        if (body.length == 0 || body.length % 6 != 0) throw new IllegalStateException("body boxes");
        if (!(mass > 0) || !(topSpeed > 0) || !(gravity > 0) || !(engineInertia > 0)) throw new IllegalStateException("bad numbers");
        double share = 0;
        for (Wheel w : wheels) {
            if (!(w.radius > 0) || !(w.spring > 0) || !(w.inertia > 0) || w.tyres < 1) throw new IllegalStateException("bad wheel");
            share += w.drive;
        }
        if (Math.abs(share - 1) > 1e-9) throw new IllegalStateException("drive shares must sum to 1");
        for (Axle a : axles) {
            if (a.left < 0 || a.right < 0 || a.left >= wheels.length || a.right >= wheels.length || a.left == a.right)
                throw new IllegalStateException("bad axle");
        }
    }

    // ------------------------------------------------------------------------------------------------ fields
    /** Visits every field once, in a fixed order: reading a map, writing bytes, reading bytes (no reflection). */
    interface Fields {
        double d(String name, double v);

        int i(String name, int v);

        boolean b(String name, boolean v);

        double[] da(String name, double[] v);

        String s(String name, String v);

        /** A list of sub-records: returns the size to use; then enter(k)/exit() around each element. */
        int list(String name, int size);

        void enter(int index);

        void exit();
    }

    void fields(Fields f) {
        id = f.s("id", id);
        mass = f.d("mass", mass); gravity = f.d("gravity", gravity); body = f.da("body", body);
        comX = f.d("comX", comX); comY = f.d("comY", comY); comZ = f.d("comZ", comZ);
        originHeight = f.d("originHeight", originHeight);
        inertiaX = f.d("inertiaX", inertiaX); inertiaY = f.d("inertiaY", inertiaY); inertiaZ = f.d("inertiaZ", inertiaZ);
        maxAngularSpeed = f.d("maxAngularSpeed", maxAngularSpeed); angularDamping = f.d("angularDamping", angularDamping);
        int n = f.list("wheels", wheels.length);
        if (n != wheels.length) {
            Wheel[] nw = new Wheel[n];
            for (int k = 0; k < n; k++) nw[k] = k < wheels.length ? wheels[k] : new Wheel();
            wheels = nw;
        }
        for (int k = 0; k < n; k++) { f.enter(k); wheels[k].fields(f); f.exit(); }
        int na = f.list("axles", axles.length);
        if (na != axles.length) {
            Axle[] nx = new Axle[na];
            for (int k = 0; k < na; k++) nx[k] = k < axles.length ? axles[k] : new Axle();
            axles = nx;
        }
        for (int k = 0; k < na; k++) { f.enter(k); axles[k].fields(f); f.exit(); }
        bumpStopRate = f.d("bumpStopRate", bumpStopRate); rollCenterHeight = f.d("rollCenterHeight", rollCenterHeight);
        mu = f.d("mu", mu); kappaPeak = f.d("kappaPeak", kappaPeak); alphaPeak = f.d("alphaPeak", alphaPeak);
        slideRatio = f.d("slideRatio", slideRatio); lowSpeed = f.d("lowSpeed", lowSpeed);
        maxSteerTan = f.d("maxSteerTan", maxSteerTan); steerSpeedRef = f.d("steerSpeedRef", steerSpeedRef);
        steerRate = f.d("steerRate", steerRate);
        torqueRpm = f.da("torqueRpm", torqueRpm); torqueNm = f.da("torqueNm", torqueNm);
        torqueScale = f.d("torqueScale", torqueScale);
        idleRpm = f.d("idleRpm", idleRpm); redlineRpm = f.d("redlineRpm", redlineRpm);
        engineBrakeNm = f.d("engineBrakeNm", engineBrakeNm); engineInertia = f.d("engineInertia", engineInertia);
        driveLock = f.d("driveLock", driveLock);
        clutchNm = f.d("clutchNm", clutchNm); clutchEngageRpm = f.d("clutchEngageRpm", clutchEngageRpm);
        gears = f.da("gears", gears); reverseRatio = f.d("reverseRatio", reverseRatio);
        finalDrive = f.d("finalDrive", finalDrive); efficiency = f.d("efficiency", efficiency);
        shiftUpRpm = f.d("shiftUpRpm", shiftUpRpm); shiftDownRpm = f.d("shiftDownRpm", shiftDownRpm);
        shiftTime = f.d("shiftTime", shiftTime);
        creepSpeed = f.d("creepSpeed", creepSpeed); creepGrade = f.d("creepGrade", creepGrade);
        handbrakeNm = f.d("handbrakeNm", handbrakeNm); coastBrake = f.d("coastBrake", coastBrake); parkGrip = f.d("parkGrip", parkGrip); abs = f.b("abs", abs); tcsSlip = f.d("tcsSlip", tcsSlip);
        topSpeed = f.d("topSpeed", topSpeed); reverseTopSpeed = f.d("reverseTopSpeed", reverseTopSpeed);
        offRoadTopSpeed = f.d("offRoadTopSpeed", offRoadTopSpeed); wadingTopSpeed = f.d("wadingTopSpeed", wadingTopSpeed);
        governorBand = f.d("governorBand", governorBand); drag = f.d("drag", drag);
        overspeedDrag = f.d("overspeedDrag", overspeedDrag);
        fuelCapacity = f.d("fuelCapacity", fuelCapacity); fuelIdle = f.d("fuelIdle", fuelIdle);
        fuelPerBlock = f.d("fuelPerBlock", fuelPerBlock); fuelThrottle = f.d("fuelThrottle", fuelThrottle);
        wearPerMeter = f.d("wearPerMeter", wearPerMeter); wearPerSlipMeter = f.d("wearPerSlipMeter", wearPerSlipMeter);
        wearGripStart = f.d("wearGripStart", wearGripStart); wornGrip = f.d("wornGrip", wornGrip);
        flatRolling = f.d("flatRolling", flatRolling); flatTopSpeed = f.d("flatTopSpeed", flatTopSpeed);
        fluidDrag = f.d("fluidDrag", fluidDrag); buoyancy = f.d("buoyancy", buoyancy);
        stallDepth = f.d("stallDepth", stallDepth); restartTime = f.d("restartTime", restartTime);
        restitution = f.d("restitution", restitution); contactFriction = f.d("contactFriction", contactFriction);
        floorFriction = f.d("floorFriction", floorFriction);
        stepWindow = f.d("stepWindow", stepWindow); stepReach = f.d("stepReach", stepReach); climbMax = f.d("climbMax", climbMax);
        stepWindowSpeed = f.d("stepWindowSpeed", stepWindowSpeed); skidHeight = f.d("skidHeight", skidHeight); edgeGrip = f.d("edgeGrip", edgeGrip);
        seats = f.i("seats", seats); seatMass = f.d("seatMass", seatMass); startGrade = f.d("startGrade", startGrade); designFirst = f.d("designFirst", designFirst);
        sleepSpeed = f.d("sleepSpeed", sleepSpeed); sleepTime = f.d("sleepTime", sleepTime);
    }

    /**
     * A spec from plain data (parsed JSON/YAML: Map, List, Number, Boolean, String), over the sedan defaults; keys are
     * the field names; "wheels"/"axles" are lists of maps. Inertia is derived when absent. Validated.
     */
    public static CarSpec load(Map<String, ?> data) {
        CarSpec s = new CarSpec();
        s.fields(new MapReader(data));
        return s.finish();
    }

    /**
     * A new, validated copy with some fields replaced by plain data (the keys of {@link #load}, top level: any scalar
     * field by its Java name, plus wheels/axles/body/gears/torqueRpm/torqueNm as lists): per-car config. An unknown key or
     * a value of the wrong type throws. New mass or body boxes derive the inertia again. For a launch car use {@link CarGeometry#forCar(String, Map, Map)}:
     * it applies the overrides before the power is calibrated.
     */
    public CarSpec with(Map<String, ?> data) {
        CarSpec s = decode(encode());
        if (data.containsKey("mass") || data.containsKey("body")) s.inertiaX = s.inertiaY = s.inertiaZ = 0;
        if (data.containsKey("gears")) s.designFirst = 0;           // the override's first gear is the new design
        MapReader r = new MapReader(data, true);
        s.fields(r);
        // a typo in a config override must not silently do nothing
        for (String k : data.keySet()) if (!r.read.contains(k)) throw new IllegalArgumentException("unknown car setting: " + k);
        return s.finish();
    }

    /**
     * Exact bytes (doubles as raw bits) for sending the spec to a client. Format 1, 2 with the drift handling after it, or 3 with
     * the spin catcher; 4 more when the gearbox's numbers come last. Every other car's bytes stay what they were (the race
     * records are kept under a hash of them).
     */
    public byte[] encode() {
        Bytes.Writer w = new Bytes.Writer();
        w.i("format", (drift != null ? 2 : spinCatch != null ? 3 : 1) + (box == null ? 0 : 4));
        fields(w);
        if (drift != null) drift.fields(w);
        else if (spinCatch != null) spinCatch.fields(w);
        if (box != null) box.fields(w);
        return w.toBytes();
    }

    public static CarSpec decode(byte[] b) {
        Bytes.Reader r = new Bytes.Reader(b);
        int format = r.i("format", 0);
        if (format < 1 || format == 4 || format > 7) throw new IllegalArgumentException("not a car spec");
        CarSpec s = new CarSpec();
        s.fields(r);
        if ((format & 3) == 2) {
            s.drift = new Drift();
            s.drift.fields(r);
        } else if ((format & 3) == 3) {
            s.spinCatch = new SpinCatch();
            s.spinCatch.fields(r);
        }
        if ((format & 4) != 0) {
            s.box = new Box();
            s.box.fields(r);
        }
        s.validate();
        return s;
    }

    /** Reads fields from nested maps and lists; absent keys keep the current value. */
    private static final class MapReader implements Fields {
        private final java.util.ArrayList<Map<String, ?>> stack = new java.util.ArrayList<>();

        private final boolean strict;
        final java.util.HashSet<String> read = new java.util.HashSet<>();

        MapReader(Map<String, ?> root) { this(root, false); }

        /** strict: a value of the wrong type is an error (unknown keys: checked by the caller against {@link #read}). */
        MapReader(Map<String, ?> root, boolean strict) { stack.add(root); this.strict = strict; }

        private Object get(String k) {
            if (stack.size() == 1) read.add(k);
            return stack.get(stack.size() - 1).get(k);
        }

        private <T> T typed(String k, Object o, Class<T> type, T v) {
            if (type.isInstance(o)) return type.cast(o);
            if (o != null && strict) throw new IllegalArgumentException("car setting " + k + ": not a " + type.getSimpleName() + ": " + o);
            return v;
        }

        public double d(String k, double v) { return typed(k, get(k), Number.class, v).doubleValue(); }

        public int i(String k, int v) { Number o = typed(k, get(k), Number.class, null); return o == null ? v : o.intValue(); }

        public boolean b(String k, boolean v) { return typed(k, get(k), Boolean.class, v); }

        public String s(String k, String v) { return typed(k, get(k), String.class, v); }

        public double[] da(String k, double[] v) {
            Object o = get(k);
            if (!(o instanceof java.util.List)) return v;
            java.util.List<?> l = (java.util.List<?>) o;
            double[] out = new double[l.size()];
            for (int j = 0; j < out.length; j++) out[j] = ((Number) l.get(j)).doubleValue();
            return out;
        }

        public int list(String k, int size) {
            Object o = get(k);
            java.util.List<?> list = o instanceof java.util.List ? (java.util.List<?>) o : null;
            listStack.add(list);
            return list == null ? size : list.size();
        }

        private final java.util.ArrayList<java.util.List<?>> listStack = new java.util.ArrayList<>();

        @SuppressWarnings("unchecked")
        public void enter(int index) {
            java.util.List<?> l = listStack.get(listStack.size() - 1);
            stack.add(l == null ? java.util.Collections.emptyMap() : (Map<String, ?>) l.get(index));
        }

        public void exit() {
            stack.remove(stack.size() - 1);
        }
    }

    /** Exact byte form of {@link #fields}: doubles as raw bits, big-endian. */
    static final class Bytes {
        static final class Writer implements Fields {
            private final java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();

            private void l(long v) { for (int k = 7; k >= 0; k--) out.write((int) (v >>> (k * 8)) & 0xff); }

            public double d(String n, double v) { l(Double.doubleToRawLongBits(v)); return v; }

            public int i(String n, int v) { l(v); return v; }

            public boolean b(String n, boolean v) { out.write(v ? 1 : 0); return v; }

            public double[] da(String n, double[] v) { l(v.length); for (double x : v) d(n, x); return v; }

            public String s(String n, String v) {
                byte[] b = v.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                l(b.length);
                out.write(b, 0, b.length);
                return v;
            }

            public int list(String n, int size) { l(size); return size; }

            public void enter(int index) {}

            public void exit() {}

            byte[] toBytes() { return out.toByteArray(); }
        }

        static final class Reader implements Fields {
            private final byte[] b;
            private int at;

            Reader(byte[] b) { this.b = b; }

            private long l() {
                if (at + 8 > b.length) throw new IllegalArgumentException("truncated car spec");
                long v = 0;
                for (int k = 0; k < 8; k++) v = v << 8 | (b[at++] & 0xffL);
                return v;
            }

            public double d(String n, double v) { return Double.longBitsToDouble(l()); }

            public int i(String n, int v) { return (int) l(); }

            public boolean b(String n, boolean v) { return b[at++] != 0; }

            public double[] da(String n, double[] v) {
                int len = (int) l();
                if (len < 0 || len > 4096) throw new IllegalArgumentException("bad car spec");
                double[] out = new double[len];
                for (int k = 0; k < len; k++) out[k] = d(n, 0);
                return out;
            }

            public String s(String n, String v) {
                int len = (int) l();
                if (len < 0 || len > 256) throw new IllegalArgumentException("bad car spec");
                String s = new String(b, at, len, java.nio.charset.StandardCharsets.UTF_8);
                at += len;
                return s;
            }

            public int list(String n, int size) {
                int len = (int) l();
                if (len < 0 || len > 16) throw new IllegalArgumentException("bad car spec");
                return len;
            }

            public void enter(int index) {}

            public void exit() {}
        }
    }
}
