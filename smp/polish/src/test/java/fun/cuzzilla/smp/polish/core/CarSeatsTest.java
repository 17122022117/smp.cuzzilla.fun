package fun.cuzzilla.smp.polish.core;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.Gson;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Seat by where the car was clicked: a door takes its seat, anywhere else the wheel if free (every car of the test geometry). */
class CarSeatsTest {
    @SuppressWarnings("unchecked")
    private static Map<String, CarFit.Fitted> cars() {
        Map<String, String> errors = new java.util.TreeMap<>();
        var r = new InputStreamReader(CarSeatsTest.class.getResourceAsStream("/cars-geometry-test.json"), StandardCharsets.UTF_8);
        var m = CarFit.all(new Gson().fromJson(r, Map.class), (id, g) -> fun.cuzzilla.smp.cars.physics.CarGeometry.forCar(id, g), errors);
        assertEquals(Map.of(), errors);
        return m;
    }

    /** Just outside the car beside a seat: its door (+x is left, so the door is on the seat's own side). */
    private static double[] door(double[] seat) {
        double side = seat[0] == 0 ? 1 : Math.signum(seat[0]);
        return new double[] {seat[0] + side * 1.2, seat[1] + 0.3, seat[2]};
    }

    @Test
    void aClickAtEachDoorTakesThatSeat() {
        for (var e : cars().entrySet()) {
            double[][] seats = e.getValue().places();
            int normal = e.getValue().seats().length;
            for (int i = 0; i < normal; i++) {
                assertEquals(i, CarSeats.choose(seats, normal, new boolean[seats.length], door(seats[i]), CarSeats.Face.SIDE), e.getKey() + ": the door of seat " + i);
            }
        }
    }

    @Test
    void takenSeatsAreSkippedAndAFullCarGivesNone() {
        var f = cars().get("cagouille");
        double[][] seats = f.places();
        int normal = f.seats().length;
        boolean[] taken = new boolean[seats.length];
        double[] rear = door(seats[3]);
        taken[3] = true;
        assertEquals(1, CarSeats.choose(seats, normal, taken, rear, CarSeats.Face.SIDE), "seat 3 taken: the front seat on the same side is nearest, not across the car");
        for (int i = 0; i < normal; i++) taken[i] = true;
        assertEquals(-1, CarSeats.choose(seats, normal, taken, rear, CarSeats.Face.SIDE), "full: the trunk place is never offered");
        assertEquals(-1, CarSeats.choose(seats, normal, taken, null, null));
    }

    @Test
    void theTrunkPlaceIsNeverChosenEvenAtTheBack() {
        var f = cars().get("cagouille");
        double[][] seats = f.places();
        int normal = f.seats().length;
        double[] behind = {0, f.trunk()[1], f.trunk()[2] - 0.5};
        boolean[] taken = new boolean[seats.length];
        taken[0] = true;                                         // (driver's seat free: the back drives, see below)
        int got = CarSeats.choose(seats, normal, taken, behind, CarSeats.Face.END);
        assertTrue(got >= 2 && got < normal, "a back seat, not the trunk: " + got);
    }

    @Test
    void anywhereButADoorDrivesWhenTheWheelIsFree() {
        for (var e : cars().entrySet()) {
            double[][] seats = e.getValue().places();
            int normal = e.getValue().seats().length;
            for (int i = 0; i < normal; i++) {
                double[] p = door(seats[i]);
                assertEquals(0, CarSeats.choose(seats, normal, new boolean[seats.length], p, CarSeats.Face.END), e.getKey() + ": front/back face");
                assertEquals(0, CarSeats.choose(seats, normal, new boolean[seats.length], p, CarSeats.Face.TOP), e.getKey() + ": roof/bonnet");
            }
            double[] behind = {0, 0.5, -3};
            assertEquals(0, CarSeats.choose(seats, normal, new boolean[seats.length], behind, CarSeats.Face.END), e.getKey() + ": from straight behind");
        }
    }

