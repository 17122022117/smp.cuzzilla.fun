package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class CarsOnRaceTest {
    @Test void theSmpIsUnchangedAndTheRacingServerGetsTheNetcodeOnly() {
        // (cars.enabled, season worlds, race.server) -> net, survival
        boolean[][] cases = {
                {true, true, false, /* -> */ true, true},      // the smp: as before
                {true, false, false, false, false},            // a side server without season worlds: as before (off)
                {false, true, false, false, false},            // cars.enabled off: as before
                {true, false, true, true, false},              // the racing server: netcode on, survival cars off
                {false, false, true, false, false},            // racing server with cars.enabled off: nothing
                {true, true, true, true, false},               // (never configured so) racing wins: no survival cars
        };
        for (boolean[] c : cases) {
            boolean net = CarsOnRace.net(c[0], c[1], c[2]);
            assertEquals(c[3], net, java.util.Arrays.toString(c));
            assertEquals(c[4], CarsOnRace.survival(net, c[2]), java.util.Arrays.toString(c));
        }
    }
}
