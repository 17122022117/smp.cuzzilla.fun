package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.cars.net.CarCodec;
import fun.cuzzilla.smp.cars.net.CarInput;
import fun.cuzzilla.smp.cars.net.CarView;
import fun.cuzzilla.smp.cars.net.Net;
import fun.cuzzilla.smp.cars.net.PhysCar;
import fun.cuzzilla.smp.cars.net.Predictor;
import fun.cuzzilla.smp.cars.net.Wire;
import fun.cuzzilla.smp.cars.physics.CarState;
import fun.cuzzilla.smp.cars.physics.Surfaces;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

/**
 * Test hooks only (SMP_POLISH_TEST=1): a scripted car client for a real player, so the real-server tests drive without a
 * car-capable browser. It is the net module's own driver side ({@link Predictor} over the server's {@link PhysCar} and the
 * same world the client must answer like), fed the messages CarNet sends that player and speaking back through the
 * same entry a client's messages arrive at. Cheats: {@code speed} (a doctored spec: 3× top speed and power),
 * {@code ghost} (a world without blocks), {@code nomods} (never applies the server's fuel, wear or limits).
 *
 * {@code state car-bot <player> on|off|in <car> <seat>|out|menu|drive <throttle> <steer> [brake] [flags]|raw <hex>|flood <n> <hex>|cheat <kind>|?}
 */
final class CarBot {
    private final SmpPolish plugin;
    private final CarNet net;
    private final Map<UUID, Bot> bots = new HashMap<>();
    private BukkitTask task;

    private final class Bot {
        final Player p;
        final Map<Integer, byte[]> specs = new HashMap<>();
        final Map<Integer, Integer> seats = new HashMap<>();
        Predictor pred, refusedBy;
        PhysCar sim;
        int input;
        String cheat = "";
        int drives, corrections, releases, mods, statuses, owns, crashFx, refusedSeen;
        final Map<Integer, Integer> statusFlags = new java.util.TreeMap<>();   // car → its last S_STATUS flags
        final Map<Integer, CarView> seen = new HashMap<>();                    // car → its last picture (ADD, SNAP)
        int tows, untows, joints, beats, removes;
        final List<CarCodec.Own> own = new ArrayList<>();
        final List<String> got = new ArrayList<>();

        Bot(Player p) {
            this.p = p;
        }

        /**
         * What the server sent, handled at the bot's own tick: never inside CarNet's send (the bot's client-side work, a
         * replay after a correction above all, would otherwise run inside the car tick and count as the server's cost).
         */
        final java.util.ArrayDeque<byte[]> inbox = new java.util.ArrayDeque<>();

        void hear(byte[] msg) {
            inbox.add(msg);
        }

        /** The clock of {@link #tick}, for what is handled in it. */
        private double clock;

