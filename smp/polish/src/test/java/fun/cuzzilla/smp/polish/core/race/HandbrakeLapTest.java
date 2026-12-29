package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;

/**
 * The spin catcher makes the handbrake safe, not fast: whoever pulls it in every bend, or only in the slow ones, for a
 * moment or all the way round, braking in time or late, on an analog stick or on keys, laps no faster than they did
 * without the catcher (a short tap in a slow corner gains a few tenths, and did before); and without the handbrake the laps
 * are the same to the bit, so reference laps and medals stay. All cars on the first tracks were measured once
 * (docs/DECISIONS.md § The spin catcher); here two of them.
 */
class HandbrakeLapTest {
    /** The fastest clean lap over the bot's safety margins; 999: none. */
    private static double best(BuiltTrack t, String car, int pull, double under, double late, boolean keys, boolean caught) {
        double best = 999;
        for (double s : new double[] {1.0, 1.3, 1.6, 2.0}) {
            RaceDriver d = new RaceDriver(t, car, Double.NaN, s);
            d.pull = pull;
            d.pullUnder = under;
            d.late = late;
            d.keys = keys;
            if (!caught) d.spec.spinCatch = null;
            RaceDriver.Lap l = d.lap();
            if (!Double.isNaN(l.lap()) && l.offTicks() == 0 && l.outside() == 0) best = Math.min(best, l.lap());
        }
        return best;
    }

    @Test
    void theCatcherMakesNoLapFaster() throws Exception {
        List<String> bad = new ArrayList<>();
        for (String[] c : new String[][] {{"ridgeway", "vandal"}, {"foundry", "diplomat"}}) {
            BuiltTrack t = TrackLapTest.load(Path.of("../../race/tracks/" + c[0] + ".yml"));
            for (boolean keys : new boolean[] {false, true}) {
                String who = c[0] + " " + c[1] + (keys ? " on keys" : " on a pad");
                double clean = best(t, c[1], 0, 9, 0, keys, true);
                assertTrue(clean < 999, who + ": no clean lap");
                assertEquals(best(t, c[1], 0, 9, 0, keys, false), clean, 0, who + " without the handbrake");
                double old = 999, now = 999;
                for (int pull : new int[] {2, 4, Integer.MAX_VALUE}) {
                    for (double late : new double[] {0, 8}) {
                        double under = pull > 4 ? 9 : 0.6;
                        old = Math.min(old, best(t, c[1], pull, under, late, keys, false));
                        now = Math.min(now, best(t, c[1], pull, under, late, keys, true));
                    }
                }
                System.out.printf(Locale.ROOT, "  %s: %.2f s; with the handbrake %.2f, before the catcher %.2f%n", who, clean, now, old);
                if (now < old - 0.05) bad.add(who + ": " + now + " s with the catcher, " + old + " before it");
            }
        }
        assertTrue(bad.isEmpty(), bad.toString());
    }
}
