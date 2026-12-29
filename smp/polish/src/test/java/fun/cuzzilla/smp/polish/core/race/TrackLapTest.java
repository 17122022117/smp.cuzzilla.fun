package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.*;

import fun.cuzzilla.smp.cars.physics.CarSpec;
import fun.cuzzilla.smp.polish.core.race.BuiltTrack.Gate;
import fun.cuzzilla.smp.polish.core.race.BuiltTrack.Pose;
import fun.cuzzilla.smp.polish.core.race.BuiltTrack.Sample;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicContainer;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/**
 * Every track in race/tracks, driven headlessly on the real cars physics core (docs/RACING-PLAN.md § How tracks are
 * built and tested): a bot laps it in every car its classes allow, cleanly (never outside the barriers, never all four
 * wheels off the road, never climb-blocked on a slab track, every gate in order); braking 12 blocks late for every
 * corner it still stays inside the barriers; a keyboard driver (steering -1/0/+1, pedals on/off) laps cleanly within 5 % of
 * the analog lap; a full grid of the class's widest and longest car launches side by side
 * into the first corner without touching; every car fits its grid slot behind the line. With the private pack geometry
 * the reference laps (and a mid-field car's racing line, for the reset placement) go to build/race/&lt;id&gt;.ref.json (-Drace.record=true: to
 * race/tracks, the shipped ones); without it the generic cars drive and no reference is written.
 */
class TrackLapTest {
    static final Path DIR = Path.of("../../race/tracks");
    static final Path DUMP = Path.of("build/race");
    /** Safety margins on the measured grip tried for the reference lap (the fastest clean one counts). */
    static final double[] SAFETY = {1.0, 1.15, 1.3, 1.45, 1.6, 1.8, 2.0};
    /** Blocks later than the line's braking point tried for the reference lap. */
    static final double[] BRAKE_LATE = {0, 4, 8, 12, 16};
    static final double LATE = 12;
    /** ... and on the formats laid out for the ×1.2 cars: half a second at their 36 b/s. */
    static final double LATE_FAST = 18;
    /** The reference line's spacing in ref.json ("line": lateral offsets every LINE_STEP blocks). */
    static final double LINE_STEP = 2.0;
    /** A keyboard driver (steering -1/0/+1, pedals on or off) laps within this much of the analog one (car-game review). */
    static final double KEYS_SLOWER = 0.05;
    /** Whole-block steps (off-road tracks): the speeds tried for taking a step up (b/s). */
    static final double[] STEP_UP = {3.5, 5, 6.5, 8};

    static List<Path> tracks() throws IOException {
        if (!Files.isDirectory(DIR)) return List.of();
        String only = System.getProperty("race.only");               // one track while laying it out; gradle never sets it
        try (Stream<Path> s = Files.list(DIR)) {
            return s.filter(p -> p.toString().endsWith(only == null ? ".yml" : "/" + only + ".yml")).sorted().toList();
        }
    }

    static BuiltTrack load(Path p) throws IOException {
        return TrackBuild.build(TrackSpec.parse(Files.readString(p), p.getFileName().toString()));
    }

