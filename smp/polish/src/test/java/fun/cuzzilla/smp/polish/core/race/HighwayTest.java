package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fun.cuzzilla.smp.cars.physics.CarSpec;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;

/** The drift maps without bends to slide round (docs/DRIFT-PLAN.md § The two highways' own rules): what {@link DriftMapTest} and {@link DriftPointsTest} ask of the others, asked of these. */
class HighwayTest {
    /** Their rules and the cars they don't offer, as in the config (race.drift-points.maps; ConfigTest holds it to these). */
    public static final DriftScore.Rules RULES = new DriftScore.Rules(8, 0.25, 25, new DriftScore.Grass(0.1, 0.1, 2));
    public static final Map<String, List<String>> WITHOUT = Map.of("long_mile", List.of("cagouille"), "bayline", List.of("cagouille", "hippo", "diplomat_estate"));

    /** No bend as tight as {@link DriftMapDriver#BEND}: there DriftMapTest would have nothing to measure. */
    static boolean straight(BuiltTrack t) {
        for (int i = 2; i + 2 < t.samples.size(); i++) {
            BuiltTrack.Sample a = t.samples.get(i - 2), b = t.samples.get(i + 2);
            if (Math.abs(a.hx() * b.hz() - a.hz() * b.hx()) / (b.s() - a.s()) > 1 / DriftMapDriver.BEND) return false;
        }
        return true;
    }

    /** The ones that are open: a closed one (race.tracks-off) has to pass here before it opens. -Ddrift.closed=true drives it too. */
    private static List<BuiltTrack> open() throws Exception {
        List<String> off = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(java.nio.file.Path.of("src/main/resources/config.yml").toFile()).getStringList("race.tracks-off");
        List<BuiltTrack> l = new ArrayList<>(roads());
        if (!Boolean.getBoolean("drift.closed")) l.removeIf(t -> off.contains(t.spec.id));
        assertTrue(!l.isEmpty(), "every highway is closed");
        return l;
    }

    private static List<BuiltTrack> roads() throws Exception {
        List<BuiltTrack> out = new ArrayList<>();
        for (var p : TrackLapTest.tracks()) {
            BuiltTrack t = TrackLapTest.load(p);
            if (t.spec.drift && straight(t)) out.add(t);
        }
        return out;
    }

    private static List<String> cars(BuiltTrack t) {
        List<String> l = new ArrayList<>(RaceRig.carsFor(t.spec));
        l.removeAll(WITHOUT.getOrDefault(t.spec.id, List.of()));
        return l;
    }

    @Test
    void theseTwoAndNoOther() throws Exception {
        assertEquals(WITHOUT.keySet(), new TreeSet<>(roads().stream().map(t -> t.spec.id).toList()), "a drift map without bends needs its own look at the points; one with bends belongs in DriftMapTest");
    }

    private static final boolean ALL = Boolean.getBoolean("drift.all");
    /** A small, a tall, an ordinary, a fast and a long car, as in DriftMapTest. */
    private static final List<String> SOME = List.of("quad", "prospector", "diplomat", "vandal", "longhauler");
    /**
     * Tidy drivers who stay clear of the edge. On Long Mile one does for every car; on Bayline, narrower and with walls nearer, none did for all of them on
     * a phone, so each car is driven its own way there, as people do. Chosen on seeds 3000-3009 (most clean runs with 62 % sideways); the seeds here are others.
     */
    private static HighwayDriver.How neat(String track, String car) {
        if (Boolean.getBoolean("drift.shared")) return new HighwayDriver.How(HighwayDriver.Aim.TIDY, 12, 4, 5);        // one way for every car: fails on Bayline
        double[] h = track.equals("long_mile") ? new double[] {12, 3, 5} : switch (car) {
            case "diplomat" -> new double[] {12, 3, 5};
            case "crocodile", "longhauler", "thunderclap" -> new double[] {12, 4, 8};
            case "prospector" -> new double[] {9, 4, 6};
            default -> new double[] {12, 4, 5};                  // highwayman, quad, vandal
        };
        return new HighwayDriver.How(HighwayDriver.Aim.TIDY, h[0], h[1], h[2]);
    }

    /**
     * 60 % for every car players drive. Without the private shapes (GitHub) the cars are stand-ins, and the stand-in quad is another car than the real one:
     * it slides at 23 degrees, near the 15 that count, and comes to 55.3 % with keys and 53.8 % on phones, the same in every run, where the real one has
     * 63.1 and 62.6 (2026-12-30, Long Mile, all of them clean). 50 % for it, so that a fault in the road or the driving still shows; the others keep 60.
     */
    private static double leastSideways(String car) {
        return !RaceRig.real() && car.equals("quad") ? 0.5 : 0.6;
    }

