package fun.cuzzilla.smp.cars.net;

/**
 * The smp:car messages (docs/CARS-PLAN.md § Netcode, "Wire"). One message per plugin payload, first byte = type.
 * Both ends use this class, so there is one definition of every layout.
 *
 * <pre>
 * view body (50 bytes with 4 wheels):
 *   x, z   i40  1/4096 block        y  i24  1/4096 block (±2048)
 *   rot    i48  smallest-three quaternion, 3 × 15 bits + 2 bits "which one was dropped"
 *   vel    3 × i16  1/256 m/s (±128)          ang vel  3 × i16  1/1024 rad/s (±32)
 *   steer  i16 1/16384   wheels u8 (n ≤ 8)     n × compression u8 (0..0.5 m)   n × spin i16 1/64 rad/s (±512)
 *   rpm    u16          gear i8               flags u8
 *
 * client → server
 *   HELLO   u8 0, i32 version
 *   STATE   u8 1, varint car, u8 epoch, u8 ack, u8 mods, varint contact car (0 = none), i32 seq,
 *           u8 runs, runs × (u8 steps, i32 input)   the inputs of the steps up to seq, oldest first
 *           blob exact                              the physics core's exact state after step seq
 *   ENTER   u8 2, varint car, u8 seat (255 = any)        EXIT  u8 3
 * server → client
 *   HELLO   u8 0, i32 version
 *   SNAP    u8 1, varint car, u8 track, u8 flags, i32 seq, i32 input, view body [, varint by, i32 its seq: flag PUSHED]
 *   CORRECT u8 2, varint car, u8 epoch, u8 id, u8 why, i32 seq, blob exact
 *   ADD     u8 3, varint car, i32 entity, text model, i32 paint, CarSpec (9 × f32), u8 track, i32 seq, i32 input, view body
 *   REMOVE  u8 4, varint car
 *   SEAT    u8 5, varint car, u8 seat, i32 player entity (−1 = empty)
 *   DRIVE   u8 6, varint car, u8 epoch, i32 seq, i32 input, blob exact     you drive it now, starting here
 *   RELEASE u8 7, varint car
 *   FX      u8 8, varint car, u8 kind, i16 strength 1/256
 *   MODS    u8 9, varint car, u8 version, blob   server-owned values the sim needs (fuel left, wear, wrecked)
 *   TOW     u8 12, varint car, varint by (your car), i32 seq, i32 input, blob exact    you push this car now: simulate it with yours
 *   UNTOW   u8 13, varint car                                                 ... not any more (from your next report on)
 *   (the rest, the survival layer's and the joint simulation's messages S_JOINT 16, S_TIME 17, C_INPUT 6, C_TIME 7:
 *   docs/CARS-PLAN.md § Netcode "Messages"; ids 5 client → server and 14, 15 server → client were the pushed-driver
 *   messages of protocol 3 and are not used again)
 * STATE and CORRECT end with the pushed cars: u8 count, then varint car + i32 input + blob exact each (CORRECT: + i32 seq).
 * (blob = varint length + bytes)
 * </pre>
 */
public final class CarCodec {
    private CarCodec() {
    }

    static final double POS = 4096, VEL = 256, ANG = 1024, SPIN = 64;
    private static final double Q = 16383 * Math.sqrt(2);   // the three kept components are within ±1/√2

    /** Worst-case rounding per field (tests and the server's tolerances build on these). */
    public static final double POS_ERR = 0.5 / POS, VEL_ERR = 0.5 / VEL, ANG_ERR = 0.5 / ANG, ROT_ERR = 2e-4;

    // ------------------------------------------------------------------ state body

