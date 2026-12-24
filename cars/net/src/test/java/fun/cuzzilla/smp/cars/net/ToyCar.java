package fun.cuzzilla.smp.cars.net;

import java.util.ArrayList;
import java.util.List;

/**
 * A stand-in for the physics core in the netcode tests: a small deterministic car on a flat plane (engine, brakes,
 * drag, a grip limit so it slides, steering that lags, walls it bounces off). Everything it knows is in CarView, so it
 * resumes exactly from one. It is not the driving model; it only has to move like a car so the network code has
 * something real to carry.
 */
final class ToyCar implements CarSim {
    /** Walls as boxes on the plane: {minX, minZ, maxX, maxZ}. Two sims with different lists disagree about the world. */
    static final class World {
        final List<double[]> walls = new ArrayList<>();

        World wall(double x0, double z0, double x1, double z1) {
            walls.add(new double[] {x0, z0, x1, z1});
            return this;
        }

        World copy() {
            World w = new World();
            w.walls.addAll(walls);
            return w;
        }
    }

    static final double TOP = 30, RADIUS = 1.0, WHEELBASE = 2.6;
    final World world;
    /** A cheat for the security tests: engine force multiplier the server does not know about. */
    double cheatPower = 1;
    /** A cheat: this client's car never runs dry. */
    boolean cheatFuel;
    private final CarView s = new CarView();
    /** Not in the view: the exact bytes must carry them. turbo lags the throttle; fuel is the server's to decide. */
    private double turbo, fuel = 1e9, power = 1;

    ToyCar(World world) {
        this.world = world;
        s.wheels = 4;
        s.qw = 1;
    }

    /** blob: [power 0..255][fuel as 8 bytes, optional]. */
    @Override
    public void mods(byte[] blob) {
        power = blob.length == 0 ? 1 : (blob[0] & 0xff) / 255.0;
        if (blob.length >= 9) {
            long v = 0;
            for (int i = 1; i < 9; i++) {
                v = v << 8 | blob[i] & 0xff;
            }
            fuel = Double.longBitsToDouble(v);
        }
    }

    static byte[] modsBlob(double power, double fuel) {
        byte[] b = new byte[9];
        b[0] = (byte) Math.round(power * 255);
        long v = Double.doubleToRawLongBits(fuel);
        for (int i = 8; i >= 1; i--) {
            b[i] = (byte) v;
            v >>>= 8;
        }
        return b;
    }

    double fuel() {
        return fuel;
    }

    @Override
    public void engine(boolean on) {
    }

    @Override
    public void view(CarView out) {
        int seq = out.seq, input = out.input;
        out.set(s);
        out.seq = seq;
        out.input = input;
    }

    private double[] doubles() {
        return new double[] {s.px, s.pz, s.qy, s.qw, s.vx, s.vz, s.wy, s.steer, turbo, fuel, power};
    }

    @Override
    public byte[] save() {
        double[] d = doubles();
        byte[] b = new byte[d.length * 8];
        for (int i = 0; i < d.length; i++) {
            long v = Double.doubleToRawLongBits(d[i]);
            for (int k = 7; k >= 0; k--) {
                b[i * 8 + k] = (byte) v;
                v >>>= 8;
            }
        }
        return b;
    }

    private void load(byte[] b, boolean motionOnly) {
        if (b.length != 88) {
            throw new IllegalArgumentException("not a toy car");
        }
        double[] d = new double[11];
        for (int i = 0; i < 11; i++) {
            long v = 0;
            for (int k = 0; k < 8; k++) {
                v = v << 8 | b[i * 8 + k] & 0xff;
            }
            d[i] = Double.longBitsToDouble(v);
            if (Double.isNaN(d[i]) || Double.isInfinite(d[i])) {
                throw new IllegalArgumentException("not a number");
            }
        }
        s.px = d[0];
        s.pz = d[1];
        s.qy = d[2];
        s.qw = d[3];
        s.vx = d[4];
        s.vz = d[5];
        s.wy = d[6];
        s.steer = d[7];
        turbo = d[8];
        if (!motionOnly) {
            fuel = d[9];
            power = d[10];
        }
        derive(0);
    }

    @Override
    public void load(byte[] exact) {
        load(exact, false);
    }

    @Override
    public void loadMotion(byte[] claimed) {
        load(claimed, true);
    }

    @Override
    public void motion(CarView in) {
        s.px = in.px;
        s.pz = in.pz;
        double yaw = M.yaw(in.qx, in.qy, in.qz, in.qw);
        s.qy = Math.sin(yaw / 2);
        s.qw = Math.cos(yaw / 2);
        s.vx = in.vx;
        s.vz = in.vz;
        s.wy = in.wy;
        derive(s.input);
    }

