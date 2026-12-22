package fun.cuzzilla.smp.cars.net;

import fun.cuzzilla.smp.cars.physics.CarSim;
import fun.cuzzilla.smp.cars.physics.CarState;
import fun.cuzzilla.smp.cars.physics.Shapes;
import fun.cuzzilla.smp.cars.physics.Surfaces;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * A driver's client without a browser, for the live test (client/test/test_carnet_live.py): the real Predictor and the
 * real physics core, fed the server's smp:car payloads on stdin ("S hex") and answering with what a client would send
 * ("C hex"). The Python side carries the bytes over a real Minecraft connection to a real Paper server.
 *
 * The world it knows is the test server's: Minecraft's default flat world (grass at y = floor - 1, dirt below).
 * Arguments: floorY (the top of the grass), seconds of full throttle, least seconds on the handbrake afterwards (it
 * reports DONE once the car has stood still for 1.5 s).
 */
public final class LiveDriver {
    private LiveDriver() {
    }

    public static void main(String[] args) throws Exception {
        int floor = Integer.parseInt(args[0]);
        double gas = Double.parseDouble(args[1]), brake = Double.parseDouble(args[2]);
        fun.cuzzilla.smp.cars.physics.World world = new fun.cuzzilla.smp.cars.physics.World() {
            @Override
            public int shape(int x, int y, int z, double[] out) {
                if (y >= floor) {
                    return 0;
                }
                System.arraycopy(Shapes.FULL, 0, out, 0, 6);
                return 1;
            }

            @Override
            public int surface(int x, int y, int z) {
                return CarBlocks.surface(y == floor - 1 ? "grass_block" : y >= floor - 3 ? "dirt" : "bedrock");
            }

            @Override
            public int fluid(int x, int y, int z) {
                return FLUID_NONE;
            }

            @Override
            public double fluidHeight(int x, int y, int z) {
                return 0;
            }
        };
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in));
        Map<Integer, byte[]> specs = new HashMap<>();
        Map<Integer, CarSpec> hulls = new HashMap<>();
        Predictor pred = null;
        double driveAt = -1;
        int adds = 0, snaps = 0, corrections = 0, seats = 0, sent = 0;
        CarView v = new CarView();
        boolean done = false;
        double restFor = 0;
        long t0 = System.nanoTime();
        System.out.println("C " + hex(CarCodec.hello()));
        System.out.flush();
        while (!done) {
            double now = (System.nanoTime() - t0) / 1e9;
            while (in.ready()) {
                String line = in.readLine();
                if (line == null || line.startsWith("Q")) {
                    done = true;
                    break;
                }
                if (!line.startsWith("S ")) {
                    continue;
                }
                Wire.In w = new Wire.In(unhex(line.substring(2).trim()));
                switch (w.u8()) {
                    case Net.S_ADD -> {
                        CarCodec.Add a = new CarCodec.Add();
                        CarCodec.readAdd(w, a);
                        specs.put(a.car, a.physSpec);
                        hulls.put(a.car, a.spec);
                        adds++;
                        System.out.println(String.format(Locale.ROOT, "INFO add car %d entity %d model %s wheels %d at %.3f %.3f %.3f boxes %d", a.car, a.entity,
                                a.model, a.state.wheels, a.state.px, a.state.py, a.state.pz, a.spec.boxCount()));
                        System.out.println("C " + hex(CarCodec.enter(a.car, 255)));
                    }
                    case Net.S_SNAP -> snaps++;
                    case Net.S_SEAT -> seats++;
                    case Net.S_DRIVE -> {
                        CarCodec.Drive d = new CarCodec.Drive();
                        CarCodec.readDrive(w, d);
                        fun.cuzzilla.smp.cars.physics.CarSpec ps = fun.cuzzilla.smp.cars.physics.CarSpec.decode(specs.get(d.car));
                        PhysCar sim = new PhysCar(new CarSim(ps, Surfaces.standard()), world, CarState.decode(d.exact));
                        pred = new Predictor(d.car, d.epoch, sim, hulls.get(d.car), d.seq, d.input, d.exact);
                        driveAt = now;
                        System.out.println("INFO drive car " + d.car + " seq " + d.seq);
                    }
                    case Net.S_CORRECT -> {
                        CarCodec.Correct c = new CarCodec.Correct();
                        CarCodec.readCorrect(w, c);
                        corrections++;
                        if (pred != null) {
                            pred.correct(c);
                            System.out.println(String.format(Locale.ROOT, "INFO correction why %d size %.4f", c.why, pred.lastCorrection));
                        }
                    }
                    case Net.S_MODS -> {
                        CarCodec.Mods m = new CarCodec.Mods();
                        CarCodec.readMods(w, m);
                        if (pred != null && pred.car == m.car) {
                            pred.mods(m.version, m.blob);
                        }
                    }
                    case Net.S_RELEASE -> {
                        System.out.println("INFO released");
                        pred = null;
                    }
                    default -> {
                    }
                }
            }
            if (pred != null) {
                double t = now - driveAt;
                int input = t < 0.5 ? 0 : t < 0.5 + gas ? CarInput.pack(1, 0, 0, 0) : CarInput.pack(0, 0, 0, CarInput.HANDBRAKE);
                pred.advance(now, input);
                byte[] m;
                while ((m = pred.poll()) != null) {
                    System.out.println("C " + hex(m));
                    sent++;
                }
                if (t > 0.5 + gas && pred.state().atRest()) {
                    restFor += 0.008;
                } else {
                    restFor = 0;
                }
                if (t > 0.5 + gas + brake && restFor > 1.5 || t > 40) {
                    pred.view(v);
                    System.out.println(String.format(Locale.ROOT, "DONE adds %d snaps %d seats %d reports %d corrections %d at %.4f %.4f %.4f", adds, snaps,
                            seats, sent, corrections, v.px, v.py, v.pz));
                    System.out.println("C " + hex(CarCodec.exit()));
                    done = true;
                }
            }
            System.out.flush();
            Thread.sleep(8);
        }
        System.out.flush();
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) {
            sb.append(Character.forDigit(x >> 4 & 15, 16)).append(Character.forDigit(x & 15, 16));
        }
        return sb.toString();
    }

    private static byte[] unhex(String s) {
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) {
            b[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
        }
        return b;
    }
}