    public static void writeView(Wire.Out o, CarView s) {
        o.i40(M.round(s.px * POS));
        o.i24((int) M.clamp(M.round(s.py * POS), -0x800000, 0x7fffff));
        o.i40(M.round(s.pz * POS));
        o.i48(packQuat(s.qx, s.qy, s.qz, s.qw));
        o.i16(q16(s.vx * VEL)).i16(q16(s.vy * VEL)).i16(q16(s.vz * VEL));
        o.i16(q16(s.wx * ANG)).i16(q16(s.wy * ANG)).i16(q16(s.wz * ANG));
        o.i16(q16(s.steer * 16384));
        int n = Math.max(0, Math.min(Net.MAX_WHEELS, s.wheels));
        o.u8(n);
        for (int i = 0; i < n; i++) {
            o.u8((int) M.round(M.clamp(s.compression[i], 0, 0.5) * 510));
        }
        for (int i = 0; i < n; i++) {
            o.i16(q16(s.spin[i] * SPIN));
        }
        o.i16((int) M.clamp(M.round(s.rpm), 0, 65535));
        o.u8(s.gear);
        o.u8(s.flags);
    }

    public static void readView(Wire.In in, CarView s) {
        s.px = in.i40() / POS;
        s.py = in.i24() / POS;
        s.pz = in.i40() / POS;
        unpackQuat(in.i48(), s);
        s.vx = in.i16() / VEL;
        s.vy = in.i16() / VEL;
        s.vz = in.i16() / VEL;
        s.wx = in.i16() / ANG;
        s.wy = in.i16() / ANG;
        s.wz = in.i16() / ANG;
        s.steer = in.i16() / 16384.0;
        int n = in.u8();
        if (n > Net.MAX_WHEELS) {
            throw new Wire.Malformed("wheels");
        }
        s.wheels = n;
        for (int i = 0; i < n; i++) {
            s.compression[i] = in.u8() / 510.0;
        }
        for (int i = 0; i < n; i++) {
            s.spin[i] = in.i16() / SPIN;
        }
        s.rpm = in.u16();
        s.gear = in.i8();
        s.flags = in.u8();
    }

    private static int q16(double v) {
        return (int) M.clamp(M.round(v), -32768, 32767);
    }

    static long packQuat(double x, double y, double z, double w) {
        double[] q = {x, y, z, w};
        if (!M.finite(x + y + z + w)) {              // (no comparison ever sees a NaN: the same bytes on both sides)
            q[0] = q[1] = q[2] = 0;
            q[3] = 1;
        }
        M.normalize(q);
        int big = 0;
        for (int i = 1; i < 4; i++) {
            if (Math.abs(q[i]) > Math.abs(q[big])) {
                big = i;
            }
        }
        double sign = q[big] < 0 ? -1 : 1;
        long r = big;
        for (int i = 0; i < 4; i++) {
            if (i != big) {
                long c = M.round(q[i] * sign * Q) + 16384;   // 1..32767
                r = r << 15 | c & 0x7fff;
            }
        }
        return r;
    }

    static void unpackQuat(long r, CarView s) {
        int big = (int) (r >> 45 & 3);
        double[] q = new double[4];
        double sum = 0;
        int shift = 30;
        for (int i = 0; i < 4; i++) {
            if (i != big) {
                q[i] = ((r >> shift & 0x7fff) - 16384) / Q;
                sum += q[i] * q[i];
                shift -= 15;
            }
        }
        q[big] = Math.sqrt(Math.max(0, 1 - sum));
        M.normalize(q);
        s.qx = q[0];
        s.qy = q[1];
        s.qz = q[2];
        s.qw = q[3];
    }

    // ------------------------------------------------------------------ client → server

    public static byte[] hello() {
        return new Wire.Out().u8(Net.C_HELLO).i32(Net.VERSION).bytes();
    }

    /** A driver's state report. {@code runSteps/runInputs[0..runs)} are the inputs of the steps ending at s.seq, oldest first. */
    public static final class StateMsg {
        public int car, epoch, ack, mods, contact;
        public int runs;
        public final int[] runSteps = new int[MAX_RUNS];
        public final int[] runInputs = new int[MAX_RUNS];
        public int seq;
        public byte[] exact = new byte[0];
        /** The cars this driver pushed over the whole span of this report, in the order they were attached. */
        public int pushed;
        public final int[] pushedCar = new int[Net.MAX_PUSHED];
        public final byte[][] pushedExact = new byte[Net.MAX_PUSHED][];
        public final int[] pushedInput = new int[Net.MAX_PUSHED];

        /** How many steps the runs cover. */
        public int covered() {
            int n = 0;
            for (int i = 0; i < runs; i++) {
                n += runSteps[i];
            }
            return n;
        }

