package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.assertTrue;

import fun.cuzzilla.smp.cars.physics.CarSpec;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;

/**
 * The points on the real maps: who only holds the throttle and turns in gets under 35 % of a good run (docs/DRIFT-PLAN.md § Points).
 * The maps without bends have rules and a test of their own: {@link HighwayTest}.
 * The middle run of each against the other, the same number of tries on both sides, runs that end in a wall included.
 */
class DriftPointsTest {
    /**
     * The quad is the closest of the cars. Every car: -Ddrift.all=true (some hours on one core; after a change of the rules or the handling).
     */
    private static final List<String> SOME = List.of("quad");
    /**
     * Tries a side. The runs scatter widely: with 3 the same rule came out anywhere from 23 to 57 % on Cedar Pass, the closest map, by luck
     * alone. So 48 there, and 12 on the maps that are far from the line. -Ddrift.seeds sets one number for all of them.
     */
    private static int tries(String map) { return Integer.getInteger("drift.seeds", map.equals("cedar_pass") ? 48 : 12); }

    /** NEAT isn't compared with anything, so it only drives when asked: -Ddrift.aims=.* */
    private static final String AIMS = System.getProperty("drift.aims", "POINTS|LAZY");

    @Test
    void holdingTheThrottleIsNoGoodRun() throws Exception {
        List<String> bad = new ArrayList<>();
        ExecutorService threads = Executors.newFixedThreadPool(Integer.getInteger("drift.threads", Runtime.getRuntime().availableProcessors()));
        try {
            for (var p : TrackLapTest.tracks()) {
                BuiltTrack t = TrackLapTest.load(p);
                if (!t.spec.drift || t.spec.id.equals("the_lot") || HighwayTest.straight(t) || !t.spec.id.matches(System.getProperty("drift.map", ".*"))) continue;
                for (String car : RaceRig.carsFor(t.spec)) {
                    if (!Boolean.getBoolean("drift.all") && !SOME.contains(car) || !car.matches(System.getProperty("drift.cars", ".*"))) continue;
                    Map<DriftMapDriver.Aim, List<Future<Double>>> runs = new EnumMap<>(DriftMapDriver.Aim.class);
                    for (DriftMapDriver.Aim aim : DriftMapDriver.Aim.values()) {
                        List<Future<Double>> l = new ArrayList<>();
                        runs.put(aim, l);
                        if (aim.name().matches(AIMS)) for (int i = 0; i < tries(t.spec.id); i++) {
                            int seed = i;
                            l.add(threads.submit(() -> total(t, car, aim, seed)));
                        }
                    }
                    List<Double> good = all(runs.get(DriftMapDriver.Aim.POINTS)), lazy = all(runs.get(DriftMapDriver.Aim.LAZY)), neat = all(runs.get(DriftMapDriver.Aim.NEAT));
                    String line = String.format(Locale.ROOT, "%s, %s, %d tries: middle run %.0f, neat %.0f, throttle only %.0f (%.1f %%); best runs %.0f, %.0f, %.0f (%.0f %%)", t.spec.id, car,
                            good.size(), middle(good), middle(neat), middle(lazy), 100 * middle(lazy) / middle(good), most(good), most(neat), most(lazy), 100 * most(lazy) / most(good));
                    System.out.println(line);
                    if (!(middle(lazy) < 0.35 * middle(good))) bad.add(line);
                }
            }
        } finally {
            threads.shutdownNow();
        }
        assertTrue(bad.isEmpty(), String.join("\n", bad));
    }

    private static double total(BuiltTrack t, String car, DriftMapDriver.Aim aim, int seed) {
        CarSpec spec = DriftSpec.of(RaceRig.model(car));
        DriftScore s = new DriftScore(t, spec.drift.pace);
        List<DriftScore.Event> said = new ArrayList<>();
        DriftMapDriver.Run r = DriftMapDriver.drive(t, spec, DriftMapDriver.KEYS, seed, aim, s, said);
        Map<DriftScore.Kind, Integer> n = new TreeMap<>();
        for (var e : said) n.merge(e.kind(), 1, Integer::sum);
        DriftScore.Sum q = s.sum();
        System.out.printf(Locale.ROOT, "  %s %s %s %d: %.0f points%s, best slide %.0f, %.0f degrees, pace %.2f, %.0f blocks sideways, zones %d of %d, %.1f s, %s%n",
                t.spec.id, car, aim, seed, q.total(), r.finished() ? "" : " (into a wall at " + Math.round(r.where()) + ")", q.bestSlide(), q.angle(), q.pace(),
                q.slid(), q.zones(), q.zonesOf(), r.seconds(), n);
        return q.total();
    }

    private static List<Double> all(List<Future<Double>> runs) throws Exception {
        List<Double> l = new ArrayList<>();
        for (Future<Double> f : runs) l.add(f.get());
        return l;
    }

    private static double middle(List<Double> l) {
        double[] a = l.stream().mapToDouble(x -> x).sorted().toArray();
        return a.length == 0 ? Double.NaN : (a[(a.length - 1) / 2] + a[a.length / 2]) / 2;
    }

    private static double most(List<Double> l) { return l.stream().mapToDouble(x -> x).max().orElse(Double.NaN); }
}
