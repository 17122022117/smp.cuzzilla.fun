package fun.cuzzilla.smp.cars.physics;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** {@link GearboxTest}'s handbrake rule on the cars players drive. Its own class: RaceCarsTest repeats all of RealCarsTest with race cars, and those have no car from before to compare with. */
class RealGearboxTest {
    @BeforeAll
    static void load() throws Exception { RealCarsTest.load(); }

    @Test
    void theHandbrakeTurnsAsFarAsBeforeTheGearbox() {
        GearboxTest.handbrakeTurnsAsFarAsBefore(new RealCarsTest()::spec);
    }

    /** Handbrake turns from 61 start speeds: per car, ground and pull no more of them end standing than before the gearbox (those counts are the numbers here). */
    @Test
    void noMoreHandbrakeTurnsEndStandingThanBefore() {
        int[][] before = {{0, 0, 0, 0}, {0, 0, 0, 0}, {9, 0, 25, 1}};      // road 0.8 s, 0.6 s, grass 0.8 s, 0.6 s
        java.util.List<String> bad = new java.util.ArrayList<>();
        for (int c = 0; c < before.length; c++) for (int k = 0; k < 4; k++) {
            String id = HandlingTest.REAR[c];
            int n = (int) HandlingTest.turns(new RealCarsTest().spec(id), k < 2 ? Surfaces.ROAD : Surfaces.GRASS, k % 2 == 0 ? 16 : 12)[0];
            if (n > before[c][k]) bad.add(id + (k < 2 ? " road " : " grass ") + (k % 2 == 0 ? "0.8 s: " : "0.6 s: ") + n + ", before " + before[c][k]);
        }
        org.junit.jupiter.api.Assertions.assertTrue(bad.isEmpty(), bad.toString());
    }
}
