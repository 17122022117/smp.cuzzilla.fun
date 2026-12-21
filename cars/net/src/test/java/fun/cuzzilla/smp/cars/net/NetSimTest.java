package fun.cuzzilla.smp.cars.net;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Driver + server + watcher on a simulated network (docs/CARS-PLAN.md § Netcode, "Measured"). Every number asserted here
 * is also written to build/reports/cars-netsim.md, the table the plan quotes.
 */
class NetSimTest {
    private static final List<String> OUT = new ArrayList<>();

    private static void out(String line) {
        synchronized (OUT) {
            OUT.add(line);
        }
    }

    private static String f(String fmt, Object... a) {
        return String.format(Locale.ROOT, fmt, a);
    }

    @AfterAll static void write() throws IOException {
        Path p = Path.of("build/reports/cars-netsim.md");
        Files.createDirectories(p.getParent());
        Files.write(p, OUT);
    }

    /** A drive with everything in it: launch, slalom, a full stop, a handbrake turn, flat out into a wall. */
    static int drive(double t) {
        if (t < 1) {
            return 0;
        }
        if (t < 9) {
            return CarInput.pack(1, 0, t > 3 ? 0.8 * Math.sin(2 * Math.PI * (t - 3) / 3) : 0, 0);
        }
        if (t < 10.5) {
            return CarInput.pack(0, 1, 0, 0);
        }
        if (t < 12) {
            return CarInput.pack(1, 0, 0.6, 0);
        }
        if (t < 12.5) {
            return CarInput.pack(0.3, 0, 0.9, CarInput.HANDBRAKE);
        }
        if (t < 23) {
            return CarInput.pack(1, 0, 0, CarInput.LIGHTS);
        }
        return 0;
    }

    static ToyCar.World arena() {
        return new ToyCar.World().wall(-145, -145, -140, 145).wall(140, -145, 145, 145).wall(-145, -145, 145, -140).wall(-145, 140, 145, 145);
    }

    static final class Cond {
        String name;
        double rtt = 60, jitter = 0.3, loss;
        double driverFps = 60, watcherFps = 60;
        double outageEvery, outageLen;
        boolean datagram, ticksOnly;
        double driverHitch = -1, watcherHitch = -1, serverStall = -1;

        Cond(String name) {
            this.name = name;
        }
    }

    static final class Result {
        Rig rig;
        Rig.Client driver, watcher;
        Rig.Report whole, braking, wall;
        double wallAt, pastWall;
    }

    static Result honest(Cond c, long seed) {
        Rig rig = new Rig(seed, arena());
        rig.onTicksOnly = c.ticksOnly;
        if (c.serverStall >= 0) {
            rig.stallAt = c.serverStall;
            rig.stallLen = 0.2;
        }
        Rig.Client d = rig.client(1, c.rtt, c.jitter, c.loss), w = rig.client(2, c.rtt, c.jitter, c.loss);
        for (NetSim.Link l : new NetSim.Link[] {d.up, d.down, w.up, w.down}) {
            l.tcp = !c.datagram;
            l.outageEvery = c.outageEvery;
            l.outageLen = c.outageLen;
            l.outageAt = 4.3;
        }
        d.fps = c.driverFps;
        w.fps = c.watcherFps;
        d.hitchAt = c.driverHitch;
        d.hitchLen = 0.5;
        w.hitchAt = c.watcherHitch;
        w.hitchLen = 0.5;
        d.script = NetSimTest::drive;
        rig.car(1, 0, 0, 0);
        d.start();
        w.start();
        rig.net.at(0.6, () -> {
            rig.server.watch(1, 1);
            rig.server.watch(2, 1);
            rig.server.setDriver(1, 1, rig.ms());
        });
        rig.net.run(25);
        Result r = new Result();
        r.rig = rig;
        r.driver = d;
        r.watcher = w;
        List<Rig.Frame> truth = d.body, seen = w.drawn.get(1);
        double dt = 1 / c.watcherFps;
        r.whole = Rig.compare(seen, truth, 1.5, 24.5, dt);
        r.braking = Rig.compare(seen, truth, 8.8, 11, dt);
        // the wall: the first frame after 13 s where the true speed collapses
        for (int i = 1; i < truth.size(); i++) {
            Rig.Frame a = truth.get(i - 1), b = truth.get(i);
            if (b.t > 13 && Math.hypot(a.vx, a.vz) - Math.hypot(b.vx, b.vz) > 8) {
                r.wallAt = b.t;
                break;
            }
        }
        r.wall = Rig.compare(seen, truth, r.wallAt - 0.3, r.wallAt + 1.2, dt);
        for (Rig.Frame x : seen) {
            r.pastWall = Math.max(r.pastWall, Math.max(Math.abs(x.x), Math.abs(x.z)) - (140 - ToyCar.RADIUS));
        }
        return r;
    }