        private void handle(byte[] msg) {
            // (as the real client, CarClient.receive: every word of the server's is a sign of life, and S_BEAT says
            // whose the car is. Protocol 6: without these the bot would drive on through a takeover)
            if (pred != null) pred.heard(clock);
            Wire.In in = new Wire.In(msg);
            int type = in.u8();
            got.add(String.valueOf(type));
            if (got.size() > 64) got.removeFirst();
            switch (type) {
                case Net.S_ADD -> {
                    CarCodec.Add a = new CarCodec.Add();
                    CarCodec.readAdd(in, a);
                    specs.put(a.car, a.physSpec);
                    seen.computeIfAbsent(a.car, k -> new CarView()).set(a.state);
                }
                case Net.S_DRIVE -> {
                    CarCodec.Drive d = new CarCodec.Drive();
                    CarCodec.readDrive(in, d);
                    byte[] raw = specs.get(d.car);
                    if (raw == null) return;
                    var spec = fun.cuzzilla.smp.cars.physics.CarSpec.decode(raw);
                    if (cheat.equals("speed")) {
                        spec.topSpeed *= 3;
                        spec.torqueScale *= 3;
                    }
                    var world = net.physicsWorld(p.getWorld());
                    fun.cuzzilla.smp.cars.physics.World w = !cheat.equals("ghost") ? world : new fun.cuzzilla.smp.cars.physics.World() {
                        public int shape(int x, int y, int z, double[] out) { return 0; }
                        public int surface(int x, int y, int z) { return world.surface(x, y - 1, z); }
                        public int fluid(int x, int y, int z) { return FLUID_NONE; }
                        public double fluidHeight(int x, int y, int z) { return 0; }
                    };
                    sim = new PhysCar(new fun.cuzzilla.smp.cars.physics.CarSim(spec, Surfaces.standard()), w, CarState.decode(d.exact));
                    pred = new Predictor(d.car, d.epoch, sim, PhysCar.netSpec(spec), d.seq, d.input, d.exact);
                    pred.heard(clock);
                    drives++;
                }
                case Net.S_CORRECT -> {
                    CarCodec.Correct c = new CarCodec.Correct();
                    CarCodec.readCorrect(in, c);
                    if (pred != null) {
                        pred.correct(c);
                        if (pred.refused && refusedBy != pred) {   // (the client fails soft: it leaves the seat; the hex is for netcode)
                            refusedBy = pred;
                            refusedSeen++;
                            plugin.testHooks().log("SMPCAR", Map.of("event", "bot-refused", "player", p.getName(), "why", String.valueOf(pred.refusedWhy),
                                    "exact", pred.refusedExact == null ? "" : java.util.HexFormat.of().formatHex(pred.refusedExact)));
                        }
                    }
                    corrections++;
                }
                case Net.S_MODS -> {
                    CarCodec.Mods m = new CarCodec.Mods();
                    CarCodec.readMods(in, m);
                    mods++;
                    if (pred != null && !cheat.equals("nomods")) pred.mods(m.version, m.from, m.blob);
                }
                case Net.S_REMOVE -> removes++;
                case Net.S_RELEASE -> {
                    pred = null;
                    sim = null;
                    releases++;
                }
                case Net.S_SNAP -> {
                    CarCodec.Snap sn = new CarCodec.Snap();
                    CarCodec.readSnap(in, sn);
                    seen.computeIfAbsent(sn.car, k -> new CarView()).set(sn.state);
                }
                // pushing (§ Netcode "Pushing"), as the net module's own test client (Rig) answers them
                case Net.S_TOW -> {
                    CarCodec.Tow w = new CarCodec.Tow();
                    CarCodec.readTow(in, w);
                    byte[] raw = specs.get(w.car);
                    if (pred != null && pred.car == w.by && raw != null) {
                        var ps = fun.cuzzilla.smp.cars.physics.CarSpec.decode(raw);
                        pred.tow(w.car, body(ps, w.exact), PhysCar.netSpec(ps), w.seq, w.input, w.exact, seen.getOrDefault(w.car, new CarView()));
                        tows++;
                    }
                }
                case Net.S_UNTOW -> {
                    int car = in.varint();
                    if (pred != null) pred.untow(car);
                    untows++;
                }
                case Net.S_JOINT -> {
                    CarCodec.Joint j = new CarCodec.Joint();
                    CarCodec.readJoint(in, j);
                    if (pred != null && pred.car == j.car) {
                        for (int i = 0; i < j.others; i++) {        // (a group joint: every other car in it, protocol 4)
                            byte[] raw = specs.get(j.other[i]);
                            if (j.otherExact[i] != null && raw != null && pred.jointWants(j.other[i])) {
                                var ps = fun.cuzzilla.smp.cars.physics.CarSpec.decode(raw);
                                pred.jointBody(j.other[i], body(ps, j.otherExact[i]), PhysCar.netSpec(ps), seen.getOrDefault(j.other[i], new CarView()));
                            }
                        }
                        pred.joint(j);
                        joints++;
                    }
                }
                case Net.S_TIME -> net.inject(p, CarCodec.time(Net.C_TIME, in.i32()));
                case Net.S_BEAT -> {
                    if (pred != null) {
                        pred.beat(in.u8());
                        pred.link(in.u8() * 0.004);
                    }
                    beats++;
                }
                case Net.S_FX -> {
                    in.varint();
                    if (in.u8() == Net.FX_CRASH) crashFx++;
                }
                case Net.S_STATUS -> {
                    CarCodec.Status st = new CarCodec.Status();
                    CarCodec.readStatus(in, st);
                    statusFlags.put(st.car, st.flags);
                    statuses++;
                }
                case Net.S_OWN -> {
                    own.clear();
                    own.addAll(CarCodec.readOwn(in));
                    owns++;
                }
                default -> { }
            }
        }

        private PhysCar body(fun.cuzzilla.smp.cars.physics.CarSpec ps, byte[] exact) {
            return new PhysCar(new fun.cuzzilla.smp.cars.physics.CarSim(ps, Surfaces.standard()), net.physicsWorld(p.getWorld()), CarState.decode(exact));
        }

        void tick(double now) {
            clock = now;
            for (byte[] m; (m = inbox.poll()) != null; ) handle(m);
            if (pred == null) return;
            pred.advance(now, input);
            for (byte[] m = pred.poll(); m != null; m = pred.poll()) net.inject(p, cheat.equals("badstate") ? badState(m) : m);
        }

