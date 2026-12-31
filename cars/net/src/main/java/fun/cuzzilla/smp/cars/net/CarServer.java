package fun.cuzzilla.smp.cars.net;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The server's side of smp:car (docs/CARS-PLAN.md § Netcode, "Server"), free of Bukkit so the network simulator runs
 * this very class. The driver's client owns its car's motion; this class
 * <ul>
 * <li>accepts a report only if it follows from the last accepted state: re-simulated with the driver's inputs through
 *     the shared physics, or (no inputs, no sim) checked against the car's limits; otherwise it corrects the driver,</li>
 * <li>limits how fast a client's car clock may run and how many reports it may send,</li>
 * <li>relays accepted states to everyone watching the car,</li>
 * <li>simulates cars itself when nobody is driving, when the driver went silent and while a correction is unanswered,</li>
 * <li>decides car-against-car hits and makes a driver take the share of a hit its client did not show.</li>
 * </ul>
 * Single-threaded: call everything from the server's main thread.
 */
public final class CarServer {
    /** What the server around us provides. */
    public interface Host {
        /** A plugin message to one player. */
        void send(long player, byte[] msg);

        /** The authoritative position changed (move the vanilla entities, at most once a tick is enough). */
        void moved(int car, CarView s);

        /** Two cars hit (once per hit): normal impulse in N·s and closing speed in m/s. For damage, sound, wear. */
        void crash(int a, int b, double impulse, double closing);

        /** A player's client asks to get into a car (seat 255 = any) or out of the one it is in (car 0). */
        void seat(long player, int car, int seat);

        /** A player's client asks for the menu of the car it sits in (at most 4 a second; the host checks the seat). */
        /**
         * About how long a message takes to reach this player, ms (half the ping; 0 = not known). Used when a pushed
         * car goes back to its own driver: it is handed over where it will be when the hand-over arrives.
         */
        default int latencyMs(long player) {
            return 0;
        }

        /** This player's client said hello with another protocol version (once per connection): it gets no car messages. */
        default void outdated(long player, int version) {
        }

        default void menu(long player) {
        }

        /**
         * A player's client tells what it swallowed, so the host can answer in words (C_NOTE; reason:
         * {@link Net#NOTE_ARMED_CLICK} = the driver clicked with a weapon in hand). At most one a second per player
         * reaches here, known reasons only; the host checks that it fits (the seat, the hand). Nothing of a car changes.
         */
        default void note(long player, int reason) {
        }

        /**
         * A player's client picked a car it draws (C_PICK): the button ({@link Net#PICK_USE}, {@link Net#PICK_OFF_HAND})
         * and the point in the car's own coordinates, blocks. Only for a car that exists and this player watches, at
         * most one per pickMs per player. The netcode checks nothing else and changes nothing: reach, line of sight,
         * the hand and what the click does are the host's to check.
         */
        default void pick(long player, int car, int button, double x, double y, double z) {
        }

        /**
         * Something threw while this player's message (its type, {@link Net}) was handled: state bytes the physics core
         * refused, or a bug of ours, the host's rules included. The message is dropped and counted as malformed either
         * way; this is so that it leaves a trace. As often as a client sends such a message: the host limits its log.
         */
        default void failed(long player, int type, RuntimeException e) {
        }

        /** The driver pressed the horn (at most once per hornMs; the watchers' S_FX went out). */
        default void horn(int car) {
        }
    }

    /** Every tolerance in one place (config: cars.net.*). */
    public static final class Tuning {
        /** Re-simulate each report with the driver's inputs (false: limits only, e.g. when the CPU is short). */
        public boolean resim = true;
        /**
         * A report within these of the server's own re-simulation is right, and the server carries on from ITS result,
         * not from the claim: the physics is deterministic, an honest client's claim is the same state bit for bit, and a
         * dishonest one's difference never enters what the server holds. The slack only decides when a client that has
         * drifted (a rounding difference between the two machines, should there ever be one) is put back.
         */
        public double posTight = 0.05, velTight = 0.3, rotTight = 0.03;
        /**
         * The driver's car clock against the server's: it started when the server said DRIVE, so an honest client is
         * always a little behind real time (by its latency; by more after a stall, and then it catches up in a burst).
         * A report may be at most clockLead seconds AHEAD of real time; the allowance grows by clockSlack − 1 a second
         * (browser clocks drift); a client more than clockBehind seconds behind is counted as that far behind, so
         * nobody can save up time by standing still and spend it driving fast.
         */
        public double clockSlack = 1.02, clockLead = 0.1, clockBehind = 1.5;
        /**
         * Time beyond clockBehind is not lost for steps with nothing pressed: up to this much of it (the takeover's
         * 2.5 s and a beat, less clockBehind), for ladderMs after the report that was that far behind. A client whose
         * line was silent sends what the server's own stand-in ran (Predictor.advance: the controls held for half a
         * second, then nothing pressed), and those steps are no driving saved up. Withheld driving stays capped at
         * clockBehind. Without this a silence of 1.6 to 2.5 s cost an honest driver a "rate" correction.
         */
        public double clockLadder = 1.25;
        public int ladderMs = 1500;
        /**
         * A second "rate" correction within rateAgainMs of the last: the car stays ours for rateHoldMs whatever the
         * client answers. One stall is one correction and the driver's clock is on ours after it; a clock that runs
         * fast is back over the allowance a quarter of a second later, and would drive in between.
         */
        public int rateAgainMs = 5000, rateHoldMs = 5000;
        /** Reports per second and how many may arrive at once. */
        public double reportsPerSec = 45, reportBank = 150;
        /** Most steps one report may cover with inputs before the server stops re-simulating it. */
        public int maxResimSteps = 360;
        /** Limits check: speed above maxSpeed × this + 1 is refused. */
        public double speedFactor = 1.2;
        /** A moving car whose driver has said nothing for this long is simulated here for the watchers ... */
        public int silentMs = 150;
        /** ... on the controls it last held for this long, then with nothing pressed ... */
        public int holdInputMs = 500;
        /** ... and after this long the server takes the car over (the driver is corrected when it comes back). */
        public int takeoverMs = 2500;
        /** While a correction is unanswered and the car still moves, the correction is renewed this often. */
        public int renewMs = 500;
        /**
         * A car the server simulates (nobody drives it, or its driver went silent) is no longer stepped once it has been
         * at rest for this many of its own steps in a row (a second): it sleeps. Steps, not time: a tick that comes late
         * on a loaded machine owes more steps at once, and a rule in wall-clock time (1000 ms at rest, until
         * 2026-12-22) froze the same drop into the same ravine one step apart. What the simulation holds must not
         * depend on when the ticks came.
         */
        public int restSteps = Net.STEP_HZ;
        /** Car against car: how long a driver has to show its share of a hit before it is corrected. */
        public int judgeMs = 250;
        /** ... hits smaller than this (m/s of velocity change) are left to the clients. */
        public double judgeMin = 0.75;
        /** ... and a driver is corrected when it shows less than its share by more than max(abs, rel × share). */
        public double judgeAbs = 1.0, judgeRel = 0.35;
        /** A claimed touch is believed if the other car was this close at any time in the last rewindMs. */
        public int rewindMs = 350;
        public double rewindGrow = 0.3;
        /**
         * A new record holds from the step the driver's client will be at when it arrives (by the car's race clock and
         * the measured round trip) plus this margin, ms: a packet sent again, a report interval, a tick.
         */
        public int modsMarginMs = 150;
        /** The horn sounds at most this often, and a menu is answered at most this often. */
        public int hornMs = 1000, menuMs = 250;
        /** A client's note (C_NOTE) reaches the host at most this often per player. */
/** A car nobody controls is stopped with the foot brake first (false: the handbrake alone, as until 2026-12-22; for measuring). */
        public boolean stopBrake = true;
                public int noteMs = 1000;
        /** A client's pick (C_PICK) reaches the host at most this often per player (a held click repeats every 4 ticks). */
        public int pickMs = 50;
        /**
         * Pushing: a driverless car is given to a driver whose car comes within towMargin blocks plus towLook seconds
         * of its speed, and the driver's round trip of it on top (so the hand-over is there before the bumpers are), and taken back when it
         * has been further away than that for towApartMs.
         */
        public double towMargin = 0.5, towLook = 0.9, towMarginMax = 12;
        public int towApartMs = 500;
        /**
         * Two driven cars that touch become one simulation here (see Joint): within shoveMargin blocks of each other,
         * or on their way to be within the next shoveLook seconds, for shoveMs. A step waits for a late driver's
         * inputs at most shoveWaitMs behind real time. Over when they are shoveApart blocks apart for shoveApartMs.
         * While both stand with the same controls held, the drivers hear the state only every shoveQuietMs.
         */
        public double shoveMargin = 0.25, shoveLook = 0.9, shoveStay = 0.5, shoveApart = 0.5;
        /** ... and each driver's clock is known from at least shoveReports reports (a new driver sends 20 in its first second). */
        public int shoveReports = 20;
        /** What a car may gain on its straight path while we look ahead (m/s²: a hard launch). */
        public double shoveAccel = 12;
        /** A driver is sent the time every tick for its first 32 answers, then every timeMs; its link counts as timed from shoveEchoes answers on. */
        public int timeMs = 1000, shoveEchoes = 16;
        /** Every driver hears from us at least this often (S_BEAT): its client takes a longer silence for a dead line (Predictor.heard). */
        public int beatMs = 250;
        /** A driver hears at least this often where the other cars' clocks stand (S_CLOCKS). */
        public int clocksMs = 250;
        /** ... while another driven car is within timeRange blocks (3 s at 40 m/s closing). */
        public double timeRange = 128;
        public int shoveMs = 100, shoveWaitMs = 400, shoveApartMs = 1500, shoveQuietMs = 1000;
        /**
         * ... or this long, while no other car of the simulation can be reached in the time waited: nothing is lost by it, and the
         * old keys would shove the car. Everybody who watches hears a stand-in meanwhile (standIn).
         */
        public int shoveRoomMs = 1000;
        /** A car coming into a joint simulation: how much later than its quickest trip its last report may have arrived (see enter). */
        public int soloSlackMs = 150;
        /** False: never (two drivers in contact stay the judged case). */
        public boolean shove = true;
        /** Reports may go on naming a pushed car we took back at once for this long (see Car.ghost). */
        public int ghostMs = 1500;
    }

    public static final int DRIVEN = 0, SILENT = 1, TAKEN = 2, FREE = 3, ASLEEP = 4;
    /** Nobody drives it and a driver's car pushes it: it lives in that driver's simulation (see {@link Push}). */
    public static final int TOWED = 5;
    /** Its driver and another driver's car lean on each other: both live in one simulation here (see {@link Joint}). */
    public static final int JOINT = 6;
    private static final int JIN = 512;
    private static final int HIST = 16;

    public final class Car {
        public final int id;
        public final CarSpec spec;
        public int world;
        /** For ADD: the vanilla root entity's id, the model and the paint. */
        public int entity, paint;
        public String model = "";
        /** For ADD: the physics core's CarSpec.encode() (the client builds its simulation from these exact bytes). */
        public byte[] physSpec = new byte[0];
        /** For ADD: the odometer (tenths of a block), kept current by the survival layer. */
        public long odometer;
        public long driver;
        public int mode = ASLEEP;
        /** The authoritative state right now, as a view; {@link #sim} holds the same state exactly. */
        public final CarView now = new CarView();
        final CarSim sim;
        /** The state the next report is checked against (the last accepted one, or the last correction): exact + view. */
        byte[] baseExact;
        final CarView base = new CarView();
        /** The last accepted state that was not touching another car. */
        final CarView pre = new CarView();
        int epoch, track, pending, nextCorr;
        long lastReportMs, renewedMs, lastStepMs, beatMs, clocksMs;
        int clocksTold;
        /** What the last S_BEAT said (−1: none yet), and why the correction that is pending was sent. */
        int beatSaid = -1, pendingWhy;
        /** Steps in a row that ended at rest (counted step by step while the server simulates it). */
        int restSteps;
        double clock, clockMs = -1, reports, reportsMs = -1, stepOwed;
        /** Seconds of the clock that only steps with nothing pressed may still use (Tuning.clockLadder), and since when. */
        double ladderCredit;
        long ladderAtMs, lastRateMs = Long.MIN_VALUE / 2, rateHoldUntilMs = Long.MIN_VALUE;
        int simInput, clockSeq;
        final Set<Long> watchers = new HashSet<>();
        final CarView[] hist = new CarView[HIST];
        final long[] histMs = new long[HIST];
        int histN;
        int modsVersion, modsApplied;
        /** People push it by hand until then: its brakes are off. */
        long pushedMs = Long.MIN_VALUE;
        /** The quickest a report has come lately (server ms minus its clock), so a held-up one can be told; -1 = none yet. */
        double lateBase;
        long lateMs = -1;
        /** The step our base is at was run by the driver's client no earlier than this (server ms): when the report with it came, less the quickest trip and soloSlackMs. */
        double baseRanMs = Double.NEGATIVE_INFINITY;
        int lateN;
        /**
         * The driver's step clock against ours, for lining two drivers up (ranAt): the quickest of the last 64 reports
         * (3 s of driving). Not lateBase: that one creeps up by the clock rule's allowance, 20 ms a second.
         */
        final double[] offs = new double[64];
        double offMin;

        void clocked(double offset) {
            offs[(lateN - 1 & 0x7fffffff) % offs.length] = offset;
            offMin = offset;
            for (int i = 0; i < Math.min(lateN, offs.length); i++) {
                offMin = Math.min(offMin, offs[i]);
            }
        }
        /** The records from a step after our base on, in step order (a ramp sends one every few ticks). */
        final java.util.ArrayList<Mods> modsQueue = new java.util.ArrayList<>();
        /** The race clock's floor: its offset when setModsAt last named a step (NaN: never); it never goes lower. */
        double raceFloor = Double.NaN;
        long contactUntilMs;
        /** The car of the hit that set contactUntilMs. */
        int contactCar;
        boolean resync;
        /** Pushing: the car that pushes this one; has its driver's client taken it into its reports yet; is it on its way out. */
        Car towedBy;
        boolean joined, untowing;
        long apartSinceMs = -1, groupHitMs;
        /** The cars this one pushes, in the order they were attached. */
        final List<Car> pushing = new ArrayList<>();
        long idleSinceMs = -1;
        /**
         * Cars we took back from this driver at once (their own driver put a pedal down, a third car hit them...):
         * its reports still on their way name them, pushed as before. Those reports are taken like a touch (the car's
         * limits, not our re-simulation) until one comes without the car.
         */
        final int[] ghost = new int[4];
        final long[] ghostMs = new long[4];
        int ghosts;
        double wheelBudget;
        /**
         * In a joint simulation: the step at which the pair stepping starts for this car, the step simulated so far,
         * the newest step its driver's inputs are known for, the newest input, the one the last step used, and the
         * inputs by step.
         */
        Joint joint;
        double soloX, soloY, soloZ;
        int jS0, jAt, jHave, jLast, jUsed, jFrom, jTold = -1;
        /** Leaving a joint simulation because its driver got out (see leaveJoint). */
        boolean jParked;
        /** Until then nothing of this driver's is late (the start has to reach it and its first inputs us); apart from every other member since. */
        double jGraceMs;
        long jApartMs = -1;
        int[] jIn;
        /**
         * While the group waits longer than shoveWaitMs for keys: the stand-in the watchers hear (its exact state and step; null: none),
         * and afterwards the step up to which its driver's own line is told as the driver's word, over the stand-in's (-1: past it).
         */
        byte[] jGuess;
        int jGuessAt, jBack = -1;

        public Car towedBy() {
            return towedBy;
        }
        long hornMs = Long.MIN_VALUE / 2;
        CarCodec.Status status;

        Car(int id, CarSpec spec, CarSim sim) {
            this.id = id;
            this.spec = spec;
            this.sim = sim;
            for (int i = 0; i < HIST; i++) {
                hist[i] = new CarView();
            }
        }

        public int epoch() {
            return epoch;
        }

        public boolean awaitingAck() {
            return pending != 0;
        }
    }

    /**
     * Driven cars in contact (docs/CARS-PLAN.md § Netcode, "Two driven cars meeting"): two to JOINT_MAX of them,
     * stepped here together on every driver's inputs, in car id order (here and in every client). Group step k
     * stands for server time tau + k steps; member c is at its own step c.jS0 + k then, and is stepped with the
     * group from group step c.jFrom on (before that it runs alone up to there, on its own driver's inputs).
     */
    private static final class Joint {
        final List<Car> cars = new ArrayList<>();        // by car id
        double tau;
        int n;                                           // group steps done
        long hitMs, startMs, snapMs, stateMs, waitMs = Long.MAX_VALUE;
        /** Another joint this one is to become one with (two pairs that met), when their clocks stand together. */
        Joint partner;
        long partnerMs;
        /** Group steps in a row after which two of its cars stood deeper than DEEP into each other. */
        int deepRun;
        /** The last snapshots that went out to the watchers were of cars standing quiet. */
        boolean saidQuiet;

        double time() {
            return tau + n * STEP_MS;
        }

        boolean active(Car c) {
            return c.jFrom <= n && c.jAt == c.jS0 + n;
        }
    }

