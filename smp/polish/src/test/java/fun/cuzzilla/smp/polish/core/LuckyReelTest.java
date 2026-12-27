package fun.cuzzilla.smp.polish.core;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** The strip a lucky block's opener sees: layout, movement, ticks, where it lands, what the filler is made of. */
class LuckyReelTest {
    @Test void startsUnderTheFourthItemAndStopsInsideTheResult() {
        for (int slack : new int[] {LuckyReel.SLACK_MIN, 500, LuckyReel.SLACK_MAX}) {
            assertEquals(LuckyReel.START + 0.5, LuckyReel.position(0, slack), 1e-9);
            assertEquals(LuckyReel.LAND + slack / 1000.0, LuckyReel.position(1, slack), 1e-9);
            assertEquals(LuckyReel.LAND, (int) LuckyReel.position(1, slack));
        }
        assertEquals(LuckyReel.position(1, 500), LuckyReel.position(7, 500), "it stays where it stopped");
    }

    @Test void neverMovesBackAndOnlyGetsSlower() {
        double last = LuckyReel.position(0, 300), speed = Double.MAX_VALUE;
        for (int i = 1; i <= 300; i++) {
            double p = LuckyReel.position(i / 300.0, 300), v = p - last;
            assertTrue(v >= 0 && v <= speed + 1e-12, "at " + i);
            last = p;
            speed = v;
        }
    }

    /** Against the real one, measured: items left to go at a share of the time (two clips, 6 s, ~32 items). */
    @Test void slowsDownLikeTheRealOne() {
        double[][] measured = {{0.14, 0.692}, {0.5, 0.195}, {0.75, 0.041}};
        for (double[] m : measured) {
            double left = (LuckyReel.position(1, 500) - LuckyReel.position(m[0], 500)) / (LuckyReel.position(1, 500) - LuckyReel.position(0, 500));
            assertEquals(m[1], left, 0.02, "at " + m[0]);
        }
    }

    @Test void oneTickForEveryItemThatPasses() {
        for (int slack = LuckyReel.SLACK_MIN; slack <= LuckyReel.SLACK_MAX; slack += 50) {
            List<Double> t = LuckyReel.ticks(slack);
            assertEquals(LuckyReel.LAND - LuckyReel.START, t.size());
            double gap = 0;
            for (int i = 0; i < t.size(); i++) {
                assertEquals(LuckyReel.START + 1 + i, LuckyReel.position(t.get(i), slack), 1e-6);
                if (i > 0) {
                    assertTrue(t.get(i) - t.get(i - 1) > gap, "the ticks only get further apart");
                    gap = t.get(i) - t.get(i - 1);
                }
            }
            assertTrue((t.get(1) - t.get(0)) * 6 > 0.055, "at the start of a 6 s strip they can still be told apart (the real one: 16 a second)");
            assertTrue(t.get(t.size() - 1) < 0.95, "and the last one comes before it stops");
        }
    }

    @Test void theMarkerStopsAnywhereInTheMiddleEightyPercent() {
        Random r = new Random(5);
        int lo = 1000, hi = 0;
        for (int i = 0; i < 20000; i++) {
            int s = LuckyReel.slack(r);
            lo = Math.min(lo, s);
            hi = Math.max(hi, s);
        }
        assertEquals(LuckyReel.SLACK_MIN, lo);
        assertEquals(LuckyReel.SLACK_MAX, hi);
    }

    @Test void theResultIsSentShortlyBeforeItCanBeSeenAndNoEarlier() {
        for (int slack = LuckyReel.SLACK_MIN; slack <= LuckyReel.SLACK_MAX; slack += 100) {
            int at = LuckyReel.sendResultAt(120, slack, 8);
            double view = LuckyReel.resultInView(slack) * 120;
            assertTrue(at <= view - 8 + 1 && at >= view - 9, at + " for " + view);
            assertTrue(at > 54, "not in the first half: " + at);
            assertTrue(LuckyReel.position(at / 120.0, slack) + LuckyReel.HALF_VIEW < LuckyReel.LAND);
        }
    }

    @Test void theResultLiesWhereItLandsAndTheRestKeepsTheOdds() throws Exception {
        Map<String, Integer> w = LuckyTableTest.shipped();
        Random r = new Random(11);
        Map<LuckyTable.Tier, Integer> seen = new HashMap<>();
        Map<LuckyTable.Tier, Integer> beside = new HashMap<>();
        int n = 4000;
        for (int i = 0; i < n; i++) {
            List<String> s = LuckyReel.strip("coal", r, w, Set.of("guns"));
            assertEquals(LuckyReel.COUNT, s.size());
            assertEquals("coal", s.get(LuckyReel.LAND));
            assertFalse(s.contains("guns"), "what can't be won here isn't shown");
            for (int k = 0; k < s.size(); k++) if (k != LuckyReel.LAND) seen.merge(LuckyTable.tier(s.get(k)), 1, Integer::sum);
            beside.merge(LuckyTable.tier(s.get(LuckyReel.LAND + 1)), 1, Integer::sum);
        }
        Map<LuckyTable.Tier, Integer> odds = LuckyTable.tierChances(w);
        for (var t : LuckyTable.Tier.values()) {
            double want = (odds.get(t) - (t == LuckyTable.Tier.UNCOMMON ? w.get("guns") : 0)) * 100.0 / (100 - w.get("guns"));
            assertEquals(want, seen.get(t) * 100.0 / (n * (LuckyReel.COUNT - 1.0)), 0.5, t + " on the strip");
            assertEquals(want, beside.get(t) * 100.0 / n, 3, t + " right beside the result: no staged near miss");
        }
    }
}
