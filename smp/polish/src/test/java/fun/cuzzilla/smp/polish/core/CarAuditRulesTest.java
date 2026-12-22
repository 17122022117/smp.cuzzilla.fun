package fun.cuzzilla.smp.polish.core;

import static org.junit.jupiter.api.Assertions.*;

import fun.cuzzilla.smp.cars.physics.CarSpec;
import fun.cuzzilla.smp.cars.physics.CarState;
import fun.cuzzilla.smp.cars.physics.Vec3;
import org.junit.jupiter.api.Test;

/**
 * Anti-dupe audit of the cars' pure rules: fuel items against the tank (nothing taken for nothing, nothing made from
 * nothing), a stored car's numbers when it stands up again, and who can end up in which seat.
 */
class CarAuditRulesTest {
    /** SurvivalCars.refuel: n = fuelTake(...), the tank becomes min(tank, fuel + n × units), n items go. */
    @Test
    void fuelItemsAndTheTankAlwaysAddUp() {
        for (int units : new int[] {1, 2, 9}) {
            for (double tank : new double[] {4, 8, 12.5, 20}) {
                for (double fuel = 0; fuel <= tank + 1e-9; fuel += 0.01) {
                    for (int have : new int[] {1, 2, 5, 64}) {
                        int n = CarRules.fuelTake(fuel, tank, units, have);
                        String at = units + " units, tank " + tank + ", fuel " + fuel + ", have " + have;
                        assertTrue(n >= 0 && n <= have, at + ": takes " + n);
                        double after = Math.min(tank, fuel + n * units), gained = after - fuel;
                        assertTrue(gained <= n * units + 1e-9, at + ": more fuel than was paid");
                        // what is paid and not gained: at most half a coal, and nothing at all of the dearer fuels
                        double wasted = n * units - gained;
                        assertTrue(wasted <= (units == 1 ? 0.5 : 0) + 1e-6, at + ": " + wasted + " wasted");
                        if (n > 0) assertTrue(gained > 0, at + ": an item taken for nothing");
                        // a second click right after takes only what still fits (spam can't overpay either)
                        int again = CarRules.fuelTake(after, tank, units, have - n);
                        double wastedAgain = again * units - (Math.min(tank, after + again * units) - after);
                        assertTrue(wastedAgain <= (units == 1 ? 0.5 : 0) + 1e-6, at + ": the second click wastes " + wastedAgain);
                    }
                }
            }
        }
    }

    @Test
    void oddFuelNumbersTakeNothing() {
        assertEquals(0, CarRules.fuelTake(9, 8, 1, 64), "over the top already (a smaller tank after a config change)");
        assertEquals(0, CarRules.fuelTake(Double.NaN, 8, 1, 64));
        assertEquals(0, CarRules.fuelTake(0, Double.NaN, 9, 64));
        assertEquals(0, CarRules.fuelTake(0, 8, 0, 64), "not a fuel");
        assertEquals(0, CarRules.fuelTake(0, 8, 1, 0));
        assertEquals(0, CarRules.fuelTake(0, 8, 1, -3));
        assertEquals(0, CarRules.fuelUnits("lava_bucket"), "no fuel that would leave a bucket behind");
        assertEquals(0, CarRules.fuelUnits("paper"), "a car item or wreckage is no fuel");
        assertEquals(0, CarRules.fuelUnits("iron_nugget"), "nor is a car part");
    }

    /** cars.yml hand-edited, or from another config: a stood-up car never has more than its tank or tyres better than new. */
    @Test
    void aStoredCarStandsUpWithinItsLimits() {
        CarSpec spec = CarSpec.tier(1);
        CarState s = CarState.spawn(spec, new Vec3(0, 64, 0), 0, spec.fuelCapacity);
        double[] wear = new double[s.wheels];
        wear[0] = -5;
        wear[1] = 7;
        CarRestore.atRest(s, spec, spec.fuelCapacity * 100, wear, true, 1);
        assertEquals(spec.fuelCapacity, s.fuel);
        assertEquals(0, s.wear[0]);
        assertEquals(1, s.wear[1]);
        CarRestore.atRest(s, spec, -3, new double[0], false, 0.8);
        assertEquals(0, s.fuel);
        for (int i = 0; i < s.wheels; i++) assertEquals(0, s.wear[i], "a shorter wear list is new tyres, not an error");
        assertFalse(s.engineEnabled);
        assertFalse(s.running);
        assertFalse(s.occupied);
        assertEquals(0, s.velocity().length());
    }

    /** Every seat request a client can send (C_ENTER with any number): never onto someone, never to or from the trunk place. */
    @Test
    void noSeatRequestPutsTwoInOnePlaceOrReachesTheTrunk() {
        for (int normal = 1; normal <= 5; normal++) {
            for (int trunk : new int[] {-1, normal}) {
                int places = normal + (trunk >= 0 ? 1 : 0);
                for (int mask = 0; mask < 1 << places; mask++) {
                    boolean[] taken = new boolean[places];
                    for (int i = 0; i < places; i++) taken[i] = (mask >> i & 1) != 0;
                    for (int from = 0; from < places; from++) {
                        if (!taken[from]) continue;
                        for (int to = -2; to <= 256; to++) {
                            CarSeats.Change c = CarSeats.change(from, to, normal, trunk, taken);
                            if (c == CarSeats.Change.MOVE) {
                                assertTrue(to >= 0 && to < normal && !taken[to] && from != trunk, "from " + from + " to " + to + " of " + normal + " mask " + mask);
                            }
                        }
                    }
                    double[][] seats = new double[places][];
                    for (int i = 0; i < places; i++) seats[i] = new double[] {i % 2 == 0 ? 0.4 : -0.4, 0.5, -i / 2};
                    for (double[] point : new double[][] {null, {0.4, 0.5, 0}, {-9, 0, -9}, {Double.NaN, 0, 0}})
                        for (CarSeats.Face face : new CarSeats.Face[] {null, CarSeats.Face.SIDE, CarSeats.Face.END, CarSeats.Face.TOP}) {
                            int seat = CarSeats.choose(seats, normal, taken, point, face);   // (every face: the seat rule of 12-22)
                            if (seat >= 0) assertTrue(seat < normal && !taken[seat], "a click got place " + seat + " of " + normal + " mask " + mask);
                            boolean free = false;
                            for (int i = 0; i < normal; i++) free |= !taken[i];
                            if (!free) assertEquals(-1, seat);
                        }
                }
            }
        }
    }
}