    private final List<Joint> joints = new ArrayList<>();
    private final Map<Long, Long> leaning = new HashMap<>();
    private final CarCodec.Joint jmsg = new CarCodec.Joint();
    /** Joint simulations begun, ended, C_INPUT messages taken, pair steps run, steps run on a late driver's last input. */
    public int jointsBegun, jointsEnded, inputsTaken, jointSteps, jointLateSteps;
    /** Cars that left a joint simulation; joint simulations that became one with another. */
    private final double[] stopV = new double[3];
    public int jointsLeft, jointsMerged;
    /** Reports whose clock had jumped past ours (see report): re-simulated over the steps they carry. */
    public int clockJumps;
    /** Cars held after a second rate correction within Tuning.rateAgainMs (an honest driver never meets it). */
    public int rateHolds;
    /** S_BEAT messages sent. */
    public int beats;
    /** The most steps a car ran alone on its way into a joint simulation (see enter). */
    public int soloLongest;
    /** Joint simulations that ended with the emptied car handed to the driver that was left, as a pushed car. */
    public int jointsHanded;
    /**
     * The deepest any two cars of a joint simulation stood into each other after one of its steps (blocks, the bodies'
     * boxes as {@link Collide} has them; the /cars debug line, the tests). Read step by step: the states the server
     * publishes once a tick catch a touch of a few steps or miss it by when the tick falls.
     */
    public double jointDeepest;
    /**
     * The most group steps in a row after which two cars of a joint simulation still stood more than {@link #DEEP}
     * into each other (a car that ran alone into the group is pushed out of the other in a few), and the furthest a car
     * ran alone on its way into a joint simulation (blocks, start to end of its solo steps; see enter). Tests.
     */
    public int jointDeepSteps;
    public double soloRan;
    /** Deeper than two cars pressed together come to rest at (0.011 to 0.012 for every launch car): blocks. */
    public static final double DEEP = 0.02;
    private final CarView[] jView = new CarView[Net.JOINT_MAX];
    private final Collide.Contact jContact = new Collide.Contact();

    /** A hit in progress between two cars. */
    /** A record of the server-owned values and the car step from which it holds (on both sides, in every replay). */
    private record Mods(int version, byte[] blob, long ms, int from) {
    }

    private static final class Hit {
        Car a, b;
        long startMs, lastMs;
        boolean judged;
        // each car's share of the hit: the velocity and spin change the server expects
        final double[] dva = new double[6], dvb = new double[6];
        final CarView preA = new CarView(), preB = new CarView();
    }

    public final Tuning tune = new Tuning();
    private final Host host;
    private final Map<Integer, Car> cars = new HashMap<>();
    private final List<Car> order = new ArrayList<>();
    private final Map<Long, Hit> hits = new HashMap<>();
    private final Set<Long> hello = new HashSet<>();
    private final Set<Long> outdated = new HashSet<>();
    /** A driver's link, timed by our own echo (S_TIME / C_TIME): the quickest of the last round trips. */
    private static final class Clock {
        final int[] sent = new int[16];
        final boolean[] open = new boolean[16];
        final double[] rtt = new double[32];
        int sentN, rttN;
        double rttMin = Double.NaN;
        long lastSentMs = Long.MIN_VALUE / 2;
    }

    private final Map<Long, Clock> clocks = new HashMap<>();

