package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fun.cuzzilla.smp.cars.physics.CarSpec;
import fun.cuzzilla.smp.cars.physics.Cars;
import java.util.Arrays;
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
        assertEquals(model.mass, race.mass);
    }

    /** Undoing the race factors gives the model's exact bytes: nothing else about the car differs, and the model is as it was. */
    @Test void aRaceCarIsTheModelButForItsFactors() {
        for (String id : Cars.IDS) {
            CarSpec model = RaceRig.model(id);
            byte[] before = model.encode();
            CarSpec race = RaceSpec.of(model);
            assertArrayEquals(before, model.encode(), id + ": the smp's car is untouched");
            assertEquals(model.topSpeed * 1.2, race.topSpeed, id);
            assertEquals(model.offRoadTopSpeed * 1.2, race.offRoadTopSpeed, id);
            double grip = race.mu / model.mu;
            assertTrue(grip >= 1 && grip <= 1.3 + 1e-9, id + ": grip x" + grip);
            race.fuelIdle = model.fuelIdle;
            race.fuelPerBlock = model.fuelPerBlock;
            race.wearPerMeter = model.wearPerMeter;
            race.wearPerSlipMeter = model.wearPerSlipMeter;
            race.topSpeed = model.topSpeed;
            race.offRoadTopSpeed = model.offRoadTopSpeed;
            race.torqueScale = model.torqueScale;
            race.mu = model.mu;
            race.steerRate = model.steerRate;
            for (int i = 0; i < race.wheels.length; i++) {
                assertEquals(model.wheels[i].brakeNm * grip, race.wheels[i].brakeNm, 1e-6, id + ": the brakes follow the grip");
                race.wheels[i].brakeNm = model.wheels[i].brakeNm;
            }
            assertArrayEquals(before, race.encode(), id + ": something else differs");
        }
    }

    /** Records are kept per spec: every faster car has another key than the car the old laps were driven in. */
    @Test void theFasterCarsKeepNoneOfTheOldLayoutKeys() {
        for (String id : Cars.IDS) {
            CarSpec model = RaceRig.model(id);
            String now = RaceSpec.layoutKey("0123456789abcdef0123", model, 1);
            assertNotEquals(slowKey("0123456789abcdef0123", model, 1), now, id);
            assertEquals(now, RaceSpec.layoutKey("0123456789abcdef0123", RaceRig.model(id), 1), id + ": the same on every start");
        }
    }

    /** The key as it was before the cars got faster: the model without fuel use and wear, nothing else (up to 2026-12-26). */
    static String slowKey(String hash, CarSpec model, int balance) {
        CarSpec s = CarSpec.decode(model.encode());
        s.fuelIdle = s.fuelPerBlock = s.wearPerMeter = s.wearPerSlipMeter = 0;
        return hash.substring(0, 16) + ":" + Integer.toHexString(Arrays.hashCode(s.encode())) + ":b" + balance;
    }
}
