package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fun.cuzzilla.smp.polish.core.race.RaceCarPolicy.Click;
import org.junit.jupiter.api.Test;

class RaceCarPolicyTest {
    @Test void oneDriverPerCarNoPassengersNobodyElsesCar() {
        assertEquals(Click.ENTER_DRIVER, RaceCarPolicy.click(true, true, false), "your car: the driver's seat");
        assertEquals(Click.NOT_YOURS, RaceCarPolicy.click(true, false, false), "someone else's: no");
        assertEquals(Click.NOTHING, RaceCarPolicy.click(true, true, true), "already in it: a click does nothing");
        assertEquals(Click.NOTHING, RaceCarPolicy.click(false, false, false), "not a race car: nothing");
        assertTrue(RaceCarPolicy.allowedSeat(true, 0));
        assertFalse(RaceCarPolicy.allowedSeat(true, 1), "no passenger seat, not even in your own");
        assertFalse(RaceCarPolicy.allowedSeat(false, 0));
    }
}