    private static List<Cond> grid() {
        List<Cond> g = new ArrayList<>();
        for (double rtt : new double[] {20, 60, 120, 250}) {
            for (double loss : new double[] {0, 0.02, 0.05}) {
                Cond c = new Cond(f("ping %.0f ms, loss %.0f %%", rtt, loss * 100));
                c.rtt = rtt;
                c.loss = loss;
                g.add(c);
            }
        }
        Cond c = new Cond("ping 120, 300 ms outages every 4 s");
        c.rtt = 120;
        c.outageEvery = 4;
        c.outageLen = 0.3;
        g.add(c);
        c = new Cond("ping 120, 5 % loss, datagrams (drops + reordering)");
        c.rtt = 120;
        c.loss = 0.05;
        c.jitter = 0.8;
        c.datagram = true;
        g.add(c);
        c = new Cond("ping 60, driver at 30 fps");
        c.driverFps = 30;
        g.add(c);
        c = new Cond("ping 60, driver at 144 fps");
        c.driverFps = 144;
        g.add(c);
        c = new Cond("ping 60, watcher at 30 fps");
        c.watcherFps = 30;
        g.add(c);
        c = new Cond("ping 60, watcher at 144 fps");
        c.watcherFps = 144;
        g.add(c);
        c = new Cond("ping 60, driver hitches 500 ms");
        c.driverHitch = 6.2;
        g.add(c);
        c = new Cond("ping 60, watcher hitches 500 ms");
        c.watcherHitch = 6.2;
        g.add(c);
        c = new Cond("ping 60, server stalls 200 ms");
        c.serverStall = 6.2;
        g.add(c);
        c = new Cond("ping 120, 2 % loss, server handles messages on ticks only");
        c.rtt = 120;
        c.loss = 0.02;
        c.ticksOnly = true;
        g.add(c);
        return g;
    }

    @Test void anHonestDriveIsNeverCorrectedAndLooksSmoothToEveryone() {
        out("### Honest drive (25 s: launch, slalom, full stop, handbrake turn, flat out into a wall)");
        out("");
        out("| condition | corrections | watcher lag ms | off the true line p95 / max (blocks) | at fixed lag: pos p95 / max (blocks) | heading p95 / max (°) | jerk ratio | frame Δv: drawn / true / excess (m/s) | backtrack (blocks) | frames guessed > 50 ms ahead | drawn past the wall (blocks) |");
        out("|---|---|---|---|---|---|---|---|---|---|---|");
        List<String> failures = new ArrayList<>();
        for (Cond c : grid()) {
            Result r = honest(c, 42);
            Rig.Report w = r.whole;
            out(f("| %s | %d | %.0f | %.3f / %.3f | %.3f / %.3f | %.2f / %.2f | %.2f | %.2f / %.2f / %.2f | %.3f | %.1f %% | %.3f |",
                    c.name, r.driver.corrections, w.lagMs, w.pathP95, w.pathMax, w.errP95, w.errMax, w.headP95, w.headMax, w.jerkRatio,
                    w.dvMax, w.dvTrueMax, w.dvExcess, w.backtrack, w.guessed * 100, r.pastWall));
            boolean rough = c.loss > 0 || c.outageEvery > 0 || c.driverHitch >= 0 || c.watcherHitch >= 0 || c.serverStall >= 0 || c.datagram;
            boolean worst = c.rtt >= 250 && c.loss >= 0.05;   // a quarter-second ping with 5 % loss: stalls of 0.4 s and more
            check(failures, c.name, "corrections", r.driver.corrections, 0);
            check(failures, c.name, "server corrections", r.rig.server.corrected, 0);
            check(failures, c.name, "lag ms", w.lagMs, c.rtt + 260);
            check(failures, c.name, "off the true line p95", w.pathP95, worst ? 0.2 : rough ? 0.1 : 0.01);
            check(failures, c.name, "off the true line max", w.pathMax, worst ? 2.5 : rough ? 1.0 : 0.1);
            check(failures, c.name, "jerk ratio", w.jerkRatio, 1.5);
            check(failures, c.name, "frame Δv excess", w.dvExcess, worst ? 6.0 : rough ? 2.5 : 0.5);
            check(failures, c.name, "backtrack", w.backtrack, rough ? 0.25 : 0.02);
            check(failures, c.name, "past the wall", r.pastWall, worst ? 2.5 : rough ? 1.0 : 0.02);
            if (!rough) {
                check(failures, c.name, "heading p95 at fixed lag", w.headP95, 2.0);
                check(failures, c.name, "frames guessed > 50 ms ahead", w.guessed, c.rtt >= 250 ? 0.1 : 0.03);
            }
        }
        out("");
        assertTrue(failures.isEmpty(), String.join("\n", failures));
    }

    private static void check(List<String> failures, String cond, String what, double got, double limit) {
        if (!(got <= limit)) {
            failures.add(f("%s: %s = %.3f > %.3f", cond, what, got, limit));
        }
    }
}
