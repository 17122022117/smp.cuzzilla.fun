package fun.cuzzilla.smp.cars.net;

import static org.junit.jupiter.api.Assertions.assertTrue;

import fun.cuzzilla.smp.cars.physics.CarSpec;
import fun.cuzzilla.smp.cars.physics.Cars;
import fun.cuzzilla.smp.polish.core.race.DriftSpec;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;

/** Drift cars through the netcode: flicks, held slides, links and walls at 20, 120 and 250 ms with loss, and never a correction. */
class NetSimDriftCarsTest {
    /** Keys only: a handbrake flick, a held slide, a link to the other side, a straight; the throttle stays down. */
    static int drift(double t) {
        if (t < 3) return CarInput.pack(t < 1 ? 0 : 1, 0, 0, 0);
        double u = (t - 3) % 5;
        int side = (int) ((t - 3) / 5) % 2 == 0 ? 1 : -1;
        if (u < 0.35) return CarInput.pack(1, 0, side, CarInput.HANDBRAKE);
        if (u < 0.8) return CarInput.pack(1, 0, side, 0);
        if (u < 2.8) return CarInput.pack(1, 0, 0, 0);
        if (u < 4.2) return CarInput.pack(1, 0, -side, 0);
        return CarInput.pack(1, 0, 0, 0);
    }

    @Test
    void anHonestDrifterIsNeverCorrected() {
        List<String> bad = new ArrayList<>();
        try {
            for (String id : Cars.IDS) {
                CarSpec model = RealPack.spec(id);
                Bench.exact = DriftSpec.of(model == null ? Cars.spec(id) : model);
                for (double[] link : new double[][] {{20, 0}, {120, 0.02}, {250, 0.05}}) {
                    Rig rig = new Rig(42, NetSimTest.arena());
                    Rig.Client d = rig.client(1, link[0], 0.3, link[1]), w = rig.client(2, link[0], 0.3, link[1]);
                    for (NetSim.Link l : new NetSim.Link[] {d.up, d.down, w.up, w.down}) l.tcp = true;
                    d.script = NetSimDriftCarsTest::drift;
                    rig.car(1, 0, 0, 0);
                    d.start();
                    w.start();
                    rig.net.at(0.6, () -> {
                        rig.server.watch(1, 1);
                        rig.server.watch(2, 1);
                        rig.server.setDriver(1, 1, rig.ms());
                    });
                    rig.net.run(33);
                    int sideways = 0;
                    for (Rig.Frame f : d.body) {
                        double v = Math.hypot(f.vx, f.vz), c = Math.abs(f.vx * Math.sin(f.yaw) + f.vz * Math.cos(f.yaw)) / Math.max(v, 1e-9);
                        if (v > 5 && c < Math.cos(Math.toRadians(15)) && c > 0.2) sideways++;
                    }
                    double share = sideways / (double) d.body.size();
                    System.out.printf(Locale.ROOT, "  %-16s ping %.0f loss %.2f corrections %d / %d, sideways %.0f%%%n", id, link[0], link[1],
                            d.corrections, rig.server.corrected, 100 * share);
                    if (d.corrections != 0 || rig.server.corrected != 0) bad.add(id + " ping " + link[0] + ": corrected");
                    if (share < 0.25) bad.add(id + " ping " + link[0] + ": hardly a slide, " + share);
                }
            }
        } finally {
            Bench.exact = null;
        }
        assertTrue(bad.isEmpty(), bad.toString());
    }
}
