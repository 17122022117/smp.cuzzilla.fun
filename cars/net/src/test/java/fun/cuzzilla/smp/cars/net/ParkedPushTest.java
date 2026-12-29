package fun.cuzzilla.smp.cars.net;

import static org.junit.jupiter.api.Assertions.assertTrue;


import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/**
 * Pushing an empty, parked car with no network at all (docs/CARS-PLAN.md § Physics, "Brakes and parking"; § Netcode,
 * "Pushing a car nobody drives"): the scene of {@code NetSimCarsTest.push}, a pusher on a fixed pedal for 10 s behind
 * its parked twin, over a gap 0 to 5 cm wider and the pedal 24 steps early to 24 late. The distance the parked car goes
 * must be continuous in those inputs: the most over the sample no more than twice the least + 1 block ("tight").
 */
class ParkedPushTest {
    static final String[] PACK = {"cagouille", "crocodile", "diplomat", "diplomat_estate", "highwayman", "hippo", "longhauler",
            "prospector", "quad", "thunderclap", "vandal"};

    /** How far a parked twin is pushed: {least, most} over 21 gaps × 17 pedal starts (NetSimCarsTest.pushAloneRange's sample). */
    static double[] range(fun.cuzzilla.smp.cars.physics.CarSpec spec, double pedal, double gap0, int gaps, int starts) {
        CarSpec s = PhysCar.netSpec(spec);
        double bodies = 2 * s.hz;
        double lo = Double.MAX_VALUE, hi = -Double.MAX_VALUE;
        CarView vb = new CarView();
        for (int gi = 0; gi < gaps; gi++) {
            double gap = gap0 + gi * (0.05 / Math.max(1, gaps - 1));
            for (int k = 0; k < starts; k++) {
                int start = Net.STEP_HZ - 24 + (starts == 1 ? 24 : k * 48 / (starts - 1));
                Bench.World w = new Bench.World();
                PhysCar a = Bench.car(w, spec, 0, 0, 0), b = Bench.car(w, spec, 0, bodies + gap, 0);
                a.engine(true);
                b.engine(false);
                b.view(vb);
                double z0 = vb.pz;
                Push push = new Push();
                for (int i = 1; i <= 14 * Net.STEP_HZ; i++) {
                    int ia = i > start && i <= start + 10 * Net.STEP_HZ ? CarInput.pack(pedal, 0, 0, 0) : 0;
                    push.step(new CarSim[] {a, b}, new CarSpec[] {s, s}, new int[] {ia, 0}, 2, ia);
                }
                b.view(vb);
                lo = Math.min(lo, vb.pz - z0);
                hi = Math.max(hi, vb.pz - z0);
            }
        }
        return new double[] {lo, hi};
    }

    static boolean tight(double[] r) {
        return r[1] <= 2 * r[0] + 1;
    }

    /** The two rows the netcode sweep found loose (thunderclap and cagouille, 60 % leaning on the parked twin). */
    @Test void aMarginalPushOnAParkedTwinIsContinuousInGapAndTiming() {
        Assumptions.assumeTrue(RealPack.present(), "no private geometry: skipped");
        List<String> loose = new ArrayList<>();
        for (String id : new String[] {"thunderclap", "cagouille"}) {
            double[] r = range(RealPack.spec(id), 0.6, 0.1, 21, 17);
            System.out.printf("PARKEDPUSH %s 60%% leaning: %.3f to %.3f blocks%n", id, r[0], r[1]);
            if (!tight(r)) {
                loose.add(id + " " + r[0] + " to " + r[1]);
            }
        }
        assertTrue(loose.isEmpty(), "a push near the coast brake is knife-edge: " + loose);
    }

    /**
     * One pedal, one speed: a quad leaning on its parked twin at 60 % settles at the same speed whether or not its
     * pedal dipped on the way (the rig saw 1.51 or 1.75 m/s by a dip at 2.5 s; with no network, 1.15-1.43 against
     * 1.75: the coast brake locked the parked car's free front wheels into a slide that came and went).
     */
    @Test void aPushSettlesAtOneSpeedWhateverItsPedalDidOnTheWay() {
        Assumptions.assumeTrue(RealPack.present(), "no private geometry: skipped");
        fun.cuzzilla.smp.cars.physics.CarSpec spec = RealPack.spec("quad");
        double lo = Double.MAX_VALUE, hi = 0;
        for (int dip : new int[] {0, 6, 12, 24, 36, 72}) {
            double v = settled(spec, 0.6, dip);
            System.out.printf("PARKEDPUSH quad 60%% dip %d steps: %.4f m/s%n", dip, v);
            lo = Math.min(lo, v);
            hi = Math.max(hi, v);
        }
        assertTrue(lo > 0.1 && hi <= 1.02 * lo, "the speed a pedal holds depends on its history: " + lo + " to " + hi);
    }

