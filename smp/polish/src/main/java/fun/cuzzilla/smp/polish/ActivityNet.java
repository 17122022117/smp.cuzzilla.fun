package fun.cuzzilla.smp.polish;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

/**
 * QoL batch 4 #1 (docs/QOL4-PLAN.md): what a player is busy with, as an icon next to their name tag for players nearby.
 * <pre>
 * client → server: 7 ACTIVITY(byte id)            server → client: 5 ACTS(int entity id, byte id)
 * ids: 0 none · 1 typing · 2 a container (chest, furnace, anvil, villager...) · 3 crafting · 4 a book · 5 the map
 *      · 6 the inventory · 7 away (the server's own AFK tracking, never the client's word) · 8 another menu (a dialog, Esc)
 *      · 9 writing a sign or a book
 * </pre>
 * Only the id, never what's in the chat or the chest. The client sends on a change (at most 4/s: QolNet's gap); the
 * server relays to players within 32 blocks who can see the player, and repeats the non-zero ones every second so
 * whoever walks up sees it (the client forgets an id after 3 s without a repeat). Nobody sees the activity of a player
 * who is invisible, vanished from them or spectating.
 */
final class ActivityNet implements Listener {
    static final int ACTIVITY = 7, ACTS = 5, AWAY = 7, MAX_ID = 9;
    static final int CHAT = 1, CONTAINER = 2, CRAFTS = 3, OWN = 6, SCREEN = 8, WRITING = 9;
    static final double RANGE = 32;

    private final SmpPolish plugin;
    private LiveNet live;
    private final Map<UUID, Integer> now = new HashMap<>();
    private final Map<String, Integer> relayed = new LinkedHashMap<>();   // test probe: "<player>:<id>" → viewers

    ActivityNet(SmpPolish plugin) {
        this.plugin = plugin;
        plugin.qolNet().on(ACTIVITY, 1, (p, in) -> set(p, in.readByte()));
        plugin.qolNet().addFeatures(p -> on(p) ? QolNet.F_ACT : 0);
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        Bukkit.getScheduler().runTaskTimer(plugin, this::repeat, 20, 20);
        plugin.testHooks().state("activity", a -> {
            Map<String, Object> m = new LinkedHashMap<>();
            Player p = a.isBlank() ? null : Bukkit.getPlayerExact(a.trim());
            m.put("id", p == null ? null : shown(p));
            m.put("relayed", relayed);
            return m;
        });
    }

    private boolean on(Player p) {
        return plugin.settings().on("qol4-client.activity.enabled") && world(p);
    }

    /** The worlds these signs of life show in (TypingNet uses the same ones). */
    boolean world(Player p) {
        return plugin.settings().play(p.getWorld()) && (plugin.museum() == null || !plugin.museum().here(p.getWorld()));
    }

    /** A player nobody should notice: no icon and no bubble (vanish is checked per viewer: canSee). */
    static boolean hidden(Player p) {
        return p.getGameMode() == GameMode.SPECTATOR || p.isInvisible()
                || p.hasPotionEffect(org.bukkit.potion.PotionEffectType.INVISIBILITY);
    }

    private void set(Player p, int id) {
        if (id < 0 || id > MAX_ID || id == AWAY) return;         // 7 (away) is the server's own
        Integer old = now.put(p.getUniqueId(), id);
        if (old == null || old != id) relay(p);
    }

    /** What their own client last said it has open (LiveNet asks: the server can't see chat, or a player's own inventory). */
    int client(Player p) {
        return now.getOrDefault(p.getUniqueId(), 0);
    }

    /** Something else about them changed (AFK, their switch): tell the others now, not at the next repeat. */
    void changed(Player p) {
        if (on(p)) relay(p);
    }

    void live(LiveNet l) {
        live = l;
    }

    /** This player has a screen of their own open (chat, inventory, map, book...), as their client says. */
    boolean screen(Player p) { return now.getOrDefault(p.getUniqueId(), 0) != 0; }

    /** What others see: away wins over the client's id. */
    int shown(Player p) {
        if (!on(p) || hidden(p) || live != null && live.silent(p)) return 0;
        if (plugin.afk() != null && plugin.afk().isAfk(p) && (live == null || !live.typedJustNow(p))) return AWAY;
        return now.getOrDefault(p.getUniqueId(), 0);
    }

    private void relay(Player p) {
        int id = shown(p);
        int eid = p.getEntityId();
        int n = 0;
        for (Player o : p.getWorld().getPlayers()) {
            if (o.equals(p) || !o.canSee(p) || o.getLocation().distanceSquared(p.getLocation()) > RANGE * RANGE) continue;
            plugin.qolNet().send(o, out -> {
                out.writeByte(ACTS);
                out.writeInt(eid);
                out.writeByte(id);
            });
            n++;
            if (id != 0) plugin.hints().offer(o, "activity");     // the first icon they see is the moment to explain it
        }
        relayed.put(p.getName() + ":" + id, n);
    }

    /** Every second: the non-zero ones again (someone walked up; the client forgets ids that stop coming). */
    private void repeat() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (shown(p) != 0) relay(p);
        }
    }

    @EventHandler
    void onQuit(PlayerQuitEvent e) {
        now.remove(e.getPlayer().getUniqueId());
    }
}
