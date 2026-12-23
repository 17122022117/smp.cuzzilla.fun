package fun.cuzzilla.smp.polish.core.race;

import java.util.ArrayList;
import java.util.List;

/**
 * The one adapter from the track builder's {@link BuiltTrack} to what the timing needs ({@link Course}): the start
 * line, sector lines, checkpoints and (a sprint's) finish in lap order, with their heights; named lines (pit entry and
 * exit) aren't timing gates. Offset: the copy of the track this car is on (track instances), added to every gate and
 * subtracted from every query, so one built track serves all its copies.
 */
public final class TrackCourse implements Course {
    private final BuiltTrack track;
    private final double ox, oz;
    private final List<Gate> gates;

    public TrackCourse(BuiltTrack track) {
        this(track, 0, 0, 0);
    }

    /** The copy of {@code track} moved by (ox, oy, oz) blocks. */
    public TrackCourse(BuiltTrack track, double ox, double oy, double oz) {
        this.track = track;
        this.ox = ox;
        this.oz = oz;
        List<Gate> g = new ArrayList<>();
        for (BuiltTrack.Gate b : track.gates) {
            if (b.kind() == BuiltTrack.GateKind.LINE) continue;
            double fl = Math.hypot(b.fx(), b.fz());
            g.add(new Gate(g.size(), b.x0() + ox, b.z0() + oz, b.x1() + ox, b.z1() + oz, b.fx() / fl, b.fz() / fl,
                    b.kind() == BuiltTrack.GateKind.SECTOR, b.yMin() + oy, b.yMax() + oy));
        }
        this.gates = List.copyOf(g);
    }

    public BuiltTrack track() {
        return track;
    }

    @Override public List<Gate> gates() {
        return gates;
    }

    @Override public boolean circuit() {
        return track.spec.closed();
    }

    @Override public double length() {
        return track.length;
    }

    @Override public boolean onTrack(double x, double z) {
        return track.onTrack(x - ox, z - oz);
    }

    @Override public double distanceAlong(double x, double z) {
        return track.distanceAlong(x - ox, z - oz);
    }
}
