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
}