    /**
     * Can it be driven sideways, by keys without a wall or a spin and on a phone in four runs of five? 60 % of the way at 15 degrees or more, the
     * share DriftMapTest asks of the bends, and like there in the mean of a car's runs. The short run allows phones a wall too (12 of 15 clean), which
     * DriftMapTest's doesn't. (-Ddrift.all=true: every car, three times with keys and ten with thumbs.)
     */
    @Test
    void peopleSwingDownTheWholeRoad() throws Exception {
        List<String> bad = new ArrayList<>();
        System.out.println("car shapes: " + (RaceRig.real() ? "private, the cars players drive" : "built-in stand-ins"));
        try (ExecutorService threads = threads()) {
            for (BuiltTrack t : open()) {
                int thumbs = 0, clean = 0;
                Map<String, List<Future<HighwayDriver.Run>>> runs = new LinkedHashMap<>();
                for (String car : cars(t)) if (ALL || SOME.contains(car)) for (var k : DriftMapDriver.ALL) {
                    List<Future<HighwayDriver.Run>> l = new ArrayList<>();
                    runs.put(car + ", " + k.name(), l);
                    for (int i = 0; i < (k == DriftMapDriver.PHONE ? ALL ? 10 : 3 : ALL ? 3 : 1); i++) {
                        int seed = 9000 + i;
                        l.add(threads.submit(() -> HighwayDriver.drive(t, DriftSpec.of(RaceRig.model(car)), k, seed, neat(t.spec.id, car), score(t, car))));
                    }
                }
                for (var e : runs.entrySet()) {
                    boolean phone = e.getKey().endsWith("phone");
                    double limit = limit(t, e.getKey().substring(0, e.getKey().indexOf(',')));
                    double slides = 0;
                    int fine = 0;
                    for (var f : e.getValue()) {
                        HighwayDriver.Run r = f.get();
                        boolean ok = r.finished() && !r.spun() && r.walls() == 0;
                        String line = String.format(Locale.ROOT, "%s, %s: %s, %d walls%s, sideways on %.0f %% of the way, %.0f degrees, %.1f wide of the road, %.0f s", t.spec.id, e.getKey(),
                                r.finished() ? "at the finish" : "stopped at " + Math.round(r.where()), r.walls(), r.spun() ? ", spun" : "", 100 * r.slides(), r.angle(), r.wide(), r.seconds());
                        System.out.println(line);
                        slides += r.slides() / e.getValue().size();
                        if (ok) fine++;
                        if (r.finished() && !(r.seconds() < 0.8 * limit)) bad.add(line + ": too near the limit of " + limit + " s");
                        if (phone) { thumbs++; if (ok) clean++; }
                        else if (!ok) bad.add(line);
                    }
                    String mean = String.format(Locale.ROOT, "%s, %s: %d of %d clean, sideways on %.1f %% of the way in the mean", t.spec.id, e.getKey(), fine, e.getValue().size(), 100 * slides);
                    System.out.println(mean);
                    if (slides < leastSideways(e.getKey().substring(0, e.getKey().indexOf(',')))) bad.add(mean);
                }
                System.out.println(t.spec.id + ", phones: " + clean + " of " + thumbs + " clean");
                if (clean < 0.8 * thumbs) bad.add(t.spec.id + ", phones: only " + clean + " of " + thumbs + " clean");
            }
        }
        assertTrue(bad.isEmpty(), String.join("\n", bad));
    }

    /** The lazy ways of the verdict that came out worst for one car or another: the key held until the car goes across the road, and the throttle alone. -Ddrift.all: all nine. */
    private static final double[] TURNS = ALL ? new double[] {0, 5, 10, 15, 20, 25} : new double[] {0, 5, 10};

