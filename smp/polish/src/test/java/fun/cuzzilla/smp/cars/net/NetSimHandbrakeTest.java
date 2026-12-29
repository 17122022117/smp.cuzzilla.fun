package fun.cuzzilla.smp.cars.net;

import static org.junit.jupiter.api.Assertions.assertTrue;

import fun.cuzzilla.smp.cars.physics.CarSpec;
import fun.cuzzilla.smp.cars.physics.Cars;
import fun.cuzzilla.smp.cars.physics.Pull;
import fun.cuzzilla.smp.polish.core.race.RaceSpec;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;

/**
 * Handbrake turns in race cars (the spin catcher at work) through the netcode, 20 to 250 ms with loss: never a correction. At the
 * acceleration races have, and at the engines' full pull, where every car is fast enough after 5 s to slide past 35 degrees.
 */
class NetSimHandbrakeTest {
    /**
     * Up to speed (5 s: the pull fades towards the top), a pull with the key held, caught or not, again to the other side; the throttle
     * stays down. The pull is {@code more} seconds longer for a car that takes that to come round.
     */
    private static int pulls(double t, double more) {
        double u = t % 7.5;
        int n = (int) (t / 7.5), side = n % 2 == 0 ? 1 : -1;
        if (u < 5) return CarInput.pack(1, 0, 0, 0);
        if (u < 5.5 + 0.2 * (n % 3) + more) return CarInput.pack(1, 0, side, CarInput.HANDBRAKE);
        if (u < 6.7) return CarInput.pack(1, 0, n % 2 == 0 ? -side : side, 0);
        return CarInput.pack(1, 0, 0, 0);
    }

    @Test
    void aHandbrakeTurnIsNeverCorrected() {
        List<String> bad = new ArrayList<>();
        try {
            for (Pull pull : Pull.values()) for (String id : Cars.IDS) {
                CarSpec model = RealPack.spec(id);
                Bench.exact = RaceSpec.of(model == null ? Cars.spec(id) : model, pull);
                for (double[] link : new double[][] {{20, 0}, {120, 0.02}, {250, 0.05}}) {
                    Rig rig = new Rig(42, NetSimTest.arena());
                    Rig.Client d = rig.client(1, link[0], 0.3, link[1]), w = rig.client(2, link[0], 0.3, link[1]);
                    for (NetSim.Link l : new NetSim.Link[] {d.up, d.down, w.up, w.down}) l.tcp = true;
                    d.script = t -> pulls(t, id.equals("longhauler") ? 0.6 : 0);
                    rig.car(1, 0, 0, 0);
                    d.start();
                    w.start();
                    rig.net.at(0.6, () -> {
                        rig.server.watch(1, 1);
                        rig.server.watch(2, 1);
                        rig.server.setDriver(1, 1, rig.ms());
                    });
                    rig.net.run(41);
                    int sideways = 0;
                    for (Rig.Frame f : d.body) {
                        double v = Math.hypot(f.vx, f.vz), c = Math.abs(f.vx * Math.sin(f.yaw) + f.vz * Math.cos(f.yaw)) / Math.max(v, 1e-9);
                        if (v > 4 && c < Math.cos(Math.toRadians(35))) sideways++;
                    }
                    double share = sideways / (double) d.body.size();
                    System.out.printf(Locale.ROOT, "  %-4s %-16s ping %.0f loss %.2f corrections %d / %d, over 35 degrees %.1f%% of the time%n", pull, id, link[0], link[1],
                            d.corrections, rig.server.corrected, 100 * share);
                    if (d.corrections != 0 || rig.server.corrected != 0) bad.add(pull + " " + id + " ping " + link[0] + ": corrected");
                    if (pull == Pull.FULL && sideways == 0) bad.add(id + " ping " + link[0] + ": never slid 35 degrees, or this shows nothing");
                }
            }
        } finally {
            Bench.exact = null;
        }
        assertTrue(bad.isEmpty(), bad.toString());
    }
}
