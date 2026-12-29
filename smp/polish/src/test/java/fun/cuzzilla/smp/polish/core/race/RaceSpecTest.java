package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fun.cuzzilla.smp.cars.physics.CarSpec;
import fun.cuzzilla.smp.cars.physics.Cars;
import fun.cuzzilla.smp.cars.physics.Pull;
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
            CarSpec model = Pull.FULL.on(RaceRig.model(id), false);      // the engines as calibrated; the calm on top: below
            byte[] before = model.encode();
            CarSpec race = RaceSpec.of(model, Pull.FULL);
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
            // the same gears, each as much faster as the car (the first as its start grade asks), and the air that balances the engine
            assertEquals(model.finalDrive / 1.2, race.finalDrive, 1e-9, id + ": each gear 1.2 x as fast");
            for (int g = 1; g < race.gears.length; g++) assertEquals(model.gears[g], race.gears[g], 1e-12, id + ": gear " + (g + 1));
            assertEquals(3.5, race.box.lift, id);
            race.finalDrive = model.finalDrive;
            race.gears = model.gears.clone();
            race.drag = model.drag;
            race.box.lift = model.box.lift;
            race.box.fade = model.box.fade;
            race.mu = model.mu;
            race.steerRate = model.steerRate;
            assertTrue(race.spinCatch != null && model.spinCatch == null, id + ": the spin catcher is the race car's alone");
            race.spinCatch = null;
            for (int i = 0; i < race.wheels.length; i++) {
                assertEquals(model.wheels[i].brakeNm * grip, race.wheels[i].brakeNm, 1e-6, id + ": the brakes follow the grip");
                race.wheels[i].brakeNm = model.wheels[i].brakeNm;
            }
            assertArrayEquals(before, race.encode(), id + ": something else differs");
        }
    }

    /**
     * Racing's calm is a layer of its own: a car asked for at full pull (drift mode's are) is the same car to the byte whether the
     * model or an earlier request was calm, and taking the calm off a race car gives exactly it.
     */
    @Test void racingsCalmNeverReachesACarAskedForAtFullPull() {
        for (String id : Cars.IDS) {
            CarSpec calm = RaceSpec.of(RaceRig.model(id));
            byte[] full = RaceSpec.of(RaceRig.model(id), Pull.FULL).encode();
            assertTrue(calm.box.pace < 1, id + ": a race car is calm");
            assertEquals(1, CarSpec.decode(full).box.pace, id);
            assertEquals(1, CarSpec.decode(full).box.low, id);
            assertArrayEquals(full, RaceSpec.of(Pull.FULL.on(RaceRig.model(id), false), Pull.FULL).encode(), id + ": whatever the smp's model has");
            assertArrayEquals(full, Pull.FULL.on(calm, true).encode(), id + ": the calm comes off without a trace");
        }
    }

    /** Records are kept per spec: every faster car has another key than the car the old laps were driven in. */
    @Test void theFasterCarsKeepNoneOfTheOldLayoutKeys() {
        for (String id : Cars.IDS) {
            CarSpec model = RaceRig.model(id);
            String now = RaceSpec.layoutKey("0123456789abcdef0123", model, 1);
            assertNotEquals(slowKey("0123456789abcdef0123", model, 1), now, id);
            CarSpec spins = RaceSpec.of(model);              // up to 2026-12-27: without the spin catcher
            spins.spinCatch = null;
            assertNotEquals("0123456789abcdef:" + Integer.toHexString(Arrays.hashCode(spins.encode())) + ":b1", now, id);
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
