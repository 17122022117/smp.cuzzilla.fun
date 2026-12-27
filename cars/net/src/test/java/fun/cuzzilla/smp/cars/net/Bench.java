package fun.cuzzilla.smp.cars.net;

import fun.cuzzilla.smp.cars.physics.CarModifiers;
import fun.cuzzilla.smp.cars.physics.CarState;
import fun.cuzzilla.smp.cars.physics.Shapes;
import fun.cuzzilla.smp.cars.physics.Surfaces;
import fun.cuzzilla.smp.cars.physics.Vec3;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The netcode tests' car and world: the REAL physics core (cars/physics, the tier-2 sedan) behind {@link PhysCar}, on a
 * flat road with walls and block shapes. Each side of the simulated network holds its own copy of the world, so the
 * tests can make them disagree (a block the client has not heard of yet).
 */
final class Bench {
    private Bench() {
    }

    /** The car every rig spawns: the tier-2 sedan unless a test names one of the launch cars ({@code Cars.spec}). */
    static String model;
    /** Or this very spec (a test's own car, e.g. the racing server's): goes before {@link #model}. */
    static fun.cuzzilla.smp.cars.physics.CarSpec exact;

    static fun.cuzzilla.smp.cars.physics.CarSpec sedan() {
        if (exact != null) {
            return fun.cuzzilla.smp.cars.physics.CarSpec.decode(exact.encode());
        }
        if (model == null && RealPack.MODEL != null) {       // -Dcars.model: every rig spawns that real car
            fun.cuzzilla.smp.cars.physics.CarSpec real = RealPack.spec(RealPack.MODEL);
            org.junit.jupiter.api.Assumptions.assumeTrue(real != null, "no private geometry for " + RealPack.MODEL + ": skipped");
            return real;
        }
        return model == null ? fun.cuzzilla.smp.cars.physics.CarSpec.tier(2) : fun.cuzzilla.smp.cars.physics.Cars.spec(model);
    }

    static byte[] spec() {
        return sedan().encode();
    }

    /** For the constants below: the car, or the tier-2 sedan where the asked-for real car is not here (those tests skip). */
    private static fun.cuzzilla.smp.cars.physics.CarSpec sized() {
        try {
            return sedan();
        } catch (org.opentest4j.TestAbortedException e) {
            return fun.cuzzilla.smp.cars.physics.CarSpec.tier(2);
        }
    }

    static final double TOP = sized().topSpeed;
    /** Centre of mass to the front bumper. */
    static final double NOSE = PhysCar.netSpec(sized()).hz + PhysCar.netSpec(sized()).cz;
    /** Centre of mass to the rear bumper (a real car's centre of mass is not in the middle). */
    static final double TAIL = PhysCar.netSpec(sized()).hz - PhysCar.netSpec(sized()).cz;

    static final class World implements fun.cuzzilla.smp.cars.physics.World {
        /** Walls three blocks high: {minX, minZ, maxX, maxZ} in whole blocks (max exclusive). */
        final List<int[]> walls = new ArrayList<>();
        final Map<Long, double[]> cells = new HashMap<>();
        /** Cells further than this from the origin (|x| or |z|) are not loaded. */
        int loaded = Integer.MAX_VALUE;

        World wall(double x0, double z0, double x1, double z1) {
            walls.add(new int[] {(int) Math.floor(x0), (int) Math.floor(z0), (int) Math.ceil(x1), (int) Math.ceil(z1)});
            return this;
        }

        private static long key(int x, int y, int z) {
            return ((long) x & 0x3FFFFFF) << 38 | ((long) z & 0x3FFFFFF) << 12 | ((long) y & 0xFFF);
        }

        World set(int x, int y, int z, double[] shape) {
            cells.put(key(x, y, z), shape);
            return this;
        }

        World copy() {
            World w = new World();
            w.walls.addAll(walls);
            w.cells.putAll(cells);
            w.loaded = loaded;
            return w;
        }

        @Override
        public int shape(int x, int y, int z, double[] out) {
            if (Math.abs(x) > loaded || Math.abs(z) > loaded) {
                return UNKNOWN;
            }
            double[] s = Shapes.EMPTY;
            if (y < 0) {
                s = Shapes.FULL;
            } else if (y < 3) {
                for (int i = 0; i < walls.size(); i++) {
                    int[] w = walls.get(i);
                    if (x >= w[0] && x < w[2] && z >= w[1] && z < w[3]) {
                        s = Shapes.FULL;
                        break;
                    }
                }
            }
            if (s == Shapes.EMPTY && !cells.isEmpty()) {
                double[] c = cells.get(key(x, y, z));
                if (c != null) {
                    s = c;
                }
            }
            System.arraycopy(s, 0, out, 0, s.length);
            return s.length / 6;
        }

        @Override
        public int surface(int x, int y, int z) {
            return Surfaces.ROAD;
        }

        @Override
        public int fluid(int x, int y, int z) {
            return FLUID_NONE;
        }

        @Override
        public double fluidHeight(int x, int y, int z) {
            return 0;
        }
    }

    /** A parked car (engine off) with its model origin on the road at x, z, turned yaw radians from +z towards +x. */
    static PhysCar car(World w, fun.cuzzilla.smp.cars.physics.CarSpec spec, double x, double z, double yaw) {
        // (x, z) is where the centre of mass stands: every script measures from there (bumper = centre + NOSE). A real
        // car's model origin is elsewhere (the thunderclap's is 1.36 blocks behind its centre of mass).
        fun.cuzzilla.smp.cars.physics.Quat q = fun.cuzzilla.smp.cars.physics.Quat.fromYawDegrees(-Math.toDegrees(yaw));
        Vec3 off = q.rotate(spec.comOffset());
        CarState s = CarState.spawn(spec, new Vec3(x - off.x, 0, z - off.z), -Math.toDegrees(yaw), spec.fuelCapacity);
        s.running = false;
        return new PhysCar(new fun.cuzzilla.smp.cars.physics.CarSim(spec, Surfaces.standard()), w, s);
    }

    static PhysCar car(World w, double x, double z, double yaw) {
        return car(w, sedan(), x, z, yaw);
    }

    /** A client's simulation of a car it was handed (its own world, its own spec: a cheat may have changed it). */
    static PhysCar client(World w, fun.cuzzilla.smp.cars.physics.CarSpec spec, byte[] exact) {
        return new PhysCar(new fun.cuzzilla.smp.cars.physics.CarSim(spec, Surfaces.standard()), w, CarState.decode(exact));
    }

    static CarView view(PhysCar c) {
        CarView v = new CarView();
        c.view(v);
        return v;
    }

    /** The car's server-owned values with the tank run dry. */
    static byte[] emptyTank(PhysCar c) {
        CarModifiers m = CarModifiers.of(c.state());
        m.fuel = 0;
        return PhysCar.modsBlob(m, true, 0);
    }
}