    /** The parts of the view that follow from the rest. */
    private void derive(int input) {
        double yaw = M.yaw(0, s.qy, 0, s.qw);
        double vf = s.vx * Math.sin(yaw) + s.vz * Math.cos(yaw);
        s.wheels = 4;
        for (int i = 0; i < 4; i++) {
            s.spin[i] = vf / 0.35;
            s.compression[i] = M.clamp(0.12 + (i < 2 ? -1 : 1) * CarInput.throttle(input) * 0.03 + (i < 2 ? 1 : -1) * CarInput.brake(input) * 0.05, 0, 0.5);
        }
        s.rpm = 900 + Math.abs(vf) * 180 + turbo * 400;
        s.gear = vf < -0.1 ? -1 : 1 + (int) (Math.abs(vf) / 8);
        s.flags = 0;
    }

    @Override
    public void step(int input) {
        double dt = Net.STEP;
        double yaw = M.yaw(s.qx, s.qy, s.qz, s.qw);
        double fx = Math.sin(yaw), fz = Math.cos(yaw), lx = fz, lz = -fx;     // forward, and the car's left (+x)
        double vf = s.vx * fx + s.vz * fz, vl = s.vx * lx + s.vz * lz;
        boolean hand = CarInput.has(input, CarInput.HANDBRAKE);
        double target = CarInput.steer(input) * 0.5 / (1 + Math.abs(vf) / 20);
        s.steer += M.clamp(target - s.steer, -2.0 * dt, 2.0 * dt);
        double throttle = fuel > 0 || cheatFuel ? CarInput.throttle(input) : 0;
        turbo += (throttle - turbo) * 3 * dt;
        fuel = Math.max(0, fuel - throttle * dt);
        vf += throttle * (7 + 2 * turbo) * power * cheatPower * (1 - vf / (TOP * Math.max(1, cheatPower))) * dt;
        double brake = (CarInput.brake(input) * 14 + (hand ? 6 : 0)) * dt;
        double drag = (0.012 * vf * Math.abs(vf) + 0.25 * Math.signum(vf)) * dt;
        double slow = brake + Math.abs(drag);
        vf = Math.abs(vf) <= slow ? 0 : vf - Math.signum(vf) * slow;
        double grip = (hand ? 5 : 16) * dt;
        vl -= M.clamp(vl, -grip, grip);
        double want = -vf * s.steer / WHEELBASE;        // steer is right-positive; +y rotation turns left
        s.wy += (want - s.wy) * Math.min(1, 14 * dt);
        s.vx = fx * vf + lx * vl;
        s.vz = fz * vf + lz * vl;
        yaw += s.wy * dt;
        s.qx = 0;
        s.qy = Math.sin(yaw / 2);
        s.qz = 0;
        s.qw = Math.cos(yaw / 2);
        s.px += s.vx * dt;
        s.pz += s.vz * dt;
        for (int i = 0; i < world.walls.size(); i++) {
            double[] w = world.walls.get(i);
            double cx = M.clamp(s.px, w[0], w[2]), cz = M.clamp(s.pz, w[1], w[3]);
            double dx = s.px - cx, dz = s.pz - cz, d = Math.sqrt(dx * dx + dz * dz);
            if (d >= RADIUS) {
                continue;
            }
            double nx, nz;
            if (d > 1e-9) {
                nx = dx / d;
                nz = dz / d;
            } else {                                     // inside the wall: out the nearest side
                double l = s.px - w[0], r = w[2] - s.px, n = s.pz - w[1], f = w[3] - s.pz, m = Math.min(Math.min(l, r), Math.min(n, f));
                nx = m == l ? -1 : m == r ? 1 : 0;
                nz = m == n ? -1 : m == f ? 1 : 0;
                d = -m;
            }
            s.px += nx * (RADIUS - d);
            s.pz += nz * (RADIUS - d);
            double vn = s.vx * nx + s.vz * nz;
            if (vn < 0) {
                s.vx -= 1.2 * vn * nx;
                s.vz -= 1.2 * vn * nz;
            }
        }
        s.input = input;
        derive(input);
    }

    static CarView at(double x, double z, double yaw) {
        CarView c = new CarView();
        c.px = x;
        c.pz = z;
        c.qy = Math.sin(yaw / 2);
        c.qw = Math.cos(yaw / 2);
        c.wheels = 4;
        return c;
    }
}
