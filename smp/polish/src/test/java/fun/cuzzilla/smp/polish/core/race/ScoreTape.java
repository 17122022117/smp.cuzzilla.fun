package fun.cuzzilla.smp.polish.core.race;

import java.util.ArrayList;
import java.util.List;

/**
 * What {@link DriftScore} was told of a run, pose by pose, to score the same run again under other rules. The time is kept as the tick it
 * was: DriftScore asks for "half a second", and a time that went through a float is now and then a hair under it, so the answer comes a
 * tick late. That moved whole runs once (docs/DRIFT-PLAN.md § The two highways' own rules).
 */
final class ScoreTape {
    /** at[] = x, z, vx, vz, yaw, hit; tick -1 is a reset. */
    private record Pose(int tick, double[] at, double[][] wheels, double[][] tail) {}

    private final List<Pose> poses = new ArrayList<>();

    void pose(int tick, double x, double z, double vx, double vz, double yaw, double[][] wheels, double[][] tail, double hit) {
        poses.add(new Pose(tick, new double[] {x, z, vx, vz, yaw, hit}, wheels, tail));
    }

    void reset() { poses.add(new Pose(-1, null, null, null)); }

    /** The run once more, into a fresh score. */
    DriftScore into(DriftScore s) {
        for (Pose p : poses) {
            if (p.tick < 0) s.reset();
            else s.pose(p.tick / 20.0, p.at[0], p.at[1], p.at[2], p.at[3], p.at[4], p.wheels, p.tail, p.at[5]);
        }
        return s;
    }
}
