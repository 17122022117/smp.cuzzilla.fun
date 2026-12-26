package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.TypingText;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The typing bubble (owner 2026-12-26): what a player is typing in chat, live, above their head for players nearby.
 * <pre>
 * client → server: 8 TYPING(UTF the whole chat line; "" = nothing any more)
 * server → client: 7 TYPED(int entity id, UTF what to show; "" = clear)
 * </pre>
 * Privacy: a line whose first visible character is a slash never leaves the client, and is refused here as well
 * ({@link TypingText}): it is not kept, not logged, not relayed, and it clears the bubble that was there. The text lives
 * only in memory, only while it is being typed, and goes only to players within {@value #RANGE} blocks in the same world
 * who can see the typist; nothing is shown for a player who is invisible, vanished, spectating or dead (the rules of the
 * activity icon). A viewer who no longer qualifies gets a clear at once.
 * <p>
 * The client sends at most 5/s and repeats an unchanged line every 2 s; without a word for {@link #SILENT_MS} the bubble
 * goes (a frozen tab). The newest line is relayed at most every {@link #RELAY_MS}, so a flood costs viewers nothing.
 */
final class TypingNet implements Listener {
    static final int TYPING = 8, TYPED = 7, MAX_BYTES = 1 + 2 + 3 * TypingText.MAX_LINE;
    static final double RANGE = 32;
    static final long RELAY_MS = 150, REPEAT_MS = 1000, SILENT_MS = 5000;

    private static final class Line {
        String text = "", sent = "";
        long heard, relayed;
        final Set<UUID> viewers = new HashSet<>();
    }

    private final SmpPolish plugin;
    private final ActivityNet activity;
    private final Map<UUID, Line> lines = new HashMap<>();
    /** Tests only (SMP_POLISH_TEST=1): every line that arrived, refused ones included, and what was relayed to whom. */
    private final List<List<String>> got = new ArrayList<>(), out = new ArrayList<>();
    private int refused;

    TypingNet(SmpPolish plugin, ActivityNet activity) {
        this.plugin = plugin;
        this.activity = activity;
        plugin.qolNet().on(TYPING, -1, MAX_BYTES, (p, in) -> {
            String line = in.readUTF();
            if (in.available() > 0) return;
            typed(p, line);
        });
        plugin.qolNet().addFeatures(p -> on(p) ? QolNet.F_TYPING : 0);
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 2, 2);
        plugin.testHooks().state("typing", a -> {
            Player p = a.isBlank() ? null : Bukkit.getPlayerExact(a.trim());
            Line l = p == null ? null : lines.get(p.getUniqueId());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("text", l == null ? "" : l.text);
            m.put("viewers", l == null ? 0 : l.viewers.size());
            m.put("got", List.copyOf(got));
            m.put("out", List.copyOf(out));
            m.put("refused", refused);
            return m;
        });
        plugin.testHooks().state("typing-reset", a -> {
            got.clear();
            out.clear();
            refused = 0;
            return Map.of("ok", true);
        });
    }

    private boolean on(Player p) {
        return plugin.settings().on("qol4-client.typing.enabled") && activity.world(p);
    }

    private void typed(Player p, String line) {
        if (plugin.testHooks().active() && got.size() < 2000) got.add(List.of(p.getName(), line));
        String s = TypingText.shown(line);
        if (s == null) refused++;
        if (s == null || s.isEmpty()) {
            clear(p);
            return;
        }
        Line l = lines.computeIfAbsent(p.getUniqueId(), u -> new Line());
        l.text = s;
        l.heard = System.currentTimeMillis();
        relay(p, l);
    }

    /** The bubble goes now, for everyone who had it. */
    void clear(Player p) {
        Line l = lines.remove(p.getUniqueId());
        if (l == null) return;
        for (UUID u : l.viewers) send(Bukkit.getPlayer(u), p, "");
    }

    private void relay(Player p, Line l) {
        long now = System.currentTimeMillis();
        boolean changed = !l.text.equals(l.sent);
        boolean due = now - l.relayed >= (changed ? RELAY_MS : REPEAT_MS);
        Set<UUID> can = new HashSet<>();
        if (on(p) && !p.isDead() && !ActivityNet.hidden(p))
            for (Player o : p.getWorld().getPlayers())
                if (!o.equals(p) && o.canSee(p) && o.getLocation().distanceSquared(p.getLocation()) <= RANGE * RANGE) can.add(o.getUniqueId());
        for (UUID u : l.viewers) if (!can.contains(u)) send(Bukkit.getPlayer(u), p, "");
        for (UUID u : can) {
            if (!due && l.viewers.contains(u)) continue;               // (whoever just walked up gets it right away)
            Player o = Bukkit.getPlayer(u);
            send(o, p, due ? l.text : l.sent.isEmpty() ? l.text : l.sent);
            plugin.hints().offer(o, "typing");
            plugin.hints().offer(p, "typing");                         // the first time someone can read along
        }
        l.viewers.clear();
        l.viewers.addAll(can);
        if (due) {
            l.sent = l.text;
            l.relayed = now;
        }
    }

    private void send(Player to, Player typist, String text) {
        if (to == null) return;
        if (plugin.testHooks().active() && out.size() < 4000) out.add(List.of(to.getName(), typist.getName(), text));
        int id = typist.getEntityId();
        plugin.qolNet().send(to, o -> {
            o.writeByte(TYPED);
            o.writeInt(id);
            o.writeUTF(text);
        });
    }

    /** Every 2 ticks, only for players who are typing: the newest line, who may see it now, and lines gone silent. */
    private void tick() {
        if (lines.isEmpty()) return;
        long now = System.currentTimeMillis();
        for (UUID u : List.copyOf(lines.keySet())) {
            Player p = Bukkit.getPlayer(u);
            Line l = lines.get(u);
            if (p == null) lines.remove(u);
            else if (now - l.heard > SILENT_MS) clear(p);
            else relay(p, l);
        }
    }

    // ------------------------------------------------------------------ the moments it ends, whatever the client says
    @EventHandler(priority = EventPriority.MONITOR)
    void onDeath(PlayerDeathEvent e) {
        clear(e.getEntity());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onQuit(PlayerQuitEvent e) {
        clear(e.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onWorld(PlayerChangedWorldEvent e) {
        clear(e.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onCommand(PlayerCommandPreprocessEvent e) {
        clear(e.getPlayer());
    }

    /** A sent line (async): the message itself is in the chat now. */
    @EventHandler(priority = EventPriority.MONITOR)
    void onChat(io.papermc.paper.event.player.AsyncChatEvent e) {
        Player p = e.getPlayer();
        if (e.isAsynchronous()) Bukkit.getScheduler().runTask(plugin, () -> clear(p));
        else clear(p);
    }
}
