package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.FriendBook;
import fun.cuzzilla.smp.polish.core.FriendBook.Switch;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

/**
 * Friends over smp:qol (docs/FRIENDS-BASES-PLAN.md § 1-2): the Friends page, and where friends are for the maps.
 * <pre>
 * client → server: 9 FRIENDS(byte op, ...)
 *     0 OPEN()                      the page is open: send the list now and on every change for the next 5 s (it repeats)
 *     1 ASK(UTF name)               2 ACCEPT(long long)   3 DENY(long long)   4 WITHDRAW(long long)   5 END(long long)
 *     6 SWITCH(byte which: 0 hide me, 1 friendly fire, 2 no join pings, byte on)
 * server → client: 8 FRIENDS(byte what, ...)
 *     0 HEADS(short n, n x (long long id, UTF name, int x, int y, int z, byte flags: 1 = afk, 2 = no friend but an
 *            intruder a base alarm shows: a made-up id and no real name))      once a second
 *     1 LIST(byte switches: 1 hide me, 2 friendly fire, 4 no join pings,
 *            short n, n x (long long id, UTF name, byte flags: 1 = on the smp, 2 = afk, 4 = both have friendly fire on, UTF where),
 *            short n, n x (long long id, UTF name, int minutes left): requests to you, then the same for yours)
 *     2 REPLY(UTF text)             what the last action did, for the page
 * </pre>
 * The one exception to "no players on the map" (DECISIONS § Client mods round), so it is decided here and nowhere else:
 * {@link #sees} (friends) and {@link BaseAlarm#marks} (intruders) are asked for every pair every second, and a position that
 * fails them is never written to anyone's connection. A modified client gets nothing it could ask for.
 */
final class FriendNet implements Listener {
    static final int TYPE_IN = 9, TYPE_OUT = 8, FEATURE = 2048;
    static final int OPEN = 0, ASK = 1, ACCEPT = 2, DENY = 3, WITHDRAW = 4, END = 5, SWITCH = 6;
    static final int HEADS = 0, LIST = 1, REPLY = 2;
    private static final long PAGE_MS = 5000;
    /** Rows of one list on the wire (far more than the server has members). */
    private static final int MAX_ROWS = 500;

    private final SmpPolish plugin;
    private final Friends friends;
    /** Whose page is open, until when (the client repeats OPEN). */
    private final Map<UUID, Long> open = new HashMap<>();
    private final Set<UUID> stale = new HashSet<>();
    /** Who was last sent at least one head: they get one empty message when the last one goes. */
    private final Set<UUID> shown = new HashSet<>();

    FriendNet(SmpPolish plugin, Friends friends) {
        this.plugin = plugin;
        this.friends = friends;
        plugin.qolNet().on(TYPE_IN, -1, this::receive);
        plugin.qolNet().addFeatures(p -> friends.on(p.getWorld()) ? FEATURE : 0);
        friends.onReply = (p, text) -> {
            if (pageOpen(p.getUniqueId())) send(p, o -> {
                o.writeByte(REPLY);
                o.writeUTF(text.length() > 200 ? text.substring(0, 200) : text);
            });
        };
        Bukkit.getScheduler().runTaskTimer(plugin, this::allHeads, 20, 20);
        Bukkit.getScheduler().runTaskTimer(plugin, this::lists, 4, 4);
        plugin.testHooks().state("friend-heads", a -> {               // who each player is shown right now
            Map<String, Object> m = new LinkedHashMap<>();
            for (Player p : Bukkit.getOnlinePlayers()) m.put(p.getName(), headsFor(p).stream().map(Player::getName).sorted().toList());
            return m;
        });
    }

    private void receive(Player p, DataInputStream in) throws IOException {
        int op = in.readUnsignedByte();
        Runnable act = switch (op) {
            case OPEN -> () -> {
                open.put(p.getUniqueId(), friends.now() + PAGE_MS);
                stale.add(p.getUniqueId());
            };
            case ASK -> {
                String name = in.readUTF();
                yield () -> friends.ask(p, name);
            }
            case ACCEPT, DENY, WITHDRAW, END -> {
                UUID u = new UUID(in.readLong(), in.readLong());
                yield switch (op) {
                    case ACCEPT -> () -> friends.accept(p, u);
                    case DENY -> () -> friends.deny(p, u);
                    case WITHDRAW -> () -> friends.withdraw(p, u);
                    default -> () -> friends.end(p, u);
                };
            }
            case SWITCH -> {
                int which = in.readUnsignedByte(), on = in.readUnsignedByte();
                if (which >= Switch.values().length || on > 1) throw new IOException("switch");
                yield () -> friends.flip(p, Switch.values()[which], on == 1);
            }
            default -> throw new IOException("op");
        };
        if (in.read() != -1) throw new IOException("bytes left over");
        act.run();
    }

