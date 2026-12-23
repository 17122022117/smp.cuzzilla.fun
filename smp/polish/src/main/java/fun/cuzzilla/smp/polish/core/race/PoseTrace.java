package fun.cuzzilla.smp.polish.core.race;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * A lap's path at 10 Hz, quantised (docs/RACING-PLAN.md § Car-game review, Records: every PB and record keeps one, so
 * the phase-2 ghost cars have the phase-1 records). Positions are in the track's own coordinates (not a copy's), so a
 * trace fits every copy. Each sample: x, y, z in 1/32 block and the yaw in 1/65536 of a turn, as 16-bit numbers
 * (±1024 blocks: a track slot is smaller), 8 bytes; stored as base64. Sample {@code i} is {@code i / HZ} s after the
 * lap's start. Pure.
 */
public final class PoseTrace {
    public static final int HZ = 10;
    static final double Q = 32;

    /** One sample. */
    public record Pose(double x, double y, double z, double yaw) {
    }

    private PoseTrace() {
    }

    /**
     * Records laps: feed every pose (time in seconds, any rate) with {@link #pose}; samples land on the 10 Hz marks after
     * the lap's start, interpolated between the poses either side. Order per move: {@link #pose} first, then (when the
     * timing says a lap ended there) {@link #lap} for the finished lap, then {@link #start} at the line's crossing time
     * (the move that crossed it is still known, so the new lap's first marks are interpolated too).
     */
    public static final class Recorder {
        private final List<Pose> out = new ArrayList<>();
        private double start = Double.NaN;
        private double pt = Double.NaN, px, py, pz, pyaw;     // the pose before the last
        private double lt = Double.NaN, lx, ly, lz, lyaw;     // the last pose

        /** The lap starts at {@code t} (a line crossing at or before the last pose). */
        public void start(double t) {
            out.clear();
            start = t;
            if (!Double.isNaN(pt) && !Double.isNaN(lt)) fill(pt, px, py, pz, pyaw, lt, lx, ly, lz, lyaw);
        }

        public void pose(double t, double x, double y, double z, double yaw) {
            if (!Double.isNaN(lt) && !(t > lt)) return;
            if (!Double.isNaN(start) && !Double.isNaN(lt)) fill(lt, lx, ly, lz, lyaw, t, x, y, z, yaw);
            pt = lt;
            px = lx;
            py = ly;
            pz = lz;
            pyaw = lyaw;
            lt = t;
            lx = x;
            ly = y;
            lz = z;
            lyaw = yaw;
        }

        private void fill(double at, double ax, double ay, double az, double ayaw, double bt, double bx, double by, double bz, double byaw) {
            double dyaw = ((byaw - ayaw) % 360 + 540) % 360 - 180;    // the short way round
            while (true) {
                double mark = start + (double) out.size() / HZ;
                if (mark > bt) return;
                double u = mark <= at ? 0 : (mark - at) / (bt - at);
                out.add(new Pose(ax + (bx - ax) * u, ay + (by - ay) * u, az + (bz - az) * u, ayaw + dyaw * u));
            }
        }

        /** The car was placed somewhere (a reset): nothing is interpolated across the jump, and this lap's trace stops. */
        public void teleported() {
            pt = Double.NaN;
            lt = Double.NaN;
            start = Double.NaN;
            out.clear();
        }

        /** This lap's samples so far. */
        public List<Pose> samples() {
            return List.copyOf(out);
        }

        /** The finished lap's trace (the samples up to {@code lapTime} after its start), encoded; null if it has none. */
        public String lap(double lapTime) {
            int n = Math.min(out.size(), (int) Math.floor(lapTime * HZ + 1e-9) + 1);
            return n <= 0 || Double.isNaN(start) ? null : PoseTrace.encode(out.subList(0, n));
        }
    }

    private static short q(double v) {
        long r = Math.round(v * Q);
        return (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, r));
    }

    public static String encode(List<Pose> poses) {
        ByteBuffer b = ByteBuffer.allocate(poses.size() * 8);
        for (Pose p : poses) {
            b.putShort(q(p.x())).putShort(q(p.y())).putShort(q(p.z()));
            double turn = ((p.yaw() % 360) + 360) % 360 / 360.0;
            b.putShort((short) Math.round(turn * 65536));
        }
        return Base64.getEncoder().encodeToString(b.array());
    }

    public static List<Pose> decode(String s) {
        List<Pose> out = new ArrayList<>();
        if (s == null || s.isEmpty()) return out;
        ByteBuffer b = ByteBuffer.wrap(Base64.getDecoder().decode(s));
        while (b.remaining() >= 8) {
            double x = b.getShort() / Q, y = b.getShort() / Q, z = b.getShort() / Q;
            double yaw = (b.getShort() & 0xFFFF) / 65536.0 * 360;
            out.add(new Pose(x, y, z, yaw > 180 ? yaw - 360 : yaw));
        }
        return out;
    }
}
