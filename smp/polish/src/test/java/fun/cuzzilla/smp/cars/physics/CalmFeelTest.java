package fun.cuzzilla.smp.cars.physics;

import static org.junit.jupiter.api.Assertions.assertTrue;

import fun.cuzzilla.smp.polish.core.race.RaceSpec;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/**
 * The acceleration as the owner drove and chose it ("Calm is perfect, for both SMP and racing", 2026-12-27, dae38e95): full throttle,
 * automatic, flat road. A row: the seconds at which each upshift comes, then to 60 and to 100 km/h (0 = never gets there). No gear's
 * time and neither of the two may move by more than 3 % without asking the owner again. (quad, crocodile and prospector: as changed
 * the same day after that drive, pulling away in second; their first row number is the step into it, standing.)
 */
class CalmFeelTest {
    private static final double LIMIT = 0.03;
    private static final String PLAIN_SMP = """
            quad 0.008 2.008 3.900 5.417 6.867 8.258 0.000
            cagouille 3.075 7.133 11.458 10.458 0.000
            crocodile 0.008 3.650 6.342 9.358 12.742 11.833 0.000
            prospector 0.008 4.108 7.208 9.850 13.250 8.175 0.000
            diplomat 2.567 5.033 8.017 11.200 6.100 0.000
            diplomat_estate 2.383 4.825 7.692 10.908 7.025 0.000
            hippo 2.917 5.900 9.375 13.242 10.042 0.000
            highwayman 2.292 4.558 7.267 10.392 5.683 0.000
            thunderclap 1.792 3.508 5.525 7.558 9.858 4.400 11.892
            vandal 1.867 3.683 5.833 8.025 10.517 4.633 12.742
            longhauler 2.392 4.017 7.000 10.908 14.192 18.225 13.425 0.000
            """;
    private static final String PLAIN_RACE = """
            quad 0.008 2.250 4.317 5.850 7.508 5.158 0.000
            cagouille 2.083 5.025 8.042 4.800 0.000
            crocodile 0.008 2.925 4.958 6.683 9.150 5.783 0.000
            prospector 0.008 3.125 5.125 7.250 9.425 4.242 12.217
            diplomat 1.558 3.133 4.800 6.908 2.667 7.400
            diplomat_estate 1.558 3.025 4.617 6.783 2.950 9.100
            hippo 2.133 4.208 6.567 9.450 5.017 0.000
            highwayman 1.508 2.925 4.608 6.617 2.550 7.050
            thunderclap 1.117 2.208 3.417 4.692 6.217 1.892 4.583
            vandal 1.317 2.583 3.975 5.442 7.192 2.192 5.308
            longhauler 1.508 3.025 4.608 6.425 8.400 10.550 5.883 0.000
            """;
    private static final String REAL_SMP = """
            quad 0.008 1.992 3.883 5.408 6.883 8.300 0.000
            cagouille 3.608 7.250 11.517 10.567 0.000
            crocodile 0.008 3.675 6.367 9.358 12.733 11.850 0.000
            prospector 0.008 4.117 7.217 9.867 13.275 8.175 0.000
            diplomat 2.542 4.967 7.908 11.058 6.025 0.000
            diplomat_estate 2.383 4.792 7.650 10.875 7.000 0.000
            hippo 2.900 5.875 9.342 13.200 10.000 0.000
            highwayman 2.258 4.492 7.175 10.267 5.617 0.000
            thunderclap 1.808 3.525 5.592 7.708 10.125 4.442 12.317
            vandal 1.850 3.633 5.750 7.942 10.475 4.567 12.817
            longhauler 2.375 3.992 6.883 10.592 13.667 17.367 12.958 0.000
            """;
    private static final String REAL_RACE = """
            quad 0.008 2.242 4.308 5.850 7.508 5.158 0.000
            cagouille 2.358 5.242 8.417 4.992 0.000
            crocodile 0.008 2.942 4.958 6.667 9.108 5.792 0.000
            prospector 0.008 3.108 5.092 7.217 9.383 4.217 12.150
            diplomat 1.708 3.467 5.325 7.675 2.908 8.117
            diplomat_estate 1.625 3.208 4.942 7.325 3.092 9.767
            hippo 2.167 4.258 6.625 9.525 5.058 0.000
            highwayman 1.592 3.125 4.958 7.158 2.692 7.550
            thunderclap 1.300 2.600 4.025 5.525 7.325 2.192 5.383
            vandal 1.400 2.758 4.250 5.833 7.725 2.325 5.683
            longhauler 1.425 2.900 4.458 6.250 8.192 10.317 5.717 0.000
            """;

