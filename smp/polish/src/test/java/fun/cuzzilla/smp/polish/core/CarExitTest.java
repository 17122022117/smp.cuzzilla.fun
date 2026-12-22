package fun.cuzzilla.smp.polish.core;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.Gson;
import fun.cuzzilla.smp.cars.net.PhysCar;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/** Getting out beside the door: every seat of every test car, on flat ground, by a wall, in a tight tunnel, at a cliff. */
class CarExitTest {
    static final int G = 64;                              // the ground's top: blocks y < 64 are stone

    /** Stone below 64, air above, plus whatever a test puts in. */
    static final class Grid implements CarExit.Terrain {
        final Map<Long, String> blocks = new HashMap<>();
        boolean voidBelow;

        static long k(int x, int y, int z) {
            return ((long) x & 0xfffff) << 40 | ((long) y & 0xfffff) << 20 | (long) z & 0xfffff;
        }

        String at(int x, int y, int z) {
            String b = blocks.get(k(x, y, z));
            return b != null ? b : y < G && !voidBelow ? "stone" : "air";
        }

        void put(int x, int y, int z, String b) {
            blocks.put(k(x, y, z), b);
        }

        void column(int x, int z, int from, int to, String b) {
            for (int y = from; y <= to; y++) put(x, y, z, b);
        }

        @Override public double top(int x, int y, int z) {
            return switch (at(x, y, z)) {
                case "stone", "magma" -> 1;
                case "slab" -> 0.5;
                default -> Double.NaN;
            };
        }

        @Override public boolean free(int x, int y, int z) {
            return at(x, y, z).equals("air");
        }

        @Override public boolean harmful(int x, int y, int z) {
            return at(x, y, z).equals("magma");
        }
    }

    record TestCar(String id, CarExit.Car car, double[][] seats) {
    }

    /** Every test car facing +z (yaw 0) with its box centred on (0.5, 0.5) in a block, its seats in the world. */
    @SuppressWarnings("unchecked")
    static Map<String, TestCar> cars() {
        Map<String, String> errors = new TreeMap<>();
        var r = new InputStreamReader(CarExitTest.class.getResourceAsStream("/cars-geometry-test.json"), StandardCharsets.UTF_8);
        Map<String, CarFit.Fitted> fitted = CarFit.all(new Gson().fromJson(r, Map.class), (id, g) -> fun.cuzzilla.smp.cars.physics.CarGeometry.forCar(id, g), errors);
        assertEquals(Map.of(), errors);
        Map<String, TestCar> out = new TreeMap<>();
        for (var e : fitted.entrySet()) {
            var spec = e.getValue().spec();
            var n = PhysCar.bodySpec(spec);
            double comX = 0.5 - n.cx, comZ = 0.5 - n.cz;    // yaw 0: the car's left is +x, forward +z
            double[][] places = e.getValue().places(), seats = new double[e.getValue().seats().length][];
            for (int i = 0; i < seats.length; i++) {
                seats[i] = new double[] {comX + places[i][0] - spec.comX, comZ + places[i][2] - spec.comZ, places[i][0]};
            }
            out.put(e.getKey(), new TestCar(e.getKey(), new CarExit.Car(0.5, 0.5, 0, n.hx, n.hz, G), seats));
        }
        return out;
    }

    /** The first block column wholly outside the car's side (sd +1 its left, +x here; -1 its right). */
    static int outside(TestCar t, int sd) {
        return sd > 0 ? (int) Math.ceil(0.5 + t.car().hx()) : (int) Math.floor(0.5 - t.car().hx()) - 1;
    }

    static int side(double[] seat) {
        return seat[2] >= 0 ? 1 : -1;
    }

    static void onGroundOutside(CarExit.Car c, double[] at, String what) {
        assertNotNull(at, what);
        assertFalse(CarExit.insideCar(c, at[0], at[2]), what + ": outside the car's box " + java.util.Arrays.toString(at));
    }

    @Test
    void onFlatGroundEachSeatGetsOutBesideItsOwnDoor() {
        for (TestCar t : cars().values()) {
            for (int i = 0; i < t.seats().length; i++) {
                double[] s = t.seats()[i];
                double[] at = CarExit.place(new Grid(), t.car(), s[0], s[1], side(s));
                String what = t.id() + " seat " + i;
                onGroundOutside(t.car(), at, what);
                assertEquals(G, at[1], 1e-9, what + ": feet on the ground");
                assertEquals(s[1], at[2], 1e-9, what + ": level with the seat");
                assertEquals(side(s), Math.signum(at[0] - 0.5), what + ": on the seat's own side");
                assertEquals(t.car().hx() + 0.6, Math.abs(at[0] - s[0]), 1e-9, what + ": half the width + 0.6 out from the seat");
            }
        }
    }

    @Test
    void aWallOnTheDoorSideSendsThemOutTheOtherSide() {
        for (TestCar t : cars().values()) {
            double[] s = t.seats()[0];
            int sd = side(s);
            Grid g = new Grid();
            for (int w = 0; w < 3; w++)                                       // a thick wall right against the driver's door
                for (int z = -10; z <= 10; z++) g.column(outside(t, sd) + sd * w, z, G, G + 3, "stone");
            double[] at = CarExit.place(g, t.car(), s[0], s[1], sd);
            onGroundOutside(t.car(), at, t.id());
            assertEquals(-sd, Math.signum(at[0] - 0.5), t.id() + ": the other side");
            assertEquals(G, at[1], 1e-9);
        }
    }

