package fun.cuzzilla.smp.cars.net;

import fun.cuzzilla.smp.cars.physics.Shapes;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.Locale;

/**
 * A driver's client without a browser, for the live test (client/test/test_carnet_live.py): the real Predictor and the
 * real physics core, fed the server's smp:car payloads on stdin ("S hex") and answering with what a client would send
 * ("C hex"). The Python side carries the bytes over a real Minecraft connection to a real Paper server.
 *
 * The world it knows is the test server's: Minecraft's default flat world (grass at y = floor - 1, dirt below).
 * Arguments: floorY (the top of the grass), seconds of full throttle, least seconds on the handbrake afterwards (it
 * reports DONE once the car has stood still for 1.5 s), the car to get into (0: the first it is told about), "idle" (touch
 * nothing at all: the driver who is pushed).
 */
public final class LiveDriver {
    private LiveDriver() {
    }

    public static void main(String[] args) throws Exception {
        int floor = Integer.parseInt(args[0]);
        double gas = Double.parseDouble(args[1]), brake = Double.parseDouble(args[2]);
        int want = args.length > 3 ? Integer.parseInt(args[3]) : 0;
        boolean idle = args.length > 4 && args[4].equals("idle");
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
        CarClient client = new CarClient(world);
        double driveAt = -1;
        int adds = 0, snaps = 0, seats = 0, sent = 0;
        boolean done = false, entered = false;
        double restFor = 0;
        long t0 = System.nanoTime();
        System.out.println("C " + hex(client.hello()));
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
                byte[] data = unhex(line.substring(2).trim());
                int was = client.driving();
                client.receive(data, now);
                switch (data[0]) {
                    case Net.S_ADD -> {
                        CarCodec.Add a = new CarCodec.Add();
                        Wire.In w = new Wire.In(data);
                        w.u8();
                        CarCodec.readAdd(w, a);
                        adds++;
                        System.out.println(String.format(Locale.ROOT, "INFO add car %d entity %d model %s wheels %d at %.3f %.3f %.3f boxes %d", a.car, a.entity,
                                a.model, a.state.wheels, a.state.px, a.state.py, a.state.pz, a.spec.boxCount()));
                        if (!entered && (want == 0 || want == a.car)) {
                            entered = true;
                            System.out.println("C " + hex(CarCodec.enter(a.car, 255)));
                        }
                    }
                    case Net.S_SNAP -> snaps++;
                    case Net.S_SEAT -> seats++;
                    case Net.S_DRIVE -> {
                        if (driveAt < 0) {
                            driveAt = now;
                        }
                        System.out.println("INFO drive car " + client.driving() + " seq " + (client.predictor() != null ? client.predictor().state().seq : -1));
                    }
                    case Net.S_CORRECT -> {
                        CarCodec.Correct c = new CarCodec.Correct();
                        Wire.In w = new Wire.In(data);
                        w.u8();
                        CarCodec.readCorrect(w, c);
                        System.out.println(String.format(Locale.ROOT, "INFO correction why %d size %.4f", c.why,
                                client.predictor() != null ? client.predictor().lastCorrection : -1));
                    }
                    case Net.S_TOW -> System.out.println("INFO tow");
                    case Net.S_UNTOW -> System.out.println("INFO untow");
                    case Net.S_JOINT -> {
                        if (client.joints + client.jointEnds != jointNotes) {
                            jointNotes = client.joints + client.jointEnds;
                            System.out.println("INFO joint begun " + client.joints + " ended " + client.jointEnds);
                        }
                    }
                    case Net.S_RELEASE -> {
                        if (was != 0 && client.driving() == 0) {
                            System.out.println("INFO released");
                        }
                    }
                    default -> {
                    }
                }
            }
            if (client.driving() != 0 && driveAt >= 0) {
                double t = now - driveAt;
                int input = idle || t < 0.5 ? 0 : t < 0.5 + gas ? CarInput.pack(1, 0, 0, 0) : CarInput.pack(0, 0, 0, CarInput.HANDBRAKE);
                for (byte[] m : client.frame(now, input)) {
                    System.out.println("C " + hex(m));
                    sent += m[0] == Net.C_STATE ? 1 : 0;         // (reports: not the echoes of S_TIME, not inputs)
                }
                Predictor pred = client.predictor();
                if (t > 0.5 + gas && pred != null && pred.state().atRest()) {
                    restFor += 0.008;
                } else {
                    restFor = 0;
                }
                if (t > 0.5 + gas + brake && restFor > 1.5 || t > 40) {
                    CarView v = client.view(client.driving());
                    StringBuilder all = new StringBuilder();
                    for (CarClient.Known k : client.cars()) {
                        CarView o = client.view(k.id);
                        if (o != null) {
                            all.append(String.format(Locale.ROOT, "%s%d:%.4f:%.4f:%.4f", all.length() > 0 ? "," : "", k.id, o.px, o.py, o.pz));
                        }
                    }
                    System.out.println(String.format(Locale.ROOT, "DONE adds %d snaps %d seats %d reports %d corrections %d at %.4f %.4f %.4f tows %d joints %d ends %d agreed %d replays %d cars %s",
                            adds, snaps, seats, sent, client.corrections, v.px, v.py, v.pz, client.tows, client.joints, client.jointEnds,
                            pred != null ? pred.jointAgreed : 0, pred != null ? pred.jointReplays : 0, all));
                    System.out.println("C " + hex(CarCodec.exit()));
                    done = true;
                }
            } else {
                for (byte[] m : client.frame(now, 0)) {
                    System.out.println("C " + hex(m));
                }
            }
            System.out.flush();
            Thread.sleep(8);
        }
        System.out.flush();
    }

    private static int jointNotes;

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