        /** The input of step (state.seq − back), back = 0 for the newest; only within {@link #covered()}. */
        public int inputAt(int back) {
            for (int i = runs - 1; i >= 0; i--) {
                if (back < runSteps[i]) {
                    return runInputs[i];
                }
                back -= runSteps[i];
            }
            return input();
        }

        /** The input held at seq. */
        public int input() {
            return runs > 0 ? runInputs[runs - 1] : 0;
        }
    }

    public static final int MAX_RUNS = 64;

    public static byte[] state(StateMsg m) {
        Wire.Out o = new Wire.Out().u8(Net.C_STATE).varint(m.car).u8(m.epoch).u8(m.ack).u8(m.mods).varint(m.contact).i32(m.seq);
        o.u8(m.runs);
        for (int i = 0; i < m.runs; i++) {
            o.u8(m.runSteps[i]).i32(m.runInputs[i]);
        }
        o.blob(m.exact);
        o.u8(m.pushed);
        for (int i = 0; i < m.pushed; i++) {
            o.varint(m.pushedCar[i]).i32(m.pushedInput[i]).blob(m.pushedExact[i]);
        }
        return o.bytes();
    }

    /** Reads a STATE after its type byte. */
    public static void readReport(Wire.In in, StateMsg m) {
        m.car = in.varint();
        m.epoch = in.u8();
        m.ack = in.u8();
        m.mods = in.u8();
        m.contact = in.varint();
        m.seq = in.i32();
        m.runs = in.u8();
        if (m.runs > MAX_RUNS) {
            throw new Wire.Malformed("runs");
        }
        for (int i = 0; i < m.runs; i++) {
            m.runSteps[i] = in.u8();
            m.runInputs[i] = in.i32();
        }
        m.exact = in.blob(Net.MAX_EXACT);
        m.pushed = in.u8();
        if (m.pushed > Net.MAX_PUSHED) {
            throw new Wire.Malformed("pushed");
        }
        for (int i = 0; i < m.pushed; i++) {
            m.pushedCar[i] = in.varint();
            m.pushedInput[i] = in.i32();
            m.pushedExact[i] = in.blob(Net.MAX_EXACT);
        }
    }

    /** A driver in a joint simulation: the inputs of its steps up to m.seq (m.runs, oldest first), no state. */
    public static byte[] input(StateMsg m) {
        Wire.Out o = new Wire.Out().u8(Net.C_INPUT).varint(m.car).u8(m.epoch).i32(m.seq).u8(m.runs);
        for (int i = 0; i < m.runs; i++) {
            o.u8(m.runSteps[i]).i32(m.runInputs[i]);
        }
        return o.bytes();
    }

    /** Reads an INPUT after its type byte (car, epoch, seq and the runs of m). */
    public static void readInput(Wire.In in, StateMsg m) {
        m.car = in.varint();
        m.epoch = in.u8();
        m.seq = in.i32();
        m.runs = in.u8();
        if (m.runs > MAX_RUNS) {
            throw new Wire.Malformed("runs");
        }
        for (int i = 0; i < m.runs; i++) {
            m.runSteps[i] = in.u8();
            m.runInputs[i] = in.i32();
        }
        if (in.left() != 0) {
            throw new Wire.Malformed("long");
        }
    }

    /**
     * The joint simulation of two driven cars, to one of the two drivers. START: car, epoch, seq (send inputs from the
     * step after it), other. END: car, new epoch, seq and exact (yours alone from here), and the cars that stay with you
     * as pushed cars from that step (their driver got out; 0 to JOINT_MAX − 1 of them, each with its step, the input it
     * holds and its exact state: as S_TOW, but from the joint's last step and not from a message later). Otherwise both cars at one
     * instant: car at seq / exact, other at otherSeq / otherExact holding otherInput, and the other's inputs for the
     * steps after that which the server already knows (runs, oldest first; after them it holds the last).
     */
    /**
     * S_JOINT, to one driver of a joint simulation. Start: the others that are in it. End: this car's exact state.
     * Else a state: this car's and every other member's at one step, and what each other driver did after it.
     */
    public static final class Joint {
        public int car, epoch, flags, seq;
        public byte[] exact;
        /** How many other cars (1 to JOINT_MAX − 1; at an end 0 to JOINT_MAX − 1: the cars we push from there), then each of them. */
        public int others;
        public final int[] other = new int[Net.JOINT_MAX - 1], otherSeq = new int[Net.JOINT_MAX - 1], otherInput = new int[Net.JOINT_MAX - 1];
        public final byte[][] otherExact = new byte[Net.JOINT_MAX - 1][];
        public final int[] runs = new int[Net.JOINT_MAX - 1];
        /** JOINT_FIRST only: the step of ours at which each other car's state holds. */
        public final int[] otherAt = new int[Net.JOINT_MAX - 1];
        public final int[][] runSteps = new int[Net.JOINT_MAX - 1][MAX_RUNS], runInputs = new int[Net.JOINT_MAX - 1][MAX_RUNS];

