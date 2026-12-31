package fun.cuzzilla.smp.cars.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fun.cuzzilla.smp.cars.physics.CarModifiers;
import fun.cuzzilla.smp.cars.physics.CarSpec;
import fun.cuzzilla.smp.cars.physics.CarState;
import fun.cuzzilla.smp.cars.physics.Cars;
import fun.cuzzilla.smp.cars.physics.Surfaces;
import fun.cuzzilla.smp.cars.physics.Vec3;
import fun.cuzzilla.smp.polish.core.race.DriftSpec;
import fun.cuzzilla.smp.polish.core.race.RaceSpec;
import fun.cuzzilla.smp.polish.core.race.Slipstream;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;

/** The slipstream through the netcode as RaceGame does it: the server works it out from its poses, nobody is corrected for it. */
class NetSimSlipstreamTest {
    /**
     * The follower drives in the next lane and the wake is laid over it: this test is about the values that change under
     * way. Nose to tail on a line of 250 ms with loss a driver's client can touch a car the server has elsewhere, and that
     * is corrected with or without a slipstream (docs/DECISIONS.md § The slipstream).
     */
    private static final double LANE = 12;

    private static byte[] values(Rig rig, int car, int level) {
        CarModifiers m = CarModifiers.of(((PhysCar) rig.server.car(car).sim).state());
        m.topSpeedScale = Slipstream.Tow.SHIPPED.topSpeed(level);
        m.powerScale = Slipstream.Tow.SHIPPED.power(level);
        return PhysCar.modsBlob(m, false, 0);
    }

    /** Level changes sent, the highest level, the follower's top speed, and the corrections. {@code cheat}: its client claims a tow. */
    private record Run(int changes, int most, double fastest, int corrected) { }

    private static Run follow(String id, double ping, double loss, long seed, boolean wake, boolean cheat) {
        return follow(id, ping, loss, seed, wake, cheat, false);
    }

    /** {@code hand}: from 20 s on, in the last gear, the follower changes gear itself, so the limiter is the one that cuts the fuel. */
    private static Run follow(String id, double ping, double loss, long seed, boolean wake, boolean cheat, boolean hand) {
        CarSpec model = RealPack.spec(id);
        Bench.exact = RaceSpec.of(model == null ? Cars.spec(id) : model);
        try {
            Rig rig = new Rig(seed, new Bench.World());
            Rig.Client lead = rig.client(1, 60, 0.3, 0.01), me = rig.client(2, ping, 0.3, loss);
            for (NetSim.Link l : new NetSim.Link[] {lead.up, lead.down, me.up, me.down}) l.tcp = true;
            lead.script = t -> t < 3 ? 0 : CarInput.pack(1, 0, 0, 0);
            // looks out of the wake for 3 s of every 9 and lifts 3 blocks behind the car ahead until it is 8 back: by what it sees, since one
            // that lifted by the clock fell out of the wake for good on a bad line, and then this showed nothing. It is back on the throttle in
            // time to be 8 back (0.7 s ahead by how fast the gap opens), as a driver is: waiting for the 8 themselves it fell out for good too
            boolean[] lifts = new boolean[1];
            double[] gap = {10, 0};                                // blocks, and how fast it opens
            me.script = t -> {
                if (gap[0] < 3) lifts[0] = true;
                if (gap[0] + gap[1] * 0.7 > 8) lifts[0] = false;
                int flags = hand && t > 20 ? CarInput.MANUAL : 0;
                return CarInput.pack(t < 3.1 || lifts[0] ? 0 : 1, 0, 0, flags);
            };
            rig.car(1, 0, 16, 0);
            rig.car(2, LANE, 0, 0);
            lead.start();
            me.start();
            rig.net.at(0.6, () -> {
                for (int i = 1; i <= 2; i++) {
                    rig.server.watch(1, i);
                    rig.server.watch(2, i);
                    rig.server.setDriver(i, i, rig.ms());
                }
            });
            Slipstream s = new Slipstream(Slipstream.Tow.SHIPPED);
            int[] told = new int[4];
            for (double at = 1; at < 40; at += 0.05) {
                double aside = at > 10 && at % 9 < 3 ? 5 : 0.6;
                rig.net.at(at, () -> {
                    CarView a = rig.server.car(1).now, b = rig.server.car(2).now;
                    s.tick(List.of(new Slipstream.Car("1", a.px, a.py, a.pz, a.vx, a.vz, 3), new Slipstream.Car("2", b.px - LANE + aside, b.py, b.pz, b.vx, b.vz, 3)), 0.05, (x, y) -> wake);
                    int level = s.level("2");
                    gap[0] = a.pz - b.pz - 6;
                    gap[1] = a.vz - b.vz;
                    if (level != told[0]) {
                        told[0] = level;
                        told[1]++;
                        told[2] = Math.max(told[2], level);
                        rig.server.setMods(2, values(rig, 2, level), rig.ms());
                    }
                });
            }
            if (cheat) rig.net.at(8, () -> me.pred.mods(200, me.pred.state().seq, values(rig, 2, Slipstream.LEVELS)));
            rig.net.run(40);
            double fastest = 0;
            for (Rig.Frame f : me.body) fastest = Math.max(fastest, Math.hypot(f.vx, f.vz));
            return new Run(told[1], told[2], fastest, rig.server.corrected);
        } finally {
            Bench.exact = null;
        }
    }