    /**
     * The pusher's mean speed 38 to 39.9 s, once steady (NetSimCarsTest.push's scene, 60 % from 1 s, held on), the pedal
     * off for dip steps from 2.5 s. (With parkGrip 0.71 the pair is still gaining speed at 10 s: 9-10.9 s measured
     * how soon it got there, not where it settles; so did 20 s once the cars accelerated calmly: 2.43-2.73 at 15 s, 3.208
     * from 40 s on whatever the pedal did.) What is left, 1.7 %, is the driven tyres' slip at the rev limiter.
     */
    static double settled(fun.cuzzilla.smp.cars.physics.CarSpec spec, double pedal, int dip) {
        CarSpec s = PhysCar.netSpec(spec);
        Bench.World w = new Bench.World();
        PhysCar a = Bench.car(w, spec, 0, 0, 0), b = Bench.car(w, spec, 0, 2 * s.hz + 0.1, 0);
        a.engine(true);
        b.engine(false);
        Push push = new Push();
        int from = (int) (2.5 * Net.STEP_HZ);
        double sum = 0;
        int count = 0;
        for (int i = 1; i <= 40 * Net.STEP_HZ; i++) {
            boolean on = i > Net.STEP_HZ && !(i > from && i <= from + dip);
            int ia = on ? CarInput.pack(pedal, 0, 0, 0) : 0;
            push.step(new CarSim[] {a, b}, new CarSpec[] {s, s}, new int[] {ia, 0}, 2, ia);
            if (i >= 38 * Net.STEP_HZ) {
                sum += a.state().vz;
                count++;
            }
        }
        return sum / count;
    }

    /**
     * An empty car (engine off) left rolling coasts to a stop at the same pace whatever the car (coastBrake is a share
     * of the weight: 3.1 m/s² ± 10 % with rolling and air), then parks and sleeps.
     */
    @Test void anEmptyCarCoastsToAStopAtThreeMetresPerSecondSquaredAndParks() {
        Assumptions.assumeTrue(RealPack.present(), "no private geometry: skipped");
        List<String> off = new ArrayList<>();
        List<String> cars = new ArrayList<>(List.of(PACK));
        cars.add(0, "sedan");
        for (String id : cars) {
            fun.cuzzilla.smp.cars.physics.CarSpec spec = id.equals("sedan") ? fun.cuzzilla.smp.cars.physics.CarSpec.tier(2) : RealPack.spec(id);
            for (double v0 : new double[] {5, 10}) {
                Bench.World w = new Bench.World();
                PhysCar c = Bench.car(w, spec, 0, 0, 0);
                c.engine(false);
                for (int i = 0; i < 240; i++) {
                    c.step(0);
                }
                fun.cuzzilla.smp.cars.physics.CarState st = c.state();
                st.wake();
                st.parked = false;
                st.vz = v0;
                for (int k = 0; k < st.spin.length; k++) {
                    st.spin[k] = v0 / spec.wheels[k].radius;
                }
                double z0 = st.pz;
                for (int i = 0; i < 20 * Net.STEP_HZ && !st.asleep; i++) {
                    c.step(0);
                }
                double decel = v0 * v0 / 2 / (st.pz - z0);
                System.out.printf("COAST %s from %.0f: %.2f m/s², %.2f blocks, parked %b asleep %b%n", id, v0, decel, st.pz - z0, st.parked, st.asleep);
                if (decel < 0.9 * 3.1 || decel > 1.1 * 3.1 || !st.parked || !st.asleep) {
                    off.add(String.format("%s from %.0f: %.2f m/s² (parked %b, asleep %b)", id, v0, decel, st.parked, st.asleep));
                }
            }
        }
        assertTrue(off.isEmpty(), "coasting: " + off);
    }

    /**
     * A car with passengers and nobody at the wheel is a car nobody drives (CarNet: a passenger getting in only wakes
     * the car; only the driver's seat calls setDriver, the one place a sim is told someone is aboard): the server brings
     * it to rest as it does an empty car, step for step the same with or without riders, and its sim stays empty.
     */
    @Test void aCarWithOnlyPassengersAboardIsDriverless() {
        double[] empty = rollOut(false), riders = rollOut(true);
        System.out.printf("PASSENGERS rolled %.4f blocks empty, %.4f with riders; driver %d, occupied %b%n", empty[0], riders[0],
                (long) riders[1], riders[2] > 0);
        assertTrue(riders[1] == 0 && riders[2] == 0, "riders made it a driven car: driver " + riders[1] + ", occupied " + riders[2]);
        assertTrue(empty[0] > 1 && Math.abs(riders[0] - empty[0]) < 1e-3,   // (a wake re-steps a car at rest: µm of settling)
                "riders changed how it came to rest: " + riders[0] + " against " + empty[0]);
    }

    /** A car nobody drives set rolling at 8 m/s; passengers get in every half second from 0.3 s: {distance, driver, occupied}. */
    private static double[] rollOut(boolean passengers) {
        Rig rig = new Rig(7, new Bench.World());
        rig.car(1, 0, 0, 0);
        rig.net.at(0.2, () -> {
            CarView v = new CarView();
            v.set(rig.server.car(1).now);
            v.vz = 8;
            rig.server.nudge(1, v, rig.ms());
        });
        if (passengers) {
            for (double t = 0.3; t < 10; t += 0.5) {             // (rolling, at rest, asleep)
                rig.net.at(t, () -> rig.server.wake(1, rig.ms()));
            }
        }
        rig.net.run(10);
        fun.cuzzilla.smp.cars.physics.CarState st = rig.sims.get(1).state();
        return new double[] {st.pz, rig.server.car(1).driver, st.occupied ? 1 : 0};
    }
}