        public int find(int car) {
            for (int i = 0; i < others; i++) {
                if (other[i] == car) {
                    return i;
                }
            }
            return -1;
        }
    }

    public static byte[] joint(Joint m) {
        Wire.Out o = new Wire.Out().u8(Net.S_JOINT).varint(m.car).u8(m.epoch).u8(m.flags).i32(m.seq);
        if ((m.flags & Net.JOINT_END) != 0) {
            o.blob(m.exact).u8(m.others);
            for (int k = 0; k < m.others; k++) {
                o.varint(m.other[k]).i32(m.otherSeq[k]).i32(m.otherInput[k]).blob(m.otherExact[k]);
            }
            return o.bytes();
        }
        o.u8(m.others);
        if ((m.flags & Net.JOINT_START) != 0) {
            for (int k = 0; k < m.others; k++) {
                o.varint(m.other[k]);
            }
            return o.bytes();
        }
        o.blob(m.exact);
        for (int k = 0; k < m.others; k++) {
            o.varint(m.other[k]).i32(m.otherSeq[k]).i32(m.otherInput[k]).blob(m.otherExact[k]).u8(m.runs[k]);
            for (int i = 0; i < m.runs[k]; i++) {
                o.u8(m.runSteps[k][i]).i32(m.runInputs[k][i]);
            }
            if ((m.flags & Net.JOINT_FIRST) != 0) {
                o.i32(m.otherAt[k]);
            }
        }
        return o.bytes();
    }

    public static void readJoint(Wire.In in, Joint m) {
        m.car = in.varint();
        m.epoch = in.u8();
        m.flags = in.u8();
        m.seq = in.i32();
        m.exact = null;
        m.others = 0;
        java.util.Arrays.fill(m.otherExact, null);
        if ((m.flags & Net.JOINT_END) != 0) {
            m.exact = in.blob(Net.MAX_EXACT);
            int left = in.u8();
            if (left > Net.JOINT_MAX - 1) {
                throw new Wire.Malformed("others");
            }
            for (int k = 0; k < left; k++) {
                m.other[k] = in.varint();
                m.otherSeq[k] = in.i32();
                m.otherInput[k] = in.i32();
                m.otherExact[k] = in.blob(Net.MAX_EXACT);
                m.runs[k] = 0;
            }
            m.others = left;
            return;
        }
        int n = in.u8();
        if (n < 1 || n > Net.JOINT_MAX - 1) {
            throw new Wire.Malformed("others");
        }
        if ((m.flags & Net.JOINT_START) != 0) {
            for (int k = 0; k < n; k++) {
                m.other[k] = in.varint();
            }
            m.others = n;
            return;
        }
        m.exact = in.blob(Net.MAX_EXACT);
        for (int k = 0; k < n; k++) {
            m.other[k] = in.varint();
            m.otherSeq[k] = in.i32();
            m.otherInput[k] = in.i32();
            m.otherExact[k] = in.blob(Net.MAX_EXACT);
            m.runs[k] = in.u8();
            if (m.runs[k] > MAX_RUNS) {
                throw new Wire.Malformed("runs");
            }
            for (int i = 0; i < m.runs[k]; i++) {
                m.runSteps[k][i] = in.u8();
                m.runInputs[k][i] = in.i32();
            }
            m.otherAt[k] = (m.flags & Net.JOINT_FIRST) != 0 ? in.i32() : m.seq;
        }
        m.others = n;
    }