    @Test
    void inATunnelJustWideEnoughTheyGetOutBehindThenInFront() {
        for (TestCar t : cars().values()) {
            Grid g = new Grid();
            int l = outside(t, 1), r = outside(t, -1);
            for (int w = 0; w < 3; w++)
                for (int z = -12; z <= 12; z++) {
                    g.column(l + w, z, G, G + 3, "stone");
                    g.column(r - w, z, G, G + 3, "stone");
                }
            double[] s = t.seats()[t.seats().length - 1];
            double[] at = CarExit.place(g, t.car(), s[0], s[1], side(s));
            onGroundOutside(t.car(), at, t.id());
            assertTrue(at[2] < 0.5 - t.car().hz(), t.id() + ": behind the car " + java.util.Arrays.toString(at));
            int back = (int) Math.floor(0.5 - t.car().hz() - 0.8);
            for (int x = r + 1; x < l; x++) g.column(x, back, G, G + 3, "stone");  // the tunnel is shut behind it
            for (int x = r + 1; x < l; x++) g.column(x, back - 1, G, G + 3, "stone");
            at = CarExit.place(g, t.car(), s[0], s[1], side(s));
            onGroundOutside(t.car(), at, t.id());
            assertTrue(at[2] > 0.5 + t.car().hz(), t.id() + ": in front " + java.util.Arrays.toString(at));
        }
    }

    @Test
    void atACliffEdgeNobodyStepsOffIt() {
        for (TestCar t : cars().values()) {
            double[] s = t.seats()[0];
            int sd = side(s);
            Grid g = new Grid();
            int edge = outside(t, sd);
            for (int x = edge; Math.abs(x - edge) < 8; x += sd)              // a sheer drop beside the driver's door
                for (int z = -12; z <= 12; z++) g.column(x, z, G - 20, G - 1, "air");
            double[] at = CarExit.place(g, t.car(), s[0], s[1], sd);
            onGroundOutside(t.car(), at, t.id());
            assertEquals(G, at[1], 1e-9, t.id() + ": still up on the ground");
            assertEquals(-sd, Math.signum(at[0] - 0.5), t.id());
        }
    }

    @Test
    void neverIntoLavaFireOrTheVoidWhileAnythingElseIsFree() {
        TestCar t = cars().get("cagouille");
        double[] s = t.seats()[0];
        Grid g = new Grid();
        for (int x = -6; x <= 6; x++)
            for (int z = -8; z <= 8; z++) {
                if (x > 0) g.put(x, G, z, "lava");          // the driver's side (+x): lava at foot height
                else g.put(x, G - 1, z, "magma");            // the other: hurts to stand on
            }
        for (int z = -3; z <= 3; z++) g.put(0, G - 1, z + 6, "stone");   // one safe block ahead of the car
        double[] at = CarExit.place(g, t.car(), s[0], s[1], side(s));
        onGroundOutside(t.car(), at, "lava/magma");
        assertEquals(0, (int) Math.floor(at[0]));
        Grid none = new Grid();
        none.voidBelow = true;
        assertNull(CarExit.place(none, t.car(), s[0], s[1], side(s)), "nothing to stand on: the caller's last resort");
    }

    @Test
    void onAHalfSlabRoadTheFeetAreOnTheSlab() {
        TestCar t = cars().get("cagouille");
        Grid g = new Grid();
        for (int x = -6; x <= 6; x++) for (int z = -8; z <= 8; z++) g.put(x, G, z, "slab");
        CarExit.Car c = new CarExit.Car(0.5, 0.5, 0, t.car().hx(), t.car().hz(), G + 0.5);
        double[] s = t.seats()[3];
        double[] at = CarExit.place(g, c, s[0], s[1], side(s));
        onGroundOutside(c, at, "slab road");
        assertEquals(G + 0.5, at[1], 1e-9);
        assertEquals(side(s), Math.signum(at[0] - 0.5));
    }

    @Test
    void theTrunkRiderGetsOutBehind() {
        TestCar t = cars().get("cagouille");
        double[] at = CarExit.place(new Grid(), t.car(), 0.5, 0.5 - t.car().hz(), 0);
        onGroundOutside(t.car(), at, "trunk");
        assertEquals(0.5, at[0], 1e-9);
        assertEquals(0.5 - t.car().hz() - 0.8, at[2], 1e-9);
    }

    @Test
    void aTurnedCarStillPutsThemBesideTheDoor() {
        TestCar t = cars().get("cagouille");
        CarExit.Car c = new CarExit.Car(0.5, 0.5, 90, t.car().hx(), t.car().hz(), G);   // yaw 90: facing -x (west), its left is +z (south)
        double[] at = CarExit.place(new Grid(), c, 0.5, 0.5, 1);
        onGroundOutside(c, at, "turned");
        assertEquals(0.5 + (t.car().hx() + 0.6), at[2], 1e-9);
        assertEquals(0.5, at[0], 1e-9);
    }
}
