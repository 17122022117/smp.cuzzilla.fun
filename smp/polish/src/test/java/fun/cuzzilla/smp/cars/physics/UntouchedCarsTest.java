package fun.cuzzilla.smp.cars.physics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import fun.cuzzilla.smp.polish.core.race.RaceSpec;
import java.util.Random;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

/**
 * What was built for the racing server changes nothing for the smp's cars: every one of them through 40 s of abuse
 * (random keys, handbrake turns, walls, a kerb, grass, sand, ice) gives the exact state after every step it gave before,
 * and the same spec bytes. The hashes were first recorded on the code of commit 01d26cbc. A race car without its spin catcher
 * (docs/DECISIONS.md § Race cars: the spin catcher) is still the car it was then too; with it, its hashes are new on
 * purpose (2026-12-27).
 *
 * <p>All recorded again on 2026-12-27: the gearbox changed every car on purpose, on the smp too (docs/GEARBOX-PLAN.md). From then on
 * they hold the cars of that commit. The generic bodies: the pack's are private.
 */
class UntouchedCarsTest {
    static final long SMP = 0xc5fa99c38cd3d387L, SMP_SPECS = 0x4c9116644dbff612L;
    static final long RACE_BEFORE = 0xc10fa4c1b3dd26fdL, RACE_SPECS_BEFORE = 0x87c0c6f7dd8e19f2L;
    static final long RACE = 0x2c6222d69eb9f117L, RACE_SPECS = 0xc650b6eb693df625L;

    private static final long PRIME = 0x100000001b3L;

    static long mix(long h, byte[] bytes) {
        for (byte b : bytes) h = (h ^ (b & 0xff)) * PRIME;
        return h;
    }

    static long abuse(Function<String, CarSpec> cars) {
        GridWorld w = new GridWorld(Surfaces.ROAD).fill(-60, 0, 60, 60, 3, 61, Shapes.FULL, Surfaces.STONE)
                .fill(-60, 0, 30, 60, 0, 32, Shapes.BOTTOM_SLAB, Surfaces.ROAD).fill(-90, -1, -120, 90, -1, -40, Shapes.FULL, Surfaces.GRASS)
                .fill(-90, -1, -40, -30, -1, 60, Shapes.FULL, Surfaces.ICE);
        long h = 0xcbf29ce484222325L;
        for (String id : Cars.IDS) {
            CarSpec spec = cars.apply(id);
            CarSim sim = new CarSim(spec, Surfaces.standard());
            CarState s = CarState.spawn(spec, new Vec3(0.5, 0, 0.5), 0, spec.fuelCapacity);
            s.occupied = true;
            Random r = new Random(id.hashCode());
            CarInput in = CarInput.NONE;
            for (int t = 0; t < 800; t++) {
                if (t % 8 == 0) in = new CarInput(r.nextInt(4) > 0 ? 255 : 0, r.nextInt(6) == 0 ? 255 : 0, (r.nextInt(3) - 1) * 127, r.nextInt(5) == 0);
                for (int k = 0; k < CarSim.SUBSTEPS; k++) {
                    sim.substep(s, in, w);
                    h = mix(h, s.encode());
                }
            }
        }
        return h;
    }

    static long specs(Function<String, CarSpec> cars) {
        long h = 0xcbf29ce484222325L;
        for (String id : Cars.IDS) h = mix(h, cars.apply(id).encode());
        return h;
    }

    private static CarSpec race(String id) { return RaceSpec.of(Cars.spec(id)); }

    private static CarSpec raceWithout(String id) {
        CarSpec s = race(id);
        s.spinCatch = null;
        return s;
    }

    @Test
    void theSmpsCarsDriveBitForBitAsBefore() {
        for (String id : Cars.IDS) assertNull(Cars.spec(id).spinCatch, id);
        for (String id : Cars.IDS) assertNull(Cars.spec(id).drift, id);
        assertEquals(SMP_SPECS, specs(Cars::spec), "the smp cars' specs");
        assertEquals(SMP, abuse(Cars::spec), "the smp's cars");
    }

    @Test
    void theRaceCarsDifferByTheSpinCatcherAlone() {
        assertEquals(RACE_SPECS_BEFORE, specs(UntouchedCarsTest::raceWithout), "a race car's spec without it");
        assertEquals(RACE_BEFORE, abuse(UntouchedCarsTest::raceWithout), "a race car without it");
        long spec = specs(UntouchedCarsTest::race), drive = abuse(UntouchedCarsTest::race);
        System.out.printf("  race cars 0x%016xL, specs 0x%016xL%n", drive, spec);
        assertEquals(RACE_SPECS, spec, "the race cars' specs");
        assertEquals(RACE, drive, "the race cars");
    }
}