    /** The rider asks for the car's menu (fuel, radio, seats, trunk). No payload: the server knows where they sit. */
    public static byte[] menu() {
        return new Wire.Out().u8(Net.C_MENU).bytes();
    }

    /**
     * C_PICK: the client's own pick against the car as it draws it. u8 9, varint car, u8 button ({@link Net#PICK_USE},
     * {@link Net#PICK_OFF_HAND}), the point 3 × i24 in the car's own coordinates (1/4096 block, ±2048). The server's
     * netcode only passes it on ({@link CarServer.Host#pick}): what a click does is the host's matter.
     */
    public static byte[] pick(int car, int button, double x, double y, double z) {
        return new Wire.Out().u8(Net.C_PICK).varint(car).u8(button).i24(pick24(x)).i24(pick24(y)).i24(pick24(z)).bytes();
    }

    private static int pick24(double v) {
        return (int) M.clamp(M.round(v * POS), -0x800000, 0x7fffff);
    }

    /** C_NOTE: the client swallowed something the server should answer in words ({@link Net#NOTE_ARMED_CLICK}). One byte. */
    public static byte[] note(int reason) {
        return new Wire.Out().u8(Net.C_NOTE).u8(reason).bytes();
    }

    public static byte[] enter(int car, int seat) {
        return new Wire.Out().u8(Net.C_ENTER).varint(car).u8(seat).bytes();
    }

    public static byte[] exit() {
        return new Wire.Out().u8(Net.C_EXIT).bytes();
    }

    // ------------------------------------------------------------------ server → client

    /**
     * S_TIME: the server's clock, to a driver; C_TIME: the same number straight back. The round trip is how the server
     * knows when a driver's client ran a step (two drivers' steps are lined up by it, see CarServer.ranAt).
     */
    public static byte[] time(int type, int stamp) {
        return new Wire.Out().u8(type).i32(stamp).bytes();
    }

    /**
     * S_CLOCKS: the server's clock ({@code stamp}, ms), the receiver's quickest round trip (ms) and, for each of {@code n}
     * cars, the step its driver's client is running at this very instant (in 1/16 steps).
     */
    public static final class Clocks {
        public int stamp, rtt, n;
        public final int[] car = new int[Net.MAX_CLOCKS], step16 = new int[Net.MAX_CLOCKS];
    }

    public static byte[] clocks(Clocks m) {
        Wire.Out o = new Wire.Out().u8(Net.S_CLOCKS).i32(m.stamp).i16(m.rtt).u8(m.n);
        for (int i = 0; i < m.n; i++) {
            o.varint(m.car[i]).i32(m.step16[i]);
        }
        return o.bytes();
    }

    public static void readClocks(Wire.In in, Clocks m) {
        m.stamp = in.i32();
        m.rtt = in.u16();
        m.n = in.u8();
        if (m.n > Net.MAX_CLOCKS) {
            throw new Wire.Malformed("clocks " + m.n);
        }
        for (int i = 0; i < m.n; i++) {
            m.car[i] = in.varint();
            m.step16[i] = in.i32();
        }
    }

    public static byte[] serverHello() {
        return new Wire.Out().u8(Net.S_HELLO).i32(Net.VERSION).bytes();
    }

    public static byte[] snap(int car, int track, int flags, CarView s) {
        Wire.Out o = new Wire.Out().u8(Net.S_SNAP).varint(car).u8(track).u8(flags).i32(s.seq).i32(s.input);
        writeView(o, s);
        return o.bytes();
    }

    /** A snapshot of a car that {@code by} pushes; {@code bySeq} is that car's step at this same instant. */
    public static byte[] snap(int car, int track, int flags, CarView s, int by, int bySeq) {
        Wire.Out o = new Wire.Out().u8(Net.S_SNAP).varint(car).u8(track).u8(flags | Net.SNAP_PUSHED).i32(s.seq).i32(s.input);
        writeView(o, s);
        return o.varint(by).i32(bySeq).bytes();
    }

    public static final class Snap {
        public int car, track, flags;
        public final CarView state = new CarView();
        /** With SNAP_PUSHED: the car that pushes this one, and its step at this instant. */
        public int by, bySeq;
    }

