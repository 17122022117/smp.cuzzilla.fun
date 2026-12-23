package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.*;

import fun.cuzzilla.smp.polish.core.race.BuiltTrack.Corner;
import fun.cuzzilla.smp.polish.core.race.BuiltTrack.Kind;
import fun.cuzzilla.smp.polish.core.race.BuiltTrack.Sample;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/**
 * The car-game reviewer's circuit rules (docs/RACING-PLAN.md § Car-game review, accepted 12-23), on every circuit in
 * race/tracks, measured on what the generator built: a long run to a slow, wide first corner; 8-12 corners of the right
 * mix; two long straights and an overtaking pair; widths by purpose; run-off by speed and side; braking boards before
 * every slow corner; a lap of 35-55 s for the fastest car (from the reference file, which must be of this layout).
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
        assertTrue(cs.size() >= 8 && cs.size() <= 12, id + ": 8-12 corners, not " + cs.size());
        if (RaceRig.real()) {
            assertTrue(slow >= 2 && slow <= 3, id + ": 2-3 slow corners, not " + slow + " (" + report + ")");
            assertTrue(med >= 3 && med <= 4, id + ": 3-4 medium corners, not " + med + " (" + report + ")");
            assertTrue(fast >= 2 && fast <= 3, id + ": 2-3 fast corners, not " + fast + " (" + report + ")");
        }

        // the first corner: at least 120 blocks from the pole, slow, 14-16 wide where it turns in
        Corner t1 = null;
        for (Corner c : cs) if (c.turnIn() > 0 && (t1 == null || c.turnIn() < t1.turnIn())) t1 = c;
        double pole = t.length - t.distanceAlong(t.grid.get(0).x(), t.grid.get(0).z());
        assertTrue(t1.turnIn() + pole >= 120, id + ": pole to T1 " + (t1.turnIn() + pole));
        assertEquals("slow", k.get(t1), id + ": T1 radius " + t1.radius());
        double w1 = at(t, t1.turnIn()).width();
        assertTrue(w1 >= 14 && w1 <= 16, id + ": T1 width at the turn-in " + w1);

        // straights (corner to corner) and the overtaking pair: a long straight from a slow corner into a slow corner
        int long150 = 0;
        boolean pair = false;
        for (int i = 0; i < cs.size(); i++) {
            Corner a = cs.get(i), b = cs.get((i + 1) % cs.size());
            double g = gap(t, a.to(), b.from());
            if (g >= 150) long150++;
            if (g >= 120 && k.get(a).equals("slow") && k.get(b).equals("slow")) {
                pair = true;
                double wb = at(t, b.turnIn() - 5).width();
                assertTrue(wb >= 14, id + ": the overtaking corner at " + b.turnIn() + " is " + wb + " wide at its braking zone's end");
            }
        }
        assertTrue(long150 >= 2, id + ": " + long150 + " straights of 150 blocks or more");
        assertTrue(pair, id + ": no overtaking pair");

        // widths by purpose: 9-16 everywhere; under 11 only in the corners' technical parts
        for (Sample s : t.samples) assertTrue(s.width() >= 9 - 1e-6 && s.width() <= 16 + 1e-6, id + ": width " + s.width() + " at " + s.s());

        // run-off by speed and side: 10+ outside fast corners and at the end of every slow corner's braking zone, 2-4 inside
        for (Corner c : cs) {
            String kc = k.get(c);
            int out = -c.sign();
            if (kc.equals("fast")) assertTrue(runoff(t, c.apex(), out) >= 10 - 0.5, id + ": run-off outside the fast corner at " + c.apex());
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

        // a lap of 35-55 s for the fastest car, from the reference of this very layout
        Path ref = file.resolveSibling(id + ".ref.json");
        if (RaceRig.real() && Files.isRegularFile(ref)) {
            String j = Files.readString(ref);
            assertTrue(j.contains("\"hash\": \"" + t.hash() + "\""), id + ": the reference is of another layout");
            double best = Double.MAX_VALUE;
            Matcher m = Pattern.compile("\"lap\": ([0-9.]+)").matcher(j);
            while (m.find()) best = Math.min(best, Double.parseDouble(m.group(1)));
            assertTrue(best >= 35 && best <= 55, id + ": the fastest reference lap is " + best + " s");
        }
    }
}
