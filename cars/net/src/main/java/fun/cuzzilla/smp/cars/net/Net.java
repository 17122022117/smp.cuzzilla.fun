package fun.cuzzilla.smp.cars.net;

/**
 * Numbers both ends of the smp:car channel agree on (docs/CARS-PLAN.md § Netcode). Pure Java, compiled into smp-polish
 * and into the browser client (TeaVM: no threads, no reflection, no String.format).
 */
public final class Net {
    private Net() {
    }

    public static final String CHANNEL = "smp:car";
    /** 2: C_MENU, S_STATUS and S_OWN. 3: C_INPUT and S_JOINT, S_TIME and C_TIME. 4: up to three others in S_JOINT. 5: the end of a joint names the others. 6: S_BEAT. 7: S_MODS names the car step it holds from. 8: gearboxes: a car's spec, exact state and input have more in them. */
    public static final int VERSION = 8;

    /**
     * The car simulation's fixed step: the physics core's substep (cars/physics CarSim.DT, 6 per 20 Hz game tick).
     * A car's "seq" counts these steps; it is the car's clock on the wire.
     */
    public static final int STEP_HZ = 120;
    public static final double STEP = 1.0 / STEP_HZ;
    /** A driver sends its state every this many steps while moving (20 Hz, one game tick) ... */
    public static final int SEND_EVERY = 6;
    /** ... and this often at rest (4 Hz heartbeat). */
    public static final int SEND_EVERY_IDLE = 30;
    /** The most physics wheels a car can have (the count itself comes from the car's spec and rides in every view). */
    public static final int MAX_WHEELS = 16;
    /** The longest exact state the physics core may hand us, bytes. */
    public static final int MAX_EXACT = 1024, MAX_SPEC = 8192, MAX_BOXES = 16;

    // client → server
    public static final int C_HELLO = 0, C_STATE = 1, C_ENTER = 2, C_EXIT = 3, C_MENU = 4, C_INPUT = 6, C_TIME = 7, C_NOTE = 8, C_PICK = 9;
    /** C_PICK buttons: bit 0 clear = attack (left click), set = use (right click); bit 1 = the off hand. */
    public static final int PICK_USE = 1, PICK_OFF_HAND = 2, PICK_MAX = 3;
    /** C_NOTE reasons: something the client swallowed that the server should answer in words. 1: the driver clicked with a weapon in hand.
     *  2: the driver changes gear by hand and used an item for the wheel (the race menu) while rolling: the click was a shift down. */
    public static final int NOTE_ARMED_CLICK = 1, NOTE_WHEEL_CLICK = 2, NOTE_MAX = 2;
    // server → client
    public static final int S_HELLO = 0, S_SNAP = 1, S_CORRECT = 2, S_ADD = 3, S_REMOVE = 4, S_SEAT = 5, S_DRIVE = 6,
            S_RELEASE = 7, S_FX = 8, S_MODS = 9, S_STATUS = 10, S_OWN = 11, S_TOW = 12, S_UNTOW = 13, S_BOX = 14,
            S_JOINT = 16, S_TIME = 17, S_BEAT = 18, S_CLOCKS = 19;
    /** S_CLOCKS (to a driver): at which step each other moving car is this instant ({@link CarClocks}). A client from before it takes no notice. */
    public static final int MAX_CLOCKS = 16;
    /** What an S_BEAT says about the driver's car: the driver's; the server stands in or waits for an answer; the server is stopping it. */
    public static final int BEAT_YOURS = 0, BEAT_STANDIN = 1, BEAT_STOPPING = 2;
    /** Most cars one driver can be pushing at once (docs/CARS-PLAN.md § Netcode, "Pushing"). */
    public static final int MAX_PUSHED = 2;
    /** Most driven cars in one joint simulation (docs/CARS-PLAN.md § Netcode, "Two driven cars meeting"). */
    public static final int JOINT_MAX = 4;
    /** Most other cars a driver's client simulates with its own: the cars it pushes, or the others of its joint simulation. */
    public static final int MAX_BODIES = Math.max(MAX_PUSHED, JOINT_MAX - 1);

    /**
     * JOINT flags (docs/CARS-PLAN.md § Netcode, "Two drivers leaning on each other"). START: the joint simulation begins,
     * send C_INPUT from the step after seq (no states). END: it is over, the car is yours alone again from this state.
     */
    public static final int JOINT_START = 1, JOINT_END = 2;
    /**
     * A state sent with START, before the group has stepped (docs/CARS-PLAN.md § Netcode, "A joint start"): our car at
     * seq (its last report) and each other car at its own last report, with the step of ours at which that state
     * holds ({@link CarCodec.Joint#otherAt}). The other car comes into our prediction at that step. In the simulator
     * these draw from their own random stream.
     */
    public static final int JOINT_FIRST = 4;

    /** SNAP flags. */
    public static final int SNAP_SERVER = 1;   // the server simulated this one (nobody drives, or the driver is silent)
    public static final int SNAP_JUMP = 2;     // a real discontinuity (teleport): show it at once, don't blend
    public static final int SNAP_GUESS = 8;    // the server's stand-in while the driver is silent: void once the driver reports
    /** A driver's car pushes this one: the message also names that car and its step at this same instant. */
    public static final int SNAP_PUSHED = 16;
    public static final int SNAP_RESYNC = 4;   // the car's clock stood still before this one (it was asleep)

    /** CORRECT reasons. */
    public static final int WHY_MOTION = 1;    // the state did not follow from the last one (re-simulation or envelope)
    public static final int WHY_RATE = 2;      // more steps than real time allows
    public static final int WHY_CRASH = 3;     // a collision the server decided
    public static final int WHY_TAKEOVER = 4;  // the driver was silent too long; this is where the car ended up
    public static final int WHY_TELEPORT = 5;  // moved by the server (command, rescue): snap, no blending

    /** STATUS flags. */
    public static final int STATUS_WRECKED = 1;
    /** The trunk lid is open (someone has the trunk menu open): a rider in the trunk place is drawn for others only then. */
    public static final int STATUS_LID = 2;

    /** OWN flags. */
    public static final int OWN_DRIVEN = 1, OWN_WRECKED = 2;
    /** The most cars in one S_OWN, and the longest name in it. */
    public static final int MAX_OWN = 32, MAX_NAME = 48;

    /** FX kinds. */
    public static final int FX_CRASH = 1, FX_HORN = 2, FX_RAM = 3;
}