    @TestFactory
    Stream<DynamicContainer> everyTrackInEveryCar() throws IOException {
        List<Path> files = tracks();
        assertFalse(files.isEmpty(), "no tracks in " + DIR.toAbsolutePath());
        if (!RaceRig.real()) {
            System.out.println("TrackLapTest: no private cars geometry (SMP_CARS_GEOMETRY): the generic cars drive, no reference laps written");
        }
        return files.stream().map(p -> {
            BuiltTrack t;
            try {
                t = load(p);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            List<DynamicTest> tests = new ArrayList<>();
            Map<String, RaceDriver.Lap> best = new LinkedHashMap<>();
            Map<String, Double> safetyUsed = new LinkedHashMap<>();
            if (t.spec.kind == TrackSpec.Kind.PROVING) {
                tests.add(DynamicTest.dynamicTest("proving pieces", () -> { if (!t.spec.drift) ProvingChecks.check(t); /* drift maps: DriftMapTest */ }));
                return DynamicContainer.dynamicContainer(t.spec.id, tests);
            }
            double lateBy = fast(t.spec) ? LATE_FAST : LATE;
            for (String car : RaceRig.carsFor(t.spec)) {
                tests.add(DynamicTest.dynamicTest(car + " laps cleanly", () -> {
                    StringBuilder tried = new StringBuilder();
                    RaceDriver.Lap fastest = fastest(t, car, false, tried, safetyUsed);
                    System.out.println(t.spec.id + " " + car + ":" + tried);
                    assertNotNull(fastest, t.spec.id + " " + car + ": no clean lap (" + tried + ")");
                    assertTrue(fastest.lap() > 5 && Double.isFinite(fastest.lap()));
                    assertEquals(t.spec.sectors.size() + 1, fastest.sectors().length, "a time for every sector");
                    best.put(car, fastest);
                }));
                tests.add(DynamicTest.dynamicTest(car + " on a keyboard laps cleanly within " + Math.round(KEYS_SLOWER * 100) + " % of the analog lap", () -> {
                    RaceDriver.Lap analog = best.get(car);
                    assertNotNull(analog, t.spec.id + " " + car + ": no analog lap to compare with");
                    StringBuilder tried = new StringBuilder();
                    RaceDriver.Lap fastest = fastest(t, car, true, tried, null);
                    System.out.println(t.spec.id + " " + car + " keyboard:" + tried);
                    assertNotNull(fastest, t.spec.id + " " + car + ": no clean keyboard lap (" + tried + ")");
                    System.out.println(String.format(Locale.ROOT, "%s %s keyboard %.2f vs analog %.2f: %+.1f %%", t.spec.id, car, fastest.lap(), analog.lap(),
                            100 * (fastest.lap() / analog.lap() - 1)));
                    assertTrue(fastest.lap() <= analog.lap() * (1 + KEYS_SLOWER), t.spec.id + " " + car + ": keyboard " + fastest.lap() + " vs analog " + analog.lap());
                }));
                tests.add(DynamicTest.dynamicTest(car + " braking " + (int) lateBy + " blocks late stays inside the barriers", () -> {
                    RaceDriver d = new RaceDriver(t, car, Double.NaN, 0.9);
                    d.late = lateBy;
                    // it may end nose-first at a wall and back out once per corner, as a player does (12-28: three generic cars on
                    // Night Shift; on the gas alone two of those three stand there for good). It still has to get away in 5 s
                    d.backsOut = true;
                    RaceDriver.Lap l = d.lap();
                    assertTrue(l.ok(), t.spec.id + " " + car + " braking late: " + l.why());
                }));
                tests.add(DynamicTest.dynamicTest(car + " fits every grid slot behind the line", () -> gridFits(t, car)));
            }
            for (String car : gridCars(t.spec)) {
                tests.add(DynamicTest.dynamicTest("full grid of " + car + " through the first corner", () -> {
                    RaceDriver.Start s = RaceDriver.fullGrid(t, car, firstCornerEnd(t));
                    System.out.println(t.spec.id + " grid " + car + ": " + s);
                    assertNull(s.why(), t.spec.id + " grid " + car);
                    assertEquals(0, s.contacts(), t.spec.id + " grid " + car + ": cars touched");
                    assertEquals(0, s.outside(), t.spec.id + " grid " + car + ": a car left the allowed area");
                    assertTrue(s.through() >= firstCornerEnd(t), t.spec.id + " grid " + car + ": all through");
                }));
            }
            tests.add(DynamicTest.dynamicTest("reference laps and the sheet dump", () -> {
                writeDump(t, best);
                if (!RaceRig.real()) {
                    System.out.println(t.spec.id + ": generic cars, reference laps not written");
                    return;
                }
                if (best.size() < RaceRig.carsFor(t.spec).size()) fail(t.spec.id + ": not every car has a lap, no reference written");
                writeRef(t, best, safetyUsed);
                if (!Boolean.getBoolean("race.record")) assertEquals(List.of(), outdated(t, best), t.spec.id + ": the shipped laps are not today's; record them again (-Drace.record=true)");
                // for information (racing reviewer 12-28): what an ordinary driver gets at speed; the rule is TrackRulesTest.HELD
                if (fast(t.spec)) for (String car : TrackRulesTest.pace(t.spec)) {
                    int run = 0, most = 0;
                    for (double[] q : best.get(car).trace()) most = Math.max(most, run = q[2] >= 0.9 * RaceRig.spec(car).topSpeed ? run + 1 : 0);
                    System.out.printf(Locale.ROOT, "%s %s: %.1f s in one go above 90 %% of its top speed%n", t.spec.id, car, most * RaceDriver.TICK);
                }
            }));
            return DynamicContainer.dynamicContainer(t.spec.id, tests);
        });
    }

    /**
     * The fastest clean lap over the safety margins (and, on whole-block steps, the speeds for taking one), then again
     * braking later at the best step speed: the line's own braking point is early for a light car (racing review
     * 2026-12-27: the cagouille laps Foundry 1.9 s faster braking 8 blocks later).
     */
    static RaceDriver.Lap fastest(BuiltTrack t, String car, boolean keys, StringBuilder tried, Map<String, Double> safetyUsed) {
        double[] steps = t.spec.elevation == TrackSpec.Elevation.BLOCKS ? STEP_UP : new double[]{RaceDriver.STEP_UP_SPEED};
        RaceDriver.Lap best = null;
        double bestStep = steps[0];
        for (double late : BRAKE_LATE) {
            for (double up : late == 0 ? steps : new double[]{bestStep}) {
                for (double s : SAFETY) {
                    RaceDriver d = new RaceDriver(t, car, Double.NaN, s, up);
                    d.keys = keys;
                    d.late = late;
                    RaceDriver.Lap l = d.lap();
                    tried.append(String.format(Locale.ROOT, " %.2f%s%s:%s", s, steps.length > 1 ? "/" + up : "", late > 0 ? "+" + (int) late : "",
                            l.ok() ? String.format(Locale.ROOT, "%.2f", l.lap()) : l.why()));
                    if (l.ok() && (best == null || l.lap() < best.lap())) {
                        best = l;
                        if (late == 0) bestStep = up;
                        if (safetyUsed != null) safetyUsed.put(car, s);
                    }
                }
            }
        }
        return best;
    }

    /** The cars whose lap in the shipped ref.json isn't the one just driven: the layout's hash says nothing about the car physics. */
    static List<String> outdated(BuiltTrack t, Map<String, RaceDriver.Lap> best) throws IOException {
        Path f = DIR.resolve(t.spec.id + ".ref.json");
        if (!Files.isRegularFile(f)) return List.of("no " + f.getFileName());
        RefLaps r = RefLaps.parse(Files.readString(f));
        List<String> out = new ArrayList<>();
        best.forEach((car, l) -> {
            RefLaps.Car c = r.cars.get(car);
            if (c == null || Math.abs(c.lap() - l.lap()) > 0.006) out.add(car + " " + f2(l.lap()) + " s, shipped " + (c == null ? "none" : f2(c.lap())));
        });
        return out;
    }

    /** A circuit of a format laid out for the ×1.2 cars. */
    static boolean fast(TrackSpec spec) { return spec.kind == TrackSpec.Kind.CIRCUIT && spec.format != TrackSpec.Format.CLUB; }

    /** The widest and the longest car of the track's classes. */
    static List<String> gridCars(TrackSpec spec) {
        String wide = null, longest = null;
        double w = 0, l = 0;
        for (String car : RaceRig.carsFor(spec)) {
            double[] e = RaceRig.extent(RaceRig.spec(car));
            if (2 * e[0] > w) { w = 2 * e[0]; wide = car; }
            if (e[1] + e[2] > l) { l = e[1] + e[2]; longest = car; }
        }
        return wide.equals(longest) ? List.of(wide) : List.of(wide, longest);
    }

    /** Where the first corner ends: the first stretch after the line bending more than 1/80 has straightened again, + 30. */
    static double firstCornerEnd(BuiltTrack t) {
        boolean bent = false;
        for (Sample s : t.samples) {
            if (s.s() < 0) continue;
            if (Math.abs(s.curvature()) > 1 / 80.0) bent = true;
            else if (bent && Math.abs(s.curvature()) < 1 / 200.0) return Math.min(s.s() + 30, t.length - 10);
        }
        return Math.min(300, t.length - 10);
    }

    static void gridFits(BuiltTrack t, String car) {
        CarSpec spec = RaceRig.spec(car);
        double[] e = RaceRig.extent(spec);
        Gate start = t.gates.get(0);
        for (int i = 0; i < t.grid.size(); i++) {
            Pose p = t.grid.get(i);
            double r = Math.toRadians(p.yaw()), fx = -Math.sin(r), fz = Math.cos(r);
            double noseX = p.x() + fx * e[1], noseZ = p.z() + fz * e[1];
            double ahead = (noseX - (start.x0() + start.x1()) / 2) * start.fx() + (noseZ - (start.z0() + start.z1()) / 2) * start.fz();
            assertTrue(ahead < -1, t.spec.id + " " + car + " slot " + (i + 1) + ": nose " + ahead + " from the line");
            // the four corners of the body on the road
            for (double u : new double[]{-e[0], e[0]}) {
                for (double v : new double[]{-e[2], e[1]}) {
                    double cx = p.x() + fz * u + fx * v, cz = p.z() - fx * u + fz * v;
                    assertTrue(t.onTrack(cx, cz), t.spec.id + " " + car + " slot " + (i + 1) + " corner off the road");
                }
            }
            for (int j = 0; j < i; j++) {
                Pose q = t.grid.get(j);
                double dx = p.x() - q.x(), dz = p.z() - q.z();
                double along = Math.abs(dx * fx + dz * fz), side = Math.abs(dx * fz - dz * fx);
                assertTrue(side > 2 * e[0] + 1 || along > e[1] + e[2] + 1,
                        t.spec.id + " " + car + ": slots " + (j + 1) + " and " + (i + 1) + " overlap (" + along + " along, " + side + " aside)");
            }
        }
    }

    static String f2(double v) { return String.format(Locale.ROOT, "%.2f", v); }

    /**
     * Where the measured references go: build/race; with -Drace.record=true into race/tracks, to be committed. A normal
     * run must not touch the shipped files: other tests judge those at the same time, and would judge fresh ones.
     */
    static void writeRef(String name, String text) throws IOException {
        Path out = (Boolean.getBoolean("race.record") ? DIR : DUMP).resolve(name);
        Files.createDirectories(out.getParent());
        if (!Files.isRegularFile(out) || !Files.readString(out).equals(text)) Files.writeString(out, text);
    }

    static void writeRef(BuiltTrack t, Map<String, RaceDriver.Lap> best, Map<String, Double> safety) throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append("{\n  \"id\": \"").append(t.spec.id).append("\",\n  \"hash\": \"").append(t.hash()).append("\",\n")
                .append("  \"length\": ").append(f2(t.length)).append(",\n")
                .append("  \"note\": \"bot reference: racing line, pure pursuit, the fastest clean lap over grip margins ")
                .append(t.spec.closed() ? "(flying lap)" : "(from the green light)").append("; written by TrackLapTest on the pack geometry\",\n")
                .append("  \"cars\": {\n");
        int i = 0;
        for (Map.Entry<String, RaceDriver.Lap> e : best.entrySet()) {
            RaceDriver.Lap l = e.getValue();
            sb.append("    \"").append(e.getKey()).append("\": {\"lap\": ").append(f2(l.lap())).append(", \"sectors\": [");
            for (int k = 0; k < l.sectors().length; k++) sb.append(k > 0 ? ", " : "").append(f2(l.sectors()[k]));
            sb.append("], \"top\": ").append(f2(l.top())).append(", \"min\": ").append(f2(l.min()))
                    .append(", \"avgOfTop\": ").append(f2(t.length / l.lap() / RaceRig.spec(e.getKey()).topSpeed))
                    .append(", \"maxRoll\": ").append(f2(l.maxRoll())).append(", \"maxPitch\": ").append(f2(l.maxPitch()))
                    .append(", \"margin\": ").append(f2(safety.get(e.getKey()))).append('}').append(++i < best.size() ? ",\n" : "\n");
        }
        // the racing line of a mid-field car (the median reference lap), for the gamemode's reset placement (12-23)
        List<Map.Entry<String, RaceDriver.Lap>> byLap = new ArrayList<>(best.entrySet());
        byLap.sort((a, b) -> Double.compare(a.getValue().lap(), b.getValue().lap()));
        String mid = byLap.get((byLap.size() - 1) / 2).getKey();
        double[] lat = new RaceDriver(t, mid, Double.NaN, 1.0).lineLateral(LINE_STEP);
        sb.append("  },\n  \"line\": {\"car\": \"").append(mid).append("\", \"step\": ").append(LINE_STEP).append(", \"lateral\": [");
        for (int k = 0; k < lat.length; k++) sb.append(k > 0 ? ", " : "").append(String.format(Locale.ROOT, "%.2f", lat[k]));
        sb.append("]}\n}\n");
        writeRef(t.spec.id + ".ref.json", sb.toString());
    }

