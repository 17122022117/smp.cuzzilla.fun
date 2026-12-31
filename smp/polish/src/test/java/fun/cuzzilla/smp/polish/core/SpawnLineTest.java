package fun.cuzzilla.smp.polish.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** The spawn's edge on the live map: a 17 x 17 platform, the spawn point in its middle, and the circle of radius 9 that was the line. */
class SpawnLineTest {
    static final int X1 = -948, X2 = -932, Z1 = -98, Z2 = -82;
    static final double CX = -939.5, CZ = -89.5;

    static boolean floor(int x, int z) {
        return x >= X1 && x <= X2 && z >= Z1 && z <= Z2;
    }

    /** Standing = part of the 0.6 wide body is over a block. */
    static boolean standsOnSpawn(double x, double z) {
        return x + 0.3 > X1 && x - 0.3 < X2 + 1 && z + 0.3 > Z1 && z - 0.3 < Z2 + 1;
    }

    static int disagree(SpawnLine line) {
        int n = 0;
        for (double x = X1 - 2.03; x < X2 + 3; x += 0.05)
            for (double z = Z1 - 2.03; z < Z2 + 3; z += 0.05) if (line.inside(x, z) != standsOnSpawn(x, z)) n++;
        return n;
    }

    @Test void whoeverStandsOnThePlatformIsInTheSpawn() {
        SpawnLine line = SpawnLine.platform(SpawnLineTest::floor, -940, -90, 32);
        assertNotNull(line);
        assertEquals(17 * 17, line.blocks());
        assertEquals(0, disagree(line));
    }

    @Test void theOldCircleLeftTheCornersInTheArena() {
        SpawnLine old = SpawnLine.circle(CX, CZ, 9);
        assertTrue(disagree(old) > 0, "this is the bug (owner, 12-23)");
        assertTrue(standsOnSpawn(X1 + 0.5, Z1 + 0.5) && !old.inside(X1 + 0.5, Z1 + 0.5), "a corner");
        assertTrue(standsOnSpawn(X2 + 0.9, CZ + 4) && !old.inside(X2 + 0.9, CZ + 4), "the rim, off the middle of a side");
    }

    @Test void anOpsBoxCoversItsOwnEdgeToo() {
        assertEquals(0, disagree(SpawnLine.box(X2, Z1, X1, Z2)));
    }

    @Test void aSpawnLevelWithTheGroundHasNoEdge() {
        assertNull(SpawnLine.platform((x, z) -> true, 0, 0, 32));
        assertNull(SpawnLine.platform((x, z) -> false, 0, 0, 32));
    }

    @Test void theLineIsAWallToSlideAlong() {
        SpawnLine line = SpawnLine.platform(SpawnLineTest::floor, -940, -90, 32);
        double out = X2 + 1 + 0.39;                      // in the arena, right beside the platform
        assertFalse(line.inside(out, CZ));
        assertArrayEquals(new double[]{out, CZ + 0.2}, line.slide(false, out, CZ, out - 0.2, CZ + 0.2), 1e-9, "walking into it at an angle goes on along it");
        assertArrayEquals(new double[]{out, CZ}, line.slide(false, out, CZ, out - 0.2, CZ), 1e-9, "straight into it stops");
        double in = X2 + 1.2;                            // still on the platform, no kit
        assertArrayEquals(new double[]{in, CZ - 0.2}, line.slide(true, in, CZ, in + 0.2, CZ - 0.2), 1e-9);
        // from anywhere, at any angle: never across
        for (double x = X1 - 1; x < X2 + 2; x += 0.37) for (double z = Z1 - 1; z < Z2 + 2; z += 0.37) for (int a = 0; a < 360; a += 15) {
            boolean side = line.inside(x, z);
            double[] to = line.slide(side, x, z, x + 0.6 * Math.cos(Math.toRadians(a)), z + 0.6 * Math.sin(Math.toRadians(a)));
            assertEquals(side, line.inside(to[0], to[1]));
            if (!side) assertFalse(line.near(to[0], to[1]), "so close that a step nobody is told of leads in");
        }
    }

    @Test void theShortestWayOff() {
        SpawnLine l = SpawnLine.box(0, 0, 9, 9);
        assertArrayEquals(new double[]{10.6, 5}, l.off(10.4, 5, 0.3), 0.011, "straight out");
        assertArrayEquals(new double[]{5, -0.6}, l.off(5, -0.35, 0.3), 0.011);
        assertArrayEquals(new double[]{12, 5}, l.off(12, 5, 0.3), 1e-9, "far enough already");
    }

    /** Paper tells of a step only when more than 1/16 block has come together: in smaller ones nobody with a kit may get in (12-31). */
    @Test void creepingInCentimetresGetsNobodyIn() {
        SpawnLine line = SpawnLine.platform(SpawnLineTest::floor, -940, -90, 32);
        for (double step : new double[]{0.005, 0.02, 0.05, 0.0624}) {
            double told = X2 + 2, x = told;
            for (int i = 0; i < 2000; i++) {
                x -= step;
                assertFalse(line.inside(x, CZ), "in with steps of " + step + " at " + x);
                if (told - x <= 0.0625) continue;                // counts, and no event
                if (line.near(x, CZ)) x = line.slide(false, told, CZ, x, CZ)[0];
                told = x;
            }
        }
    }

    @Test void risingAlongTheSideYouComeUpBesideIt() {
        SpawnLine l = SpawnLine.box(0, 0, 9, 9);
        double x = 10.29;                                     // pressed against it: still within half a body of the edge
        assertTrue(l.inside(x, 5));
        double[] at = l.slide(false, x, 5, x, 5);
        assertFalse(l.inside(at[0], at[1]));
        assertEquals(x, at[0], SpawnLine.GAP + 0.02);
        assertEquals(5, at[1], 1e-9);
        assertArrayEquals(new double[]{x, 5}, l.slide(true, x, 5, 12, 5), 1e-9, "from inside nothing pushes out");
    }
}
