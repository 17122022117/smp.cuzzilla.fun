package fun.cuzzilla.smp.polish;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

/**
 * QoL batch 4 #14 (docs/QOL4-PLAN.md): ping a spot. The client's ping key (default O) marks the block it looks at, up
 * to 128 blocks away; friends in the same world within 256 blocks of the spot see a marker with the name and distance
 * for 8 s (and a dot on their maps), with a short sound.
 * <pre>
 * client → server: 6 PING(int x, int y, int z)            server → client: 4 PINGED(int x, int y, int z, UTF name)
 * </pre>
 * Checked here: the feature is on in this world, the spot is within 128 blocks of the player's eyes, and the rate
 * limit (1 per 1.5 s, 6 per 30 s). The sender gets their own marker back too (what everyone sees). Spectators and
 * invisible players can't ping (they'd give themselves away / it isn't theirs to mark).
 */
final class PingNet implements Listener {
    static final int PING = 6, PINGED = 4;
    static final double MAX_DISTANCE = 128, RELAY_DISTANCE = 256;
    static final long GAP_MS = 1500, WINDOW_MS = 30_000;
    static final int PER_WINDOW = 6;

    private final SmpPolish plugin;
    private final Map<UUID, ArrayDeque<Long>> sent = new HashMap<>();
    private final Map<String, Integer> refused = new LinkedHashMap<>();
    private String last = "";

    PingNet(SmpPolish plugin) {
        this.plugin = plugin;
        plugin.qolNet().on(PING, 12, (p, in) -> ping(p, in.readInt(), in.readInt(), in.readInt()));
        plugin.qolNet().addFeatures(p -> on(p) ? QolNet.F_PING : 0);
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.testHooks().state("pings", a -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("last", last);
            m.put("refused", refused);
            return m;
        });
    }

    private boolean on(Player p) {
        return plugin.settings().on("qol4-client.ping.enabled") && plugin.settings().play(p.getWorld())
                && (plugin.museum() == null || !plugin.museum().here(p.getWorld()));
    }

    private void ping(Player p, int x, int y, int z) {
        if (!on(p)) { refuse("off"); return; }
        if (p.getGameMode() == org.bukkit.GameMode.SPECTATOR || p.isInvisible()) { refuse("hidden"); return; }
        Location eye = p.getEyeLocation();
        Location at = new Location(p.getWorld(), x + 0.5, y + 0.5, z + 0.5);
        if (eye.distanceSquared(at) > MAX_DISTANCE * MAX_DISTANCE) { refuse("far"); return; }
        long now = plugin.clock().millis();
        ArrayDeque<Long> q = sent.computeIfAbsent(p.getUniqueId(), u -> new ArrayDeque<>());
        while (!q.isEmpty() && now - q.peekFirst() >= WINDOW_MS) q.pollFirst();
        if (!q.isEmpty() && now - q.peekLast() < GAP_MS) { refuse("gap"); return; }
        if (q.size() >= PER_WINDOW) { refuse("window"); return; }
        q.addLast(now);
        String name = p.getName();
        int n = 0;
        for (Player o : p.getWorld().getPlayers()) {
            if (o.getLocation().distanceSquared(at) > RELAY_DISTANCE * RELAY_DISTANCE) continue;
            if (!o.equals(p) && !o.canSee(p)) continue;                   // hidden from them: no marker either
            plugin.qolNet().send(o, out -> {
                out.writeByte(PINGED);
                out.writeInt(x);
                out.writeInt(y);
                out.writeInt(z);
                out.writeUTF(name);
            });
            n++;
            if (!o.equals(p)) plugin.hints().offer(o, "ping");       // seeing one is the moment to learn the key
        }
        last = name + "@" + x + "," + y + "," + z + ">" + n;
        plugin.getLogger().info("SMPPING {\"player\":\"" + name + "\",\"x\":" + x + ",\"y\":" + y + ",\"z\":" + z + ",\"to\":" + n + "}");
    }

    /**
     * Chest shops: "show me where" from /shops: the same marker a ping draws (8 s, a dot on both maps), for one player
     * only, labelled with what the shop sells. Only for shops whose owner shows the location (ShopDirectory checks).
     */
    static void mark(SmpPolish plugin, Player to, int x, int y, int z, String label) {
        String l = label.length() > 32 ? label.substring(0, 31) + "…" : label;
        plugin.qolNet().send(to, out -> {
            out.writeByte(PINGED);
            out.writeInt(x);
            out.writeInt(y);
            out.writeInt(z);
            out.writeUTF(l);
        });
    }

    private void refuse(String why) {
        refused.merge(why, 1, Integer::sum);
    }

    @EventHandler
    void onQuit(PlayerQuitEvent e) {
        sent.remove(e.getPlayer().getUniqueId());
    }
}