    static void writeDump(BuiltTrack t, Map<String, RaceDriver.Lap> best) throws IOException {
        Files.createDirectories(DUMP);
        StringBuilder sb = new StringBuilder(t.toJson());
        sb.setLength(sb.length() - 1);
        RaceDriver.Lap shown = null;
        for (RaceDriver.Lap l : best.values()) if (shown == null || l.lap() < shown.lap()) shown = l;
        if (shown != null) {
            sb.append(",\"bot\":[");
            List<double[]> tr = shown.trace();
            for (int i = 0; i < tr.size(); i++) {
                double[] p = tr.get(i);
                sb.append(i > 0 ? "," : "").append('[').append(f2(p[0])).append(',').append(f2(p[1])).append(',').append(f2(p[2])).append(']');
            }
            sb.append("],\"botLabel\":\"fastest: ").append(shown.car()).append(' ').append(f2(shown.lap())).append(" s");
            for (Map.Entry<String, RaceDriver.Lap> e : best.entrySet()) sb.append("\\n").append(e.getKey()).append(' ').append(f2(e.getValue().lap())).append(" s");
            sb.append(RaceRig.real() ? "" : "\\n(generic cars)").append('"');
        }
        sb.append('}');
        Files.writeString(DUMP.resolve(t.spec.id + ".json"), sb.toString());
    }
}
