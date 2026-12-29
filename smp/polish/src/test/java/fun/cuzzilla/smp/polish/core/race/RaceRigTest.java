package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.*;

import fun.cuzzilla.smp.cars.physics.CarSpec;
import fun.cuzzilla.smp.cars.physics.Cars;
import fun.cuzzilla.smp.cars.physics.GridWorld;
import fun.cuzzilla.smp.cars.physics.Surfaces;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The lap bot plans its corners by {@link RaceRig#circleSpeed}: a speed the car doesn't reach on that circle drives it into the barrier. */
class RaceRigTest {
    @Test
    void aCircleSpeedIsOneTheCarReachesOnThatCircle() {
        GridWorld flat = new GridWorld(Surfaces.ROAD);
        List<String> bad = new ArrayList<>();
        for (String id : new String[]{"cagouille", "diplomat", "quad"}) {
            CarSpec spec = RaceSpec.of(Cars.spec(id));               // (the generic cars: the ones it went wrong with)
            double before = 0;
            for (double radius : new double[]{15, 30}) {
                double v = RaceRig.circleSpeed(spec, flat, radius), g = v * v / radius / (spec.mu * spec.gravity);
                if (g > 1.25) bad.add(String.format("%s on %.0f blocks: %.0f b/s, %.2f x its tyres' grip", id, radius, v, g));
                if (v < before) bad.add(id + ": slower on the wider circle");
                before = v;
            }
        }
        assertTrue(bad.isEmpty(), bad.toString());
    }
}