    /**
     * Weaving down the road with the key held, or the throttle alone, gets under 35 % of the good driver's middle run. The seeds are the verdict's
     * (7000 on), so this repeats a part of it and is no new one: a clear car a road, 12 tries. -Ddrift.all=true: every car the road offers, 48 tries (an
     * hour); crocodile, prospector and longhauler are close to the line on Bayline (DRIFT-PLAN.md).
     */
    @Test
    void holdingAKeyIsNoGoodRunThereEither() throws Exception {
        int tries = Integer.getInteger("drift.seeds", ALL ? 48 : 12);
        List<HighwayDriver.How> lazy = new ArrayList<>(List.of(new HighwayDriver.How(HighwayDriver.Aim.LAZY, 0, 0)));
        for (double turn : TURNS) lazy.add(new HighwayDriver.How(HighwayDriver.Aim.TURN, turn, 0));
        List<String> bad = new ArrayList<>();
        try (ExecutorService threads = threads()) {
            for (BuiltTrack t : open()) for (String car : cars(t)) {
                if (!ALL && !car.equals("thunderclap") && !car.equals("quad")) continue;
                List<Future<Double>> good = runs(threads, t, car, HighwayDriver.How.GOOD, tries);
                List<List<Future<Double>>> ways = lazy.stream().map(h -> runs(threads, t, car, h, tries)).toList();
                double middle = middle(good);
                for (int i = 0; i < ways.size(); i++) {
                    double m = middle(ways.get(i));
                    String line = String.format(Locale.ROOT, "%s, %s, %d tries: good %.0f, %s %.0f %.0f (%.1f %%)", t.spec.id, car, tries, middle, lazy.get(i).aim(), lazy.get(i).turn(), m, 100 * m / middle);
                    System.out.println(line);
                    if (!(m < 0.35 * middle)) bad.add(line);
                }
            }
        }
        assertTrue(bad.isEmpty(), String.join("\n", bad));
    }

    /**
     * A recorded run scored again gets the points it got live, to the last one. Runs that came out up to a fifth too low or too high while the
     * tapes kept the time as a float (2026-12-30: it moved the estate on Bayline from just under 35 % to 36.7 %).
     */
    @Test
    void aRunScoredAgainGetsItsLivePoints() throws Exception {
        Map<String, Future<List<DriftScore.Sum>>> runs = new LinkedHashMap<>();
        try (ExecutorService threads = threads()) {
            for (BuiltTrack t : roads()) {
                boolean mile = t.spec.id.equals("long_mile");
                String car = mile ? "hippo" : "diplomat_estate";
                for (int seed : mile ? new int[] {7000, 7003} : new int[] {7001, 7002}) runs.put(t.spec.id + ", " + car + ", " + seed, threads.submit(() -> {
                    ScoreTape tape = new ScoreTape();
                    DriftScore live = score(t, car);
                    HighwayDriver.drive(t, DriftSpec.of(RaceRig.model(car)), DriftMapDriver.KEYS, seed, new HighwayDriver.How(HighwayDriver.Aim.LAZY, 0, 0), live, tape);
                    return List.of(live.sum(), tape.into(score(t, car)).sum());
                }));
            }
        }
        assertEquals(4, runs.size());
        for (var r : runs.entrySet()) {
            DriftScore.Sum live = r.getValue().get().get(0);
            assertTrue(live.total() > 0, r.getKey() + ": there was a run");
            assertEquals(live, r.getValue().get().get(1), r.getKey());
        }
    }

    /** The seconds a run may take, with the settings that ship (DriftRuns.limit). A tidy run has to have a fifth of them to spare. */
    private static double limit(BuiltTrack t, String car) throws Exception {
        var c = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(java.nio.file.Path.of("src/main/resources/config.yml").toFile());
        return DriftTime.limit(DriftTime.way(t), DriftSpec.of(RaceRig.model(car)).drift.pace, c.getDouble("race.drift-points.time.factor"), c.getDouble("race.drift-points.time.extra"));
    }

    private static ExecutorService threads() { return Executors.newFixedThreadPool(Integer.getInteger("drift.threads", Runtime.getRuntime().availableProcessors())); }

    private static DriftScore score(BuiltTrack t, String car) {
        return new DriftScore(t, DriftSpec.of(RaceRig.model(car)).drift.pace, false, DriftScore.OneSide.NEVER, RULES, DriftScore.SCALE);
    }

    private static List<Future<Double>> runs(ExecutorService threads, BuiltTrack t, String car, HighwayDriver.How how, int tries) {
        List<Future<Double>> l = new ArrayList<>();
        for (int i = 0; i < tries; i++) {
            int seed = 7000 + i;
            l.add(threads.submit(() -> {
                CarSpec spec = DriftSpec.of(RaceRig.model(car));
                DriftScore s = score(t, car);
                HighwayDriver.Run r = HighwayDriver.drive(t, spec, DriftMapDriver.KEYS, seed, how, s);
                System.out.printf(Locale.ROOT, "  %s %s %s/%.0f %d: %.0f points, %d walls%n", t.spec.id, car, how.aim(), how.turn(), seed, s.total(), r.walls());
                return s.total();
            }));
        }
        return l;
    }

    private static double middle(List<Future<Double>> runs) {
        double[] a = new double[runs.size()];
        try {
            for (int i = 0; i < a.length; i++) a[i] = runs.get(i).get();
        } catch (InterruptedException | java.util.concurrent.ExecutionException e) {
            throw new IllegalStateException(e);
        }
        java.util.Arrays.sort(a);
        return (a[(a.length - 1) / 2] + a[a.length / 2]) / 2;
    }
}