    public static void readSnap(Wire.In in, Snap m) {
        m.car = in.varint();
        m.track = in.u8();
        m.flags = in.u8();
        int seq = in.i32(), input = in.i32();
        readView(in, m.state);
        m.state.seq = seq;
        m.state.input = input;
        m.by = 0;
        if ((m.flags & Net.SNAP_PUSHED) != 0) {
            m.by = in.varint();
            m.bySeq = in.i32();
        }
    }

    public static byte[] correct(int car, int epoch, int id, int why, int seq, byte[] exact) {
        return correct(car, epoch, id, why, seq, exact, 0, null, null, null, null);
    }

    /** A correction with the cars the driver pushes from this step on (exactly these, at these states). */
    public static byte[] correct(int car, int epoch, int id, int why, int seq, byte[] exact, int pushed, int[] pushedCar, int[] pushedSeq,
            int[] pushedInput, byte[][] pushedExact) {
        Wire.Out o = new Wire.Out().u8(Net.S_CORRECT).varint(car).u8(epoch).u8(id).u8(why).i32(seq).blob(exact).u8(pushed);
        for (int i = 0; i < pushed; i++) {
            o.varint(pushedCar[i]).i32(pushedSeq[i]).i32(pushedInput[i]).blob(pushedExact[i]);
        }
        return o.bytes();
    }

    public static final class Correct {
        public int car, epoch, id, why, seq;
        public byte[] exact;
        public int pushed;
        public final int[] pushedCar = new int[Net.MAX_PUSHED], pushedSeq = new int[Net.MAX_PUSHED], pushedInput = new int[Net.MAX_PUSHED];
        public final byte[][] pushedExact = new byte[Net.MAX_PUSHED][];
    }

    public static void readCorrect(Wire.In in, Correct m) {
        m.car = in.varint();
        m.epoch = in.u8();
        m.id = in.u8();
        m.why = in.u8();
        m.seq = in.i32();
        m.exact = in.blob(Net.MAX_EXACT);
        m.pushed = in.u8();
        if (m.pushed > Net.MAX_PUSHED) {
            throw new Wire.Malformed("pushed");
        }
        for (int i = 0; i < m.pushed; i++) {
            m.pushedCar[i] = in.varint();
            m.pushedSeq[i] = in.i32();
            m.pushedInput[i] = in.i32();
            m.pushedExact[i] = in.blob(Net.MAX_EXACT);
        }
    }

    public static byte[] tow(int car, int by, int seq, int input, byte[] exact) {
        return new Wire.Out().u8(Net.S_TOW).varint(car).varint(by).i32(seq).i32(input).blob(exact).bytes();
    }

    public static final class Tow {
        public int car, by, seq, input;
        public byte[] exact;
    }

    public static void readTow(Wire.In in, Tow m) {
        m.car = in.varint();
        m.by = in.varint();
        m.seq = in.i32();
        m.input = in.i32();
        m.exact = in.blob(Net.MAX_EXACT);
    }

    public static byte[] untow(int car) {
        return new Wire.Out().u8(Net.S_UNTOW).varint(car).bytes();
    }

    public static final class Add {
        public int car, entity, paint, track;
        public String model = "";
        public CarSpec spec = new CarSpec();
        /** The physics core's CarSpec.encode(): exact, opaque here. The client builds its simulation from it. */
        public byte[] physSpec = new byte[0];
        public final CarView state = new CarView();
        /** The dashboard's odometer when the car came into view: tenths of a block (u32). The client counts on itself. */
        public long odometer;
    }

