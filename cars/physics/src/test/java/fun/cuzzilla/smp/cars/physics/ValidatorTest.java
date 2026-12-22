package fun.cuzzilla.smp.cars.physics;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Random;
import org.junit.jupiter.api.Test;

/** The server's check: honest driving is always accepted, every cheat is corrected to the re-simulated state. */
class ValidatorTest {
    private final CarSpec spec = CarSpec.sedan();
    private final CarSim sim = new CarSim(spec, Surfaces.standard()), server = new CarSim(spec, Surfaces.standard());
    private final CarValidator check = new CarValidator(server, new CarValidator.Tolerance());

    private static GridWorld world() {
        GridWorld w = new GridWorld(Surfaces.ROAD);
        w.fill(-8, 0, 30, 8, 0, 60, Shapes.BOTTOM_SLAB, Surfaces.ROAD);
        w.fill(-30, 0, 120, 30, 3, 120, Shapes.FULL, Surfaces.ROAD);
        return w;
    }

    private CarState start(double z, double v) {
        CarState s = CarState.spawn(spec, new Vec3(0.5, 0, z), 0, 10);
        s.vz = v;
        for (int i = 0; i < 4; i++) s.spin[i] = v / spec.wheels[i].radius;
        return s;
    }

    private static CarInput[] inputs(Random r, int n) {
        CarInput in = CarInput.of(r.nextDouble(), r.nextInt(5) == 0 ? 1 : 0, r.nextDouble() * 2 - 1, r.nextInt(8) == 0);
        CarInput[] a = new CarInput[n];
        java.util.Arrays.fill(a, in);
        return a;
    }

    private void rejected(CarValidator.Reason why, CarState from, CarInput[] in, CarState claim, World w) {
        CarValidator.Verdict v = check.check(from, in, claim, w);
        assertFalse(v.accepted, "expected " + why);
        if (why != null) assertEquals(why, v.reason);
        CarState re = from.copy();
        for (CarInput i : in) sim.tick(re, i, w);
        assertTrue(re.sameBits(v.state), "corrected to the honest re-simulation, bit for bit");
    }

    @Test
    void honestDrivingIsAcceptedInBatchesOfAnySize() {
        GridWorld w = world();
        for (int seed = 0; seed < 6; seed++) {
            Random r = new Random(seed);
            CarState client = start(0.5, 0), held = client.copy();
            for (int batch = 0; batch < 150; batch++) {
                CarInput[] in = inputs(r, 1 + r.nextInt(10));
                for (CarInput i : in) sim.tick(client, i, w);
                CarValidator.Verdict v = check.check(held, in, CarState.decode(client.encode(), spec), w);
                assertTrue(v.accepted, "seed " + seed + " batch " + batch + ": " + v.reason);
                assertTrue(client.sameBits(v.state), "seed " + seed + " batch " + batch + ": the same state");
                held = v.state;
            }
        }
    }

    @Test
    void cheatsAreCorrected() {
        GridWorld w = world();
        CarInput[] in = new CarInput[5];
        java.util.Arrays.fill(in, CarInput.of(1, 0, 0, false));
        CarState from = start(70, 10), honest = from.copy();
        for (CarInput i : in) sim.tick(honest, i, w);
        assertTrue(check.check(from, in, honest, w).accepted);

        CarState c = honest.copy();
        c.vz = spec.topSpeed * 1.5;
        rejected(CarValidator.Reason.SPEED, from, in, c, w);
        c = honest.copy();
        c.vz += 5;
        rejected(CarValidator.Reason.DIVERGED, from, in, c, w);
        c = honest.copy();
        c.pz += 40;
        rejected(CarValidator.Reason.TELEPORT, from, in, c, w);
        c = honest.copy();
        c.py += 1.2;                                            // hovering
        rejected(CarValidator.Reason.DIVERGED, from, in, c, w);
        c = honest.copy();
        c.px = Double.NaN;
        rejected(CarValidator.Reason.INSANE, from, in, c, w);

        // through the wall at z 120, and inside it
        CarState near = start(116, 12);
        c = near.copy();
        for (CarInput i : in) sim.tick(c, i, w);
        CarState through = c.copy();
        through.pz = 121.5 + 2;
        through.steps = c.steps;
        rejected(null, near, in, through, w);
        CarState inside = c.copy();
        inside.pz = 119;
        rejected(CarValidator.Reason.WALL, near, in, inside, w);
    }

    @Test
    void manySmallClaimsDontAddUpToFreeSpeed() {
        GridWorld w = new GridWorld(Surfaces.ROAD);
        CarInput[] in = {CarInput.NONE};
        CarState held = start(0.5, 0), honest = held.copy();
        for (int t = 0; t < 100; t++) {
            CarState c = held.copy();
            sim.tick(c, CarInput.NONE, w);
            c.pz += 0.5;                                        // half a block a tick from a parked car
            held = check.check(held, in, c, w).state;
        }
        for (int t = 0; t < 100; t++) sim.tick(honest, CarInput.NONE, w);
        assertTrue(Math.abs(held.pz - honest.pz) < 0.1, "gained " + (held.pz - honest.pz));
    }

    @Test
    void fuelWearAndEngineStayTheServers() {
        GridWorld w = new GridWorld(Surfaces.ROAD);
        CarState from = start(0.5, 10);
        from.fuel = 3;
        from.wear[2] = 0.5;
        CarInput[] in = {CarInput.of(1, 0, 0, false)};
        CarState c = from.copy();
        sim.tick(c, in[0], w);
        double fuel = c.fuel, wear = c.wear[2];
        c.fuel = 10;
        c.wear[2] = 0;
        CarValidator.Verdict v = check.check(from, in, c, w);
        assertEquals(fuel, v.state.fuel);
        assertEquals(wear, v.state.wear[2]);
    }
}
