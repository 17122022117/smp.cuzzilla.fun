package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.*;

import fun.cuzzilla.smp.cars.physics.CarInput;
import fun.cuzzilla.smp.cars.physics.Vec3;
import fun.cuzzilla.smp.polish.core.race.BuiltTrack.Board;
import fun.cuzzilla.smp.polish.core.race.BuiltTrack.Corner;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/**
 * Is the slipstream worth something on the tracks laid out for speed (racing reviewer, 2026-12-28)? Two equal cars and the same
 * ordinary driver, the second {@link #BEHIND} blocks behind at the exit of the corner before the longest straight: at the first
 * braking board of the next corner the tow must have brought it a car's length closer than it comes without one. If this turns
 * red, the slipstream is what's wrong, not the track. (How long a track holds top speed is TrackRulesTest.HELD.)
 */
class TowOnTrackTest {
    static final double BEHIND = 10, CLOSER = 5;

    @TestFactory
    Stream<DynamicTest> theTowBringsACarCloserOnTheLongestStraight() throws IOException {
        List<DynamicTest> out = new ArrayList<>();
        for (Path p : TrackLapTest.tracks()) {
            if (!TrackLapTest.fast(TrackSpec.parse(Files.readString(p), p.getFileName().toString()))) continue;
            BuiltTrack t = TrackLapTest.load(p);
            for (String car : TrackRulesTest.pace(t.spec)) out.add(DynamicTest.dynamicTest(t.spec.id + " " + car, () -> {
                double without = gapAtTheBoard(t, car, false), with = gapAtTheBoard(t, car, true);
                System.out.printf(Locale.ROOT, "%s %s: %.0f blocks behind at the exit, at the board %.1f, with the tow %.1f%n", t.spec.id, car, BEHIND, without, with);
                assertTrue(without - with >= CLOSER, t.spec.id + " " + car + ": the tow brings only " + (without - with) + " blocks");
            }));
        }
        assertFalse(out.isEmpty(), "there are tracks laid out for speed");
        return out.stream();
    }

    /** How far behind (blocks along the track, middle to middle) the second car is when the first one is at the first board. */
    static double gapAtTheBoard(BuiltTrack t, String car, boolean tow) {
        Corner exit = null, next = null;
        double longest = -1;
        for (int i = 0; i < t.corners.size(); i++) {
            Corner a = t.corners.get(i), b = t.corners.get((i + 1) % t.corners.size());
            double len = ahead(t, a.to(), b.from());
            if (len > longest) { longest = len; exit = a; next = b; }
        }
        double from = exit.to(), run = longest - 48;
        for (Board b : t.boards) if (b.corner() == next.turnIn()) run = Math.min(run, ahead(t, from, b.s()));

        // the first car alone, a lap from the grid to be up to speed: the second drives the same way a moment later
        RaceDriver d = new RaceDriver(t, car, Double.NaN, 0.7);
        RaceDriver.Run first = d.new Run(t.grid.get(0));
        List<Double> along = new ArrayList<>();
        int laps = 0, atExit = -1;
        double last = s(t, first);
        while (atExit < 0) {
            tick(d, first);
            double now = s(t, first);
            if (ahead(t, now, last) > t.length / 2 && ahead(t, last, from) <= ahead(t, last, now) && ++laps == 2) atExit = along.size();
            along.add(now);
            last = now;
            assertNull(first.failure, t.spec.id + " " + car);
            assertTrue(along.size() < 20 * 400, "the first car gets round");
        }
        int late = 0;
        while (ahead(t, along.get(atExit - late), along.get(atExit)) < BEHIND) late++;

        // the second car, in place when the first is at the exit; the first drives on from where it is
        RaceDriver.Run second = d.new Run(t.grid.get(0));
        for (int i = 0; i <= atExit - late; i++) tick(d, second);
        Slipstream wake = new Slipstream(Slipstream.Tow.SHIPPED);
        double half = (RaceRig.extent(d.spec)[1] + RaceRig.extent(d.spec)[2]) / 2;
        while (ahead(t, from, s(t, first)) < run) {
            if (tow) {
                wake.tick(List.of(car("first", first, half), car("second", second, half)), RaceDriver.TICK, (a, b) -> true);
                second.s.topSpeedScale = Slipstream.Tow.SHIPPED.topSpeed(wake.level("second"));
                second.s.powerScale = Slipstream.Tow.SHIPPED.power(wake.level("second"));
            }
            flatOut(d, first);
            flatOut(d, second);
            double gap = ahead(t, s(t, second), s(t, first));
            if (gap > t.length / 2 || gap < 2 * half) {                           // bumper to bumper before the board: no closer than that counts
                System.out.printf(Locale.ROOT, "%s %s: bumper to bumper %.0f of %.0f blocks before the board%n", t.spec.id, car, run - ahead(t, from, s(t, first)), run);
                return 2 * half;
            }
        }
        return ahead(t, s(t, second), s(t, first));
    }

    private static void tick(RaceDriver d, RaceDriver.Run r) { go(r, r.input(), d.world); }

    /** The driver's steering with the pedal down: on the straight nobody lifts, however fast the tow makes the car. */
    private static void flatOut(RaceDriver d, RaceDriver.Run r) { go(r, CarInput.of(1, 0, r.input().steer11(), false), d.world); }

    private static void go(RaceDriver.Run r, CarInput in, RaceRig.TrackWorld world) {
        r.sim.tick(r.s, in, world);
        r.after();
    }

    private static Slipstream.Car car(String id, RaceDriver.Run r, double half) {
        Vec3 v = r.s.velocity();
        return new Slipstream.Car(id, r.prev.x, r.prev.y, r.prev.z, v.x, v.z, half);
    }

    private static double s(BuiltTrack t, RaceDriver.Run r) { return t.distanceAlong(r.prev.x, r.prev.z); }

    /** Blocks forward from a to b on a circuit. */
    private static double ahead(BuiltTrack t, double a, double b) { return ((b - a) % t.length + t.length) % t.length; }
}