        /** The report with a state record the physics core refuses (its first byte, the format, is wrong). */
        private static byte[] badState(byte[] m) {
            if (m[0] != Net.C_STATE) return m;
            Wire.In in = new Wire.In(m);
            in.u8();
            CarCodec.StateMsg s = new CarCodec.StateMsg();
            CarCodec.readReport(in, s);
            s.exact[0] ^= 0x55;
            return CarCodec.state(s);
        }

        Map<String, Object> show() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("driving", pred != null);
            m.put("drives", drives);
            m.put("corrections", corrections);
            m.put("releases", releases);
            m.put("mods", mods);
            m.put("statuses", statuses);
            m.put("crashFx", crashFx);
            m.put("refused", refusedSeen);
            m.put("tows", tows);
            m.put("untows", untows);
            m.put("joints", joints);
            m.put("beats", beats);
            m.put("removes", removes);
            m.put("mirrored", pred == null ? 0 : pred.mirrored);
            Map<String, Object> fl = new LinkedHashMap<>();
            statusFlags.forEach((k, f) -> fl.put(String.valueOf(k), f));
            m.put("flags", fl);
            m.put("owns", owns);
            List<Map<String, Object>> o = new ArrayList<>();
            for (CarCodec.Own c : own) o.add(Map.of("id", c.id, "name", c.name, "world", c.world, "x", c.x, "y", c.y, "z", c.z, "flags", c.flags));
            m.put("own", o);
            m.put("got", String.join(",", got));
            if (pred != null) {
                CarView v = new CarView();
                pred.view(v);
                m.put("x", v.px);
                m.put("y", v.py);
                m.put("z", v.pz);
                m.put("speed", Math.sqrt(v.vx * v.vx + v.vy * v.vy + v.vz * v.vz));
                m.put("fuel", sim.state().fuel);
                m.put("predCorrections", pred.corrections);
            }
            return m;
        }
    }

    CarBot(SmpPolish plugin, CarNet net) {
        this.plugin = plugin;
        this.net = net;
        plugin.testHooks().state("car-bot", this::command);
        plugin.testHooks().reset("car-bot", () -> {
            for (Bot b : List.copyOf(bots.values())) stop(b);
        });
    }

    private void stop(Bot b) {
        net.tap(b.p, null);
        bots.remove(b.p.getUniqueId());
    }

    private static byte[] hex(String s) {
        byte[] out = new byte[s.length() / 2];
        for (int i = 0; i < out.length; i++) out[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        return out;
    }

    private Map<String, Object> command(String a) {
        String[] v = a.trim().split("\\s+");
        Player p = Bukkit.getPlayerExact(v[0]);
        if (p == null) return Map.of("error", "no player " + v[0]);
        String what = v.length > 1 ? v[1] : "?";
        Bot b = bots.get(p.getUniqueId());
        if (what.equals("on")) {
            if (b != null) return b.show();              // (already on: keep what it has heard)
            Bot nb = new Bot(p);
            bots.put(p.getUniqueId(), nb);
            net.tap(p, nb::hear);
            net.inject(p, CarCodec.hello());
            net.rewatch(p);                              // a new bot knows no car yet: send every car it sees again
            if (task == null) task = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
                double now = System.nanoTime() / 1e9;
                for (Bot x : List.copyOf(bots.values())) {
                    if (!x.p.isOnline()) stop(x);
                    else x.tick(now);
                }
            }, 1, 1);
            return nb.show();
        }
        if (b == null) return Map.of("error", "no bot for " + v[0]);
        switch (what) {
            case "off" -> {
                stop(b);
                return Map.of("off", true);
            }
            case "in" -> net.inject(p, CarCodec.enter(Integer.parseInt(v[2]), v.length > 3 ? Integer.parseInt(v[3]) : 255));
            case "out" -> net.inject(p, CarCodec.exit());
            case "menu" -> net.inject(p, CarCodec.menu());
            case "drive" -> b.input = CarInput.pack(Double.parseDouble(v[2]), v.length > 4 ? Double.parseDouble(v[4]) : 0,
                    Double.parseDouble(v[3]), v.length > 5 ? Integer.parseInt(v[5]) : 0);
            case "raw" -> net.inject(p, hex(v[2]));
            case "flood" -> {
                byte[] m = hex(v[3]);
                for (int i = 0, n = Integer.parseInt(v[2]); i < n; i++) net.inject(p, m);
            }
            case "cheat" -> b.cheat = v.length > 2 ? v[2] : "";
            default -> { }
        }
        return b.show();
    }
}
