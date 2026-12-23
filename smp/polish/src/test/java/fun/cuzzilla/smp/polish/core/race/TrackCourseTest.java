package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The adapter on the track builder's own test tracks: a lap of the loop and the sprint, timed through it. */
class TrackCourseTest {
    /** Drive the centreline (every sample, 1 s apart) from sample `from` for `n` samples, at a copy offset. */
    static List<Timing.Event> drive(Timing t, BuiltTrack b, int from, int n, double ox, double oy, double oz) {
        List<Timing.Event> out = new ArrayList<>();
        int size = b.samples.size();
        for (int i = 0; i < n; i++) {
            BuiltTrack.Sample s = b.samples.get((from + i) % size);
            out.addAll(t.move(i, s.x() + ox, s.y() + 1 + oy, s.z() + oz));
        }
        return out;
    }

    static long count(List<Timing.Event> ev, Timing.Kind k) {
        return ev.stream().filter(e -> e.kind() == k).count();
    }

    @Test void aLapOfTheLoopPassesEveryGateInOrder() {
        BuiltTrack b = TrackBuildTest.loop;
        TrackCourse c = new TrackCourse(b);
        assertTrue(c.circuit());
        assertEquals(b.length, c.length());
        long timing = b.gates.stream().filter(g -> g.kind() != BuiltTrack.GateKind.LINE).count();
        assertEquals(timing, c.gates().size(), "named lines aren't timing gates");
        assertEquals(2, c.gates().stream().filter(Course.Gate::sector).count());
        Timing t = new Timing(c, false);
        int size = b.samples.size();
        List<Timing.Event> ev = drive(t, b, size - 3, size + 6, 0, 0, 0);   // just behind the line, once round and over it
        assertEquals(2, count(ev, Timing.Kind.LAP_START), "the line starts lap 1, ends it and starts lap 2");
        assertEquals(1, count(ev, Timing.Kind.LAP));
        assertEquals(timing - 1, count(ev, Timing.Kind.CHECKPOINT), "every gate but the line");
        assertEquals(0, count(ev, Timing.Kind.MISSED));
        assertEquals(0, count(ev, Timing.Kind.WRONG_WAY));
        assertEquals(3, count(ev, Timing.Kind.SECTOR), "two sector lines and the finish");
        BuiltTrack.Sample mid = b.samples.get(size / 2);
        assertTrue(c.onTrack(mid.x(), mid.z()));
        assertEquals(mid.s(), c.distanceAlong(mid.x(), mid.z()), 1e-6);
    }

    @Test void aCopyOfTheTrackIsTimedWhereItIsBuilt() {
        BuiltTrack b = TrackBuildTest.loop;
        double ox = 2000, oy = 0, oz = -3000;
        TrackCourse copy = new TrackCourse(b, ox, oy, oz);
        Timing t = new Timing(copy, false);
        int size = b.samples.size();
        List<Timing.Event> ev = drive(t, b, size - 3, size + 6, ox, oy, oz);
        assertEquals(1, count(ev, Timing.Kind.LAP));
        Timing original = new Timing(copy, false);
        assertEquals(0, drive(original, b, size - 3, size + 6, 0, 0, 0).size(), "the original's place is nothing to a copy");
        BuiltTrack.Sample mid = b.samples.get(size / 2);
        assertTrue(copy.onTrack(mid.x() + ox, mid.z() + oz));
        assertFalse(copy.onTrack(mid.x(), mid.z()));
        assertEquals(mid.s(), copy.distanceAlong(mid.x() + ox, mid.z() + oz), 1e-6);
        assertEquals(b, copy.track());
    }

    @Test void aDriveHighAboveTheGatesCrossesNone() {
        BuiltTrack b = TrackBuildTest.loop;
        Timing t = new Timing(new TrackCourse(b), false);
        int size = b.samples.size();
        assertEquals(0, drive(t, b, size - 3, size + 6, 0, 200, 0).size(), "a bridge over a gate isn't the gate");
    }

    @Test void theSprintRunsStartToFinishOnce() {
        BuiltTrack b = TrackBuildTest.sprint;
        TrackCourse c = new TrackCourse(b);
        assertFalse(c.circuit());
        Timing t = new Timing(c, false);
        List<Timing.Event> ev = drive(t, b, 0, b.samples.size(), 0, 0, 0);
        assertEquals(1, count(ev, Timing.Kind.LAP_START));
        assertEquals(1, count(ev, Timing.Kind.LAP));
        assertEquals(0, count(ev, Timing.Kind.MISSED));
    }
}