    private static double[] drive(CarSpec c) {
        CarSim sim = new CarSim(c, Surfaces.standard());
        CarState s = CarState.spawn(c, new Vec3(0.5, 0, 0.5), 0, c.fuelCapacity);
        s.occupied = true;
        s.running = true;
        World road = new GridWorld(Surfaces.ROAD);
        int n = c.gears.length, gear = 1;
        double[] t = new double[n + 1];
        for (int k = 1; k < 45 * 120; k++) {
            sim.substep(s, CarInput.of(1, 0, 0, false), road);
            if (s.gear > gear) { t[gear - 1] = k / 120.0; gear = s.gear; }
            if (t[n - 1] == 0 && s.speed() >= 60 / 3.6) t[n - 1] = k / 120.0;
            if (t[n] == 0 && s.speed() >= 100 / 3.6) t[n] = k / 120.0;
        }
        return t;
    }

    private static void same(String what, String pins, Function<String, CarSpec> car) {
        List<String> bad = new ArrayList<>();
        for (String line : pins.strip().split("\\R")) {
            String[] w = line.strip().split(" +");
            double[] now = drive(car.apply(w[0])), was = new double[w.length - 1];
            for (int i = 0; i < was.length; i++) was[i] = Double.parseDouble(w[i + 1]);
            int n = was.length;
            assertTrue(now.length == n, what + " " + w[0] + ": as many gears as then");
            for (int i = 0; i < n; i++) {
                boolean shift = i < n - 2;
                double a = shift && i > 0 ? was[i] - was[i - 1] : was[i], b = shift && i > 0 ? now[i] - now[i - 1] : now[i];
                // (one step of the clock is 0.008 s: nothing is held to less than two)
                if ((a == 0) != (b == 0) || Math.abs(b - a) > Math.max(LIMIT * a, 0.017))
                    bad.add(String.format("%s %s %s: %.3f s then, %.3f now", what, w[0], shift ? "gear " + (i + 1) : i == n - 2 ? "0-60" : "0-100", a, b));
            }
        }
        assertTrue(bad.isEmpty(), bad.toString());
    }

    @Test
    void theSmpsCars() { same("smp", PLAIN_SMP, Cars::spec); }

    @Test
    void theRaceCars() { same("race", PLAIN_RACE, id -> RaceSpec.of(Cars.spec(id))); }

    @Test
    void theCarsPlayersDrive() throws Exception {
        Assumptions.assumeTrue(RealCarsTest.find() != null, "no private geometry here");
        RealCarsTest.load();
        RealCarsTest real = new RealCarsTest();
        same("smp, pack", REAL_SMP, real::spec);
        same("race, pack", REAL_RACE, id -> RaceSpec.of(real.spec(id)));
    }

    /** Down a slope for three seconds from this speed and gear; hand: the gear stays in. {speed, highest speed, highest revs}. */
    private static double[] down(CarSpec c, double grade, double from, int gear, boolean hand, double pedal, boolean engine) {
        CarSim sim = new CarSim(c, Surfaces.standard());
        CarState s = CarState.spawn(c, new Vec3(0.5, 0, 0.5), 0, engine ? c.fuelCapacity : 0);
        s.occupied = true;
        s.running = engine;
        World road = new GridWorld(Surfaces.ROAD);
        s.gear = gear;
        s.vz = from;
        for (int i = 0; i < c.wheels.length; i++) s.spin[i] = from / c.wheels[i].radius;
        s.engineSpeed = engine ? from / c.wheels[0].radius * c.gears[gear - 1] * c.finalDrive : 0;
        Vec3 pull = new Vec3(0, 0, grade / Math.sqrt(1 + grade * grade) * c.gravity * c.mass);
        CarInput in = CarInput.of(pedal, 0, 0, false);
        if (hand) in = in.shifting(0);
        double fast = 0, revs = 0;
        for (int k = 0; k < 3 * 120; k++) {
            sim.substep(s, in, road, pull);
            fast = Math.max(fast, s.speed());
            revs = Math.max(revs, s.rpm());
        }
        return new double[]{s.velocity().dot(s.rotation().rotate(Vec3.FORWARD)), fast, revs};
    }

