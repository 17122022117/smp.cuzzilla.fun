package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.*;

import fun.cuzzilla.smp.polish.core.race.BuiltTrack.Corner;
import fun.cuzzilla.smp.polish.core.race.BuiltTrack.Kind;
import fun.cuzzilla.smp.polish.core.race.BuiltTrack.Sample;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/**
 * The car-game reviewer's circuit rules (docs/RACING-PLAN.md § Car-game review, accepted 12-23), on every circuit in
 * race/tracks, measured on what the generator built: a long run to a slow, wide first corner; 8-12 corners of the right
 * mix; two long straights and an overtaking pair; widths by purpose; run-off by speed and side; braking boards before
 * every slow corner; a lap of 35-55 s for the fastest car (the key search's, driven on this layout). Those
 * are the numbers of a club circuit; {@link #rules} has the ones of the bigger formats.
 *
 * <p>Corner classes go by how much the pace-setters of the track's fastest class slow for them (see {@link #pace}): their
 * steady speed on the corner's measured radius (RaceRig.Grip, the measured circles), as a share of their top speed, averaged:
 * slow under 60 %, medium 60-85 %, fast 85 % and over (flat, a lift or a light brake). The reviewer's radius bands
 * (slow ≤ 16, medium 20-40, fast 50-110) assumed about 0.8 g; our cars grip more, so a radius said little about the
 * braking (12-23: at r55 the sport cars stay flat at their top speed). The grip is measured on the real cars only:
 * with the generic stand-ins (no private geometry) the radius bands stand in and the class counts are printed, not checked.
 */
class TrackRulesTest {
    static final double SLOW = 0.60, FAST = 0.85;
    /**
     * A track laid out for speed: its pace-setters stay at {@link #HELD} of their top speed for this long in one go (s), so that the
     * speed is felt and a tow is worth something. On the key search's lap, without a tow: a statement about the track, not about
     * what an ordinary driver gets there.
     *
     * <p>PROVISIONAL, 2026-12-28 (agreed with the racing reviewer): 5 s on {@link RaceDriver}'s lap until the owner chose the calmer
     * acceleration; that driver leaves corners so slowly that no straight was long enough. Laps of a line search held it for
     * 8.1 s and more on all three such tracks, and for 6.6 s at most once a third of the longest straight was cut out (Night
     * Shift's cut was made flat as well: its ramp didn't fit any more). To be measured again on the final physics with the key search, three
     * searches a car, cut tracks too: the limit goes midway between the two groups, which must be 1 s apart.
     *
     * <p>KNOWN RED, 2026-12-28: The Cauldron, 6.70 s (thunderclap) and 6.95 s (vandal) on its key laps. Neither skipped nor loosened: that
     * measurement is still to be made, without The Cauldron's own laps in it, or the limit would always come out below them. The track
     * stays as it is; if it misses the measured limit as well, it becomes an exception here with its own number and the reason.
     */
    static final double HELD = 0.97, HELD_SECONDS = 7;

    /**
     * The numbers per format ({@link TrackSpec.Format}): from - to. CLUB is the reviewer's rules (12-23). The others are laid out for
     * the ×1.2 cars (owner 12-27: "scaled kind of bigger to accommodate for the increased speed"): longer, wider, longer
     * straights; docs/RACE-MAPS-PLAN.md.
     *
     * @param straights how many corner-to-corner straights of at least {@code straight} blocks
     * @param longest what the longest of them has at least. (GRAND asked for two of 350 until the racing review of 12-27: 18 s of
     *     lake straight with nothing to decide; now one of 400 and the others broken up, 230 and more)
     * @param pair the shortest straight of an overtaking pair (0: none needed)
     * @param fastRunoff run-off outside fast corners
     */
    record Rules(int[] corners, int[] slow, int[] medium, int[] fast, double[] t1Width, double[] width, int straights, double straight, double longest,
                 double pair, double fastRunoff, double[] lap) {
    }

