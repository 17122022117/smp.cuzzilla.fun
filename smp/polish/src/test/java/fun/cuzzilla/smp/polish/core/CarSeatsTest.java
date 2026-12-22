package fun.cuzzilla.smp.polish.core;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.Gson;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Seat by where the car was clicked: every car of the test geometry, a point at each seat's door. */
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
                assertEquals(i, CarSeats.choose(seats, normal, new boolean[seats.length], door(seats[i])), e.getKey() + ": the door of seat " + i);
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
        assertEquals(1, CarSeats.choose(seats, normal, taken, rear), "seat 3 taken: the front seat on the same side is nearest, not across the car");
        for (int i = 0; i < normal; i++) taken[i] = true;
        assertEquals(-1, CarSeats.choose(seats, normal, taken, rear), "full: the trunk place is never offered");
        assertEquals(-1, CarSeats.choose(seats, normal, taken, null));
    }

    @Test
    void theTrunkPlaceIsNeverChosenEvenAtTheBack() {
        var f = cars().get("cagouille");
        double[][] seats = f.places();
        double[] behind = {0, f.trunk()[1], f.trunk()[2] - 0.5};
        int got = CarSeats.choose(seats, f.seats().length, new boolean[seats.length], behind);
        assertTrue(got >= 2 && got < f.seats().length, "a back seat, not the trunk: " + got);
    }

    @Test
    void noPointMeansTheFirstFreeSeat() {
        double[][] seats = {{0.45, 0, 1}, {-0.45, 0, 1}, {0.45, 0, 0}};
        assertEquals(0, CarSeats.choose(seats, 3, new boolean[3], null));
        assertEquals(1, CarSeats.choose(seats, 3, new boolean[] {true, false, false}, null));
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