    @Test
    void theTowComesAndGoesWithoutACorrection() {
        for (String id : new String[] {"thunderclap", "diplomat", "quad"}) {
            double alone = follow(id, 20, 0, 1, false, false).fastest;
            for (double[] link : new double[][] {{20, 0}, {120, 0.02}, {250, 0.05}}) {
                for (long seed = 1; seed <= 3; seed++) {
                    Run r = follow(id, link[0], link[1], seed, true, false);
                    System.out.printf(Locale.ROOT, "  %-12s ping %.0f loss %.2f: %d changes, up to level %d, %.1f b/s (alone %.1f), %d corrections%n", id, link[0], link[1],
                            r.changes, r.most, r.fastest, alone, r.corrected);
                    assertEquals(0, r.corrected, id + " ping " + link[0]);
                    assertTrue(r.most == Slipstream.LEVELS && r.changes >= 12, "it came and went, or this shows nothing: " + r);
                    assertTrue(r.fastest > alone * 1.04, "faster in the wake: " + r + " alone " + alone);
                }
            }
        }
    }

    /**
     * By hand the limiter cuts the fuel, and in the tow it moves with it (CarSim.limitRpm): the client and the server must do that at the
     * same step, or every change of the tow is a correction. In a race car the last gear is the one the automatic is in by then.
     */
    @Test
    void byHandTheLimiterMovesWithTheTowOnBothSides() {
        for (String id : new String[] {"thunderclap", "diplomat", "quad"}) {
            double alone = follow(id, 20, 0, 1, false, false).fastest;
            for (double[] link : new double[][] {{20, 0}, {120, 0.02}, {250, 0.05}}) for (long seed = 1; seed <= 3; seed++) {
                Run r = follow(id, link[0], link[1], seed, true, false, true);
                System.out.printf(Locale.ROOT, "  by hand %-12s ping %.0f: %d changes, %.1f b/s (alone %.1f), %d corrections%n", id, link[0], r.changes, r.fastest, alone, r.corrected);
                assertEquals(0, r.corrected, id + " ping " + link[0]);
                assertTrue(r.most == Slipstream.LEVELS && r.changes >= 12 && r.fastest > alone * 1.04, id + ": " + r + " alone " + alone);
            }
        }
    }

    /** A client that gives itself the tow is corrected, and keeps none of it. */
    @Test
    void aClaimedTowIsCorrected() {
        Run honest = follow("thunderclap", 60, 0, 7, false, false), cheat = follow("thunderclap", 60, 0, 7, false, true);
        System.out.println("  honest " + honest + ", claims a tow " + cheat);
        assertEquals(0, honest.corrected);
        assertTrue(cheat.corrected > 0, "the claim is corrected");
    }