    /** Another driven car within timeRange: only then two step clocks may have to be lined up. */
    private boolean driverNear(Car c) {
        for (int i = 0; i < order.size(); i++) {
            Car o = order.get(i);
            if (o != c && o.driver != 0 && o.world == c.world) {
                double dx = o.now.px - c.now.px, dy = o.now.py - c.now.py, dz = o.now.pz - c.now.pz;
                if (dx * dx + dy * dy + dz * dz < tune.timeRange * tune.timeRange) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean timed(long player) {
        Clock k = clocks.get(player);
        return k != null && k.rttN >= tune.shoveEchoes;
    }

    public int timesSent, timesTaken;
    private final CarCodec.StateMsg msg = new CarCodec.StateMsg();
    private final CarView re = new CarView(), claim = new CarView(), tmpA = new CarView(), tmpB = new CarView();
    private final Collide.Contact contact = new Collide.Contact();
    private final Push push = new Push();
    private final CarSim[] gSims = new CarSim[1 + Net.MAX_PUSHED];
    private final CarSpec[] gSpecs = new CarSpec[1 + Net.MAX_PUSHED];
    private final int[] gInputs = new int[1 + Net.MAX_PUSHED];
    private final Car[] gCars = new Car[1 + Net.MAX_PUSHED];
    private final int[] gAt = new int[1 + Net.MAX_PUSHED];
    private final CarView[] gClaim = {new CarView(), new CarView()};
    public int tows, untows;

    /** Whether this player's client is kept posted about the car (also for the host's checks and tests). */
    public boolean watches(long player, int car) {
        Car c = cars.get(car);
        return c != null && c.watchers.contains(player);
    }

    /** Counters (the /cars debug line, the tests). */
    private final Map<Long, Long> menuAt = new HashMap<>(), noteAt = new HashMap<>();
    /** C_NOTE messages passed to the host, and those over the limit or with a reason we do not know (dropped, no error). */
    public int notes, notesDropped;
    /** C_PICK messages passed to the host, and those dropped (too many, a car the player does not watch, a button we do not know). */
    public int picks, picksDropped;
    private final Map<Long, Long> pickAt = new HashMap<>();
    public int accepted, corrected, dropped, ignoredStale, malformed, resimSteps, takeovers, crashes, crashCorrections;
    public final int[] correctedWhy = new int[8];

    public CarServer(Host host) {
        this.host = host;
    }

    // ------------------------------------------------------------------ cars and who sees them

    /**
     * A car exists from now on. {@code sim} is its simulation in the server's world, already holding the car's saved
     * state (or a fresh one); {@code at} places it (pose and motion).
     */
    public Car add(int id, CarSpec spec, CarSim sim, CarView at, long nowMs) {
        Car c = new Car(id, spec, sim);
        sim.motion(at);
        sim.view(c.now);
        c.now.seq = at.seq;
        c.now.input = at.input;
        c.base.set(c.now);
        c.baseExact = sim.save();
        c.pre.set(c.now);
        c.lastStepMs = nowMs;
        c.mode = c.now.atRest() ? ASLEEP : FREE;
        cars.put(id, c);
        order.add(c);
        return c;
    }

    public void remove(int id) {
        Car c = cars.remove(id);
        if (c == null) {
            return;
        }
        if (c.joint != null) {
            leaveJoint(c, c.lastReportMs);
        }
        order.remove(c);
        if (c.towedBy != null) {
            release(c, 0);
        }
        while (!c.pushing.isEmpty()) {
            release(c.pushing.get(0), 0);
        }
        byte[] m = CarCodec.remove(id);
        for (long w : c.watchers) {
            host.send(w, m);
        }
        if (c.driver != 0 && !c.watchers.contains(c.driver)) {
            host.send(c.driver, m);
        }
        hits.values().removeIf(h -> h.a == c || h.b == c);
    }

    /** How many cars the joint simulation this car is in has (0: it is in none). */
    public int jointSize(int car) {
        Car c = cars.get(car);
        return c == null || c.joint == null ? 0 : c.joint.cars.size();
    }

    public Car car(int id) {
        return cars.get(id);
    }

    public List<Car> cars() {
        return order;
    }

    /** The player's client can see the car now (entity tracking): describe it and keep it posted. */
    public void watch(long player, int id) {
        Car c = cars.get(id);
        if (c == null || !hello.contains(player) || !c.watchers.add(player)) {
            return;
        }
        CarCodec.Add a = new CarCodec.Add();
        a.car = id;
        a.entity = c.entity;
        a.model = c.model;
        a.paint = c.paint;
        a.spec = c.spec;
        a.physSpec = c.physSpec;
        a.track = c.track;
        a.state.set(c.now);
        a.odometer = c.odometer;
        host.send(player, CarCodec.add(a));
        if (c.status != null) {
            host.send(player, CarCodec.status(c.status));
        }
    }

    /**
     * The driver's client gets the wheel again from the car as it is now: the takeover a new driver gets (S_RELEASE of
     * the old run, a new epoch, S_DRIVE), with the same driver; reports of the old run are dropped by their epoch. For
     * the host, right after it shows a driver the car ({@link #watch}): a client takes S_DRIVE only for a car it knows,
     * so a driver seated in a car their client did not know yet (placed far away and seated at once, before Paper
     * tracked it for them) sat with no wheel while the server kept them as the driver (racing's e2e, 2026-12-23).
     */
    public void redrive(int id, long nowMs) {
        Car c = cars.get(id);
        if (c == null || c.driver == 0) {
            return;
        }
        long driver = c.driver;
        setDriver(id, 0, nowMs);
        setDriver(id, driver, nowMs);
        redrives++;
    }

    /** How many times a driver was handed the wheel again by {@link #redrive} (for the tests). */
    public int redrives;

    /**
     * The car's status for everyone who sees it: sent when a watcher could tell the difference (health in steps of 1 %),
     * so it may be called every tick. The object is kept: hand over a new one each time.
     */
    public void setStatus(int id, CarCodec.Status s) {
        Car c = cars.get(id);
        if (c == null || c.status != null && !s.differs(c.status)) {
            return;
        }
        s.car = id;
        c.status = s;
        c.paint = s.paint;
        byte[] m = CarCodec.status(s);
        for (long w : c.watchers) {
            host.send(w, m);
        }
    }

    public void unwatch(long player, int id) {
        Car c = cars.get(id);
        if (c != null && c.watchers.remove(player)) {
            if (c.towedBy != null && c.towedBy.driver == player) {
                release(c, c.towedBy.lastReportMs);
            }
            host.send(player, CarCodec.remove(id));
        }
    }

    /** The player left the server. */
    public void quit(long player, long nowMs) {
        hello.remove(player);
        outdated.remove(player);
        clocks.remove(player);
        menuAt.remove(player);
        noteAt.remove(player);
        pickAt.remove(player);
        for (Car c : order) {
            c.watchers.remove(player);
            if (c.driver == player) {
                setDriver(c.id, 0, nowMs);
            }
        }
    }

    public boolean saidHello(long player) {
        return hello.contains(player);
    }

    /**
     * Who drives (0 = nobody). The new driver's client starts from the car's state as it is this instant, moving or
     * not, on the car's own clock, so nothing jumps for anyone; a car that loses its driver rolls on here.
     */
    public void setDriver(int id, long player, long nowMs) {
        if (player != 0 && !hello.contains(player)) {
            player = 0;                                  // a client that does not speak this protocol drives nothing
        }
        Car c = cars.get(id);
        if (c == null || c.driver == player) {
            return;
        }
        boolean handed = false;
        if (c.joint != null && player == 0 && c.joint.active(c) && c.joint.cars.size() >= 3 && drivers(c.joint, c) >= 1) {
            // Its driver gets out of a group of three or four in which someone still drives: the car stays a member,
            // on the handbrake with its engine off, until the group is over for it (apart from every other member,
            // or nobody drives any more). Taken out, the cars leaning on it met it again as a parked car a few steps
            // on: they went 0.03 to 0.06 block there and back on the server. (Of two cars, protocol 5 hands the
            // emptied one to the driver that is left, see leaveJoint.)
            Joint g = c.joint;
            long was = c.driver;
            host.send(was, CarCodec.release(id));
            takeMods(c);
            c.sim.engine(false);
            c.driver = 0;
            c.pending = 0;
            c.jHave = c.jAt;                             // (what it sent ahead of the group's step is nobody's driving)
            jointsStayed++;
            for (Car o : g.cars) {                       // its picture of every member starts again from here
                if (o.watchers.contains(was)) {
                    host.send(was, CarCodec.snap(o.id, o.track, Net.SNAP_SERVER, o.now));
                }
            }
            return;
        }
        if (c.joint != null) {
            if (player == 0) {
                c.sim.engine(false);                     // (before the other driver is handed its state)
                c.jParked = true;
            }
            leaveJoint(c, nowMs);
            c.jParked = false;
            handed = c.towedBy != null;                  // (the end of the joint made it the other driver's pushed car)
        }
        if (c.towedBy != null && !handed) {
            release(c, nowMs, false);                    // someone takes (or leaves) the wheel of a car being pushed
        }
        while (!c.pushing.isEmpty()) {
            release(c.pushing.get(0), nowMs);            // what it pushed rolls on by itself
        }
        if (c.driver != 0) {
            host.send(c.driver, CarCodec.release(id));
        }
        if (c.mode == DRIVEN) {                          // our simulation holds the driver's last word: carry on from then
            c.lastStepMs = c.lastReportMs;
            c.simInput = CarInput.coast(c.now.input);
            c.stepOwed = 0;
        }
        takeMods(c);                                     // nobody is left to name them
        c.driver = player;
        c.epoch = c.epoch + 1 & 0xff;
        c.pending = 0;
        if (player == 0) {
            c.sim.engine(false);
            if (!handed) {
                c.mode = FREE;
            }
            c.restSteps = 0;
            return;
        }
        if (c.mode == ASLEEP) {
            c.resync = true;                             // its clock stood still while it slept
        } else if (c.mode != DRIVEN) {
            simulate(c, nowMs);                          // up to this instant
        }
        c.sim.engine(true);
        c.mode = DRIVEN;
        c.base.set(c.now);
        c.baseExact = c.sim.save();
        c.pre.set(c.now);
        c.lastReportMs = nowMs;
        c.baseRanMs = nowMs - tune.soloSlackMs;
        c.clock = 0;
        c.clockSeq = c.now.seq;
        c.clockMs = nowMs;
        c.lateMs = -1;
        c.raceFloor = Double.NaN;                        // (another driver, another step clock)
        sound(c);
        host.send(player, CarCodec.drive(id, c.epoch, c.now.seq, c.now.input, c.baseExact));
    }

    /**
     * Server-owned values changed (fuel, wear, wrecked...). They hold from a car step on, the same on both sides and
     * in every replay: the step the driver's client will be at when the message reaches it (by the car's race clock,
     * see {@link #serverMs}, and the measured round trip) plus {@link Tuning#modsMarginMs}. A car nobody drives takes
     * them at once.
     */
    public void setMods(int id, byte[] blob, long nowMs) {
        Car c = cars.get(id);
        if (c == null) {
            return;
        }
        int from = Integer.MIN_VALUE;
        if (c.driver != 0 && c.lateMs >= 0) {
            Clock k = clocks.get(c.driver);
            double rtt = k == null || M.nan(k.rttMin) ? 2.0 * host.latencyMs(c.driver) : k.rttMin;
            // (+ one lost segment sent again: TCP's least retransmission timeout, 200 ms, or three one-way trips. Not a
            // window for a cheat: whoever hears it sooner still has to take it at that step, or is corrected)
            double resend = Math.max(200, 1.5 * rtt);
            from = (int) Math.ceil((nowMs - c.lateBase + rtt + resend + tune.modsMarginMs) / STEP_MS - 1e-9);
            // (never before one already on its way: a quicker report in between makes this step earlier, and the older
            // values would come after the newer ones and stay)
            if (!c.modsQueue.isEmpty()) {
                from = Math.max(from, c.modsQueue.get(c.modsQueue.size() - 1).from);
            }
        }
        modsFrom(c, blob, from, nowMs);
    }

    /**
     * For racing (a grid's release, a penalty, a time trial's start): the values hold from the step that is
     * {@code serverMs} on this car's race clock ({@link #serverMs}), so every car of a grid switches at the same server
     * instant whatever its ping. Call it at least a round trip and a margin ahead (the lead is returned, ms: what the
     * driver's client has between hearing it and the step; below a round trip it hears it late and its car is corrected
     * once). A car nobody drives takes the values at once (returns 0); a car whose driver has sent nothing yet, too.
     */
    public double setModsAt(int id, byte[] blob, double serverMs, long nowMs) {
        Car c = cars.get(id);
        if (c == null) {
            return 0;
        }
        if (c.driver == 0 || c.lateMs < 0) {
            modsFrom(c, blob, Integer.MIN_VALUE, nowMs);
            return 0;
        }
        c.raceFloor = raceBase(c);                       // (from here the race clock never reads earlier)
        int from = (int) Math.ceil((serverMs - c.raceFloor) / STEP_MS - 1e-9);
        modsFrom(c, blob, from, nowMs);
        Clock k = clocks.get(c.driver);
        double rtt = k == null || M.nan(k.rttMin) ? 2.0 * host.latencyMs(c.driver) : k.rttMin;
        return serverMs - nowMs - rtt / 2;
    }

    /**
     * THE race clock: the server time (ms) at which this car's step {@code seq} counts as run. Its driver's step clock
     * against ours at the low edge of its reports' timing ({@code lateBase}), and from a {@link #setModsAt} on never
     * below what it was then: monotonic in seq, and a client that holds its reports back is never credited earlier
     * than they imply (its whole run shifts by the delay; dropping the delay later does not take it back). NaN while
     * nobody drives the car or its driver has not reported yet.
     * Race timing (start, splits, finish) is read from this, or from arrival, never from a time a client states.
     */
    public double serverMs(int id, int seq) {
        Car c = cars.get(id);
        return c == null || c.driver == 0 || c.lateMs < 0 ? Double.NaN : seq * STEP_MS + raceBase(c);
    }

    /** The race clock's offset: the low edge of the driver's reports' timing, never below the floor setModsAt left. */
    private static double raceBase(Car c) {
        return M.nan(c.raceFloor) ? c.lateBase : Math.max(c.lateBase, c.raceFloor);
    }

    private void modsFrom(Car c, byte[] blob, int from, long nowMs) {
        if (c.towedBy != null) {
            release(c, nowMs);                           // (it is attached again, with the new values, at the next tick)
        }
        c.modsVersion = c.modsVersion % 255 + 1;
        if (c.driver == 0 && c.joint == null) {
            c.sim.mods(blob);                            // a car nobody drives: at once
            c.modsApplied = c.modsVersion;
            return;
        }
        int at = simSeq(c);
        // (too late for a step our base holds: from the next one on; a client that ran past it is corrected for it)
        from = Math.max(from, c.base.seq + 1);
        int i = c.modsQueue.size();
        while (i > 0 && c.modsQueue.get(i - 1).from > from) {
            i--;
        }
        c.modsQueue.add(i, new Mods(c.modsVersion, blob, nowMs, from));
        if (at >= from) {
            c.sim.mods(blob);                            // our own run is past that step already: it takes them now
            c.modsApplied = c.modsVersion;
        }
        if (c.driver != 0) {
            host.send(c.driver, CarCodec.mods(c.id, c.modsVersion, from, blob));
        }
    }

    /** The step our simulation of the car stands at. */
    private int simSeq(Car c) {
        return c.joint != null ? c.jAt : c.mode == DRIVEN ? c.base.seq : c.now.seq;
    }

    /** Before our simulation runs step {@code seq}: the records that hold from it on (and those our base holds go). */
    private void modsAt(Car c, int seq) {
        for (int i = 0; i < c.modsQueue.size(); i++) {
            Mods q = c.modsQueue.get(i);
            if (q.from == seq) {
                c.sim.mods(q.blob);
                c.modsApplied = q.version;
            }
        }
        dropMods(c);
    }

    /** Records at or before the step our base is at are in baseExact (and in every state we send from it). */
    private void dropMods(Car c) {
        while (!c.modsQueue.isEmpty() && c.modsQueue.get(0).from <= c.base.seq) {
            c.modsQueue.remove(0);
        }
    }

    /** A new driver's step clock is another: what was waiting is taken at once. */
    private void takeMods(Car c) {
        for (Mods q : c.modsQueue) {
            if (q.from > simSeq(c)) {
                c.sim.mods(q.blob);
                c.modsApplied = q.version;
            }
        }
        c.modsQueue.clear();
    }

    /** How many versions of the server-owned values the driver has not switched to yet (0 = the simulation holds them all). */
    public int modsWaiting(int id) {
        Car c = cars.get(id);
        return c == null ? 0 : c.modsQueue.size();
    }

    /** The server moves a car itself (a command, a rescue from the void). Everyone sees it jump; that is the point. */
    public void teleport(int id, CarView to, long nowMs) {
        Car c = cars.get(id);
        if (c == null) {
            return;
        }
        if (c.joint != null) {
            leaveJoint(c, nowMs);
        }
        if (c.towedBy != null) {
            release(c, nowMs);
        }
        place(c, to);
        if (c.driver != 0) {
            sendCorrection(c, Net.WHY_TELEPORT, nowMs, Net.SNAP_SERVER | Net.SNAP_JUMP);
        } else {
            c.base.set(c.now);
            c.baseExact = c.sim.save();
            c.mode = c.now.atRest() && !c.sim.settling() ? ASLEEP : FREE;
            c.lastStepMs = nowMs;
            c.restSteps = 0;
            relay(c, Net.SNAP_SERVER | Net.SNAP_JUMP, 0);
            host.moved(c.id, c.now);
        }
    }

    /** Put the car's body where {@code to} says (pose and motion); everything else about it stays. */
    private void place(Car c, CarView to) {
        int seq = c.now.seq, input = c.now.input;
        c.sim.motion(to);
        c.sim.view(c.now);
        c.now.seq = seq;
        c.now.input = input;
    }

    /**
     * The server moves a car softly (a piston pushed it, it was freed from a block): the driver's client blends over,
     * nobody sees a jump. For a jump use {@link #teleport}.
     */
    public void nudge(int id, CarView to, long nowMs) {
        Car c = cars.get(id);
        if (c == null) {
            return;
        }
        if (c.joint != null) {
            leaveJoint(c, nowMs);
        }
        if (c.towedBy != null) {
            release(c, nowMs);
        }
        place(c, to);
        if (c.driver != 0) {
            sendCorrection(c, Net.WHY_MOTION, nowMs, Net.SNAP_SERVER);
        } else {
            c.base.set(c.now);
            c.baseExact = c.sim.save();
            c.mode = FREE;
            c.lastStepMs = nowMs;
            c.restSteps = 0;
            c.track = c.track + 1 & 0xff;
            relay(c, Net.SNAP_SERVER, 0);
            host.moved(c.id, c.now);
        }
    }

    /** Something pushed a parked or rolling car (a block changed under it, a piston, a player's shove): look again. */
    public void wake(int id, long nowMs) {
        Car c = cars.get(id);
        if (c != null && c.mode == ASLEEP) {
            c.mode = FREE;
            c.resync = true;                             // its clock stood still while it slept
            c.lastStepMs = nowMs;
            c.restSteps = 0;
        }
    }

    /** People push a car nobody drives: its handbrake is off for the next moment (the force is the simulation's own). */
    public void pushed(int id, long nowMs) {
        Car c = cars.get(id);
        if (c != null && c.driver == 0) {
            c.pushedMs = nowMs + 150;
            wake(id, nowMs);
        }
    }

    // ------------------------------------------------------------------ messages in

    /** A plugin message from a player's client. Never throws: a bad message is counted and dropped. */
    public void receive(long player, byte[] data, long nowMs) {
        int type = -1;
        try {
            Wire.In in = new Wire.In(data);
            type = in.u8();
            if (type != Net.C_HELLO && !hello.contains(player)) {
                dropped++;                               // no hello, or one of another version: nothing is half done
                return;
            }
            switch (type) {
                case Net.C_HELLO -> {
                    int version = in.i32();
                    if (version != Net.VERSION) {
                        // A browser with an older (cached) client after a deploy. It gets no car message at all, not
                        // even the answer, and nothing it sends is read: cars are plain entities for it until it reloads.
                        if (hello.contains(player)) {
                            quit(player, nowMs);         // (said a good hello before: as if it had left)
                        }
                        if (outdated.add(player)) {
                            host.outdated(player, version);
                        }
                        return;
                    }
                    outdated.remove(player);
                    hello.add(player);
                    host.send(player, CarCodec.serverHello());
                }
                case Net.C_STATE -> {
                    CarCodec.readReport(in, msg);
                    report(player, msg, nowMs);
                }
                case Net.C_TIME -> {
                    int stamp = in.i32();
                    Clock k = clocks.get(player);
                    boolean ours = false;
                    for (int i = 0; k != null && i < k.sent.length; i++) {
                        if (k.open[i] && k.sent[i] == stamp) {       // only an answer to what we asked, once
                            k.open[i] = false;
                            ours = true;
                        }
                    }
                    int rtt = (int) nowMs - stamp;
                    if (!ours || rtt < 0 || rtt > 5000) {
                        dropped++;
                        return;
                    }
                    k.rtt[k.rttN++ % k.rtt.length] = rtt;
                    k.rttMin = rtt;
                    for (int i = 0; i < Math.min(k.rttN, k.rtt.length); i++) {
                        k.rttMin = Math.min(k.rttMin, k.rtt[i]);
                    }
                    timesTaken++;
                }
                case Net.C_INPUT -> {
                    CarCodec.readInput(in, msg);
                    inputs(player, msg, nowMs);
                }
                case Net.C_ENTER -> host.seat(player, in.varint(), in.u8());
                case Net.C_EXIT -> host.seat(player, 0, 0);
                case Net.C_MENU -> {
                    if (in.left() != 0) {
                        throw new Wire.Malformed("long");
                    }
                    Long last = menuAt.get(player);
                    if (last != null && nowMs - last < tune.menuMs) {
                        dropped++;
                    } else {
                        menuAt.put(player, nowMs);
                        host.menu(player);
                    }
                }
                case Net.C_NOTE -> {
                    int reason = in.u8();
                    if (in.left() != 0) {
                        throw new Wire.Malformed("long");
                    }
                    Long last = noteAt.get(player);
                    if (reason < 1 || reason > Net.NOTE_MAX || last != null && nowMs - last < tune.noteMs) {
                        notesDropped++;                  // (a newer client's reason, or too many: silently)
                    } else {
                        noteAt.put(player, nowMs);
                        notes++;
                        host.note(player, reason);
                    }
                }
                case Net.C_PICK -> {
                    int id = in.varint(), button = in.u8();
                    double x = in.i24() / 4096.0, y = in.i24() / 4096.0, z = in.i24() / 4096.0;
                    if (in.left() != 0) {
                        throw new Wire.Malformed("long");
                    }
                    Long last = pickAt.get(player);
                    if (button > Net.PICK_MAX || !watches(player, id) || last != null && nowMs - last < tune.pickMs) {
                        picksDropped++;                  // (silently: the car may have gone a moment ago)
                    } else {
                        pickAt.put(player, nowMs);
                        picks++;
                        host.pick(player, id, button, x, y, z);
                    }
                }
                default -> malformed++;
            }
        } catch (Wire.Malformed e) {
            malformed++;
        } catch (IllegalArgumentException e) {
            malformed++;                                 // the physics core refused the state bytes, or a bug of ours
            host.failed(player, type, e);                // (the host's rules run in here too)
        }
    }

    private void report(long player, CarCodec.StateMsg m, long nowMs) {
        Car c = cars.get(m.car);
        if (c == null || c.driver != player || m.epoch != c.epoch || c.joint != null) {
            dropped++;                                   // not its car (any more), or one we simulate: its inputs count,
            return;                                      // not its word on where the car is
        }
        // Sent before our correction arrived: nothing is done with it, so it is not counted against the driver's
        // reports either. (A line dead for 12 s delivers 240 of them at once when it is back; counted, they emptied
        // the bank and the first reports after the correction were dropped: the car was corrected a second time.)
        if (c.pending != 0 && m.ack != c.pending || nowMs < c.rateHoldUntilMs) {
            ignoredStale++;
            return;
        }
        // how many reports
        if (c.reportsMs < 0) {
            c.reports = tune.reportBank;
        } else {
            c.reports = Math.min(tune.reportBank, c.reports + (nowMs - c.reportsMs) * tune.reportsPerSec / 1000.0);
        }
        c.reportsMs = nowMs;
        if (c.reports < 1) {
            dropped++;
            return;
        }
        c.reports -= 1;
        // (the answer to a takeover: the steps between our state and the first one it has inputs for were ours,
        // stopping the car, and are run so below)
        boolean wasStopping = c.pending != 0 && c.pendingWhy == Net.WHY_TAKEOVER;
        if (c.pending != 0) {
            c.pending = 0;
        }
        int steps = m.seq - c.base.seq;
        if (steps <= 0) {
            ignoredStale++;
            return;
        }
        // how fast its clock runs: clock = seconds the server's time is ahead of the report's (see Tuning.clockSlack)
        c.clock += (nowMs - c.clockMs) / 1000.0 * tune.clockSlack;
        c.clockMs = nowMs;
        double behind = c.clock - (m.seq - c.clockSeq) * Net.STEP;
        if (c.ladderCredit > 0 && nowMs - c.ladderAtMs > tune.ladderMs) {
            c.ladderCredit = 0;
        }
        if (behind < 0 && c.ladderCredit > 0) {          // ahead of the clock: steps with nothing pressed may use the
            int have = Math.min(m.covered(), steps), idle = steps - have;    // time that was cut off (Tuning.clockLadder)
            for (int k = 0; k < have; k++) {
                int in = m.inputAt(k);
                idle += in == CarInput.coast(in) ? 1 : 0;
            }
            double pay = Math.min(Math.min(idle * Net.STEP, c.ladderCredit), 0 - behind);
            c.clock += pay;
            c.ladderCredit -= pay;
            behind += pay;
        }
        if (behind < 0 - tune.clockLead) {
            takeOver(c, Net.WHY_RATE, nowMs);
            c.lateMs = -1;                               // what its reports said about its clock counts for nothing:
            c.lateN = 0;                                 // no joint simulation until shoveReports sound ones (canLean)
            c.ladderCredit = 0;
            if (nowMs - c.lastRateMs < tune.rateAgainMs) {
                c.rateHoldUntilMs = nowMs + tune.rateHoldMs;
                rateHolds++;
            }
            c.lastRateMs = nowMs;
            return;
        }
        if (behind > tune.clockBehind) {
            c.clock -= behind - tune.clockBehind;
            c.ladderCredit = Math.min(tune.clockLadder, c.ladderCredit + behind - tune.clockBehind);
            c.ladderAtMs = nowMs;
        }
        // the cars it pushed over this report: exactly the ones we gave it (a car we are taking back may be missing; one
        // we took back at once may still be there)
        boolean wrongGroup = false, ghostly = false;
        for (int i = c.ghosts - 1; i >= 0; i--) {
            boolean listed = false;
            for (int k = 0; k < m.pushed; k++) {
                listed |= m.pushedCar[k] == c.ghost[i];
            }
            if (!listed || nowMs - c.ghostMs[i] > tune.ghostMs) {
                c.ghost[i] = c.ghost[--c.ghosts];        // its client has let go (or never will: then the list is wrong)
                c.ghostMs[i] = c.ghostMs[c.ghosts];
            } else {
                ghostly = true;
            }
        }
        for (int i = c.pushing.size() - 1; i >= 0; i--) {
            Car b = c.pushing.get(i);
            boolean listed = false;
            for (int k = 0; k < m.pushed; k++) {
                listed |= m.pushedCar[k] == b.id;
            }
            if (!listed && b.joined) {
                if (b.untowing) {
                    release(b, nowMs);                   // its client has let go, as told
                } else {
                    wrongGroup = true;
                }
            }
        }
        int g = 0, last = -1, listedCars = 0;
        for (int k = 0; k < m.pushed; k++) {
            boolean gone = false;
            for (int i = 0; i < c.ghosts; i++) {
                gone |= c.ghost[i] == m.pushedCar[k];
            }
            listedCars += gone ? 0 : 1;
        }
        for (int i = 0; i < c.pushing.size(); i++) {
            Car b = c.pushing.get(i);
            for (int k = 0; k < m.pushed; k++) {
                if (m.pushedCar[k] == b.id) {
                    wrongGroup |= k < last;              // (and in our order)
                    last = k;
                    gCars[++g] = b;
                    gAt[g] = k;
                }
            }
        }
        wrongGroup |= g != listedCars;
        for (int k = 1; k <= g && !wrongGroup; k++) {   // what each pushed car held: the handbrake, or a wheel
            wrongGroup = !held(gCars[k], m.pushedInput[gAt[k]], nowMs);   // position its own driver did send
        }
        // the claim, as a view (a state the physics core cannot read throws; nothing of ours has changed yet)
        byte[] keep = c.mode == DRIVEN ? c.baseExact : c.sim.save();
        CarView st = claim;
        try {
            c.sim.load(m.exact);
            c.sim.view(st);
            for (int k = 1; k <= g && !wrongGroup; k++) {
                Car b = gCars[k];
                byte[] own = b.sim.save();
                try {
                    b.sim.load(m.pushedExact[gAt[k]]);
                    b.sim.view(gClaim[k - 1]);
                } finally {
                    b.sim.load(own);
                }
            }
        } catch (IllegalArgumentException e) {
            c.sim.load(keep);
            throw e;
        }
        st.seq = m.seq;
        st.input = m.input();
        if (wrongGroup) {
            c.sim.load(keep);
            if (c.mode == DRIVEN) {
                c.sim.view(c.now);
                c.now.seq = c.base.seq;
                c.now.input = c.base.input;
            }
            sendCorrection(c, Net.WHY_MOTION, nowMs, Net.SNAP_SERVER);
            return;
        }
        for (int k = 1; k <= g; k++) {
            Car b = gCars[k];
            if (!b.joined) {                             // its first report with the car: from here it moves on this
                b.joined = true;                         // driver's reports
                b.track = b.track + 1 & 0xff;
            }
            b.sim.load(b.baseExact);
            b.simInput = m.pushedInput[gAt[k]];
        }

        // what the server gets from the same inputs: re = the base run forward (this also moves on what the server
        // owns: fuel, wear). Inputs the report does not cover are taken as "nothing pressed".
        // The server-owned records hold from their own steps on (setMods): the run takes each at its step.
        boolean covered = m.covered() >= steps && steps <= tune.maxResimSteps;
        c.sim.load(c.baseExact);
        // A report held up on its way says what the driver knew when it was sent: its delay doesn't count against it.
        double offset = nowMs - m.seq * Net.STEP * 1000;
        c.lateBase = c.lateMs < 0 ? offset : Math.min(offset, c.lateBase + (nowMs - c.lateMs) * (tune.clockSlack - 1));
        c.lateN = c.lateMs < 0 ? 1 : c.lateN + 1;
        c.lateMs = nowMs;
        c.clocked(offset);
        int n = Math.min(steps, tune.maxResimSteps), have = m.covered();
        // The driver's clock is over a second past ours and it has inputs for the last steps only: its client took our
        // state at its own present step (a takeover it heard of late: the car was parked while its line was dead).
        // Those steps are re-simulated from our state and the time in between is nobody's driving.
        // (With no inputs at all the claim has to be our state as it stands. A touch changes nothing here: over a
        // second without inputs is not a touch being answered.)
        boolean jump = !covered && have <= tune.maxResimSteps && steps - have > Net.STEP_HZ;
        if (jump) {
            n = have;
            clockJumps++;
        }
        group(c, g);
        push.clear();
        for (Mods q : c.modsQueue) {                     // (steps a clock jump leaves out: their records come first)
            if (q.from > c.base.seq && q.from <= m.seq - n) {
                c.sim.mods(q.blob);
            }
        }
        for (int k = n - 1; k >= 0; k--) {
            int in = k < have ? m.inputAt(k) : CarInput.coast(c.base.input);
            modsAt(c, m.seq - k);
            if (k >= have && wasStopping && tune.stopBrake) {
                c.sim.view(restView);
                M.unrotate(restView.qx, restView.qy, restView.qz, restView.qw, restView.vx, restView.vy, restView.vz, stopV);
                in = CarInput.stop(c.base.input, stopV[2], restView.gear);
            }
            if (g == 0) {
                c.sim.step(in);
            } else {
                push.step(gSims, gSpecs, gInputs, g + 1, in);
            }
        }
        resimSteps += n * (g + 1);
        c.sim.view(re);
        re.seq = m.seq;
        re.input = st.input;
        for (int k = 1; k <= g; k++) {                   // the pushed cars are where our own run put them, always
            Car b = gCars[k];
            int seq = b.base.seq;
            b.sim.view(b.now);
            b.now.seq = seq + (jump ? steps : n);
            b.now.input = b.simInput;
        }

        // A touch is the driver's word only where our own cars are in contact, and only for what that contact can do
        // (see inContact, kick): a claim next to a car that is not there is judged like any other state.
        boolean claimed = m.contact != 0 && inContact(c, st, m.contact, nowMs);
        boolean touching = claimed || nowMs < c.contactUntilMs || ghostly;
        Car with = claimed ? cars.get(m.contact) : nowMs < c.contactUntilMs ? cars.get(c.contactCar) : null;
        double kick = kick(c, with, nowMs);
        for (int i = 0; i < c.ghosts; i++) {                 // (a car we took back that it still pushes: the same bound)
            kick = Math.max(kick, kick(c, cars.get(c.ghost[i]), nowMs));
        }
        if (m.contact != 0 && !claimed) {
            touchesRefused++;
        }
        boolean bad;
        if (!st.finite() || st.speed() > c.spec.maxSpeed * tune.speedFactor + 1 || M.len(st.wx, st.wy, st.wz) > c.spec.maxAngVel * 1.5) {
            bad = true;
        } else if (tune.resim && (covered && !touching || jump)) {
            double pos = M.len(st.px - re.px, st.py - re.py, st.pz - re.pz);
            double vel = M.len(st.vx - re.vx, st.vy - re.vy, st.vz - re.vz);
            double rot = M.angle(st.qx, st.qy, st.qz, st.qw, re.qx, re.qy, re.qz, re.qw);
            bad = !(pos <= tune.posTight && vel <= tune.velTight && rot <= tune.rotTight);
            for (int k = 1; k <= g && !bad; k++) {
                CarView mine = gCars[k].now, its = gClaim[k - 1];
                bad = !(M.len(its.px - mine.px, its.py - mine.py, its.pz - mine.pz) <= tune.posTight
                        && M.len(its.vx - mine.vx, its.vy - mine.vy, its.vz - mine.vz) <= tune.velTight
                        && M.angle(its.qx, its.qy, its.qz, its.qw, mine.qx, mine.qy, mine.qz, mine.qw) <= tune.rotTight);
            }
            if (!bad) {
                st.set(re);                              // carry on from our own result (see Tuning.posTight)
            }
        } else if (tune.resim && steps > tune.maxResimSteps) {
            bad = true;                                  // (seconds of driving we cannot re-simulate are not taken on limits)
        } else {
            bad = !withinLimits(c, st, steps, touching, kick);
            if (!bad) {
                c.sim.loadMotion(m.exact);               // nothing to re-simulate against (a touch, inputs missing):
            }                                            // the driver's motion within the car's limits, our fuel and wear
        }
        for (int k = 1; k <= g; k++) {
            Car b = gCars[k];
            b.base.set(b.now);
            b.baseExact = b.sim.save();
        }
        if (g > 0 && push.closing > tune.judgeMin && nowMs - c.groupHitMs > 400) {
            Car x = gCars[push.hitA], y = gCars[push.hitB];
            crashes++;
            host.crash(x.id, y.id, push.impulse, push.closing);
            byte[] fx = CarCodec.fx(x.id, Net.FX_CRASH, Math.min(120, push.closing));
            for (long w : x.watchers) {
                host.send(w, fx);
            }
        }
        if (g > 0 && push.closing > tune.judgeMin) {
            c.groupHitMs = nowMs;
        }
        if (bad) {
            c.now.set(re);                               // the simulation holds exactly this
            keepOut(c, nowMs);
            sendCorrection(c, Net.WHY_MOTION, nowMs, Net.SNAP_SERVER);
            return;
        }
        accept(c, m, st, nowMs);
        for (int k = 1; k <= g; k++) {
            Car b = gCars[k];
            remember(b, nowMs);
            relay(b, 0, c.driver);
            host.moved(b.id, b.now);
        }
    }

    /** The pusher's line changed hands (driver ↔ server): so did the line of every car it pushes. */
    private void newTrack(Car c) {
        for (int i = 0; i < c.pushing.size(); i++) {
            Car b = c.pushing.get(i);
            if (b.joined) {
                b.track = b.track + 1 & 0xff;
            }
        }
    }

    /** gSims / gSpecs / gInputs for c and the first g cars of gCars[1..]. */
    private void group(Car c, int g) {
        gCars[0] = c;
        for (int k = 0; k <= g; k++) {
            gSims[k] = gCars[k].sim;
            gSpecs[k] = gCars[k].spec;
            gInputs[k] = gCars[k].simInput;
        }
    }

    // ------------------------------------------------------------------ pushing

    /** Is b within reach of a (bodies grown by margin)? */
    private boolean within(Car a, Car b, double margin) {
        double far = M.len(a.spec.hx, a.spec.hy, a.spec.hz) + M.len(a.spec.cx, a.spec.cy, a.spec.cz) + M.len(b.spec.hx, b.spec.hy, b.spec.hz)
                + M.len(b.spec.cx, b.spec.cy, b.spec.cz) + margin * 1.8;
        if (M.len(a.now.px - b.now.px, a.now.py - b.now.py, a.now.pz - b.now.pz) > far) {
            return false;
        }
        CarSpec grown = b.spec.copy();
        grown.grow = margin;
        grown.hx += margin;
        grown.hy += margin;
        grown.hz += margin;
        return Collide.overlap(a.now, a.spec, b.now, grown, contact);
    }

    /** Is a's driver driving it towards b: the pedal that moves the car in its gear is down, and b is on that side? */
    private boolean drivesAt(Car a, Car b) {
        boolean back = a.now.gear < 0;
        if ((back ? CarInput.brake(a.now.input) : CarInput.throttle(a.now.input)) <= 0 || CarInput.has(a.now.input, CarInput.HANDBRAKE)) {
            return false;
        }
        M.rotate(a.now.qx, a.now.qy, a.now.qz, a.now.qw, 0, 0, back ? -1 : 1, v3);
        return (b.now.px - a.now.px) * v3[0] + (b.now.pz - a.now.pz) * v3[2] > 0;
    }

    private final double[] v3 = new double[3];

    private double margin(Car a) {
        // (the driver's round trip on top: what the server sees is half of it old, the hand-over takes the other half;
        // without it a ping of 250 left 0.35 s, less than one message sent again: the car then met a parked wall)
        long driver = a.driver != 0 ? a.driver : a.towedBy != null ? a.towedBy.driver : 0;
        double look = tune.towLook + (driver != 0 ? rtt(driver) / 1000.0 : 0);
        return Math.min(tune.towMarginMax, tune.towMargin + a.now.speed() * look);
    }

    /** Give driverless cars to the drivers about to touch them, take back the ones left behind. Once a tick. */
    private void towing(long nowMs) {
        for (int i = 0; i < order.size(); i++) {
            Car a = order.get(i);
            if (a.driver == 0 || a.mode != DRIVEN || a.pending != 0) {
                continue;
            }
            double reach = margin(a);
            // still with us: near our car, or near a pushed car that is
            int np = a.pushing.size();
            boolean[] with = new boolean[np];
            for (int k = 0; k < np; k++) {
                with[k] = within(a, a.pushing.get(k), reach);
            }
            for (int pass = 1; pass < np; pass++) {
                for (int k = 0; k < np; k++) {
                    for (int j = 0; j < np && !with[k]; j++) {
                        with[k] = with[j] && within(a.pushing.get(j), a.pushing.get(k), margin(a.pushing.get(j)));
                    }
                }
            }
            for (int k = np - 1; k >= 0; k--) {
                Car b = a.pushing.get(k);
                boolean near = with[k];
                if (near) {
                    b.apartSinceMs = -1;
                } else if (b.apartSinceMs < 0) {
                    b.apartSinceMs = nowMs;
                } else if (nowMs - b.apartSinceMs >= tune.towApartMs && !b.untowing) {
                    if (!b.joined) {
                        release(b, nowMs);               // its client never took it up
                    } else {
                        b.untowing = true;
                        host.send(a.driver, CarCodec.untow(b.id));
                    }
                }
            }
            for (int j = 0; j < order.size() && a.pushing.size() < Net.MAX_PUSHED; j++) {
                Car b = order.get(j);
                if (b == a || b.world != a.world || b.towedBy != null || !b.watchers.contains(a.driver)) {
                    continue;
                }
                if (b.driver != 0 || b.mode != FREE && b.mode != ASLEEP) {
                    continue;                            // (only a car nobody drives; two driven cars: lean())
                }
                boolean ghost = false;
                for (int k = 0; k < a.ghosts; k++) {
                    ghost |= a.ghost[k] == b.id;
                }
                if (ghost) {
                    continue;                            // its reports still carry the car from last time
                }
                boolean near = within(a, b, reach);
                for (int k = 0; k < a.pushing.size() && !near; k++) {
                    Car p = a.pushing.get(k);                // (through a pushed car that is itself still with us)
                    near = p.apartSinceMs < 0 && !p.untowing && within(p, b, margin(p));
                }
                if (near) {
                    attach(a, b, nowMs);
                }
            }
        }
    }

    private void attach(Car a, Car b, long nowMs) {
        if (b.mode == FREE) {
            simulate(b, nowMs);                          // up to this instant
            b.simInput = CarInput.coast(b.simInput);     // (nothing pressed: the core parks an empty car itself, and
        } else {                                         // lets it go when the push beats its tyres)
            b.resync = true;                             // its clock stood still while it slept
            b.simInput = CarInput.coast(b.simInput);
        }
        for (int i = a.ghosts - 1; i >= 0; i--) {
            if (a.ghost[i] == b.id) {
                a.ghost[i] = a.ghost[--a.ghosts];
                a.ghostMs[i] = a.ghostMs[a.ghosts];
            }
        }
        b.mode = TOWED;
        b.towedBy = a;
        b.joined = false;
        b.untowing = false;
        b.apartSinceMs = -1;
        b.base.set(b.now);
        b.baseExact = b.sim.save();
        a.pushing.add(b);
        tows++;
        host.send(a.driver, CarCodec.tow(b.id, a.id, b.now.seq, b.simInput, b.baseExact));
    }

    /** The pushed car is its own again, from the state we hold, rolling on from nowMs (0 = it is being removed). */
    private void release(Car b, long nowMs) {
        release(b, nowMs, true);
    }

    /** Does the pushed car's input in a report stand: an empty car holds what we gave it (its handbrake). */
    private boolean held(Car b, int input, long nowMs) {
        return input == b.simInput;
    }

    private void release(Car b, long nowMs, boolean giveBack) {
        Car a = b.towedBy;
        if (a == null) {
            return;
        }
        a.pushing.remove(b);
        b.towedBy = null;
        if (a.driver != 0 && !b.untowing && nowMs != 0) {
            host.send(a.driver, CarCodec.untow(b.id));
            if (b.joined && a.ghosts < a.ghost.length) { // its reports on their way still carry the car
                a.ghost[a.ghosts] = b.id;
                a.ghostMs[a.ghosts++] = nowMs;
            }
        }
        untows++;
        boolean wasJoined = b.joined;
        b.joined = false;
        b.untowing = false;
        b.mode = FREE;
        b.track = b.track + 1 & 0xff;
        b.lastStepMs = nowMs;
        b.stepOwed = 0;
        b.restSteps = 0;
        b.base.set(b.now);
        b.baseExact = b.sim.save();
    }

    /** No inputs to re-simulate with (or a touch in progress): does the report at least respect the car's limits? */
    private boolean withinLimits(Car c, CarView st, int steps, boolean touching, double kick) {
        CarView b = c.base;
        double dt = steps * Net.STEP;
        double gain = st.speed() - b.speed();
        double dv = M.len(st.vx - b.vx, st.vy - b.vy, st.vz - b.vz);
        if (!touching && gain > c.spec.maxAccel * dt * 1.5 + 0.5) {
            return false;
        }
        if (touching && gain > c.spec.maxAccel * dt * 1.5 + 0.5 + Math.min(c.spec.maxSpeed, kick)) {
            return false;
        }
        // ... and over the whole touch: no faster than before it began, plus what the contact can give, plus the engine
        if (touching && st.speed() > c.pre.speed() + kick + c.spec.maxAccel * Math.max(0, st.seq - c.pre.seq) * Net.STEP * 1.5 + 0.5) {
            return false;
        }
        // where it should be if the velocity changed smoothly, give or take a sudden change somewhere in between
        double ex = b.px + (b.vx + st.vx) * 0.5 * dt, ey = b.py + (b.vy + st.vy) * 0.5 * dt, ez = b.pz + (b.vz + st.vz) * 0.5 * dt;
        double off = M.len(st.px - ex, st.py - ey, st.pz - ez);
        return off <= 0.25 + 0.5 * dv * dt + c.spec.maxAccel * dt * dt + (touching ? 0.75 : 0);
    }

    private void accept(Car c, CarCodec.StateMsg m, CarView st, long nowMs) {
        accepted++;
        if (c.mode != DRIVEN) {
            c.track = c.track + 1 & 0xff;                // the driver's line replaces the one we simulated meanwhile
            newTrack(c);
            c.mode = DRIVEN;
        }
        horn(c, m, nowMs);
        boolean idle = m.runs > 0;
        for (int i = 0; i < m.runs; i++) {
            idle &= CarInput.idle(m.runInputs[i]);
        }
        c.idleSinceMs = !idle ? -1 : c.idleSinceMs < 0 ? nowMs : c.idleSinceMs;
        c.base.set(st);
        c.baseExact = c.sim.save();
        c.now.set(st);
        c.lastReportMs = nowMs;
        c.baseRanMs = nowMs - rtt(c.driver) / 2 - tune.soloSlackMs;
        if (m.contact == 0 && nowMs >= c.contactUntilMs) {
            c.pre.set(st);
        }
        remember(c, nowMs);
        relay(c, 0, c.driver);
        host.moved(c.id, c.now);
        if (m.contact != 0) {
            Car o = cars.get(m.contact);
            if (o != null && o != c && o.world == c.world && touched(c, st, o, nowMs)) {
                hit(c, o, nowMs);
            }
        }
    }

    /** The horn's bit went up somewhere in an accepted report's inputs. */
    private void horn(Car c, CarCodec.StateMsg m, long nowMs) {
        boolean was = CarInput.has(c.base.input, CarInput.HORN), rose = false;
        for (int i = 0; i < m.runs; i++) {
            boolean on = CarInput.has(m.runInputs[i], CarInput.HORN);
            rose |= on && !was;
            was = on;
        }
        if (!rose || nowMs - c.hornMs < tune.hornMs) {
            return;
        }
        c.hornMs = nowMs;
        byte[] fx = CarCodec.fx(c.id, Net.FX_HORN, 1);
        for (long w : c.watchers) {
            if (w != c.driver) {                         // the driver's own client played it at the key press
                host.send(w, fx);
            }
        }
        host.horn(c.id);
    }

    private void remember(Car c, long nowMs) {
        int i = c.histN++ % HIST;
        c.hist[i].set(c.now);
        c.histMs[i] = nowMs;
    }

    /** Is the car the report claims to touch anywhere near (so the claim can loosen the checks)? */
    private boolean near(Car c, CarView st, int other, long nowMs) {
        Car o = cars.get(other);
        if (o == null || o == c || o.world != c.world) {
            return false;
        }
        double reach = M.len(c.spec.hx, c.spec.hy, c.spec.hz) + M.len(o.spec.hx, o.spec.hy, o.spec.hz)
                + (st.speed() + o.now.speed()) * tune.rewindMs / 1000.0 + 0.5;
        return M.len(st.px - o.now.px, st.py - o.now.py, st.pz - o.now.pz) <= reach;
    }

    /** Claimed touches that were not believed (the other car was not there): judged as ordinary states. */
    public int touchesRefused;

    /**
     * Is the claimed state in contact with the other car as WE have it: now, or anywhere it was in the last rewindMs
     * (what the claimant can have been drawing: its picture runs behind by the snapshot delay), its box grown by
     * rewindGrow plus what it moves between two of our records (one tick)?
     */
    private boolean inContact(Car c, CarView st, int other, long nowMs) {
        Car o = cars.get(other);
        if (o == null || o == c || o.world != c.world || !near(c, st, other, nowMs)) {
            return false;
        }
        double grow = tune.rewindGrow + o.now.speed() * 0.05;
        CarSpec grown = o.spec.copy();
        grown.grow = grow;
        grown.hx += grow;
        grown.hy += grow;
        grown.hz += grow;
        if (Collide.overlap(st, c.spec, o.now, grown, contact) || Collide.overlap(c.base, c.spec, o.now, grown, contact)) {
            return true;
        }
        for (int i = 0; i < Math.min(HIST, o.histN); i++) {
            if (nowMs - o.histMs[i] <= tune.rewindMs
                    && (Collide.overlap(st, c.spec, o.hist[i], grown, contact) || Collide.overlap(c.base, c.spec, o.hist[i], grown, contact))) {
                return true;
            }
        }
        return false;
    }

    /**
     * The most speed a contact with this car can give ours: the two cars' speed against each other before the touch
     * began (ours then, the other's fastest in the last rewindMs), times what the masses allow at restitution 1
     * (2·m₂ / (m₁ + m₂)), and never less than once (a car leaning on ours can bring it up to its own speed).
     */
    private double kick(Car c, Car o, long nowMs) {
        if (o == null) {
            return 0;
        }
        double rel = M.len(c.pre.vx - o.now.vx, c.pre.vy - o.now.vy, c.pre.vz - o.now.vz);
        for (int i = 0; i < Math.min(HIST, o.histN); i++) {
            if (nowMs - o.histMs[i] <= tune.rewindMs) {
                rel = Math.max(rel, M.len(c.pre.vx - o.hist[i].vx, c.pre.vy - o.hist[i].vy, c.pre.vz - o.hist[i].vz));
            }
        }
        return Math.max(1, 2 * o.spec.mass / (c.spec.mass + o.spec.mass)) * rel;
    }

    /** Did the claimed state overlap the other car where the claimant can have seen it (now or up to rewindMs ago)? */
    private boolean touched(Car c, CarView st, Car o, long nowMs) {
        CarSpec grown = o.spec.copy();
        grown.grow = tune.rewindGrow;
        grown.hx += tune.rewindGrow;
        grown.hy += tune.rewindGrow;
        grown.hz += tune.rewindGrow;
        if (Collide.overlap(st, c.spec, o.now, grown, contact)) {
            return true;
        }
        for (int i = 0; i < Math.min(HIST, o.histN); i++) {
            if (nowMs - o.histMs[i] <= tune.rewindMs && Collide.overlap(st, c.spec, o.hist[i], grown, contact)) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ corrections and our own simulation

    /** The driver's car is, as of now.seq, at c.now: tell it, and simulate here until it answers. */
    /**
     * States we were about to hand a driver that our own simulation would refuse to load (a client refuses it the same
     * way and leaves the seat rather than drive from it). It must stay 0: the simulation's steps and what it accepts are
     * meant to be one set. Counted, with the last one kept, so a host can log it.
     */
    public int unsound;
    public byte[] lastUnsound;
    public String lastUnsoundWhy;

    private void sound(Car c) {
        try {
            c.sim.load(c.baseExact);                         // (its own state: loading it changes nothing)
        } catch (IllegalArgumentException e) {
            unsound++;
            lastUnsound = c.baseExact.clone();
            lastUnsoundWhy = String.valueOf(e.getMessage());
        }
    }

    /** Nobody controls this car (its driver is gone, or has said nothing for takeoverMs): we bring it to rest. */
    private boolean stopping(Car c, long nowMs) {
        return c.driver == 0 ? nowMs >= c.pushedMs : nowMs - c.lastReportMs > tune.takeoverMs;
    }

    private void sendCorrection(Car c, int why, long nowMs, int snapFlags) {
        corrected++;
        correctedWhy[why & 7]++;
        c.nextCorr = c.nextCorr % 255 + 1;
        c.pending = c.nextCorr;
        c.pendingWhy = why;
        c.base.set(c.now);                               // (records from a later step stay: the client keeps them too)
        c.baseExact = c.sim.save();
        dropMods(c);
        if (c.mode == DRIVEN || c.mode == SILENT) {
            c.track = c.track + 1 & 0xff;
            newTrack(c);
        }
        if (c.mode == DRIVEN) {
            c.simInput = c.now.input;
        }
        c.mode = TAKEN;
        c.lastStepMs = nowMs;
        c.renewedMs = nowMs;
        c.stepOwed = 0;
        c.restSteps = 0;
        c.ghosts = 0;                                    // (the correction names the group: nothing else is carried on)
        // the cars it pushes from this step on: every one we gave it and are not taking back, at our states
        for (int i = c.pushing.size() - 1; i >= 0; i--) {
            if (c.pushing.get(i).untowing) {
                release(c.pushing.get(i), nowMs);
            }
        }
        int g = c.pushing.size();
        int[] ids = new int[g], seqs = new int[g], ins = new int[g];
        byte[][] exacts = new byte[g][];
        for (int i = 0; i < g; i++) {
            Car b = c.pushing.get(i);
            if (!b.joined) {
                b.joined = true;
                b.track = b.track + 1 & 0xff;
            }
            b.base.set(b.now);
            b.baseExact = b.sim.save();
            ids[i] = b.id;
            ins[i] = b.simInput;
            seqs[i] = b.now.seq;
            exacts[i] = b.baseExact;
        }
        sound(c);
        host.send(c.driver, CarCodec.correct(c.id, c.epoch, c.pending, why, c.now.seq, c.baseExact, g, ids, seqs, ins, exacts));
        remember(c, nowMs);
        relay(c, snapFlags, why == Net.WHY_TELEPORT ? 0 : c.driver);
        host.moved(c.id, c.now);
    }

    /** The driver broke the clock or stayed silent: the car is ours until its client takes our state. */
    private void takeOver(Car c, int why, long nowMs) {
        takeovers++;
        if (c.mode == DRIVEN) {
            c.lastStepMs = Math.max(c.lastReportMs, nowMs - 1000);
            c.simInput = c.now.input;
            c.stepOwed = 0;
            c.mode = SILENT;
            c.track = c.track + 1 & 0xff;
            newTrack(c);
            simulate(c, nowMs);
        }
        sendCorrection(c, why, nowMs, Net.SNAP_SERVER);
    }

    /** Run our simulation of the car up to nowMs. Returns the steps run. */
    private final CarView restView = new CarView();

    private int simulate(Car c, long nowMs) {
        c.stepOwed += (nowMs - c.lastStepMs) * Net.STEP_HZ / 1000.0;
        c.lastStepMs = nowMs;
        int n = (int) c.stepOwed;
        if (n > Net.STEP_HZ) {
            n = Net.STEP_HZ;                             // a server stall: never more than a second at once
            c.stepOwed = n;
        }
        c.stepOwed -= n;
        if (n == 0) {
            return 0;
        }
        // A car nobody controls (its driver is gone, or has said nothing for takeoverMs) is brought to rest: the foot
        // brake down to walking pace, then the handbrake (CarInput.stop, chosen step by step from the car's own
        // motion). Until 2026-12-22 it was the handbrake alone: from 25 m/s that took 38 blocks, after the 2.5 s it
        // had already rolled.
        boolean stopping = stopping(c, nowMs);
        int in = stopping ? CarInput.park(c.simInput) : c.driver == 0 || nowMs - c.lastReportMs > tune.holdInputMs ? CarInput.coast(c.simInput) : c.simInput;
        int seq = c.now.seq;
        int g = 0;
        for (int i = 0; i < c.pushing.size(); i++) {
            if (c.pushing.get(i).joined) {
                gCars[++g] = c.pushing.get(i);
            }
        }
        if (g > 0) {
            group(c, g);
        }
        for (int i = 0; i < n; i++) {
            if (stopping) {
                c.sim.view(restView);
                M.unrotate(restView.qx, restView.qy, restView.qz, restView.qw, restView.vx, restView.vy, restView.vz, stopV);
                in = tune.stopBrake ? CarInput.stop(c.simInput, stopV[2], restView.gear) : in;
            }
            modsAt(c, seq + i + 1);
            if (g == 0) {
                c.sim.step(in);
            } else {
                push.step(gSims, gSpecs, gInputs, g + 1, in);
            }
            // where the stepping ends is counted in steps, step by step (see Tuning.restSteps)
            if (c.mode == TAKEN || c.mode == FREE) {
                c.sim.view(restView);
                // (not the last one while the core still counts towards an answer: 120 steps at rest are
                // 0.9999999999999989 s of the second after which a car is off its wheels, see CarSim.settling)
                c.restSteps = !restView.atRest() ? 0 : c.restSteps + 1 < tune.restSteps || !c.sim.settling() ? c.restSteps + 1 : c.restSteps;
                if (c.restSteps >= tune.restSteps) {
                    n = i + 1;
                    c.stepOwed = 0;
                    break;
                }
            }
        }
        c.sim.view(c.now);
        c.now.seq = seq + n;
        c.now.input = in;
        for (int k = 1; k <= g; k++) {
            Car b = gCars[k];
            int bs = b.now.seq;
            b.sim.view(b.now);
            b.now.seq = bs + n;
            b.now.input = b.simInput;
            remember(b, nowMs);
            relay(b, c.mode == SILENT ? Net.SNAP_SERVER | Net.SNAP_GUESS : Net.SNAP_SERVER, c.driver);
            host.moved(b.id, b.now);
        }
        return n;
    }

    /** One S_TIME to this player if one is due: every tick for the first 32 answers, then every {@code thenMs}. */
    private void time(long player, long nowMs, long thenMs) {
        Clock k = clocks.computeIfAbsent(player, p -> new Clock());
        if (nowMs - k.lastSentMs >= (k.rttN < k.rtt.length ? 45 : thenMs)) {
            k.lastSentMs = nowMs;
            int slot = k.sentN++ % k.sent.length;
            k.sent[slot] = (int) nowMs;
            k.open[slot] = true;
            host.send(player, CarCodec.time(Net.S_TIME, (int) nowMs));
            timesSent++;
        }
    }

    /** Call every server tick (20 Hz), after the tick's messages. */
    public void tick(long nowMs) {
        // Every client is timed once when it has said hello, 32 answers long: whoever gets into a car and floors it
        // into another one within a second has a link the server knows already (found by the row "floored the
        // moment the car is placed": a head-on 1.5 s after both appeared was judged as a hit at ping 250)
        for (long p : hello) {
            time(p, nowMs, Long.MAX_VALUE / 4);
        }
        for (int i = 0; i < order.size(); i++) {
            Car c = order.get(i);
            if (c.driver != 0 && hello.contains(c.driver) && driverNear(c)) {   // a driver's link is timed (see ranAt)
                time(c.driver, nowMs, tune.timeMs);
            }

            switch (c.mode) {
                case DRIVEN -> {
                    long silent = nowMs - c.lastReportMs;
                    if (silent > tune.takeoverMs) {
                        takeOver(c, Net.WHY_TAKEOVER, nowMs);
                    } else if (silent > tune.silentMs && !c.now.atRest()) {
                        c.lastStepMs = c.lastReportMs;   // catch up: the car did not stop when the reports did
                        c.simInput = c.now.input;
                        c.stepOwed = 0;
                                    c.mode = SILENT;
                        c.track = c.track + 1 & 0xff;
                        newTrack(c);
                        stepAndTell(c, nowMs);
                    }
                }
                case SILENT -> {
                    if (nowMs - c.lastReportMs > tune.takeoverMs) {
                        takeOver(c, Net.WHY_TAKEOVER, nowMs);
                    } else {
                        stepAndTell(c, nowMs);
                    }
                }
                case TAKEN -> {
                    if (c.restSteps >= tune.restSteps) {
                        c.lastStepMs = nowMs;            // parked, waiting for the driver's answer
                        break;
                    }
                    boolean wasMoving = !c.now.atRest();
                    stepAndTell(c, nowMs);
                    // (stopped: under the rest speeds; settled: no longer stepped, this is the state the driver's
                    // answer is held against. Between the two the body comes up out of its brake dive.)
                    boolean stopped = wasMoving && c.now.atRest(), settled = c.restSteps >= tune.restSteps;
                    if (c.pending != 0 && (stopped || settled || !c.now.atRest() && nowMs - c.renewedMs >= tune.renewMs)) {
                        // the correction the driver has not answered is out of date: replace it
                        // ("takeover" only while we brake the car: the client replays a takeover's steps as braked
                        // ones. A driver whose answer is merely late drove on with its own keys.)
                        int why = stopping(c, nowMs) ? Net.WHY_TAKEOVER : Net.WHY_MOTION;
                        corrected--;
                        correctedWhy[why]--;
                        sendCorrection(c, why, nowMs, Net.SNAP_SERVER);
                        if (settled) {
                            c.restSteps = tune.restSteps;    // (it is: that was the last word about this stop)
                        }
                    }
                }
                case FREE -> {
                    stepAndTell(c, nowMs);
                    if (c.restSteps >= tune.restSteps) { // (simulate stopped at that very step)
                        c.mode = ASLEEP;
                    }
                }
                default -> {
                }
            }
            // and never silent: three bytes that ask for no answer (S_BEAT), so a driver's client can tell a dead line
            // from a quiet road (Predictor.heard), and knows whose the car is: 0 the driver's (we take its reports),
            // 1 we stand in for a silent driver or wait for the answer to a correction, 2 we are stopping the car
            // (a takeover, until it is answered). Every beatMs, and at once when what it says changes: the client
            // drives nothing after a takeover until a beat says 0 (Predictor.beat).
            if (c.driver != 0 && hello.contains(c.driver)) {
                int says = c.joint != null || c.mode == DRIVEN ? Net.BEAT_YOURS
                        : c.mode == TAKEN && c.pending != 0 && c.pendingWhy == Net.WHY_TAKEOVER || stopping(c, nowMs) ? Net.BEAT_STOPPING : Net.BEAT_STANDIN;
                if (says != c.beatSaid || nowMs - c.beatMs >= tune.beatMs) {
                    c.beatMs = nowMs;
                    c.beatSaid = says;
                    // (and the round trip we measured for this driver, in steps of 4 ms: what a silence on that
                    // line has to exceed before its client takes it for a dead one, see Predictor.link)
                    host.send(c.driver, new byte[] {(byte) Net.S_BEAT, (byte) says, (byte) Math.min(255, M.round(rtt(c.driver) / 4))});
                    beats++;
                }
            }
        }
        clocks(nowMs);
        towing(nowMs);
        if (tune.shove) {
            lean(nowMs);
        }
        shoving(nowMs);
        judge(nowMs);
    }

    /**
     * Do we know when this car's driver runs which step? The same knowledge lets it into a joint simulation (canLean): a
     * pair without it is judged by each driver's word, and there a picture of the past has to be able to push.
     */
    private boolean clockKnown(Car c) {
        return c.lateMs >= 0 && c.lateN >= tune.shoveReports && hello.contains(c.driver) && timed(c.driver);
    }

    private final double[] sorted = new double[64];

    /** The middle one of the last values of a ring that was written {@code n} times. */
    private double middle(double[] ring, int n) {
        int m = Math.min(n, ring.length);
        System.arraycopy(ring, 0, sorted, 0, m);
        java.util.Arrays.sort(sorted, 0, m);
        return (sorted[(m - 1) / 2] + sorted[m / 2]) / 2;
    }

    /**
     * The usual round trip, for S_CLOCKS. Not the quickest, as everywhere else (rtt): a quickest trip one way and a
     * quickest round trip are seldom equally lucky, and the clocks came out up to 34 ms wrong, a block at racing speed.
     */
    private double usualRtt(long player) {
        Clock k = clocks.get(player);
        return middle(k.rtt, k.rttN);
    }

    private final CarCodec.Clocks cmsg = new CarCodec.Clocks();
    /** S_CLOCKS messages sent. */
    public int clocksSent;

    /**
     * To every driver, four times a second: at which step each other car it sees is right now, by our clock (ranAt), so
     * its client can draw them where they are and not where they were (docs/CARS-PLAN.md § Netcode, "The others in the
     * present"). Only for pictures: nothing the server decides is read from it.
     */
    private void clocks(long nowMs) {
        for (int i = 0; i < order.size(); i++) {
            Car c = order.get(i);
            if (c.driver == 0 || nowMs - c.clocksMs < tune.clocksMs || !timed(c.driver)) {
                continue;
            }
            cmsg.n = 0;
            boolean ready = clockKnown(c);
            for (int j = 0; ready && j < order.size() && cmsg.n < Net.MAX_CLOCKS; j++) {
                Car o = order.get(j);
                if (o == c || o.mode == ASLEEP || o.mode == TOWED || o.world != c.world || !o.watchers.contains(c.driver)) {
                    continue;
                }
                double step;
                if (o.driver != 0) {
                    if (!clockKnown(o)) {
                        continue;                        // (the picture is in the past until it is)
                    }
                    // (a link said to be slower than half a second counts as that: nobody is drawn further ahead)
                    step = (nowMs - middle(o.offs, o.lateN) + Math.min(usualRtt(o.driver), 500) / 2) / STEP_MS;
                } else if (o.mode == FREE || o.mode == TAKEN) {
                    step = o.now.seq;                    // (ours to simulate: it is where we have it)
                } else {
                    continue;
                }
                cmsg.car[cmsg.n] = o.id;
                cmsg.step16[cmsg.n++] = (int) M.round(step * 16);
            }
            if (cmsg.n == 0 && c.clocksTold == 0) {
                continue;
            }
            c.clocksTold = cmsg.n;                       // (none any more is said once: a car not named goes back to the past)
            c.clocksMs = nowMs;
            cmsg.stamp = (int) nowMs;
            cmsg.rtt = (int) M.round(Math.min(1000, usualRtt(c.driver)));
            host.send(c.driver, CarCodec.clocks(cmsg));
            clocksSent++;
        }
    }

    private void stepAndTell(Car c, long nowMs) {
        if (simulate(c, nowMs) > 0) {
            remember(c, nowMs);
            relay(c, c.mode == SILENT ? Net.SNAP_SERVER | Net.SNAP_GUESS : Net.SNAP_SERVER, c.mode == FREE ? 0 : c.driver);
            host.moved(c.id, c.now);
        }
    }

    private void relay(Car c, int flags, long except) {
        if (c.watchers.isEmpty()) {
            return;
        }
        if (c.resync) {
            flags |= Net.SNAP_RESYNC;
            c.resync = false;
        }
        byte[] m = c.towedBy != null && c.joined ? CarCodec.snap(c.id, c.track, flags, c.now, c.towedBy.id, c.towedBy.now.seq)
                : CarCodec.snap(c.id, c.track, flags, c.now);
        for (long w : c.watchers) {
            if (w != except) {
                host.send(w, m);
            }
        }
    }

    // ------------------------------------------------------------------ two drivers leaning on each other

    private static final double STEP_MS = 1000.0 / Net.STEP_HZ;

    private boolean canLean(Car c) {
        return c.mode == DRIVEN && c.driver != 0 && c.pending == 0 && c.towedBy == null && c.pushing.isEmpty() && c.ghosts == 0
                && c.lateMs >= 0 && c.lateN >= tune.shoveReports && hello.contains(c.driver) && timed(c.driver);
    }

    /**
     * Do these two driven cars lean on each other, or are about to? Touching (within shoveMargin), or coming together
     * and within reach in the time the look-ahead covers (there before the bumpers are). The
     * same question brings a car into a joint simulation and keeps it there.
     */
    private boolean leans(Car a, Car b, long nowMs) {
        if (withinNow(a, b, tune.shoveMargin, 0)) {
            return true;
        }
        double dx = b.now.px - a.now.px, dy = b.now.py - a.now.py, dz = b.now.pz - a.now.pz, dl = Math.max(1e-6, M.len(dx, dy, dz));
        double closing = M.neg((b.now.vx - a.now.vx) * dx + (b.now.vy - a.now.vy) * dy + (b.now.vz - a.now.vz) * dz) / dl;
        // (cars moving apart, or standing, get no more than the margin; any closing at all gets the whole reach: two
        // cars 3 blocks apart meet 0.4 s after the pedals go down, and every step the start is later shows)
        return closing > 0 && withinNow(a, b, tune.shoveMargin, look(a, b, nowMs));
    }

    /** A member of a joint simulation that is stepped with its group (not still on its way into it). */
    private static boolean inGroup(Car c) {
        return c.joint != null && c.joint.active(c);
    }

    /**
     * Which driven cars lean on each other: two free ones become a joint simulation, a free one that reaches a joint
     * simulation joins it, two joint simulations that meet become one (up to JOINT_MAX cars; past that the newcomer
     * is judged the older way). Once a tick.
     */
    private void lean(long nowMs) {
        // (a pair waiting to be joined is not judged meanwhile: only as long as both can still be joined)
        leaning.keySet().removeIf(k -> {
            Car x = cars.get((int) (k >> 32)), y = cars.get((int) (long) k);
            return x == null || y == null || !(canLean(x) || inGroup(x)) || !(canLean(y) || inGroup(y)) || x.joint != null && x.joint == y.joint;
        });
        for (int i = 0; i < order.size(); i++) {
            Car a = order.get(i);
            if (!canLean(a) && !inGroup(a)) {
                continue;
            }
            for (int j = i + 1; j < order.size(); j++) {
                Car b = order.get(j);
                if (b.world != a.world || !canLean(b) && !inGroup(b) || a.joint != null && a.joint == b.joint) {
                    continue;
                }
                if (!canLean(a) && !inGroup(a)) {
                    break;                               // (a was joined to something a moment ago, in this loop)
                }
                int size = (a.joint != null ? a.joint.cars.size() : 1) + (b.joint != null ? b.joint.cars.size() : 1);
                long key = a.id < b.id ? (long) a.id << 32 | b.id & 0xffffffffL : (long) b.id << 32 | a.id & 0xffffffffL;
                if (size > Net.JOINT_MAX) {
                    leaning.remove(key);
                    continue;
                }
                boolean on = leans(a, b, nowMs);
                if (!on) {
                    leaning.remove(key);
                    continue;
                }
                Long since = leaning.putIfAbsent(key, nowMs);
                if (since != null && nowMs - since >= tune.shoveMs) {
                    leaning.remove(key);
                    hits.remove(key);                    // (a touch still being judged: the one simulation has it now)
                    if (a.joint == null && b.joint == null) {
                        Joint g = new Joint();
                        g.startMs = nowMs;
                        g.tau = Math.max(ranAt(a, a.base.seq), ranAt(b, b.base.seq));
                        joints.add(g);
                        jointsBegun++;
                        enter(g, a, nowMs);
                        enter(g, b, nowMs);
                    } else if (a.joint != null && b.joint != null) {
                        a.joint.partner = b.joint;       // (made one in shoving(), when their clocks stand together)
                        b.joint.partner = a.joint;
                        a.joint.partnerMs = b.joint.partnerMs = nowMs;
                    } else {
                        enter(a.joint != null ? a.joint : b.joint, a.joint != null ? b : a, nowMs);
                    }
                }
            }
        }
        if (leaning.size() > 256) {
            leaning.clear();
        }
    }

    /**
     * {@link #within} for two driven cars, at one instant: their last reports are of different ages (by the difference
     * of their pings and up to a report interval), which at speed is blocks; the older one is carried on along its
     * velocity to the newer one's instant.
     */
    /**
     * How far ahead two driven cars' meeting is looked for, so that both clients simulate the pair before the bumpers
     * meet: shoveLook, plus the age of what we know of them (their last reports), plus the start's way to the slower
     * client, its first inputs' way back and the first states' way out again (a round trip and a half).
     */
    private double look(Car a, Car b, long nowMs) {
        double age = Math.max(nowMs - ranAt(a, a.now.seq), nowMs - ranAt(b, b.now.seq));
        return tune.shoveLook + (M.clamp(age, 0, 500) + 1.5 * Math.max(rtt(a.driver), rtt(b.driver))) / 1000.0;
    }

    /** A driver's round trip in ms: our own echo's quickest, the game's ping until there is one. */
    private double rtt(long player) {
        Clock k = clocks.get(player);
        return k != null && k.rttN > 0 ? Math.min(1000, k.rttMin) : 2.0 * Math.max(0, Math.min(500, host.latencyMs(player)));
    }

    private boolean withinNow(Car a, Car b, double margin, double look) {
        if (a.joint != null && a.joint == b.joint) {
            return look > 0 ? withinSoon(a, b, margin, look, 0, 0) : within(a, b, margin);   // (one simulation: one instant)
        }
        double ta = ranAt(a, a.now.seq), tb = ranAt(b, b.now.seq);
        double da = ta < tb ? Math.min(0.5, (tb - ta) / 1000) : 0, db = tb < ta ? Math.min(0.5, (ta - tb) / 1000) : 0;
        return look > 0 ? withinSoon(a, b, margin, look, da, db) : withinAt(a, b, margin, da, db);
    }

    /** On their way to each other: within margin at some instant up to when they are closest, in the next `look` seconds? */
    private boolean withinSoon(Car a, Car b, double margin, double look, double da, double db) {
        CarView p = a.now, q = b.now;
        double ax = p.px, ay = p.py, az = p.pz, bx = q.px, by = q.py, bz = q.pz;
        {
            double rx = bx + q.vx * db - ax - p.vx * da, ry = by + q.vy * db - ay - p.vy * da, rz = bz + q.vz * db - az - p.vz * da;
            double vx = q.vx - p.vx, vy = q.vy - p.vy, vz = q.vz - p.vz, v2 = vx * vx + vy * vy + vz * vz;
            double t = v2 < 1e-9 ? 0 : M.clamp(M.neg(rx * vx + ry * vy + rz * vz) / v2, 0, look);
            // (their hulls meet before their centres are closest: any instant up to then will do)
            boolean in = false;
            int n = (int) M.clamp(Math.ceil(Math.sqrt(v2) * t), 1, 40);      // (a look every block of the way)
            for (int i = 1; i <= n && !in; i++) {
                // (their paths are straight lines at today's speed; a pedal can add shoveAccel to each meanwhile)
                double ti = t * i / n;
                in = withinAt(a, b, margin + tune.shoveAccel * ti * ti, da + ti, db + ti);
            }
            return in;
        }
    }

    private boolean withinAt(Car a, Car b, double margin, double da, double db) {
        CarView p = a.now, q = b.now;
        double ax = p.px, ay = p.py, az = p.pz, bx = q.px, by = q.py, bz = q.pz;
        p.px += p.vx * da;
        p.py += p.vy * da;
        p.pz += p.vz * da;
        q.px += q.vx * db;
        q.py += q.vy * db;
        q.pz += q.vz * db;
        boolean in = within(a, b, margin);
        p.px = ax;
        p.py = ay;
        p.pz = az;
        q.px = bx;
        q.py = by;
        q.pz = bz;
        return in;
    }

    /**
     * The server time (ms) step seq of a car stands for in the joint simulation it is in (the group's clock; NaN for a
     * car in none). For the tests, to put two cars' published states side by side at one instant.
     */
    public double jointStepMs(int car, int seq) {
        Car c = cars.get(car);
        return c == null || c.mode != JOINT || c.joint == null ? Double.NaN : c.joint.tau + (seq - c.jS0) * STEP_MS;
    }

    /**
     * When (server ms) the driver's client ran step seq of its car: its quickest reports of the last seconds arrived
     * one quickest trip after their step, and the quickest trip is half the quickest round trip of our own echo
     * (S_TIME). The game's ping is no good for this: it is an average, refreshed every 15 s, in whole ticks.
     */
    private double ranAt(Car c, int seq) {
        return seq * STEP_MS + c.offMin - rtt(c.driver) / 2;
    }

    /**
     * A driven car comes into a joint simulation, from its last accepted report, bit for bit. It is lined up to the
     * group's clock: it runs alone, on its own driver's inputs, from its report's step up to the first group step
     * that lies at or after its report's instant and is not yet done, and is stepped with the group from there. The
     * members already in it are not touched: no new epoch, no restart; their next state names one car more.
     */
    private void enter(Joint g, Car c, long nowMs) {
        // (When its client ran that step, by its reports' timing; but no earlier than that report can have been on its
        // way: the quickest trip plus soloSlackMs of jitter, see baseRanMs. The steps from there to the group's clock it runs alone,
        // through whatever stands in front of it, so they are only ever a link's lateness. A client whose clock ran
        // fast had this estimate a second in the past: its car crept alone through the one it was joining.)
        double at = Math.max(ranAt(c, c.base.seq), c.baseRanMs);
        int k0 = (int) Math.max(g.n, Math.ceil((at - g.tau) / STEP_MS - 1e-6));
        int solo = (int) Math.max(0, Math.min(Net.STEP_HZ, M.round((g.tau + k0 * STEP_MS - at) / STEP_MS)));
        soloLongest = Math.max(soloLongest, solo);
        c.sim.load(c.baseExact);                         // its last accepted report, exactly
        dropMods(c);                                     // (later records: at their steps in the group's run)
        c.jFrom = k0;
        c.jS0 = c.base.seq + solo - k0;
        c.jAt = c.jHave = c.base.seq;
        c.jLast = c.jUsed = c.base.input;
        c.jTold = -1;
        c.jApartMs = -1;
        c.jGraceMs = nowMs + tune.shoveWaitMs + 2.0 * Math.max(0, Math.min(500, host.latencyMs(c.driver)));
        if (c.jIn == null) {
            c.jIn = new int[JIN];
        }
        c.joint = g;
        c.mode = JOINT;
        c.epoch = c.epoch + 1 & 0xff;                    // its reports still on their way are not for this any more
        c.pending = 0;
        c.lastReportMs = nowMs;
        c.restSteps = 0;
        int at0 = 0;
        while (at0 < g.cars.size() && g.cars.get(at0).id < c.id) {
            at0++;
        }
        g.cars.add(at0, c);
        jmsg.car = c.id;
        jmsg.epoch = c.epoch;
        jmsg.flags = Net.JOINT_START;
        jmsg.seq = c.base.seq;
        jmsg.others = 0;
        for (Car o : g.cars) {
            if (o != c) {
                jmsg.other[jmsg.others++] = o.id;
            }
        }
        if (jmsg.others == 0) {
            first = c;                                   // (the first of a new pair: told when the second is in)
            return;
        }
        byte[] start = CarCodec.joint(jmsg);
        if (first != null && first.joint == g) {
            jmsg.car = first.id;
            jmsg.epoch = first.epoch;
            jmsg.seq = first.base.seq;
            jmsg.others = 1;
            jmsg.other[0] = c.id;
            host.send(first.driver, CarCodec.joint(jmsg));
        }
        first = null;
        host.send(c.driver, start);
        if (g.cars.size() == 2) {
            // A new pair: each driver hears the other car's state at once (JOINT_FIRST). The group's own first state
            // comes only when it first steps, and it steps once both drivers' inputs since the start are in: a round
            // trip after they heard of it. Until then the client had nothing of the other car to predict, and a start
            // a quarter of a second before the hit drew the own car through the other one and then back
            // (NetSimStallTest.aJointThatBeginsJustBeforeTheHitIsPredictedFromItsStart). Each car is sent as its last
            // report has it, exactly; the two reports are of different instants, so the message says at which step
            // of the receiver's the other car's state holds (by the group's own lining-up, see above), and its client
            // brings the car in there. Nothing is run forward here.
            for (int i = 0; i < 2; i++) {
                firstState(g.cars.get(i), g.cars.get(1 - i));
            }
        }
    }

    private void firstState(Car to, Car o) {
        int at = to.base.seq + (o.base.seq - o.jS0) - (to.base.seq - to.jS0);
        if (to.driver == 0 || Math.abs(at - to.base.seq) > Net.STEP_HZ) {
            return;                                      // (it waits for the group's first state, as before)
        }
        jmsg.car = to.id;
        jmsg.epoch = to.epoch;
        jmsg.flags = Net.JOINT_FIRST;
        jmsg.seq = to.base.seq;
        jmsg.exact = to.baseExact;
        jmsg.others = 1;
        jmsg.other[0] = o.id;
        jmsg.otherSeq[0] = o.base.seq;
        jmsg.otherInput[0] = o.base.input;
        jmsg.otherExact[0] = o.baseExact;
        jmsg.runs[0] = 0;
        jmsg.otherAt[0] = at;
        host.send(to.driver, CarCodec.joint(jmsg));
    }

    private Car first;

    /** A joint car's driver says what it pressed, step by step. */
    private void inputs(long player, CarCodec.StateMsg m, long nowMs) {
        Car c = cars.get(m.car);
        if (c == null || c.driver != player || m.epoch != c.epoch || c.joint == null) {
            dropped++;
            return;
        }
        if (c.reportsMs < 0) {
            c.reports = tune.reportBank;
        } else {
            c.reports = Math.min(tune.reportBank, c.reports + (nowMs - c.reportsMs) * tune.reportsPerSec / 1000.0);
        }
        c.reportsMs = nowMs;
        if (c.reports < 1) {
            dropped++;
            return;
        }
        c.reports -= 1;
        if (m.seq <= c.jHave || m.runs == 0) {
            ignoredStale++;
            return;
        }
        // the same clock as a report's: nobody's steps run faster than real time
        c.clock += (nowMs - c.clockMs) / 1000.0 * tune.clockSlack;
        c.clockMs = nowMs;
        double behind = c.clock - (m.seq - c.clockSeq) * Net.STEP;
        if (behind < 0 - tune.clockLead) {
            dropped++;                                   // steps from further ahead than real time allows: not taken
            return;                                      // (the pair goes on with what it has; see absent())
        }
        if (behind > tune.clockBehind) {
            c.clock -= behind - tune.clockBehind;
        }
        if (m.seq - c.jAt >= JIN - 8) {
            dropped++;                                   // (further ahead of the simulation than a late driver can be)
            return;
        }
        int covered = m.covered();
        for (int s = Math.max(c.jHave, c.jAt) + 1; s <= m.seq; s++) {
            int back = m.seq - s;
            c.jIn[s & JIN - 1] = m.inputAt(Math.min(back, covered - 1));
        }
        c.jHave = m.seq;
        c.base.input = c.jLast;
        horn(c, m, nowMs);
        c.jLast = m.input();
        c.base.input = c.jLast;
        c.lastReportMs = nowMs;
        double offset = nowMs - m.seq * STEP_MS;
        c.lateBase = Math.min(offset, c.lateBase + (nowMs - c.lateMs) * (tune.clockSlack - 1));
        c.lateMs = nowMs;
        c.lateN++;
        c.clocked(offset);
        inputsTaken++;
    }

    /** The input a joint car holds over step seq: its driver's, or (not here in time) the last one we have. */
    /**
     * A joint driver who has said nothing for holdInputMs (a hung browser, a dead line): nobody waits for its inputs,
     * its car coasts in the pair until it speaks again. The pair stays one simulation: two cars pressed together are
     * never handed back to two separate ones because one driver went quiet.
     */
    private boolean absent(Car c, long nowMs) {
        return c.driver == 0 || nowMs - c.lastReportMs > tune.holdInputMs && nowMs > c.jGraceMs;
    }

    private int jointInput(Car c, int seq, double ran, long nowMs) {
        if (c.driver == 0) {
            return CarInput.park(c.jLast);               // (a member whose driver got out, see setDriver)
        }
        if (seq <= c.jHave) {
            return c.jIn[seq & JIN - 1];
        }
        jointLateSteps++;
        // (waited for longer because nobody was near: the same keys as if it had not been, or a dead line's car stopped shorter)
        return Math.min(nowMs, ran + tune.shoveWaitMs) - c.lastReportMs > tune.holdInputMs ? CarInput.coast(c.jLast) : c.jLast;
    }

    /** Must the simulation still wait for this driver's inputs for its step seq, which stands for server time ran? */
    private boolean awaited(Car c, int seq, double ran, long nowMs) {
        if (c.jHave >= seq || c.driver == 0) {
            return false;
        }
        return !absent(c, nowMs) && nowMs <= Math.max(c.jGraceMs, ran + tune.shoveWaitMs)
            // (from a driver heard of within that time: a line that is dead for longer is waited for no more, or the group would
            // stay that far behind for good)
            || nowMs <= ran + tune.shoveRoomMs && nowMs - c.lastReportMs <= tune.shoveRoomMs && alone(c, nowMs);
    }

    /**
     * The group stands and waits for keys that are later than shoveWaitMs, because nobody is near (alone). The drivers know better
     * themselves, but who watches would hear nothing of these cars for up to a second, and guess them so far ahead that a car whose
     * line had died rolled back at 9 m/s. So they are told where the cars go on the keys we have, as when a driver outside falls
     * silent: a stand-in, void when the driver speaks. The simulation itself stays where it is. True while it does.
     */
    private boolean standIn(Joint g, long nowMs) {
        boolean late = false, quiet = true;
        for (Car c : g.cars) {
            double ran = g.tau + (c.jAt + 1 - c.jS0) * STEP_MS;
            if (c.driver != 0 && c.jHave <= c.jAt && nowMs > Math.max(c.jGraceMs, ran + tune.shoveWaitMs)) {
                late = true;
                quiet &= absent(c, nowMs);
            }
        }
        if (!late) {
            boolean kept = false;
            for (Car c : g.cars) {
                kept |= c.driver != 0 && c.jAt > c.jHave;
            }
            for (Car c : g.cars) {
                endStandIn(c, kept);
            }
            return false;
        }
        double until = quiet ? nowMs : nowMs - tune.shoveWaitMs;
        for (Car c : g.cars) {
            byte[] real = c.sim.save();
            if (c.jGuess == null) {
                c.jGuess = real;
                c.jGuessAt = c.jAt;
                c.track = c.track + 1 & 0xff;
            }
            c.sim.load(c.jGuess);
            int steps = 0;
            for (double ran; steps < Net.STEP_HZ && (ran = g.tau + (c.jGuessAt + 1 - c.jS0) * STEP_MS) <= until; steps++) {
                c.sim.step(tmpInput = guessInput(c, ++c.jGuessAt, ran, nowMs));
            }
            if (steps > 0) {
                c.sim.view(tmpB);
                tmpB.seq = c.jGuessAt;
                tmpB.input = tmpInput;
                byte[] m = CarCodec.snap(c.id, c.track, Net.SNAP_SERVER | Net.SNAP_GUESS, tmpB);
                for (long w : c.watchers) {
                    if (w != c.driver) {
                        host.send(w, m);
                    }
                }
                c.jGuess = c.sim.save();
                resimSteps += steps;
            }
            c.sim.load(real);
        }
        return true;
    }

    private int tmpInput;

    /** The stand-in's keys: the driver's where they are known, else what the joint simulation would have used. */
    private int guessInput(Car c, int seq, double ran, long nowMs) {
        int was = jointLateSteps, in = jointInput(c, seq, ran, nowMs);
        jointLateSteps = was;                            // (nothing was really stepped on them)
        return in;
    }

    /** {@code kept}: the simulation itself went on on the old keys, just as the stand-in did, so its line simply goes on. */
    private void endStandIn(Car c, boolean kept) {
        if (c.jGuess == null) {
            return;
        }
        c.jGuess = null;
        if (!kept) {
            c.track = c.track + 1 & 0xff;
            c.jBack = c.jGuessAt;
        }
    }

    /** Can no other car of its joint simulation have reached this one by now, whatever the pedals did since the last steps we have of the two? */
    private boolean alone(Car c, long nowMs) {
        double tc = c.joint.tau + (c.jAt - c.jS0) * STEP_MS;
        for (Car o : c.joint.cars) {
            if (o == c) {
                continue;
            }
            // (one still on its way in stands at another instant: carried on to the later one first)
            double to = c.joint.tau + (o.jAt - o.jS0) * STEP_MS, dc = Math.max(0, to - tc) / 1000, d = Math.max(0, tc - to) / 1000;
            double left = Math.max(0, nowMs - Math.max(tc, to)) / 1000;
            for (int i = 0; i <= 5; i++) {
                double t = left * i / 5, pedal = t + Math.max(dc, d);
                if (withinAt(c, o, tune.shoveMargin + tune.shoveAccel * pedal * pedal, dc + t, d + t)) {
                    return false;
                }
            }
        }
        return true;
    }

    private final Car[] jCars = new Car[Net.JOINT_MAX];
    private final CarSim[] jSims = new CarSim[Net.JOINT_MAX];
    private final CarSpec[] jSpecs = new CarSpec[Net.JOINT_MAX];
    private final int[] jInputs = new int[Net.JOINT_MAX];
    private final byte[][] jExact = new byte[Net.JOINT_MAX][];

    /** Steps every joint simulation as far as its drivers' inputs (or the wait for them) allow. Once a tick. */
    private void shoving(long nowMs) {
        // two joint simulations that met: one, as soon as their clocks stand within half a step of each other (the one
        // that is ahead holds still for the other meanwhile, which is at most the wait for a late driver; given up
        // after half a second, and tried again if they still lean on each other)
        for (int at = joints.size() - 1; at >= 0; at--) {
            Joint g = joints.get(at), o = g.partner;
            if (o == null) {
                continue;
            }
            boolean all = true;
            for (Car c : g.cars) {
                all &= g.active(c);
            }
            for (Car c : o.cars) {
                all &= o.active(c);
            }
            if (!joints.contains(o) || o.partner != g || g.cars.size() + o.cars.size() > Net.JOINT_MAX || nowMs - g.partnerMs > 500) {
                g.partner = null;
                if (o.partner == g) {
                    o.partner = null;
                }
            } else if (all && Math.abs(g.time() - o.time()) <= STEP_MS / 2 + 1e-6 && joints.indexOf(o) < at) {
                for (Car c : g.cars) {                   // g's cars go on in o, at the step they are at
                    c.jFrom = o.n;
                    c.jS0 = c.jAt - o.n;
                    c.joint = o;
                    int at0 = 0;
                    while (at0 < o.cars.size() && o.cars.get(at0).id < c.id) {
                        at0++;
                    }
                    o.cars.add(at0, c);
                }
                o.partner = null;
                joints.remove(at);
                jointsMerged++;
            }
        }
        for (int at = joints.size() - 1; at >= 0; at--) {
            Joint g = joints.get(at);
            int steps = 0, groupSteps = 0;
            // a newcomer first runs alone up to the group step it comes in at
            for (int i = 0; i < g.cars.size(); i++) {
                Car c = g.cars.get(i);
                boolean moved = false;
                while (c.jAt < c.jS0 + c.jFrom && steps < Net.STEP_HZ) {
                    int seq = c.jAt + 1;
                    if (awaited(c, seq, g.tau + (seq - c.jS0) * STEP_MS, nowMs)) {
                        break;
                    }
                    if (seq == c.base.seq + 1 && c.jAt == c.base.seq) {
                        c.sim.view(tmpB);                // (where its solo steps start: soloRan)
                        c.soloX = tmpB.px;
                        c.soloY = tmpB.py;
                        c.soloZ = tmpB.pz;
                    }
                    c.jUsed = jointInput(c, seq, g.tau + (seq - c.jS0) * STEP_MS, nowMs);
                    modsAt(c, seq);
                    c.sim.step(c.jUsed);
                    c.jAt = seq;
                    steps++;
                    moved = true;
                }
                if (moved) {
                    c.sim.view(c.now);
                    c.now.seq = c.jAt;
                    c.now.input = c.jUsed;
                    soloRan = Math.max(soloRan, M.len(c.now.px - c.soloX, c.now.py - c.soloY, c.now.pz - c.soloZ));
                }
            }
            push.clear();
            boolean stepped = false;
            while (steps < Net.STEP_HZ) {
                double ran = g.tau + (g.n + 1) * STEP_MS;
                if (nowMs < ran - 50) {
                    break;                               // never ahead of real time
                }
                if (g.partner != null && g.time() + STEP_MS > g.partner.time() + STEP_MS / 2 + 1e-6) {
                    break;                               // (no further than level with the other one: then they are one)
                }
                int k = 0;
                boolean wait = false;
                for (int i = 0; i < g.cars.size() && !wait; i++) {
                    Car c = g.cars.get(i);
                    if (c.jFrom > g.n) {
                        continue;                        // comes in at a later group step
                    }
                    // not there yet (still running alone), or its driver's inputs for this step are still on their way
                    wait = c.jAt < c.jS0 + g.n || awaited(c, c.jAt + 1, ran, nowMs);
                    jCars[k++] = c;
                }
                if (wait || k < 2) {
                    break;
                }
                for (int i = 0; i < k; i++) {
                    Car c = jCars[i];
                    c.jUsed = jointInput(c, c.jAt + 1, ran, nowMs);
                    modsAt(c, c.jAt + 1);
                    jSims[i] = c.sim;
                    jSpecs[i] = c.spec;
                    jInputs[i] = c.jUsed;
                }
                push.step(jSims, jSpecs, jInputs, k, jInputs[0]);
                if (push.closing > tune.judgeMin && push.hitA >= 0) {
                    hitA = jCars[push.hitA];
                    hitB = jCars[push.hitB];
                }
                for (int i = 0; i < k; i++) {
                    jCars[i].jAt++;
                    jSims[i].view(jView[i] == null ? jView[i] = new CarView() : jView[i]);
                }
                boolean deep = false;
                for (int i = 0; i < k; i++) {
                    for (int j = i + 1; j < k; j++) {
                        if (Collide.overlap(jView[i], jSpecs[i], jView[j], jSpecs[j], jContact)) {
                            jointDeepest = Math.max(jointDeepest, jContact.depth);
                            deep |= jContact.depth > DEEP;
                        }
                    }
                }
                g.deepRun = deep ? g.deepRun + 1 : 0;
                jointDeepSteps = Math.max(jointDeepSteps, g.deepRun);
                g.n++;
                steps++;
                groupSteps++;
                stepped = true;
            }
            jointSteps += groupSteps;
            resimSteps += steps + groupSteps * (g.cars.size() - 1);
            // who was stepped with the group (and is at its step): they are told, and their states go out
            int k = 0;
            boolean quiet = true;
            for (Car c : g.cars) {
                if (g.active(c)) {
                    if (stepped) {
                        c.sim.view(c.now);
                        c.now.seq = c.jAt;
                        c.now.input = c.jUsed;
                    }
                    // cars standing with the same controls held: said once, then four times a second to the watchers
                    // and once a second to the drivers (who predict exactly that)
                    quiet &= c.now.atRest() && c.jUsed == c.jTold;
                    jCars[k++] = c;
                }
            }
            // (the step that stops them is shown to the watchers at once, like every moving one: until 2026-12-24 a pair
            // that came to rest in one step, as the joint contact solve stops a pair at a wall, went quiet with its last
            // word a moving frame, and every watcher drew the cars driving on for 250 ms, then snapping back; a rider saw
            // 0.50 m/s jolts. The drivers predict the stop themselves: their states stay as they were, once a second;
            // an extra state at the stop restarted their replays and cost a longhauler's own car 1.88 m/s at ping 250
            // as a third car came in)
            boolean waits = standIn(g, nowMs);
            boolean snaps = !quiet || !g.saidQuiet || nowMs - g.snapMs >= 250, states = !quiet || nowMs - g.stateMs >= tune.shoveQuietMs;
            if (stepped && snaps) {
                g.snapMs = nowMs;
                g.saidQuiet = quiet;
                for (int i = 0; i < k; i++) {
                    Car c = jCars[i];
                    remember(c, nowMs);
                    if (!c.watchers.isEmpty()) {
                        int flags = Net.SNAP_SERVER;
                        if (c.resync) {
                            flags |= Net.SNAP_RESYNC;
                            c.resync = false;
                        }
                        if (c.jBack >= 0) {              // (its driver's keys came after all: its own word, over the stand-in)
                            flags &= ~Net.SNAP_SERVER;
                            c.jBack = c.now.seq > c.jBack ? -1 : c.jBack;
                        }
                        byte[] m = CarCodec.snap(c.id, c.track, flags, c.now);
                        for (long w : c.watchers) {
                            if (w != c.driver) {             // (the other drivers too: their picture of this car is
                                host.send(w, m);             // not drawn meanwhile, but must be there, warm, at the end)
                            }
                        }
                    }
                    host.moved(c.id, c.now);
                }
            }
            if (stepped && states && k >= 2) {
                for (int i = 0; i < k; i++) {
                    jExact[i] = jCars[i].sim.save();
                }
                for (int i = 0; i < k; i++) {
                    tellJoint(i, k);
                    jCars[i].jTold = jCars[i].jUsed;
                }
                g.stateMs = nowMs;
            }
            if (stepped && push.closing > tune.judgeMin && hitA != null) {
                if (nowMs - g.hitMs > 400) {
                    crashes++;
                    host.crash(hitA.id, hitB.id, push.impulse, push.closing);
                    byte[] fx = CarCodec.fx(hitA.id, Net.FX_CRASH, Math.min(120, push.closing));
                    for (long w : hitA.watchers) {
                        host.send(w, fx);
                    }
                }
                g.hitMs = nowMs;
            }
            hitA = hitB = null;
            // over for a member that has been apart from every other one (and not about to meet one again) for a while; not
            // while the group stands and waits: it would go on alone from up to a second ago
            g.waitMs = waits ? Math.min(g.waitMs, nowMs) : Long.MAX_VALUE;
            if (waits && nowMs - g.waitMs <= tune.shoveRoomMs) {
                continue;
            }
            for (int i = g.cars.size() - 1; i >= 0 && g.cars.size() > 1; i--) {
                Car c = g.cars.get(i);
                if (!g.active(c)) {
                    continue;
                }
                boolean near = false;
                for (Car o : g.cars) {
                    Car lo = c.id < o.id ? c : o, hi = lo == c ? o : c;      // (one answer for a pair, whoever asks)
                    near |= o != c && (!g.active(o) || within(lo, hi, tune.shoveApart) || withinNow(lo, hi, tune.shoveMargin, tune.shoveStay) || leans(lo, hi, nowMs));
                }
                if (near) {
                    c.jApartMs = -1;
                } else if (c.jApartMs < 0) {
                    c.jApartMs = nowMs;
                } else if (nowMs - c.jApartMs >= tune.shoveApartMs) {
                    leaveJoint(c, nowMs);
                }
            }
        }
    }

    private Car hitA, hitB;

    /** To member i of the k that were stepped (jCars, jExact): its state and every other's, at this step. */
    private void tellJoint(int i, int k) {
        Car c = jCars[i];
        if (c.driver == 0) {
            return;
        }
        jmsg.car = c.id;
        jmsg.epoch = c.epoch;
        jmsg.flags = 0;
        jmsg.seq = c.jAt;
        jmsg.exact = jExact[i];
        jmsg.others = 0;
        for (int x = 0; x < k; x++) {
            if (x == i) {
                continue;
            }
            Car o = jCars[x];
            int at = jmsg.others++;
            jmsg.other[at] = o.id;
            jmsg.otherSeq[at] = o.jAt;
            jmsg.otherInput[at] = o.jUsed;
            jmsg.otherExact[at] = jExact[x];
            int runs = 0, most = CarCodec.MAX_RUNS / (k - 1);
            for (int q = o.jAt + 1; q <= o.jHave; q++) { // what that driver did after this step, as far as we know
                int in = o.jIn[q & JIN - 1];
                if (runs > 0 && jmsg.runInputs[at][runs - 1] == in && jmsg.runSteps[at][runs - 1] < 255) {
                    jmsg.runSteps[at][runs - 1]++;
                } else if (runs == most) {
                    break;
                } else {
                    jmsg.runSteps[at][runs] = 1;
                    jmsg.runInputs[at][runs++] = in;
                }
            }
            jmsg.runs[at] = runs;
        }
        host.send(c.driver, CarCodec.joint(jmsg));
    }

    /**
     * The joint simulation is over for this car: it is its own driver's again, from exactly the state it has here.
     * The others go on, told at once that they are one fewer; the last one left goes too. Every driver first hears
     * what ends (S_JOINT), then gets the snapshot its picture of the other car starts again from: the other way round
     * that snapshot would belong to the time before, and the picture would wait for the next one (a ping of jolt).
     */
    private void leaveJoint(Car c, long nowMs) {
        Joint g = c.joint;
        if (g == null) {
            return;
        }
        // A car whose driver got out while the joint held it against another: the driver that is left gets it as a
        // pushed car in the same message that ends the joint (protocol 5), from the joint's own last step. Its client
        // replays to its present with the car in place, and its reports carry it from their first step, so we
        // re-simulate them with it. Ended without it, that client replayed up to the slower link's lateness with its
        // car alone, and a car leaning on the emptied one sprang into its place and was put back a message later.
        Car parked = c.jParked && g.cars.size() == 2 && g.active(c) ? c : null;
        int left = 0;
        left(g, c, nowMs, null);
        gone[left++] = c;
        if (g.cars.size() == 1) {
            Car o = g.cars.get(0);
            gone[left++] = o;
            left(g, o, nowMs, parked != null && g.active(o) && o.driver != 0 && o.world == c.world && c.watchers.contains(o.driver)
                    && c.towedBy == null && c.pushing.isEmpty() && o.pushing.size() < Net.MAX_PUSHED ? parked : null);
        }
        if (g.cars.isEmpty()) {
            if (joints.remove(g)) {
                jointsEnded++;
            }
            if (g.partner != null && g.partner.partner == g) {
                g.partner.partner = null;
            }
        } else {
            int k = 0;
            for (Car o : g.cars) {
                if (g.active(o)) {
                    jExact[k] = o.sim.save();
                    jCars[k++] = o;
                }
            }
            for (int i = 0; i < k && k >= 2; i++) {
                tellJoint(i, k);
            }
        }
        for (int i = 0; i < left; i++) {
            Car x = gone[i];
            remember(x, nowMs);
            relay(x, Net.SNAP_SERVER, x.driver);         // (the other drivers' picture of it starts again from here)
            for (Car o : g.cars) {                       // and its driver's picture of each car that goes on
                if (x.driver != 0 && o.watchers.contains(x.driver)) {
                    host.send(x.driver, CarCodec.snap(o.id, o.track, Net.SNAP_SERVER, o.now));
                }
            }
            if (x.driver == 0 && x.towedBy == null && x.mode == DRIVEN && (x != c || !c.jParked)) {
                freed(x, nowMs);                         // a member nobody drove (see setDriver): ours to simulate
            }
        }
        // Nobody drives any more: the members that stayed (see setDriver) are every one its own again.
        if (!dissolving && joints.contains(g) && drivers(g, null) == 0) {
            dissolving = true;
            while (joints.contains(g) && !g.cars.isEmpty()) {
                leaveJoint(g.cars.get(g.cars.size() - 1), nowMs);
            }
            dissolving = false;
        }
    }

    private boolean dissolving;
    /** Times a car stayed a member of a joint simulation when its driver got out (see setDriver). */
    public int jointsStayed;

    /** The members of a joint simulation that have a driver, not counting {@code but}. */
    private static int drivers(Joint g, Car but) {
        int n = 0;
        for (Car o : g.cars) {
            if (o != but && o.driver != 0) {
                n++;
            }
        }
        return n;
    }

    /** A car nobody drives is out of its joint simulation: we simulate it from here until it rests. */
    private void freed(Car c, long nowMs) {
        c.lastStepMs = nowMs;
        c.simInput = CarInput.coast(c.now.input);
        c.stepOwed = 0;
        c.pending = 0;
        c.mode = FREE;
        c.restSteps = 0;
    }

    private final Car[] gone = new Car[2];
    /** {@code with}: a car that has just left the same joint without a driver and is this driver's to push from here. */
    private void left(Joint g, Car c, long nowMs, Car with) {
        g.cars.remove(c);
        c.joint = null;
        endStandIn(c, false);
        c.jBack = -1;
        c.sim.view(c.now);
        c.now.seq = c.jAt;
        c.now.input = c.jUsed;
        c.mode = DRIVEN;
        c.epoch = c.epoch + 1 & 0xff;
        c.pending = 0;
        c.base.set(c.now);
        c.baseExact = c.sim.save();
        c.pre.set(c.now);
        c.lastReportMs = nowMs;
        c.baseRanMs = g.time() - tune.soloSlackMs;       // (the group's clock is when its client ran that step)
        c.idleSinceMs = -1;
        c.restSteps = 0;
        c.jApartMs = -1;
        if (c.driver != 0) {
            jmsg.car = c.id;
            jmsg.epoch = c.epoch;
            jmsg.flags = Net.JOINT_END;
            jmsg.seq = c.jAt;
            jmsg.exact = c.baseExact;
            jmsg.others = 0;
            if (with != null) {                          // (as attach() does, at the joint's last step and without S_TOW)
                with.mode = TOWED;
                with.towedBy = c;
                with.joined = false;
                with.untowing = false;
                with.apartSinceMs = -1;
                with.simInput = CarInput.coast(with.now.input);
                with.now.input = with.simInput;
                with.base.set(with.now);
                with.baseExact = with.sim.save();
                c.pushing.add(with);
                tows++;
                jointsHanded++;
                jmsg.others = 1;
                jmsg.other[0] = with.id;
                jmsg.otherSeq[0] = with.now.seq;
                jmsg.otherInput[0] = with.simInput;
                jmsg.otherExact[0] = with.baseExact;
                jmsg.runs[0] = 0;
            }
            host.send(c.driver, CarCodec.joint(jmsg));
        }
        jointsLeft++;
    }

    // ------------------------------------------------------------------ car against car

    private void judge(long nowMs) {
        for (int i = 0; i < order.size(); i++) {
            Car a = order.get(i);
            for (int j = i + 1; j < order.size(); j++) {
                Car b = order.get(j);
                if (a.world != b.world || a.mode == ASLEEP && b.mode == ASLEEP) {
                    continue;
                }
                if (a.towedBy == b || b.towedBy == a
                        || a.towedBy != null && a.towedBy == b.towedBy && a.joined && b.joined) {
                    continue;                            // one simulation: their contact is solved in its steps
                }
                if (a.joint != null && a.joint == b.joint) {
                    continue;
                }
                if (Collide.overlap(a.now, a.spec, b.now, b.spec, contact)) {
                    hit(a, b, nowMs);
                    // cars we simulate ourselves are pushed apart here; drivers' clients do their own share
                    double ma = a.spec.mass, mb = b.spec.mass;
                    boolean oa = ours(a), ob = ours(b);
                    if (oa) {
                        Collide.separate(a.now, contact, -1, ob ? mb / (ma + mb) : 1);
                        place(a, a.now);
                    }
                    if (ob) {
                        Collide.separate(b.now, contact, 1, oa ? ma / (ma + mb) : 1);
                        place(b, b.now);
                    }
                }
            }
        }
        if (hits.isEmpty()) {
            return;
        }
        List<Long> over = null;
        for (Map.Entry<Long, Hit> e : hits.entrySet()) {
            Hit h = e.getValue();
            if (!h.judged && nowMs - h.startMs >= tune.judgeMs) {
                h.judged = true;
                owe(h, h.a, h.preA, h.dva, nowMs);
                owe(h, h.b, h.preB, h.dvb, nowMs);
            }
            if (nowMs - h.lastMs > 400) {
                if (over == null) {
                    over = new ArrayList<>();
                }
                over.add(e.getKey());
            }
        }
        if (over != null) {
            for (Long k : over) {
                hits.remove(k);
            }
        }
    }

    /**
     * Our re-run of a report the driver's word could not stand for (the correction's state) runs the car alone: it
     * knows nothing of a car that is not in its group. Left like that, a car whose reports keep being corrected while it
     * drives into another driver's car went into it by its re-runs: each correction started where the last one ended,
     * inside the other car (judge pushed only the car we step meanwhile apart, never the correction's state), and the
     * next re-run drove on from there (NetSimStalePictureTest, the pusher's client with a ghost of the car ahead: 0.37
     * blocks between the two centres, 37 corrections). So the correction's state is never inside another car as we
     * have it: the touch is judged like one we saw (hit), and the car is put out of the other one and loses its speed
     * into it.
     */
    private void keepOut(Car c, long nowMs) {
        for (int i = 0; i < order.size(); i++) {
            Car o = order.get(i);
            if (o == c || o.world != c.world || o.towedBy == c || c.towedBy == o || c.joint != null && c.joint == o.joint
                    || o.towedBy != null && o.towedBy == c.towedBy || !Collide.overlap(c.now, c.spec, o.now, o.spec, contact)) {
                continue;
            }
            hit(c, o, nowMs);
            boolean ob = ours(o);
            Collide.separate(c.now, contact, -1, ob ? o.spec.mass / (c.spec.mass + o.spec.mass) : 1);
            if (ob) {
                Collide.separate(o.now, contact, 1, c.spec.mass / (c.spec.mass + o.spec.mass));
                place(o, o.now);
            }
            stopInto(c.now, o.now, contact);
            place(c, c.now);
        }
    }

    /**
     * A car we step, pressed into another one: whatever speed it still has into the other car along the contact normal
     * (A → B, s being A) is taken out, so its next steps do not drive it in again (a pushed-apart position alone keeps
     * a throttle's speed, and every tick ends a tick's way inside again).
     */
    private static void stopInto(CarView s, CarView other, Collide.Contact n) {
        double closing = (s.vx - other.vx) * n.nx + (s.vy - other.vy) * n.ny + (s.vz - other.vz) * n.nz;
        if (closing > 0) {
            s.vx -= closing * n.nx;
            s.vy -= closing * n.ny;
            s.vz -= closing * n.nz;
        }
    }

    /** Do we move this car ourselves (nobody's client simulates it)? */
    private static boolean ours(Car c) {
        return c.mode != DRIVEN && c.mode != TOWED;
    }

    /** The two cars touch (seen here, or claimed by a driver and believed). `contact` holds the overlap. */
    private void hit(Car a, Car b, long nowMs) {
        if (leaning.containsKey(a.id < b.id ? (long) a.id << 32 | b.id & 0xffffffffL : (long) b.id << 32 | a.id & 0xffffffffL)) {
            return;                                      // a slow touch about to become one simulation: nothing to judge
        }
        if (a.id > b.id) {                               // keep the pair (and the normal) in one order
            flip();
            hit0(b, a, nowMs);
            flip();
        } else {
            hit0(a, b, nowMs);
        }
    }

    private void flip() {
        contact.nx = M.neg(contact.nx);
        contact.ny = M.neg(contact.ny);
        contact.nz = M.neg(contact.nz);
    }

    private void hit0(Car a, Car b, long nowMs) {
        if (a.towedBy == b || b.towedBy == a) {
            return;                                      // being handed to the very driver who touches it: no hit to
        }                                                // judge, their contact is solved in that driver's steps
        // a pushed car that a third car hits is taken back at once (ours, or its own driver's, for this hit; its
        // pusher's reports still naming it are taken like a touch) and given anew at a later tick
        if (a.towedBy != null) {
            release(a, nowMs);
        }
        if (b.towedBy != null) {
            release(b, nowMs);
        }
        long key = (long) a.id << 32 | b.id & 0xffffffffL;
        Hit h = hits.get(key);
        if (h != null) {
            h.lastMs = nowMs;
            return;
        }
        h = new Hit();
        h.a = a;
        h.b = b;
        h.startMs = h.lastMs = nowMs;
        hits.put(key, h);
        a.contactUntilMs = b.contactUntilMs = nowMs + tune.judgeMs + 400;
        a.contactCar = b.id;
        b.contactCar = a.id;
        // what the hit does, from how both were moving before either showed it
        CarView pa = a.mode == DRIVEN ? a.pre : a.now, pb = b.mode == DRIVEN ? b.pre : b.now;
        h.preA.set(pa);
        h.preB.set(pb);
        tmpA.set(a.now);
        tmpB.set(b.now);
        copyMotion(pa, tmpA);
        copyMotion(pb, tmpB);
        double j = Collide.resolve(tmpA, a.spec, tmpB, b.spec, contact, true, true, 1);
        delta(pa, tmpA, h.dva);
        delta(pb, tmpB, h.dvb);
        if (j <= 0) {
            h.judged = true;                             // touching without closing: nothing to hand out
            return;
        }
        crashes++;
        host.crash(a.id, b.id, j, contact.closing);
        byte[] fx = CarCodec.fx(a.id, Net.FX_CRASH, Math.min(120, contact.closing));
        for (long w : a.watchers) {
            host.send(w, fx);
        }
        // cars we simulate take their share now; drivers get judgeMs to show theirs
        if (a.mode != DRIVEN) {
            apply(a, h.dva, 1, nowMs);
        }
        if (b.mode != DRIVEN) {
            apply(b, h.dvb, 1, nowMs);
        }
        // a pushed car that someone else hit: its pusher's client has to hear what that did to it
        for (Car t : new Car[] {a, b}) {
            Car by = t.towedBy;
            if (by != null && t.joined && by.driver != 0 && by.mode == DRIVEN && by.pending == 0) {
                crashCorrections++;
                sendCorrection(by, Net.WHY_CRASH, nowMs, Net.SNAP_SERVER);
            }
        }
    }

    private static void copyMotion(CarView from, CarView to) {
        to.vx = from.vx;
        to.vy = from.vy;
        to.vz = from.vz;
        to.wx = from.wx;
        to.wy = from.wy;
        to.wz = from.wz;
    }

    private static void delta(CarView before, CarView after, double[] d) {
        d[0] = after.vx - before.vx;
        d[1] = after.vy - before.vy;
        d[2] = after.vz - before.vz;
        d[3] = after.wx - before.wx;
        d[4] = after.wy - before.wy;
        d[5] = after.wz - before.wz;
    }

    private void apply(Car c, double[] d, double share, long nowMs) {
        if (c.mode == ASLEEP) {
            wake(c.id, nowMs);
        }
        c.now.vx += d[0] * share;
        c.now.vy += d[1] * share;
        c.now.vz += d[2] * share;
        c.now.wx += d[3] * share;
        c.now.wy += d[4] * share;
        c.now.wz += d[5] * share;
        place(c, c.now);
        c.restSteps = 0;
        if (c.mode == TOWED) {                           // (its pusher's next report starts from this)
            c.base.set(c.now);
            c.baseExact = c.sim.save();
        }
    }

    /** judgeMs after the hit: did this driver's car change its velocity the way the hit says? If not, it gets the rest. */
    private void owe(Hit h, Car c, CarView pre, double[] d, long nowMs) {
        double want = M.len(d[0], d[1], d[2]);
        if (c.mode != DRIVEN || c.pending != 0 || want < tune.judgeMin) {
            return;
        }
        double got = ((c.now.vx - pre.vx) * d[0] + (c.now.vy - pre.vy) * d[1] + (c.now.vz - pre.vz) * d[2]) / want;
        double missing = want - got;
        if (missing <= Math.max(tune.judgeAbs, tune.judgeRel * want)) {
            return;
        }
        double share = M.clamp(missing / want, 0, 1);
        c.now.vx += d[0] * share;
        c.now.vy += d[1] * share;
        c.now.vz += d[2] * share;
        c.now.wx += d[3] * share;
        c.now.wy += d[4] * share;
        c.now.wz += d[5] * share;
        place(c, c.now);
        crashCorrections++;
        sendCorrection(c, Net.WHY_CRASH, nowMs, Net.SNAP_SERVER);
    }
}