    public static byte[] add(Add m) {
        Wire.Out o = new Wire.Out().u8(Net.S_ADD).varint(m.car).i32(m.entity).text(m.model).i32(m.paint);
        CarSpec c = m.spec;
        float[] f = {(float) c.mass, (float) c.hx, (float) c.hy, (float) c.hz, (float) c.cx, (float) c.cy, (float) c.cz, (float) c.maxSpeed,
                (float) c.maxAccel, (float) c.maxAngVel, (float) c.restitution, (float) c.friction};
        for (float v : f) {
            o.i32(Float.floatToIntBits(v));
        }
        o.u8(m.track).i32(m.state.seq).i32(m.state.input);
        writeView(o, m.state);
        o.blob(m.physSpec);
        int boxes = Math.min(Net.MAX_BOXES, c.boxes.length / 6);
        o.u8(boxes);
        for (int i = 0; i < boxes * 6; i++) {
            o.i32(Float.floatToIntBits((float) c.boxes[i]));
        }
        o.i32((int) Math.max(0, Math.min(0xffffffffL, m.odometer)));
        if (c.apart) {
            o.u8(1);                                     // only then: every other car is told as before (a page from before it reads on)
        }
        return o.bytes();
    }

    public static void readAdd(Wire.In in, Add m) {
        m.car = in.varint();
        m.entity = in.i32();
        m.model = in.text();
        m.paint = in.i32();
        CarSpec c = m.spec;
        c.mass = Float.intBitsToFloat(in.i32());
        c.hx = Float.intBitsToFloat(in.i32());
        c.hy = Float.intBitsToFloat(in.i32());
        c.hz = Float.intBitsToFloat(in.i32());
        c.cx = Float.intBitsToFloat(in.i32());
        c.cy = Float.intBitsToFloat(in.i32());
        c.cz = Float.intBitsToFloat(in.i32());
        c.maxSpeed = Float.intBitsToFloat(in.i32());
        c.maxAccel = Float.intBitsToFloat(in.i32());
        c.maxAngVel = Float.intBitsToFloat(in.i32());
        c.restitution = Float.intBitsToFloat(in.i32());
        c.friction = Float.intBitsToFloat(in.i32());
        m.track = in.u8();
        int seq = in.i32(), input = in.i32();
        readView(in, m.state);
        m.state.seq = seq;
        m.state.input = input;
        m.physSpec = in.blob(Net.MAX_SPEC);
        int boxes = in.u8();
        if (boxes > Net.MAX_BOXES) {
            throw new Wire.Malformed("boxes");
        }
        c.boxes = new double[boxes * 6];
        for (int i = 0; i < boxes * 6; i++) {
            c.boxes[i] = Float.intBitsToFloat(in.i32());
        }
        m.odometer = in.i32() & 0xffffffffL;
        c.apart = in.left() > 0 && in.u8() == 1;
    }

    public static byte[] remove(int car) {
        return new Wire.Out().u8(Net.S_REMOVE).varint(car).bytes();
    }

    public static byte[] seat(int car, int seat, int playerEntity) {
        return new Wire.Out().u8(Net.S_SEAT).varint(car).u8(seat).i32(playerEntity).bytes();
    }

    public static byte[] drive(int car, int epoch, int seq, int input, byte[] exact) {
        return new Wire.Out().u8(Net.S_DRIVE).varint(car).u8(epoch).i32(seq).i32(input).blob(exact).bytes();
    }

    public static final class Drive {
        public int car, epoch, seq, input;
        public byte[] exact;
    }

    public static void readDrive(Wire.In in, Drive m) {
        m.car = in.varint();
        m.epoch = in.u8();
        m.seq = in.i32();
        m.input = in.i32();
        m.exact = in.blob(Net.MAX_EXACT);
    }

    public static byte[] release(int car) {
        return new Wire.Out().u8(Net.S_RELEASE).varint(car).bytes();
    }

    /** Server-owned values that hold from car step {@code from} on (on both sides, in every replay; protocol 7). */
    public static byte[] mods(int car, int version, int from, byte[] blob) {
        return new Wire.Out().u8(Net.S_MODS).varint(car).u8(version).i32(from).blob(blob).bytes();
    }

    public static final class Mods {
        public int car, version, from;
        public byte[] blob;
    }

    public static void readMods(Wire.In in, Mods m) {
        m.car = in.varint();
        m.version = in.u8();
        m.from = in.i32();
        m.blob = in.blob(Net.MAX_EXACT);
    }

    public static byte[] fx(int car, int kind, double strength) {
        return new Wire.Out().u8(Net.S_FX).varint(car).u8(kind).i16(q16(strength * 256)).bytes();
    }

