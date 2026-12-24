package fun.cuzzilla.smp.polish.core;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

/** docs/CARS-PLAN.md § Numbers the physics must hit, the survival half: every formula at its corner points. */
class CarRulesTest {
    @Test
    void crashes() {
        assertEquals(0, CarRules.crashDamage(8));
        assertEquals(0, CarRules.crashDamage(3));
        assertEquals(0.15, CarRules.crashDamage(9), 1e-12);
        assertEquals(0.15 * 19 * 19, CarRules.crashDamage(27), 1e-9);          // a wall at top speed: 54 of a tier 2's 60
        assertTrue(CarRules.crashDamage(27) < 60, "one crash at top speed never wrecks a new tier 2 sedan");
        assertEquals(0, CarRules.occupantDamage(15, 20));
        assertEquals(6, CarRules.occupantDamage(27, 20), 1e-12);
        assertEquals(1, CarRules.occupantDamage(27, 3), 1e-12);
        assertEquals(0, CarRules.occupantDamage(100, 2), "never below one heart");
        assertEquals(0, CarRules.occupantDamage(100, 1));
    }

    @Test
    void ramming() {
        assertEquals(0, CarRules.ramDamage(5, 1));
        assertEquals(0.05, CarRules.ramDamage(6, 1), 1e-12);
        assertEquals(24.2, CarRules.ramDamage(27, 1), 1e-9);
        assertEquals(24.2 * 1.5, CarRules.ramDamage(27, 1.5), 1e-9);
        assertEquals(0, CarRules.ramTame(12, 1));
        assertEquals(CarRules.ramDamage(13, 1), CarRules.ramTame(13, 1));
        assertEquals(7, CarRules.ramTame(30, 1.5), "a pet never takes more than a sword hit");
        assertTrue(CarRules.ramKnock(10) > CarRules.ramKnock(5));
        assertEquals(1.8, CarRules.ramKnock(200));
        assertEquals(0.5, CarRules.ramHop(200));
    }

    @Test
    void fuel() {
        assertEquals(List.of(1, 1, 2, 9, 0), List.of(CarRules.fuelUnits("coal"), CarRules.fuelUnits("charcoal"),
                CarRules.fuelUnits("blaze_rod"), CarRules.fuelUnits("coal_block"), CarRules.fuelUnits("lava_bucket")));
        assertEquals(16, CarRules.fuelTake(0, 16, 1, 64));
        assertEquals(5, CarRules.fuelTake(0, 16, 1, 5));
        assertEquals(1, CarRules.fuelTake(0, 16, 9, 64));
        assertEquals(0, CarRules.fuelTake(8, 16, 9, 64), "a coal block is never half wasted");
        assertEquals(1, CarRules.fuelTake(15.4, 16, 1, 64), "topping up");
        assertEquals(0, CarRules.fuelTake(15.6, 16, 1, 64));
        assertEquals(0, CarRules.fuelTake(16, 16, 1, 64));
        assertEquals(0, CarRules.fuelTake(0, 16, 0, 64));
        assertEquals(0, CarRules.fuelTake(0, 16, 1, 0));
    }

    @Test
    void health() {
        assertEquals(1, CarRules.healthSpeed(10, 40));
        assertEquals(0.8, CarRules.healthSpeed(9.9, 40));
        assertEquals(List.of(0, 1, 2, 3), List.of(CarRules.smoke(20, 40), CarRules.smoke(19, 40), CarRules.smoke(9, 40), CarRules.smoke(0, 40)));
    }

    @Test
    void theGovernorEasesOverASecondAndNeverBelowTwelve() {
        double s = 1;
        for (int t = 0; t < 10; t++) s = CarRules.governor(s, false, 30, 0.05);
        assertEquals(0.7, s, 1e-9, "half way after half a second");
        for (int t = 0; t < 100; t++) s = CarRules.governor(s, false, 30, 0.05);
        assertEquals(12.0 / 30, s, 1e-9);
        for (int t = 0; t < 19; t++) s = CarRules.governor(s, true, 30, 0.05);
        assertTrue(s < 1);
        for (int t = 0; t < 2; t++) s = CarRules.governor(s, true, 30, 0.05);
        assertEquals(1, s);
        assertEquals(1, CarRules.governor(1, false, 10, 1), "a car slower than 12 is never held");
    }

    @Test
    void theChunksAhead() {
        long[] c = CarRules.chunksAhead(8, 8, 0, 27);
        assertEquals(List.of("0,0", "0,1", "0,2", "0,3"), names(c));
        assertEquals(List.of("-1,-1", "-2,-1", "-3,-1", "-4,-1"), names(CarRules.chunksAhead(-1, -1, -5, 0)));
        assertEquals(List.of("0,0"), names(CarRules.chunksAhead(8, 8, 0, 0)));
        assertTrue(CarRules.chunksAhead(15.9, 0.1, 20, 20).length <= 14);
    }

    private static List<String> names(long[] c) {
        return java.util.Arrays.stream(c).mapToObj(x -> CarRules.chunkX(x) + "," + CarRules.chunkZ(x)).toList();
    }

    @Test
    void pushingStopsAtWalkingPace() {
        assertEquals(1200 * 2.5, CarRules.pushForce(1200, 0));
        assertEquals(1200 * 0.5, CarRules.pushForce(1200, 1.4), 1e-9);
        assertEquals(0, CarRules.pushForce(1200, 1.5));
        assertEquals(0, CarRules.pushForce(1200, 5));
    }

    @Test
    void theWheelNearestToTheClick() {
        double[][] w = {{0.8, 1.5}, {-0.8, 1.5}, {0.8, -1.5}, {-0.8, -1.5}};
        assertEquals(0, CarRules.nearestWheel(w, 1.2, 1.2, 1));
        assertEquals(3, CarRules.nearestWheel(w, -1.0, -2.0, 1));
        assertEquals(-1, CarRules.nearestWheel(w, 0, 0, 1));
    }

    @Test
    void dyesFindTheNearestPaint() {
        List<CarFit.Paint> p = List.of(new CarFit.Paint("white", 235, 235, 230), new CarFit.Paint("black", 28, 28, 30),
                new CarFit.Paint("red", 170, 32, 30), new CarFit.Paint("blue", 40, 60, 150));
        assertEquals(2, CarPaint.nearest(p, 176, 46, 38), "red dye");
        assertEquals(0, CarPaint.nearest(p, 249, 255, 254), "white dye");
        assertEquals(1, CarPaint.nearest(p, 29, 29, 33), "black dye");
        assertEquals(3, CarPaint.nearest(p, 60, 68, 170), "blue dye");
        assertEquals(-1, CarPaint.nearest(p, 128, 199, 31), "no green one: lime dye is refused");
        assertEquals(-1, CarPaint.nearest(List.of(), 0, 0, 0));
        double[] white = CarPaint.lab(255, 255, 255), black = CarPaint.lab(0, 0, 0);
        assertEquals(100, white[0], 0.01);
        assertEquals(0, black[0], 0.01);
        assertEquals(53.24, CarPaint.lab(255, 0, 0)[0], 0.02);
        assertEquals(80.09, CarPaint.lab(255, 0, 0)[1], 0.05);
    }
}