    /**
     * Where the server has a car after 20 s flat out (blocks, and the car step that is: a car under correction is run on by the server and
     * so is some steps further than one whose reports are on their way); {@code claims}: its client gives itself this level again and again.
     */
    private static double[] alone(CarSpec spec, int claims) {
        Bench.exact = spec;
        try {
            Rig rig = new Rig(3, new Bench.World());
            Rig.Client me = rig.client(1, 60, 0.3, 0);
            me.up.tcp = me.down.tcp = true;
            me.script = t -> t < 2 ? 0 : CarInput.pack(1, 0, 0, 0);
            rig.car(1, 0, 0, 0);
            me.start();
            rig.net.at(0.6, () -> {
                rig.server.watch(1, 1);
                rig.server.setDriver(1, 1, rig.ms());
            });
            if (claims > 0) for (double at = 3; at < 22; at += 0.1) rig.net.at(at, () -> {
                if (me.pred != null) me.pred.mods(200, me.pred.state().seq, values(rig, 1, claims));
            });
            rig.net.run(22);
            CarState held = ((PhysCar) rig.server.car(1).sim).state();
            return new double[] {rig.server.car(1).now.pz, held.topSpeedScale, held.powerScale, rig.server.corrected, rig.server.car(1).now.seq, rig.server.car(1).now.vz};
        } finally {
            Bench.exact = null;
        }
    }

    /**
     * The tow travels in two values every car has always had and only the server writes, so there is nothing new to claim: on a
     * race car outside a race (time trial, proving ground) and on the smp's cars alike, whoever claims it is corrected and gets no further.
     */
    @Test
    void whoeverClaimsATowAgainAndAgainGetsNoFurther() {
        for (String id : new String[] {"thunderclap", "quad"}) {
            CarSpec model = RealPack.spec(id) == null ? Cars.spec(id) : RealPack.spec(id);
            for (CarSpec spec : new CarSpec[] {model, RaceSpec.of(model), DriftSpec.of(model)}) {
                double[] honest = alone(spec, 0), cheat = alone(spec, Slipstream.LEVELS);
                double further = cheat[0] - honest[0] - (cheat[4] - honest[4]) * Net.STEP * honest[5];       // at the same car step
                System.out.printf(Locale.ROOT, "  %s %s: honest %.1f blocks at step %.0f, claiming %.1f at step %.0f: %+.2f at the same step, %.0f corrections%n", id,
                        spec == model ? "smp" : spec.drift != null ? "drift" : "race", honest[0], honest[4], cheat[0], cheat[4], further, cheat[3]);
                assertEquals(0, honest[3], id);
                assertTrue(cheat[3] > 0, id + ": the claim is corrected");
                assertTrue(further <= 0.1, id + ": got further by " + further);
                assertEquals(1, cheat[1], 0, "the server's own top speed");
                assertEquals(1, cheat[2], 0, "... and power");
            }
        }
    }

    /** Where the server takes a driver's motion as it is (a touch), the crafted values in it are thrown away; its own tow stays. */
    @Test
    void aCraftedStateNeverCarriesItsOwnTow() {
        for (String id : Cars.IDS) {
            CarSpec model = RealPack.spec(id) == null ? Cars.spec(id) : RealPack.spec(id);
            for (CarSpec spec : new CarSpec[] {model, RaceSpec.of(model), DriftSpec.of(model)}) {
                for (int level : new int[] {0, 3}) {
                    CarState s = CarState.spawn(spec, new Vec3(0, 0, 0), 0, spec.fuelCapacity);
                    s.topSpeedScale = Slipstream.Tow.SHIPPED.topSpeed(level);
                    s.powerScale = Slipstream.Tow.SHIPPED.power(level);
                    PhysCar mine = new PhysCar(new fun.cuzzilla.smp.cars.physics.CarSim(spec, Surfaces.standard()), new Bench.World(), s);
                    for (double claim : new double[] {1.08, 4, 0}) {
                        CarState crafted = mine.state().copy();
                        crafted.topSpeedScale = crafted.powerScale = claim;
                        mine.loadMotion(crafted.encode());
                        assertEquals(Slipstream.Tow.SHIPPED.topSpeed(level), mine.state().topSpeedScale, 0, id);
                        assertEquals(Slipstream.Tow.SHIPPED.power(level), mine.state().powerScale, 0, id);
                    }
                    for (double claim : new double[] {-1, 5, Double.NaN, Double.POSITIVE_INFINITY}) {
                        CarState crafted = mine.state().copy();
                        crafted.topSpeedScale = claim;
                        byte[] bytes = crafted.encode();
                        assertThrows(IllegalArgumentException.class, () -> mine.loadMotion(bytes), id + " " + claim);
                    }
                }
            }
        }
    }
}
