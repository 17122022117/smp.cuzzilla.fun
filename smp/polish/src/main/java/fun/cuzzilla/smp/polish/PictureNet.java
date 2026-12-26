package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.PictureCodec;
import fun.cuzzilla.smp.polish.core.PictureShelf;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

import java.io.DataInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Moving pictures played by the client itself (owner 2026-12-26: GIFs were choppy). Pushing every frame of every tile
 * costs 40 map packets a second for one 2×2 GIF at 10 fps, for as long as anyone looks; the 20-a-second budget made it
 * stand still for half of every second. Now a client that can (it answers feature bit 4096) gets all frames once,
 * compressed, and shows them on its own clock.
 * <pre>
 * client → server: 10 PICTURES(byte op: 0 READY(int memory for frames in bytes) · 1 GOT(int key, int bytes so far)
 *                  · 2 CANT(int key))
 * server → client: 9 PICTURE(byte op: 0 BEGIN(int key, long server ms, byte tiles, tiles × int map id, short frames,
 *                  frames × int ms, int memory, int bytes) · 1 PART(int key, int offset, bytes) · 2 DROP(int key))
 * </pre>
 * Bandwidth: at most {@code image.stream-kb-per-second} per player and {@code image.stream-total-kb-per-second} for all,
 * in small parts between the game's own packets, and never more than {@link #WINDOW} bytes the client hasn't confirmed:
 * on a slow line the picture takes longer, it doesn't delay the game. Memory: {@link PictureShelf}. Until a client has
 * a whole picture (and for what doesn't fit, and for clients that never said READY) ImageMaps keeps pushing frames.
 */
final class PictureNet implements Listener {
    static final int PICTURES = 10, PICTURE = 9;
    static final int PART = 12 * 1024, WINDOW = 192 * 1024;
    /** A packed picture nobody was sent for this long is packed again when needed. */
    private static final long KEEP_PACKED_MS = 600_000;

    /** A picture: its tiles' map ids and one Animation per tile (same frames and delays). The key is the first map id. */
    record Picture(int[] maps, ImageMaps.Animation[] tiles) {
        int key() {
            return maps[0];
        }
    }

    private static final class Packed {
        volatile PictureCodec.Packed data;      // null while the packer works on it
        long used;
        final Picture of;

        Packed(Picture of) {
            this.of = of;
        }
    }

    private static final class Client {
        final PictureShelf shelf;
        PictureCodec.Packed data;
        int sent, got;
        double allowance;

        Client(long cap) {
            shelf = new PictureShelf(cap);
        }
    }

    private final SmpPolish plugin;
    private final Map<UUID, Client> clients = new HashMap<>();
    private final Map<Integer, Packed> packed = new ConcurrentHashMap<>();
    private final ExecutorService packer = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "smp-picture");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });
    private double total;
    private long sentBytes;

    PictureNet(SmpPolish plugin) {
        this.plugin = plugin;
        plugin.qolNet().on(PICTURES, -1, this::received);
        plugin.qolNet().addFeatures(p -> on() ? QolNet.F_PICTURES : 0);
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.testHooks().state("pictures", a -> {
            Map<String, Object> m = new LinkedHashMap<>();
            Player p = a.isBlank() ? null : Bukkit.getPlayerExact(a.trim());
            Client c = p == null ? null : clients.get(p.getUniqueId());
            m.put("ready", c != null);
            m.put("sentBytes", sentBytes);
            if (c != null) {
                m.put("cap", c.shelf.cap());
                m.put("used", c.shelf.used());
                m.put("held", c.shelf.keys());
                m.put("playing", c.shelf.keys().stream().filter(c.shelf::plays).toList());
                m.put("sending", c.shelf.sending());
                m.put("sent", c.sent);
                m.put("got", c.got);
            }
            Map<String, Object> sizes = new LinkedHashMap<>();
            packed.forEach((k, v) -> {
                if (v.data != null) sizes.put(Integer.toString(k), List.of(v.data.data().length, v.data.memory()));
            });
            m.put("packed", sizes);
            return m;
        });
    }

    void shutdown() {
        packer.shutdownNow();
    }

    private boolean on() {
        return plugin.settings().on("image.client-playback");
    }

    private long setting(String key) {
        return Math.max(1, plugin.settings().merged().getLong("image." + key));
    }

    /** This player's client shows the picture by itself: nothing to push. */
    boolean plays(Player p, int key) {
        Client c = clients.get(p.getUniqueId());
        return c != null && c.shelf.plays(key);
    }

    // ------------------------------------------------------------------ from the client
    private void received(Player p, DataInputStream in) throws IOException {
        int op = in.readByte();
        if (op == 0) {
            long memory = Math.max(0, in.readInt());
            if (on()) clients.put(p.getUniqueId(), new Client(Math.min(memory, setting("client-memory-mb") << 20)));
            return;
        }
        int key = in.readInt();
        Client c = clients.get(p.getUniqueId());
        if (c == null || c.shelf.sending() != key) {
            if (op == 2 && c != null && c.shelf.holds(key)) c.shelf.refuse(key);
            return;
        }
        if (op == 1) {
            int got = in.readInt();
            if (got <= c.got || got > c.sent) return;                    // never more than was sent
            c.got = got;
            if (c.data != null && got == c.data.data().length) {
                c.shelf.arrived(key);
                c.data = null;
            }
        } else if (op == 2) {
            c.shelf.refuse(key);
            c.data = null;
        }
    }

    // ------------------------------------------------------------------ to the client
    /** Once a second (ImageMaps.findWatched): the pictures near this player with their distance. */
    void look(Player p, Map<Picture, Double> near) {
        Client c = clients.get(p.getUniqueId());
        if (c == null) return;
        if (!on()) {
            dropAll(p, c);
            return;
        }
        long now = System.currentTimeMillis();
        List<PictureShelf.Want> want = new ArrayList<>();
        near.forEach((pic, d) -> {
            Packed k = packed.computeIfAbsent(pic.key(), i -> pack(pic));
            k.used = now;
            PictureCodec.Packed data = k.data;
            if (data != null) want.add(new PictureShelf.Want(pic.key(), data.memory(), d));
        });
        PictureShelf.Plan plan = c.shelf.look(want, now);
        for (int key : plan.drop()) drop(p, key);
        if (c.shelf.sending() < 0) c.data = null;
        if (plan.send() < 0) return;
        Packed k = packed.get(plan.send());
        c.data = k.data;
        c.sent = c.got = 0;
        ImageMaps.Animation a = k.of.tiles()[0];
        plugin.qolNet().send(p, o -> {
            o.writeByte(PICTURE);
            o.writeByte(0);
            o.writeInt(k.of.key());
            o.writeLong(System.currentTimeMillis());
            o.writeByte(k.of.maps().length);
            for (int id : k.of.maps()) o.writeInt(id);
            o.writeShort(a.frames().length);
            for (int d : a.delays()) o.writeInt(d);
            o.writeInt(k.data.memory());
            o.writeInt(k.data.data().length);
        });
    }

    private Packed pack(Picture pic) {
        Packed k = new Packed(pic);
        packer.execute(() -> {
            byte[][][] t = new byte[pic.tiles().length][][];
            for (int i = 0; i < t.length; i++) t[i] = pic.tiles()[i].frames();
            k.data = PictureCodec.pack(t);
        });
        return k;
    }

    private int turn;

    /** Every tick: the next parts, everyone in turn. */
    void pump() {
        if (clients.isEmpty()) return;
        double perTick = setting("stream-kb-per-second") * 1024 / 20.0, all = setting("stream-total-kb-per-second") * 1024 / 20.0;
        total = Math.min(Math.max(all, PART), total + all);
        List<UUID> order = new ArrayList<>(clients.keySet());
        turn++;
        for (int i = 0; i < order.size(); i++) {
            UUID u = order.get(Math.floorMod(i + turn, order.size()));
            Client c = clients.get(u);
            Player p = Bukkit.getPlayer(u);
            if (p == null || c.data == null || c.shelf.sending() < 0) continue;
            c.allowance = Math.min(Math.max(perTick, PART), c.allowance + perTick);
            byte[] data = c.data.data();
            while (c.sent < data.length) {
                int n = Math.min(PART, data.length - c.sent), from = c.sent, key = c.shelf.sending();
                if (n > c.allowance || n > total || c.sent + n - c.got > WINDOW) break;
                plugin.qolNet().send(p, o -> {
                    o.writeByte(PICTURE);
                    o.writeByte(1);
                    o.writeInt(key);
                    o.writeInt(from);
                    o.write(data, from, n);
                });
                c.sent += n;
                c.allowance -= n;
                total -= n;
                sentBytes += n;
            }
        }
    }

    /** The client lets go of it; what it showed last may be any frame, so the real map content follows in full. */
    private void drop(Player p, int key) {
        plugin.qolNet().send(p, o -> {
            o.writeByte(PICTURE);
            o.writeByte(2);
            o.writeInt(key);
        });
        Packed k = packed.get(key);
        if (k != null) plugin.images().resend(p, k.of.maps());
    }

    private void dropAll(Player p, Client c) {
        for (int key : c.shelf.keys()) drop(p, key);
        clients.remove(p.getUniqueId());
    }

    /** The picture was deleted, blanked or replaced (called after the new content is stored). */
    void changed(int mapId) {
        for (Map.Entry<Integer, Packed> e : List.copyOf(packed.entrySet())) {
            boolean hit = false;
            for (int id : e.getValue().of.maps()) hit |= id == mapId;
            if (!hit) continue;
            clients.forEach((u, c) -> {
                boolean was = c.shelf.sending() == e.getKey();
                if (!c.shelf.forget(e.getKey())) return;
                if (was) c.data = null;
                Player p = Bukkit.getPlayer(u);
                if (p != null) drop(p, e.getKey());
            });
            packed.remove(e.getKey());
        }
    }

    /** Once a second: packed copies nobody needed for a while. */
    void tidy() {
        long now = System.currentTimeMillis();
        packed.values().removeIf(k -> k.data != null && now - k.used > KEEP_PACKED_MS);
    }

    @EventHandler
    void onQuit(PlayerQuitEvent e) {
        clients.remove(e.getPlayer().getUniqueId());
    }
}