    static Rules rules(TrackSpec.Format f) {
        return switch (f) {
            case CLUB -> new Rules(new int[]{8, 12}, new int[]{2, 3}, new int[]{3, 4}, new int[]{2, 3}, new double[]{14, 16}, new double[]{9, 16},
                    2, 150, 150, 120, 10, new double[]{35, 55});
            case GRAND -> new Rules(new int[]{10, 16}, new int[]{2, 4}, new int[]{3, 8}, new int[]{3, 6}, new double[]{16, 20}, new double[]{12, 20},
                    2, 230, 400, 200, 10, new double[]{60, 90});
            case STREET -> new Rules(new int[]{8, 16}, new int[]{3, 6}, new int[]{2, 8}, new int[]{0, 6}, new double[]{14, 18}, new double[]{11, 18},
                    1, 400, 400, 120, 5, new double[]{45, 75});
            case OVAL -> new Rules(new int[]{2, 5}, new int[]{0, 0}, new int[]{1, 4}, new int[]{0, 4}, new double[]{18, 24}, new double[]{18, 24},
                    2, 150, 150, 0, 8, new double[]{22, 45});
        };
    }

    static boolean in(int n, int[] r) { return n >= r[0] && n <= r[1]; }

    static Stream<Path> circuits() throws IOException {
        List<Path> out = new ArrayList<>();
        for (Path p : TrackLapTest.tracks()) {
            if (TrackSpec.parse(Files.readString(p), p.getFileName().toString()).kind == TrackSpec.Kind.CIRCUIT) out.add(p);
        }
        return out.stream();
    }

    @TestFactory
    Stream<DynamicTest> everyCircuitKeepsTheReviewersRules() throws IOException {
        return circuits().map(p -> DynamicTest.dynamicTest(p.getFileName().toString(), () -> check(TrackLapTest.load(p), p)));
    }

    /**
     * The cars the corners are classed for: the track's fastest class (the class of the highest top speed among its
     * cars), its pace-setters only (top speed within 90 % of the fastest: the classic sedan doesn't set the road pace).
     */
    static List<String> pace(TrackSpec spec) {
        String fastest = null;
        for (String car : RaceRig.carsFor(spec)) if (fastest == null || RaceRig.spec(car).topSpeed > RaceRig.spec(fastest).topSpeed) fastest = car;
        double top = RaceRig.spec(fastest).topSpeed;
        List<String> out = new ArrayList<>();
        for (var e : RaceRig.CLASS_CARS.entrySet()) {
            if (!spec.classes.contains(e.getKey()) || !e.getValue().contains(fastest)) continue;
            for (String car : e.getValue()) if (RaceRig.spec(car).topSpeed >= 0.9 * top && !out.contains(car)) out.add(car);
        }
        return out;
    }

    /** The share of their top speed the cars keep (on average) through a corner of this measured radius. */
    static double share(List<RaceRig.Grip> gs, double radius) {
        double sum = 0;
        for (RaceRig.Grip g : gs) sum += Math.min(g.top(), g.corner(1 / radius)) / g.top();
        return sum / gs.size();
    }

    /** A sprint with a grid: the first bend is wide (12+) or far (120+ blocks from the pole), as on the circuits. */
    @TestFactory
    Stream<DynamicTest> everySprintStartsWithRoomForTheGrid() throws IOException {
        List<DynamicTest> out = new ArrayList<>();
        for (Path p : TrackLapTest.tracks()) {
            if (TrackSpec.parse(Files.readString(p), p.getFileName().toString()).kind != TrackSpec.Kind.SPRINT) continue;
            out.add(DynamicTest.dynamicTest(p.getFileName().toString(), () -> {
                BuiltTrack t = TrackLapTest.load(p);
                if (t.grid.size() < 2) return;
                Corner t1 = null;
                for (Corner c : t.corners) if (c.turnIn() > 0 && (t1 == null || c.turnIn() < t1.turnIn())) t1 = c;
                double pole = -t.distanceAlong(t.grid.get(0).x(), t.grid.get(0).z());
                double w = Double.MAX_VALUE;
                for (Sample s : t.samples) if (s.s() >= t1.turnIn() - 10 && s.s() <= t1.apex()) w = Math.min(w, s.width());
                System.out.printf(Locale.ROOT, "%s: pole to T1 %.0f, T1 %.1f wide%n", t.spec.id, t1.turnIn() + pole, w);
                assertTrue(w >= 12 - 1e-6 || t1.turnIn() + pole >= 120, t.spec.id + ": T1 is " + w + " wide and "
                        + (t1.turnIn() + pole) + " blocks from the pole: widen it to 12 or move the start back");
            }));
        }
        return out.stream();
    }