    @Test
    void anEndOrRoofClickWithTheWheelTakenGivesTheNearestFreeSeat() {
        var f = cars().get("cagouille");
        double[][] seats = f.places();
        int normal = f.seats().length;
        boolean[] taken = new boolean[seats.length];
        taken[0] = true;
        double[] rearRight = {seats[3][0], seats[3][1] + 1, seats[3][2] - 0.2};   // the roof over seat 3
        assertEquals(3, CarSeats.choose(seats, normal, taken, rearRight, CarSeats.Face.TOP));
        double[] front = {seats[1][0], seats[1][1], seats[1][2] + 2};             // the bonnet end, passenger's side
        assertEquals(1, CarSeats.choose(seats, normal, taken, front, CarSeats.Face.END));
    }

    @Test
    void aCarWithoutSideDoorsDrivesFromAnySideElseThePillion() {
        double[][] quad = {{0, 0.4, 0.7}, {0, 0.5, 0.1}};            // driver and pillion on the centre line
        assertFalse(CarSeats.sideDoors(quad, 2));
        double[] besideThePillion = {1.0, 0.6, 0.1};
        assertEquals(0, CarSeats.choose(quad, 2, new boolean[2], besideThePillion, CarSeats.Face.SIDE), "a side click drives");
        assertEquals(1, CarSeats.choose(quad, 2, new boolean[] {true, false}, besideThePillion, CarSeats.Face.SIDE), "else the pillion");
        assertEquals(-1, CarSeats.choose(quad, 2, new boolean[] {true, true}, besideThePillion, CarSeats.Face.END));
        var test = cars().get("quad");
        assertFalse(CarSeats.sideDoors(test.places(), test.seats().length), "the test quad too");
        assertTrue(CarSeats.sideDoors(cars().get("cagouille").places(), 4));
    }

    @Test
    void theFaceIsTheOneThePointIsNearest() {
        double[] lo = {-1, -0.5, -2}, hi = {1, 1, 2};
        assertEquals(CarSeats.Face.SIDE, CarSeats.face(new double[] {1, 0.2, 1.5}, lo, hi), "left side, by the front");
        assertEquals(CarSeats.Face.SIDE, CarSeats.face(new double[] {-1, 0.9, 0}, lo, hi), "right side, high up");
        assertEquals(CarSeats.Face.END, CarSeats.face(new double[] {0.9, 0, -2}, lo, hi), "the back, by the corner");
        assertEquals(CarSeats.Face.END, CarSeats.face(new double[] {0, 0.2, 2}, lo, hi), "the front");
        assertEquals(CarSeats.Face.TOP, CarSeats.face(new double[] {0.5, 1, 1}, lo, hi), "the roof");
        assertEquals(CarSeats.Face.TOP, CarSeats.face(new double[] {0.2, -0.5, 0}, lo, hi), "underneath counts as the top");
    }

    @Test
    void noPointMeansTheWheelElseTheFirstFreeSeat() {
        double[][] seats = {{0.45, 0, 1}, {-0.45, 0, 1}, {0.45, 0, 0}};
        assertEquals(0, CarSeats.choose(seats, 3, new boolean[3], null, null));
        assertEquals(1, CarSeats.choose(seats, 3, new boolean[] {true, false, false}, null, null));
    }

    @Test
    void aRiderMovesToAFreeSeatTheWheelTooButNeverThroughTheBack() {
        int normal = 4, trunk = 4;
        boolean[] taken = {false, true, false, true, false};        // the driver's seat free, the passenger in 1, someone in 3
        assertEquals(CarSeats.Change.MOVE, CarSeats.change(1, 0, normal, trunk, taken), "a passenger takes the wheel");
        assertEquals(CarSeats.Change.MOVE, CarSeats.change(1, 2, normal, trunk, taken));
        assertEquals(CarSeats.Change.TAKEN, CarSeats.change(1, 3, normal, trunk, taken), "a taken seat: the line");
        assertEquals(CarSeats.Change.REFUSED, CarSeats.change(1, 4, normal, trunk, taken), "seat → trunk: no");
        taken[4] = true;
        assertEquals(CarSeats.Change.REFUSED, CarSeats.change(4, 0, normal, trunk, taken), "trunk → seat: no");
        assertEquals(CarSeats.Change.REFUSED, CarSeats.change(1, 1, normal, trunk, taken), "where they are");
        assertEquals(CarSeats.Change.REFUSED, CarSeats.change(1, 7, normal, trunk, taken));
        assertEquals(CarSeats.Change.MOVE, CarSeats.change(0, 2, 4, -1, new boolean[] {true, false, false, false}), "the driver moves over");
    }
}