    /** The car menu's gearbox choice, for the driver's client to keep: changing gear by hand, or not. */
    public static byte[] box(boolean manual) {
        return new Wire.Out().u8(Net.S_BOX).u8(manual ? 1 : 0).bytes();
    }

    /** What a watcher's picture needs beyond the motion: health, a wreck, flat tyres, the paint, the radio, the fuel. */
    public static final class Status {
        public int car;
        public float health = 1, maxHealth = 1;
        /** Net.STATUS_*. */
        public int flags;
        /** The car radio's channel, 0 = off. */
        public int radio;
        /** Bit i = wheel i is flat (as CarModifiers.flatMask). */
        public int flatMask;
        public int paint;
        /** 0..255 of the tank (0 only when it is really empty). */
        public int fuel;

        public static int fuelLevel(double fuel, double capacity) {
            if (!M.finite(fuel) || !M.finite(capacity) || !(fuel > 0) || !(capacity > 0)) {
                return 0;
            }
            return Math.max(1, Math.min(255, (int) M.round(fuel / capacity * 255)));
        }

        /** Would a watcher notice the difference? Health counts in steps of 1 % of the full health (and its ends). */
        public boolean differs(Status o) {
            boolean ends = health != o.health && (health <= 0 || o.health <= 0 || health >= maxHealth);
            return ends || Math.abs(health - o.health) >= maxHealth * 0.01f || maxHealth != o.maxHealth || flags != o.flags || radio != o.radio
                    || flatMask != o.flatMask || paint != o.paint || fuel != o.fuel;
        }
    }

    public static byte[] status(Status m) {
        return new Wire.Out().u8(Net.S_STATUS).varint(m.car).i32(Float.floatToIntBits(m.health)).i32(Float.floatToIntBits(m.maxHealth))
                .u8(m.flags).u8(m.radio).u8(m.flatMask).i32(m.paint).u8(m.fuel).bytes();
    }

    public static void readStatus(Wire.In in, Status m) {
        int car = in.varint();
        float health = Float.intBitsToFloat(in.i32()), max = Float.intBitsToFloat(in.i32());
        if (!(max > 0) || max > 1e6f || !(health >= 0) || health > max) {
            throw new Wire.Malformed("health");
        }
        int flags = in.u8(), radio = in.u8(), flat = in.u8(), paint = in.i32(), fuel = in.u8();
        if (in.left() != 0) {
            throw new Wire.Malformed("long");
        }
        m.car = car;
        m.health = health;
        m.maxHealth = max;
        m.flags = flags;
        m.radio = radio;
        m.flatMask = flat;
        m.paint = paint;
        m.fuel = fuel;
    }

    /** One of the player's own placed cars, for their map: only its owner is ever sent this. */
    public static final class Own {
        /** The registry's id: the same after a restart (not the id the other messages use). */
        public int id;
        public String name = "", world = "";
        public int x, y, z;
        /** Net.OWN_*. */
        public int flags;
    }

    public static byte[] own(java.util.List<Own> cars) {
        int n = Math.min(Net.MAX_OWN, cars.size());
        Wire.Out o = new Wire.Out().u8(Net.S_OWN).u8(n);
        for (int i = 0; i < n; i++) {
            Own c = cars.get(i);
            String name = c.name.length() > Net.MAX_NAME ? c.name.substring(0, Net.MAX_NAME) : c.name;
            o.varint(c.id).text(name).text(c.world).i32(c.x).i32(c.y).i32(c.z).u8(c.flags);
        }
        return o.bytes();
    }

    public static java.util.List<Own> readOwn(Wire.In in) {
        int n = in.u8();
        if (n > Net.MAX_OWN) {
            throw new Wire.Malformed("cars");
        }
        java.util.List<Own> out = new java.util.ArrayList<>();
        for (int i = 0; i < n; i++) {
            Own c = new Own();
            c.id = in.varint();
            c.name = in.text();
            if (c.name.length() > Net.MAX_NAME) {
                throw new Wire.Malformed("name");
            }
            c.world = in.text();
            c.x = in.i32();
            c.y = in.i32();
            c.z = in.i32();
            c.flags = in.u8();
            out.add(c);
        }
        if (in.left() != 0) {
            throw new Wire.Malformed("long");
        }
        return out;
    }
}
