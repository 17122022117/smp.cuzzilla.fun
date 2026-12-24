package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fun.cuzzilla.smp.cars.physics.CarSpec;
import org.junit.jupiter.api.Test;

class RaceSpecTest {
    @Test void aRaceCarBurnsNoFuelAndWearsNoTyreAndTheModelIsUntouched() {
        CarSpec model = new CarSpec();
        double idle = model.fuelIdle, per = model.fuelPerBlock, wear = model.wearPerMeter, slip = model.wearPerSlipMeter;
        CarSpec race = RaceSpec.of(model);
        assertNotSame(model, race);
        assertEquals(0, race.fuelIdle);
        assertEquals(0, race.fuelPerBlock);
        assertEquals(0, race.wearPerMeter);
        assertEquals(0, race.wearPerSlipMeter);
        assertEquals(idle, model.fuelIdle);
        assertEquals(per, model.fuelPerBlock);
        assertEquals(wear, model.wearPerMeter);
        assertEquals(slip, model.wearPerSlipMeter);
        assertTrue(idle > 0 && wear > 0, "the model does burn and wear");
        assertEquals(model.fuelCapacity, race.fuelCapacity);
        assertEquals(model.mass, race.mass, "everything that drives is the model's");
    }
}