    private void send(Player p, QolNet.Writer w) {
        plugin.qolNet().send(p, o -> {
            o.writeByte(TYPE_OUT);
            w.write(o);
        });
    }

    private static void id(DataOutputStream o, UUID u) throws IOException {
        o.writeLong(u.getMostSignificantBits());
        o.writeLong(u.getLeastSignificantBits());
    }

    // ------------------------------------------------------------------ the maps

    /** May {@code p} know where {@code f} is? Friends now, same world, and {@code f} isn't hiding in any way. */
    private boolean sees(Player p, Player f) {
        return !p.equals(f) && friends.areFriends(p.getUniqueId(), f.getUniqueId())
                && p.getWorld().equals(f.getWorld()) && friends.on(f.getWorld())
                && !friends.book().on(Switch.HIDE, f.getUniqueId())
                && f.getGameMode() != GameMode.SPECTATOR && !f.isInvisible() && !f.isDead() && p.canSee(f);
    }

    private List<Player> headsFor(Player p) {
        List<Player> out = new ArrayList<>();
        for (UUID u : friends.friendsOf(p.getUniqueId())) {
            Player f = Bukkit.getPlayer(u);
            if (f != null && sees(p, f)) out.add(f);
        }
        return out;
    }

    private void allHeads() { for (Player p : Bukkit.getOnlinePlayers()) heads(p); }

    /** Everything this player's maps show, new. (Also right away when somebody must not be on them any more.) */
    void heads(Player p) {
        List<Player> l = headsFor(p);
        Map<UUID, Player> marks = plugin.bases() == null ? Map.of() : plugin.bases().alarm().marks(p);
        boolean none = l.isEmpty() && marks.isEmpty();
        if (none ? !shown.remove(p.getUniqueId()) : !plugin.qolNet().helloed(p)) return;
        if (!none) shown.add(p.getUniqueId());
        send(p, o -> {
            o.writeByte(HEADS);
            o.writeShort(Math.min(MAX_ROWS, l.size()) + marks.size());
            for (Player f : l.subList(0, Math.min(MAX_ROWS, l.size()))) head(o, f.getUniqueId(), f.getName(), f, plugin.afk().isAfk(f) ? 1 : 0);
            for (var m : marks.entrySet()) head(o, m.getKey(), "intruder", m.getValue(), 2);
        });
    }

    private static void head(DataOutputStream o, UUID as, String name, Player f, int flags) throws IOException {
        Location at = f.getLocation();
        id(o, as);
        o.writeUTF(name);
        o.writeInt(at.getBlockX());
        o.writeInt(at.getBlockY());
        o.writeInt(at.getBlockZ());
        o.writeByte(flags);
    }

    // ------------------------------------------------------------------ the page

    private boolean pageOpen(UUID u) {
        return open.getOrDefault(u, 0L) > friends.now();
    }

    /** Something about these two changed. */
    void refresh(UUID a, UUID b) {
        stale.add(a);
        stale.add(b);
    }

    private void lists() {
        if (stale.isEmpty()) return;
        List<UUID> now = List.copyOf(stale);
        stale.clear();
        for (UUID u : now) {
            Player p = Bukkit.getPlayer(u);
            if (p != null && pageOpen(u)) sendList(p);
        }
    }

    private void sendList(Player p) {
        UUID me = p.getUniqueId();
        FriendBook book = friends.book();
        long now = friends.now();
        int sw = 0;
        for (Switch s : Switch.values()) if (book.on(s, me)) sw |= 1 << s.ordinal();
        int bits = sw;
        List<UUID> all = book.friendsOf(me).stream().limit(MAX_ROWS).toList();
        send(p, o -> {
            o.writeByte(LIST);
            o.writeByte(bits);
            o.writeShort(all.size());
            for (UUID u : all) {
                Player f = Bukkit.getPlayer(u);
                boolean here = f != null && p.canSee(f);
                String where = f == null ? friends.elsewhere(u) : null;
                id(o, u);
                o.writeUTF(friends.name(u));
                o.writeByte((here ? 1 : 0) | (here && plugin.afk().isAfk(f) ? 2 : 0) | (book.bothFire(me, u) ? 4 : 0));
                o.writeUTF(where == null ? "" : where);
            }
            for (Map<UUID, Long> l : List.of(book.incoming(me, now), book.outgoing(me, now))) {
                o.writeShort(Math.min(MAX_ROWS, l.size()));
                int n = 0;
                for (var e : l.entrySet()) {
                    if (n++ >= MAX_ROWS) break;
                    id(o, e.getKey());
                    o.writeUTF(friends.name(e.getKey()));
                    o.writeInt((int) ((e.getValue() + FriendBook.REQUEST_MS - now + 59_999) / 60_000));
                }
            }
        });
    }

    @EventHandler
    void onQuit(PlayerQuitEvent e) {
        UUID u = e.getPlayer().getUniqueId();
        open.remove(u);
        stale.remove(u);
        shown.remove(u);
    }
}