    /**
     * Downhill, flat out is never slower than the foot off the pedal in the same gear, for every car on the smp and in races, by itself
     * and by hand in every gear; nor, short of the limiter and the top speed, than rolling with the engine off. Only where the hill has pushed the car
     * past the speed at which its engine is off anyway ({@link CarSpec.Box#past}) may its gear's braking cost it a little: 3 %.
     */
    @Test
    void fullThrottleDownhillIsNeverSlowerThanCoasting() {
        List<String> bad = new ArrayList<>();
        int free = 0, all = 0;
        for (boolean race : new boolean[]{false, true}) for (String id : Cars.IDS) {
            CarSpec c = race ? RaceSpec.of(Cars.spec(id)) : Cars.spec(id);
            for (boolean hand : new boolean[]{false, true}) for (int g = 1; g <= c.gears.length; g++) {
                double most = Math.min(c.topSpeed, c.redlineRpm * Math.PI / 30 / (c.gears[g - 1] * c.finalDrive) * c.wheels[0].radius);
                for (double share : new double[]{0.35, 0.6, 0.85}) for (double grade : new double[]{0.02, 0.05, 0.125, 0.25, 0.5}) {
                    double[] flat = down(c, grade, share * most, g, hand, 1, true), off = down(c, grade, share * most, g, hand, 0, true),
                            roll = down(c, grade, share * most, g, hand, 0, false);
                    String what = String.format("%s %s %s gear %d from %.1f down %.3f", race ? "race" : "smp", id, hand ? "by hand" : "automatic", g, share * most, grade);
                    all++;
                    if (flat[0] < (flat[1] > c.box.past * c.topSpeed ? 0.97 : 1) * off[0] - 1e-9) bad.add(what + ": " + flat[0] + ", coasting " + off[0]);
                    if (Math.max(flat[1], roll[1]) > 0.97 * (hand ? most : c.topSpeed) || flat[2] > 0.95 * c.redlineRpm) continue;
                    free++;
                    if (flat[0] < roll[0] - 1e-9) bad.add(what + ": " + flat[0] + ", rolling " + roll[0]);
                }
            }
        }
        System.out.printf("  downhill: %d drives, %d of them also against an engine that is off%n", all, free);
        assertTrue(bad.isEmpty(), bad.size() + ": " + String.join("\n", bad));
        assertTrue(free > all / 4, "the free rolling is compared too: " + free + " of " + all);
    }

    /** Speed after a minute flat out on grass; hand: the gear changed up to by hand and kept (0 = automatic). */
    private static double onGrass(CarSpec c, int hand) {
        CarSim sim = new CarSim(c, Surfaces.standard());
        CarState s = CarState.spawn(c, new Vec3(0.5, 0, 0.5), 0, c.fuelCapacity);
        s.occupied = true;
        s.running = true;
        World grass = new GridWorld(Surfaces.GRASS);
        for (int k = 0; k < 60 * 120; k++) {
            CarInput in = CarInput.of(1, 0, 0, false);
            if (hand > 0) in = in.shifting(s.gear < hand && s.rpm() > 0.9 * c.redlineRpm && k % 6 < 3 ? 1 : 0);
            sim.substep(s, in, grass);
        }
        return s.speed();
    }

    /** The quad's automatic stayed in fifth on grass, just short of its last upshift: 15.6 blocks/s, sixth by hand 16.3 (12-27). */
    @Test
    void offTheRoadTheAutomaticIsAsFastAsTheBestGearByHand() {
        List<String> bad = new ArrayList<>();
        for (boolean race : new boolean[]{false, true}) for (String id : Cars.IDS) {
            CarSpec c = race ? RaceSpec.of(Cars.spec(id)) : Cars.spec(id);
            double auto = onGrass(c, 0), best = Math.max(onGrass(c, c.gears.length), onGrass(c, c.gears.length - 1));
            if (auto < 0.98 * best) bad.add(String.format("%s %s: %.2f, by hand %.2f", race ? "race" : "smp", id, auto, best));
        }
        assertTrue(bad.isEmpty(), bad.toString());
    }
}
