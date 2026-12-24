package fun.cuzzilla.smp.cars.net;

import static org.junit.jupiter.api.Assertions.assertTrue;

import fun.cuzzilla.smp.cars.physics.CarSpec;
import fun.cuzzilla.smp.cars.physics.CarState;
import org.junit.jupiter.api.Test;

/**
 * Every state the simulation produces is one it accepts (CarState.sane): the server hands its states to drivers, and a
 * client that is handed one its own simulation refuses leaves the seat (CarServer.unsound counts them, it must stay 0).
 *
 * Found by the real-server tests, 2026-12-22: the limited-slip coupling of an axle was applied as a plain torque,
 * lsd × the difference of the two wheels' spins. Where lsd × step / wheel inertia is over 1 (the test geometry's quad:
 * 158 N·m·s on wheels of 0.38 kg·m², 3.46; a pack car's lsd grows with its mass, its wheels' inertia with their
 * radius) the difference changes sign and grows every step: −203 / 91 rad/s, then 92 / −902, then −2245 / 82, the
 * bound of 600 catching it at the start of every step and the step throwing it out again. The coupling now never
 * does more in a step than bring the two wheels to one speed.
 */
class StiffDifferentialTest {
    private static CarSpec stiff(double times) {
        CarSpec sp = CarSpec.decode(Bench.sedan().encode());
        for (CarSpec.Axle a : sp.axles) {
            a.lsd = times * sp.wheels[a.left].inertia * Net.STEP_HZ;
        }
        return sp;
    }

    @Test void aDifferentialStifferThanItsWheelsAreHeavyNeverThrowsAWheelPastWhatACarCanDo() {
        for (double times : new double[] {0.3, 0.7, 1.5, 3.5, 20}) {
            CarSpec sp = stiff(times);
            Bench.World world = new Bench.World();
            PhysCar car = Bench.car(world, sp, 0, 0, 0);
            car.engine(true);
            double worst = 0;
            // floored in a tight circle, through the gears (the inner driven wheel spins up), then the two driven
            // wheels set against each other as a kerb or another car leaves them
            for (int step = 0; step < 20 * Net.STEP_HZ; step++) {
                if (step == 8 * Net.STEP_HZ || step == 14 * Net.STEP_HZ) {
                    CarState s = CarState.decode(car.save());
                    for (CarSpec.Axle a : sp.axles) {
                        s.spin[a.left] = -200;
                        s.spin[a.right] = 90;
                    }
                    s.clutchLocked = false;
                    car.load(s.encode());
                }
                car.step(CarInput.pack(0.8, 0, 0.3, 0));
                CarState s = CarState.decode(car.save());
                for (int i = 0; i < s.wheels; i++) {
                    worst = Math.max(worst, Math.abs(s.spin[i]));
                }
                assertTrue(s.sane(sp), "lsd × step / wheel inertia = " + times + ": the state after step " + step + " is one the simulation accepts (worst wheel " + worst + " rad/s)");
            }
            assertTrue(worst < 300, "lsd × step / wheel inertia = " + times + ": no wheel beyond what it was set to: " + worst);
        }
    }

    /** The tracked test geometry (smp/polish/src/test/resources), found upwards from the working directory or cars.root. */
    private static java.nio.file.Path testGeometry() {
        String root = System.getProperty("cars.root");
        for (java.nio.file.Path d = (root != null ? java.nio.file.Path.of(root) : java.nio.file.Path.of("")).toAbsolutePath(); d != null; d = d.getParent()) {
            java.nio.file.Path p = d.resolve("smp/polish/src/test/resources/cars-geometry-test.json");
            if (java.nio.file.Files.isRegularFile(p)) {
                return p;
            }
        }
        return null;
    }

    /** Road and ice in a checkerboard of 4 blocks: the wheels of one axle, and of one side, keep finding different grip. */
    private static fun.cuzzilla.smp.cars.physics.World patchy(Bench.World flat) {
        return new fun.cuzzilla.smp.cars.physics.World() {
            @Override public int shape(int x, int y, int z, double[] out) {
                return flat.shape(x, y, z, out);
            }

            @Override public int surface(int x, int y, int z) {
                return (Math.floorDiv(x, 4) + Math.floorDiv(z, 4) & 1) == 0 ? fun.cuzzilla.smp.cars.physics.Surfaces.ICE : fun.cuzzilla.smp.cars.physics.Surfaces.ROAD;
            }

            @Override public int fluid(int x, int y, int z) {
                return flat.fluid(x, y, z);
            }

            @Override public double fluidHeight(int x, int y, int z) {
                return flat.fluidHeight(x, y, z);
            }
        };
    }

    /**
     * Every car of the tracked test geometry and (where it is here) of the real one, abused for a minute on road and
     * ice: floored with the wheel turned, the handbrake pulled with the pedal down, the brake held into reverse. After
     * every step the state is one the simulation accepts.
     */
    @Test void everyCarsStateStaysOneTheSimulationAcceptsThroughAMinuteOfAbuse() {
        java.util.Map<String, java.util.Map<String, CarSpec>> files = new java.util.LinkedHashMap<>();
        java.nio.file.Path test = testGeometry(), real = RealPack.file();
        assertTrue(test != null, "the tracked test geometry is found");
        files.put("test geometry", RealPack.all(test));
        if (real != null) {
            files.put("real geometry", RealPack.all(real));
        }
        int cars = 0;
        for (java.util.Map.Entry<String, java.util.Map<String, CarSpec>> f : files.entrySet()) {
            for (java.util.Map.Entry<String, CarSpec> e : f.getValue().entrySet()) {
                CarSpec sp = e.getValue();
                Bench.World flat = new Bench.World();
                PhysCar car = Bench.car(flat, sp, 0, 0, 0);
                car.world(patchy(flat));
                car.engine(true);
                double worst = 0;
                for (int step = 0; step < 60 * Net.STEP_HZ; step++) {
                    double t = step / (double) Net.STEP_HZ, in6 = t % 6;
                    double steer = (int) (t / 6) % 2 == 0 ? 0.5 : -0.5;
                    int in = t >= 42 && t < 48 ? CarInput.pack(0, 1, steer, 0)                 // braked to a stop, then reverse
                            : in6 < 4 ? CarInput.pack(1, 0, steer, 0)
                            : in6 < 5 ? CarInput.pack(1, 0, steer, CarInput.HANDBRAKE) : CarInput.pack(0, 0, 0, CarInput.HANDBRAKE);
                    car.step(in);
                    CarState s = CarState.decode(car.save());
                    for (int i = 0; i < s.wheels; i++) {
                        worst = Math.max(worst, Math.abs(s.spin[i]));
                    }
                    assertTrue(s.sane(sp), f.getKey() + ", " + e.getKey() + ": the state after step " + step + " (" + t + " s) is one the simulation accepts; worst wheel " + worst + " rad/s");
                }
                cars++;
            }
        }
        assertTrue(cars >= 5, "cars abused: " + cars);
    }
}
