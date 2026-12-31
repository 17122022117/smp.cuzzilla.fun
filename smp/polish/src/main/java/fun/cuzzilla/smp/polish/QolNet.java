package fun.cuzzilla.smp.polish;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.messaging.PluginMessageListener;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * The smp:qol channel (QoL batch 4, docs/QOL4-PLAN.md § Client ↔ server). Big-endian DataOutput, one message per
 * payload, first byte = type. The client half is the overlay's SmpQolNet (same numbers; change both together).
 * <pre>
 * client → server: 0 HELLO(int version) · 1 SORT(int window, byte area: 0 the open container, 1 own main inventory)
 *                  2 QUICK_STACK(int window) · 3 CRAFT(byte op: 0 rotate 1 spread 2 clear, int window, int state)
 *                  4 TRASH(int window, int state, int seq) · 5 LOOK (LookNet) · 6 PING (PingNet) · 7 ACTIVITY (ActivityNet)
 *                  8 TYPING (TypingNet) · 9 FRIENDS (FriendNet) · 10 PICTURES (PictureNet) · 11 REEL (LuckyReelNet)
 *                  12 LIVE (LiveNet: menu cursor, keystrokes, the player's switch; its own budget) · 16-19 TVs (TvNet) · 22 CARDS (RaceCards) · 23 LINKS (LinkCards)
 * server → client: 0 FEATURES(int bits: 1 sort, 2 quick-stack, 4 crafting buttons, 8 trash, 16 faster ladders,
 *                  32 mouse tweaks, 64 chest peek, 128 pickup feed, 256 ping, 512 activity,
 *                  1024 typing bubble, 2048 friends, 4096 moving pictures, 8192 lucky block reel,
 *                  16384 live activity, 32768 AFK pose, 65536 TVs, 262144 this server has 20 HUD: racing,
 *                  16777216 no minimap on this server: Brawl, 33554432 a name close by stays small: Brawl;
 *                  2097152, 4194304 and 8388608 are taken by branches, the next free one is 1 << 26) · 1 VIEW(int window,
 *                  byte flags: 1 = the open container can be sorted, 2 = a button menu: no inventory buttons) · 2 TRASHED(int seq, byte result: 1 = the trash
 *                  slot now holds what that request deleted, 0 = it is empty, 2 = nothing changed; seq -1 = emptied by
 *                  a death) · 3 LINES (LookNet) · 4 PINGED (PingNet) · 5 ACTS (ActivityNet)
 *                  · 6 SHOPS (ShopDirectory: short n, n × (int x, int z, byte 1 = has stock, UTF label))
 *                  · 7 TYPED (TypingNet) · 8 FRIENDS (FriendNet) · 9 PICTURE (PictureNet) · 11 REEL (LuckyReelNet)
 *                  · 12 LIVE (LiveNet) · 16-19 TVs (TvNet)
 *                  · 20 HUD(byte: 1 = the minimap is away while this player drives on a track, 0 = as they like it)
 *                  · 21 DRIFT (DriftRuns) · 22 CARDS (RaceCards, feature bit 1 << 19) · 23 LINKS (LinkCards, 1 << 20) · 24 OVER (DriftRuns.overs)
 * </pre>
 * The client is UX only: every request is checked again here. Each player has a budget (burst {@link #BURST}, refilled
 * {@link #PER_SECOND}/s) plus a minimum gap per type, and a size cap. A message that is too big, too fast, unknown, short
 * or has bytes left over is dropped and counted, never answered with a kick (an older or modified client).
 */
final class QolNet implements PluginMessageListener, Listener {
    static final String CHANNEL = "smp:qol";
    static final int VERSION = 1;
    static final int MAX_BYTES = 64;
    static final int BURST = 20;
    static final double PER_SECOND = 10;

    /** Server → client: RaceGame.clearForTheRoad. */
    static final int HUD = 20;
    static final int HELLO = 0, SORT = 1, QUICK_STACK = 2, CRAFT = 3, TRASH = 4;
    static final int F_SORT = 1, F_QUICK = 2, F_CRAFT = 4, F_TRASH = 8, F_LADDER = 16, F_MOUSE = 32, F_PEEK = 64, F_FEED = 128, F_PING = 256, F_ACT = 512;
    static final int F_TYPING = 1024, F_PICTURES = 4096, F_HUD = 1 << 18, F_NO_MAP = 1 << 24, F_NEAR_NAMES = 1 << 25;
    static final int F_LIVE = 16384, F_SLEEP = 32768;
    /** Minimum gap per message type (ms). The sort's own 250 ms gap (Sorting) applies on top. */
    private static final long[] GAP_MS = {500, 0, 400, 60, 60, 150, 0, 250};

    /** A message handler: reads its fields from {@code in}; the reader checks nothing is left over afterwards. */
    interface Handler {
        void handle(Player p, DataInputStream in) throws IOException;
    }

    private final SmpPolish plugin;
    /** Message numbers there is room for: every table below that is looked up by number has this size. */
    static final int TYPES = 24;
    private final Handler[] handlers = new Handler[TYPES];
    /** Payload length per type after the type byte (-1 = the handler checks it). */
    private final int[] lengths = new int[TYPES];
    /** Size cap per type (type byte included) where {@link #MAX_BYTES} is too small. */
    private final int[] maxBytes = new int[TYPES];
    private final Map<UUID, double[]> budget = new HashMap<>();          // {tokens, last refill ms}
    /** Types with a budget of their own ({burst, per second}): a steady stream (the menu cursor) must not eat the buttons'. */
    private final double[][] ownBudget = new double[TYPES][];
    private final Map<UUID, double[][]> own = new HashMap<>();
    private final Map<UUID, long[]> lastOf = new HashMap<>();            // per type: last accepted ms
    private final Map<UUID, Integer> hello = new HashMap<>();            // players whose client said hello: version
    private final Map<String, Integer> dropped = new LinkedHashMap<>();
    private int received;
    /** Feature bits for a player (InvButtons adds its own); computed when they are sent. */
    private final java.util.List<java.util.function.Function<Player, Integer>> features = new java.util.ArrayList<>();

    QolNet(SmpPolish plugin) {
        this.plugin = plugin;
        Bukkit.getMessenger().registerIncomingPluginChannel(plugin, CHANNEL, this);
        Bukkit.getMessenger().registerOutgoingPluginChannel(plugin, CHANNEL);
        on(HELLO, 4, (p, in) -> {
            int v = in.readInt();
            hello.put(p.getUniqueId(), v);
            lastOf.remove(p.getUniqueId());
            sendFeatures(p);
        });
        TestHooks th = plugin.testHooks();
        th.state("qol-net", a -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("received", received);
            m.put("dropped", new LinkedHashMap<>(dropped));
            Player p = a.isBlank() ? null : Bukkit.getPlayerExact(a.trim());
            if (p != null) {
                m.put("hello", hello.getOrDefault(p.getUniqueId(), -1));
                m.put("features", features(p));
            }
            return m;
        });
        // `state qol-raw <player> <hex> [times]`: smp:qol bytes as if that player's client had sent them (what a modified
        // client can send; the e2e harness has no other way to forge one)
        th.state("qol-raw", a -> {
            String[] v = a.trim().split("\\s+");
            Player p = Bukkit.getPlayerExact(v[0]);
            if (p == null) return Map.of("ok", false);
            byte[] data = v.length > 1 && !v[1].equals("-") ? java.util.HexFormat.of().parseHex(v[1]) : new byte[0];
            int times = v.length > 2 ? Integer.parseInt(v[2]) : 1;
            String thrown = "";
            for (int i = 0; i < times; i++) {
                try {
                    onPluginMessageReceived(CHANNEL, p, data);
                } catch (RuntimeException ex) {
                    thrown = ex.toString();
                }
            }
            return Map.of("ok", true, "thrown", thrown, "online", p.isOnline());
        });
        th.state("qol-reset", a -> {
            budget.clear();
            own.clear();
            lastOf.clear();
            dropped.clear();
            received = 0;
            return Map.of("ok", true);
        });
    }

    void on(int type, int length, Handler h) {
        handlers[type] = h;
        lengths[type] = length;
    }

    /** A type whose payload is variable and may be longer than {@link #MAX_BYTES}. */
    void on(int type, int length, int max, Handler h) {
        on(type, length, h);
        maxBytes[type] = max;
    }

    /** Gives a type its own budget instead of a share of everybody's. */
    void budget(int type, double burst, double perSecond) {
        ownBudget[type] = new double[]{burst, perSecond};
    }

    void addFeatures(java.util.function.Function<Player, Integer> f) {
        features.add(f);
    }

    boolean helloed(Player p) {
        return hello.containsKey(p.getUniqueId());
    }

    int features(Player p) {
        int bits = 0;
        for (var f : features) bits |= f.apply(p);
        return bits;
    }

    // ------------------------------------------------------------------ in

    @Override
    public void onPluginMessageReceived(String channel, Player p, byte[] data) {
        if (!CHANNEL.equals(channel) || p == null) return;
        received++;
        if (data == null || data.length == 0) { drop("empty", p); return; }
        int type = data[0] & 0xFF;
        if (data.length > (type < maxBytes.length && maxBytes[type] > 0 ? maxBytes[type] : MAX_BYTES)) { drop("size", p); return; }
        if (type >= handlers.length || handlers[type] == null) { drop("type", p); return; }
        if (lengths[type] >= 0 && data.length - 1 != lengths[type]) { drop("length", p); return; }
        long now = plugin.clock().millis();
        double[] mine = ownBudget[type];
        boolean paid = mine == null ? spend(p.getUniqueId(), now)
                : spend(own.computeIfAbsent(p.getUniqueId(), u -> new double[ownBudget.length][]), type, mine, now);
        if (!paid) { drop("rate", p); return; }
        long[] last = lastOf.computeIfAbsent(p.getUniqueId(), u -> new long[handlers.length]);
        long gap = type < GAP_MS.length ? GAP_MS[type] : 0;
        if (gap > 0 && last[type] != 0 && now - last[type] < gap) { drop("gap", p); return; }
        if (type != HELLO && !hello.containsKey(p.getUniqueId())) { drop("no-hello", p); return; }
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(data, 1, data.length - 1));
        try {
            handlers[type].handle(p, in);
            last[type] = now;
        } catch (IOException e) {
            drop("short", p);
        } catch (RuntimeException e) {
            drop("error", p);
            plugin.handlerLog().failed("smp:qol " + type, p.getName(), e, System.nanoTime() / 1_000_000L);
        }
    }

    /** Token bucket: true (and one token spent) when the player has budget left. */
    private boolean spend(UUID u, long now) {
        double[] b = budget.computeIfAbsent(u, k -> new double[]{BURST, now});
        b[0] = Math.min(BURST, b[0] + (now - b[1]) / 1000.0 * PER_SECOND);
        b[1] = now;
        if (b[0] < 1) return false;
        b[0] -= 1;
        return true;
    }

    private static boolean spend(double[][] of, int type, double[] rule, long now) {
        double[] b = of[type] == null ? of[type] = new double[]{rule[0], now} : of[type];
        b[0] = Math.min(rule[0], b[0] + Math.max(0, now - b[1]) / 1000.0 * rule[1]);
        b[1] = now;
        if (b[0] < 1) return false;
        b[0] -= 1;
        return true;
    }

    private void drop(String why, Player p) {
        dropped.merge(why, 1, Integer::sum);
        plugin.getLogger().fine("smp:qol from " + p.getName() + " dropped: " + why);
    }

    // ------------------------------------------------------------------ out

    interface Writer {
        void write(DataOutputStream o) throws IOException;
    }

    void send(Player p, Writer w) {
        if (!p.isOnline() || !hello.containsKey(p.getUniqueId())) return;
        try {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            w.write(new DataOutputStream(b));
            p.sendPluginMessage(plugin, CHANNEL, b.toByteArray());
        } catch (IOException e) {
            plugin.getLogger().warning("smp:qol send: " + e);
        }
    }

    void sendFeatures(Player p) {
        int bits = features(p);
        send(p, o -> {
            o.writeByte(0);
            o.writeInt(bits);
        });
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onWorld(PlayerChangedWorldEvent e) {
        sendFeatures(e.getPlayer());
    }

    @EventHandler
    void onQuit(PlayerQuitEvent e) {
        UUID u = e.getPlayer().getUniqueId();
        budget.remove(u);
        own.remove(u);
        lastOf.remove(u);
        hello.remove(u);
    }

    /** The feature bits every helloed player has now (after a config reload). */
    void resendAll() {
        for (Player p : Bukkit.getOnlinePlayers()) sendFeatures(p);
    }
}
