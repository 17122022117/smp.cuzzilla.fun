package fun.cuzzilla.smp.cars.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fun.cuzzilla.smp.cars.physics.CarSpec;
import fun.cuzzilla.smp.cars.physics.Cars;
import fun.cuzzilla.smp.polish.core.race.RaceSpec;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;

/**
 * The racing server's faster cars ({@link RaceSpec}) through the netcode: driver and server simulate the spec the server
 * sends, so an honest driver is never corrected, up to 130 km/h and into a wall from there.
 */
class NetSimRaceCarsTest {
    @Test void anHonestRaceDriverIsNeverCorrected() {
        List<String> bad = new ArrayList<>();
        try {
            for (String id : Cars.IDS) {
                CarSpec model = RealPack.spec(id);
                CarSpec race = RaceSpec.of(model == null ? Cars.spec(id) : model);
                Bench.exact = race;
                for (double[] link : new double[][]{{20, 0}, {120, 0.02}, {250, 0.05}}) {
                    NetSimTest.Cond c = new NetSimTest.Cond("ping " + link[0] + ", loss " + link[1]);
                    c.rtt = link[0];
                    c.loss = link[1];
                    NetSimTest.Result r = NetSimTest.honest(c, 42);
                    double top = 0;
                    for (Rig.Frame x : r.driver.body) top = Math.max(top, Math.hypot(x.vx, x.vz));
                    System.out.printf(Locale.ROOT, "  %-16s %-22s corrections %d / %d, fastest %.1f km/h%n", id, c.name, r.driver.corrections, r.rig.server.corrected, top * 3.6);
                    if (r.driver.corrections != 0 || r.rig.server.corrected != 0) bad.add(id + " " + c.name + ": corrected");
                    if (top < race.topSpeed * 0.93 || top > race.topSpeed + 1) bad.add(id + " " + c.name + ": fastest " + top + " of " + race.topSpeed);
                }
            }
        } finally {
            Bench.exact = null;
        }
        assertTrue(bad.isEmpty(), bad.toString());
        assertEquals(null, Bench.exact);
    }
}
