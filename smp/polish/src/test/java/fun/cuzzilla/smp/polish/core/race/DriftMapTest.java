package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Every drift map (tracks with {@code mode: drift}) with bends, driven by scripted people (docs/DRIFT-PLAN.md § Drift maps); the ones without: {@link HighwayTest}. */
class DriftMapTest {
    private static List<BuiltTrack> maps() throws Exception {
        List<BuiltTrack> out = new ArrayList<>();
        for (var p : TrackLapTest.tracks()) {
            BuiltTrack t = TrackLapTest.load(p);
            if (t.spec.drift && !HighwayTest.straight(t) && t.spec.id.matches(System.getProperty("drift.map", ".*"))) out.add(t);
        }
        return out;
    }

    /** A small, a tall, an ordinary, a fast and a long car; -Ddrift.all=true: every car three times, -Ddrift.phones=10: and ten times with thumbs (an hour, before a map ships). */
    private static final List<String> SOME = List.of("quad", "prospector", "diplomat", "vandal", "longhauler");
    private static final boolean ALL = Boolean.getBoolean("drift.all");

    @Test
    void peopleSlideRoundEveryMap() throws Exception {
        List<BuiltTrack> maps = maps();
        assertFalse(maps.isEmpty(), "no drift maps");
        List<String> bad = new ArrayList<>();
        for (BuiltTrack t : maps) {
            TrackLapTest.writeDump(t, Map.of());
            System.out.println(t.spec.id + ": " + Math.round(t.length) + " blocks long, " + t.blockCount() + " blocks a copy");
            int thumbs = 0, thumbsClean = 0;
            for (String car : RaceRig.carsFor(t.spec)) for (DriftMapDriver.Person k : DriftMapDriver.ALL) {
                if (!ALL && !SOME.contains(car)) continue;
                int n = !ALL ? 1 : k == DriftMapDriver.PHONE ? Integer.getInteger("drift.phones", 3) : 3, clean = 0, spun = 0, out = 0;
                StringBuilder at = new StringBuilder();
                double bend = 0, angle = 0, wide = 0, time = 0;
                for (int seed = 0; seed < n; seed++) {
                    DriftMapDriver.Run r = DriftMapDriver.drive(t, DriftSpec.of(RaceRig.model(car), DriftSpec.Feel.valueOf(System.getProperty("drift.feel", "MIX"))), k, seed);
                    if (r.finished() && !r.spun()) clean++;
                    else {
                        at.append(' ').append(Math.round(r.where()));
                        for (int i = Math.max(0, r.trace().size() - 60); i < r.trace().size(); i += 6) {     // the last three seconds
                            double[] q = r.trace().get(i);
                            System.out.printf(Locale.ROOT, "    %s %s: x %.0f z %.0f, %.0f b/s, %.0f degrees%n", car, k.name(), q[0], q[1], q[2], q[3]);
                        }
                    }
                    if (r.spun()) spun++;
                    if (!r.finished()) out++;
                    bend += r.bend() / n; angle += r.angle() / n; time += r.seconds() / n;
                    wide = Math.max(wide, r.wide());
                }
                String line = String.format(Locale.ROOT, "%s, %s, %s: %d of %d clean, %d spun, %d into a wall%s, sideways in %.0f %% of the bends, %.0f degrees, %.1f wide of the road, %.1f s",
                        t.spec.id, car, k.name(), clean, n, spun, out, at.isEmpty() ? "" : " (at" + at + ")", 100 * bend, angle, wide, time);
                System.out.println("  " + line);
                // the long run asks more of a map (every car, 33 runs with thumbs that choose wrongly one time in ten): there a phone may
                // hit a wall in one run of five, which costs it the combo it hasn't banked; keys never
                boolean counted = ALL && k == DriftMapDriver.PHONE;
                if (counted) { thumbs += n; thumbsClean += clean; }
                if (clean < n && !counted || bend < 0.6) bad.add(line);
            }
            if (thumbs > 0) System.out.println("  " + t.spec.id + ", phones: " + thumbsClean + " of " + thumbs + " clean");
            if (thumbsClean < 0.8 * thumbs) bad.add(t.spec.id + ", phones: only " + thumbsClean + " of " + thumbs + " clean");
        }
        assertTrue(bad.isEmpty(), String.join("\n", bad));
    }
}