    static String cls(double share) {
        return share < SLOW ? "slow" : share < FAST ? "medium" : "fast";
    }

    static double gap(BuiltTrack t, double from, double to) { return ((to - from) % t.length + t.length) % t.length; }

    static Sample at(BuiltTrack t, double s) {
        double d = ((s % t.length) + t.length) % t.length;
        return t.samples.get((int) Math.round(d / (t.length / t.samples.size())) % t.samples.size());
    }

    /** Run-off beside the road at lap distance s on one side (left +1): from the on-track edge to the allowed edge. */
    static double runoff(BuiltTrack t, double s, int side) {
        Sample m = at(t, s);
        double track = 0, allowed = 0;
        for (double o = 0; o < 60; o += 0.25) {
            Kind k = t.kind(m.x() + m.hz() * o * side, m.z() - m.hx() * o * side);
            if (k.onTrack()) track = o;
            if (k.allowed()) allowed = o;
            else if (o > 2) break;
        }
        return allowed - track;
    }

    static void check(BuiltTrack t, Path file) throws IOException {
        String id = t.spec.id;
        Rules rules = rules(t.spec.format);
        List<Corner> cs = t.corners;
        List<String> cars = pace(t.spec);
        List<RaceRig.Grip> grip = new ArrayList<>();
        for (String car : cars) grip.add(RaceRig.grip(car));
        java.util.Map<Corner, String> k = new java.util.HashMap<>();
        StringBuilder report = new StringBuilder(id + " (classed for " + String.join("+", cars) + "):");
        int slow = 0, med = 0, fast = 0;
        for (Corner c : cs) {
            double sh = share(grip, c.radius());
            // the generic stand-ins don't grip like the real cars: there the old radius bands stand in (no counts)
            String kc = RaceRig.real() ? cls(sh) : c.radius() <= 17 ? "slow" : c.radius() >= 50 ? "fast" : "medium";
            k.put(c, kc);
            switch (kc) {
                case "slow" -> slow++;
                case "medium" -> med++;
                default -> fast++;
            }
            report.append(String.format(Locale.ROOT, " %s%.0f=%.0f%%%s", c.sign() > 0 ? "L" : "R", c.radius(), 100 * sh, kc.substring(0, 1)));
        }
        System.out.println(report);
        assertTrue(in(cs.size(), rules.corners), id + ": " + Arrays.toString(rules.corners) + " corners, not " + cs.size());
        if (RaceRig.real()) {
            assertTrue(in(slow, rules.slow), id + ": " + Arrays.toString(rules.slow) + " slow corners, not " + slow + " (" + report + ")");
            assertTrue(in(med, rules.medium), id + ": " + Arrays.toString(rules.medium) + " medium corners, not " + med + " (" + report + ")");
            assertTrue(in(fast, rules.fast), id + ": " + Arrays.toString(rules.fast) + " fast corners, not " + fast + " (" + report + ")");
        }

        // the first corner: at least 120 blocks from the pole, slow, 14-16 wide where it turns in
        Corner t1 = null;
        for (Corner c : cs) if (c.turnIn() > 0 && (t1 == null || c.turnIn() < t1.turnIn())) t1 = c;
        double pole = t.length - t.distanceAlong(t.grid.get(0).x(), t.grid.get(0).z());
        assertTrue(t1.turnIn() + pole >= 120, id + ": pole to T1 " + (t1.turnIn() + pole));
        if (rules.slow[0] > 0) assertEquals("slow", k.get(t1), id + ": T1 radius " + t1.radius());
        double w1 = at(t, t1.turnIn()).width();
        assertTrue(w1 >= rules.t1Width[0] - 1e-6 && w1 <= rules.t1Width[1] + 1e-6, id + ": T1 width at the turn-in " + w1);

        // straights (corner to corner) and the overtaking pair: a long straight from a slow corner into a slow corner
        int long150 = 0;
        double longest = 0;
        boolean pair = false;
        for (int i = 0; i < cs.size(); i++) {
            Corner a = cs.get(i), b = cs.get((i + 1) % cs.size());
            double g = gap(t, a.to(), b.from());
            if (g >= rules.straight) long150++;
            longest = Math.max(longest, g);
            if (g >= rules.pair && k.get(a).equals("slow") && k.get(b).equals("slow")) {
                pair = true;
                double wb = at(t, b.turnIn() - 5).width();
                assertTrue(wb >= 14, id + ": the overtaking corner at " + b.turnIn() + " is " + wb + " wide at its braking zone's end");
            }
        }
        assertTrue(long150 >= rules.straights, id + ": " + long150 + " straights of " + rules.straight + " blocks or more, not " + rules.straights);
        assertTrue(longest >= rules.longest, id + ": the longest straight is " + longest + ", not " + rules.longest);
        assertTrue(pair || rules.pair == 0, id + ": no overtaking pair");

        // widths by purpose (club: 9-16 everywhere; under 11 only in the corners' technical parts)
        for (Sample s : t.samples) assertTrue(s.width() >= rules.width[0] - 1e-6 && s.width() <= rules.width[1] + 1e-6, id + ": width " + s.width() + " at " + s.s());

        // run-off by speed and side: 10+ outside fast corners and at the end of every slow corner's braking zone, 2-4 inside
        for (Corner c : cs) {
            String kc = k.get(c);
            int out = -c.sign();
            if (kc.equals("fast")) assertTrue(runoff(t, c.apex(), out) >= rules.fastRunoff - 0.5, id + ": run-off outside the fast corner at " + c.apex());
            if (kc.equals("slow")) assertTrue(runoff(t, c.turnIn() - 4, out) >= 10 - 0.5, id + ": run-off at the end of the braking zone before " + c.turnIn());
            double in = runoff(t, c.apex(), -out);
            assertTrue(in >= 2 - 0.5 && in <= 4 + 0.5, id + ": run-off inside the corner at " + c.apex() + ": " + in);
        }

        // braking boards: before every slow corner, all of them unless the corner before is in the way
        for (Corner c : cs) {
            if (c.radius() > TrackBuild.BOARD_RADIUS) continue;
            long n = t.boards.stream().filter(b -> b.corner() == c.turnIn()).count();
            assertTrue(n >= 1, id + ": no braking board before the corner at " + c.turnIn());
        }

        // laid out for speed: every corner a car brakes for after a long straight has its boards, not only the slow ones
        if (t.spec.format != TrackSpec.Format.CLUB) {
            for (int i = 0; i < cs.size(); i++) {
                Corner a = cs.get(i), b = cs.get((i + 1) % cs.size());
                if (k.get(b).equals("fast") || gap(t, a.to(), b.from()) < 100) continue;
                long n = t.boards.stream().filter(x -> x.corner() == b.turnIn()).count();
                if (!RaceRig.real() && n == 0 && b.radius() > Math.max(TrackBuild.BOARD_RADIUS, t.spec.boardRadius)) {
                    // whether anybody brakes there only the real cars tell (12-28: on radius alone corners they take flat were
                    // to get boards, which would mislead). A corner tight enough for its track's boards stays checked here too
                    System.out.printf(Locale.ROOT, "%s: no boards before the corner at %.0f (radius %.0f): generic cars, not judged%n", id, b.turnIn(), b.radius());
                    continue;
                }
                assertEquals(t.spec.boards.size(), n, id + ": braking boards before the corner at " + b.turnIn());
            }
        }

        // a lap (club: 35-55 s) for the fastest car, and top speed held: what the key search drove on this very layout (KeyLap -Dkeep;
        // until 12-28 the lap was RaceDriver's, some 14 % slower than a good one)
        if (RaceRig.real()) {
            Path keys = file.resolveSibling(id + ".keys.json");
            assertTrue(Files.isRegularFile(keys), id + ": no lap of the key search (KeyLap -Dkeep)");
            RefLaps r = RefLaps.parse(Files.readString(keys));
            assertTrue(r.matches(t), id + ": the key search's laps are of another layout");
            for (String car : pace(t.spec)) assertNotNull(r.cars.get(car), id + ": no flying lap of the key search in the " + car);
            double best = r.cars.values().stream().mapToDouble(RefLaps.Car::lap).min().orElseThrow();
            assertTrue(best >= rules.lap[0] && best <= rules.lap[1], id + ": the fastest lap is " + best + " s");
            if (TrackLapTest.fast(t.spec)) for (String car : pace(t.spec)) {
                double held = r.numbers.get(car).get("held");
                assertTrue(held >= HELD_SECONDS, id + " " + car + ": at its top speed for only " + held + " s in one go");
            }
        }
    }
}
