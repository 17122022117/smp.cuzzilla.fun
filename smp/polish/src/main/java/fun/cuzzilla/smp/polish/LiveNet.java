package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.ItemFlow;
import fun.cuzzilla.smp.polish.core.LiveLook;
import fun.cuzzilla.smp.polish.core.LiveMenus;
import io.papermc.paper.datacomponent.DataComponentTypes;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.block.Container;
import org.bukkit.block.DoubleChest;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;

import java.io.DataInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Live player activity (owner 2026-12-27; DECISIONS.md § Live activity): the menu someone has open floats in front of them
 * with their hand on it, items fly to and from the container, arms type, and "name is typing" stands over the chat line.
 * One smp:qol type, {@value #LIVE}, both ways; the byte after it says which:
 * <pre>
 * client → server: 0 MODE(byte 0 on, 1 read, 2 off)     1 CURSOR(short x, short y, short ms, byte clicks, byte down): menu pixels
 *                  2 KEYS(byte n): that many keystrokes, never which; 0 = stopped
 * server → client: 0 MENU(int entity, byte kind, byte rows, byte flags: 1 = contents follow, 2 = just opened, 4 = its clicks may be heard); kind 0 = closed; repeated every second
 *                  1 ITEMS(int entity, byte n, n × (byte slot, LiveLook)); slot 255 = on the cursor
 *                  2 CURSOR(int entity, short x, short y, short ms, byte clicks, byte down)     3 KEYS(int entity, byte n)
 *                  4 FLY(int entity, byte 1 = to the player, double x y z, LiveLook)     5 WHO(byte n, n × UTF name)
 * </pre>
 * <b>Privacy.</b> Which menu is open and what is in it comes from the server's own InventoryView. The client is only asked
 * for what the server can't know (its own inventory is open, where the mouse is, that a key was hit). Items go only to viewers
 * {@link #mayRead} allows (config {@code items: friends | everyone | nobody}), decided again at every send; everybody else is
 * sent the same menu without a single item. Of an item only its {@link LiveLook} leaves. A menu whose top part isn't plainly a
 * container ({@link #open}) stays blank for friends too: shops, mailboxes, vault, trades, and anything new until it says
 * {@link Shown}. Nobody sees anything of a player who is invisible, vanished, spectating, dead or farther than
 * {@link #RANGE} blocks, or whose own switch isn't on.
 */
final class LiveNet implements Listener {
    /** On an InventoryHolder of ours: its contents may show on the floating menu (to friends). */
    interface Shown {}

    static final int LIVE = 12, MAX_BYTES = 16;
    static final double RANGE = 32, ITEM_RANGE = 12;
    static final long REPEAT_MS = 1000, WHO_REPEAT_MS = 3000, TYPING_MS = 3000, CURSOR_MS = 80;
    private static final int ON = 0, OFF = 2, ON_CURSOR = 255, MAX_FLIGHTS = 8;

    private static final class Seen {
        boolean items;
        long told;
    }

    private static final class Live {
        int mode = -1;                                             // not said yet: nothing of theirs is shown
        int x = 88, y = 83, ms, clicks, down;
        boolean moved;
        long cursorAt, keysAt;
        int kind, rows;
        Inventory top;
        boolean blank;
        ItemStack[] last = new ItemStack[0];
        LiveLook[] looks = new LiveLook[0];
        ItemFlow flow;
        final Map<UUID, Seen> viewers = new HashMap<>();
        List<String> who = List.of();
        long whoAt;
    }

    private final SmpPolish plugin;
    private final ActivityNet activity;
    private final Map<UUID, Live> all = new HashMap<>();
    private int ticks;
    // test probes and the measurement (state live)
    private long nanos, rounds, bytes;
    private final Map<String, Long> sentTo = new LinkedHashMap<>();

    LiveNet(SmpPolish plugin, ActivityNet activity) {
        this.plugin = plugin;
        this.activity = activity;
        plugin.qolNet().on(LIVE, -1, MAX_BYTES, this::received);
        plugin.qolNet().budget(LIVE, 30, 16);
        plugin.qolNet().addFeatures(p -> !on("") || !activity.world(p) ? 0
                : QolNet.F_LIVE | (on("afk-pose") ? QolNet.F_SLEEP : 0));
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.friends().onChange((a, b, friends) -> {
            if (!friends) {                                       // this very moment, not at the next look
                stopItems(a, b);
                stopItems(b, a);
            }
        });
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 2, 2);
        plugin.testHooks().state("live", a -> {
            Map<String, Object> m = new LinkedHashMap<>();
            Player p = a.isBlank() ? null : Bukkit.getPlayerExact(a.trim());
            Live l = p == null ? null : all.get(p.getUniqueId());
            if (l != null) {
                m.put("mode", l.mode);
                m.put("kind", l.kind);
                m.put("rows", l.rows);
                m.put("blank", l.blank);
                m.put("cursor", List.of(l.x, l.y));
                m.put("typing", typing(p, l));
                Map<String, Object> v = new LinkedHashMap<>();
                l.viewers.forEach((u, s) -> v.put(String.valueOf(Bukkit.getOfflinePlayer(u).getName()), s.items));
                m.put("viewers", v);
            }
            m.put("players", all.size());
            m.put("rounds", rounds);
            m.put("msPerRound", rounds == 0 ? 0 : nanos / 1e6 / rounds);
            m.put("bytes", bytes);
            m.put("sentTo", new LinkedHashMap<>(sentTo));
            return m;
        });
        plugin.testHooks().state("live-swap", a -> {               // the first stack of their open container into their inventory, in one tick
            Player p = Bukkit.getPlayerExact(a.trim());
            Inventory top = p.getOpenInventory().getTopInventory();
            ItemStack it = top.getItem(0);
            top.setItem(0, null);
            p.getInventory().addItem(it);
            return Map.of("ok", true);
        });
        plugin.testHooks().state("live-reset", a -> {
            nanos = rounds = bytes = 0;
            sentTo.clear();
            return Map.of("ok", true);
        });
    }

    private boolean on(String part) {
        return plugin.settings().on("qol4-client.live.enabled") && (part.isEmpty() || plugin.settings().on("qol4-client.live." + part + ".enabled"));
    }

    // ------------------------------------------------------------------ in

    private void received(Player p, DataInputStream in) throws IOException {
        int op = in.readUnsignedByte();
        switch (op) {
            case 0 -> {
                int mode = in.readUnsignedByte();
                if (in.available() > 0 || mode > OFF) return;
                Live l = all.computeIfAbsent(p.getUniqueId(), u -> new Live());
                l.mode = mode;
                if (mode != ON) {
                    close(p, l);
                    l.keysAt = 0;
                    activity.changed(p);
                }
            }
            case 1 -> {
                int x = in.readShort(), y = in.readShort(), ms = in.readShort(), clicks = in.readUnsignedByte(), down = in.readUnsignedByte();
                Live l = all.get(p.getUniqueId());
                if (in.available() > 0 || l == null || l.mode != ON || !LiveMenus.plausible(x, y) || clicks > 20 || down > 1) return;
                l.x = x;
                l.y = y;
                l.ms = ms;
                l.down = down;
                l.clicks = Math.min(20, l.clicks + clicks);
                l.moved = true;
                if (System.currentTimeMillis() - l.cursorAt >= CURSOR_MS) cursor(p, l);
            }
            case 2 -> {
                int n = in.readUnsignedByte();
                Live l = all.get(p.getUniqueId());
                if (in.available() > 0 || l == null || l.mode != ON || n > 40) return;
                keys(p, l, n);
            }
            default -> { }
        }
    }

    private void keys(Player p, Live l, int n) {
        int id = activity.client(p);
        if (n > 0 && (id != ActivityNet.CHAT && id != ActivityNet.WRITING)) return;      // no keys without a text field
        boolean was = System.currentTimeMillis() - l.keysAt < TYPING_MS;
        l.keysAt = n == 0 ? 0 : System.currentTimeMillis();
        if (n > 0 && !was && plugin.afk() != null && plugin.afk().isAfk(p)) activity.changed(p);   // nobody sleeps and types
        if (!on("typing-pose") || hidden(p)) return;
        for (Player o : p.getWorld().getPlayers())
            if (sees(o, p, RANGE)) send(o, out -> {
                out.writeByte(3);
                out.writeInt(p.getEntityId());
                out.writeByte(n);
            });
    }

    // ------------------------------------------------------------------ who may see what

    /** Their switch says others may see what they do (a client that never said so: only the old icons). */
    boolean silent(Player p) {
        Live l = all.get(p.getUniqueId());
        return on("") && l != null && l.mode > ON;
    }

    /** Typed in the last {@link #TYPING_MS}: not asleep, whatever the AFK clock says (which only the server's own events stop). */
    boolean typedJustNow(Player p) {
        Live l = all.get(p.getUniqueId());
        return l != null && l.mode == ON && System.currentTimeMillis() - l.keysAt < TYPING_MS;
    }

    private boolean hidden(Player p) {
        return p.isDead() || !activity.world(p) || ActivityNet.hidden(p);
    }

    private boolean watching(Player o) {
        Live v = all.get(o.getUniqueId());
        return v != null && v.mode != OFF && v.mode >= 0;
    }

    private boolean sees(Player o, Player p, double range) {
        return !o.equals(p) && o.getWorld().equals(p.getWorld()) && watching(o) && o.canSee(p)
                && o.getLocation().distanceSquared(p.getLocation()) <= range * range;
    }

    /** May this viewer be sent the items? The one place that decides it. */
    private boolean mayRead(Player viewer, Player p) {
        return switch (String.valueOf(plugin.settings().merged().getString("qol4-client.live.items"))) {
            case "everyone" -> true;
            case "friends" -> plugin.friends().areFriends(viewer.getUniqueId(), p.getUniqueId());
            default -> false;
        };
    }

    /** The top of this menu is an ordinary container whose contents may show; unknown = no. */
    private boolean open(Player p, Inventory top) {
        InventoryHolder h = top.getHolder(false);
        if (h instanceof Shown) return true;
        if (h instanceof Container c) return !plugin.containerAccess().special(c.getBlock());
        if (h instanceof DoubleChest dc) {
            for (InventoryHolder side : new InventoryHolder[]{dc.getLeftSide(false), dc.getRightSide(false)})
                if (!(side instanceof Container c) || plugin.containerAccess().special(c.getBlock())) return false;
            return true;
        }
        if (h instanceof Entity) return true;                      // a chest minecart, a horse, a villager
        return switch (top.getType()) {
            case ENDER_CHEST -> top.equals(p.getEnderChest());
            case WORKBENCH, CRAFTING, ENCHANTING, ANVIL, SMITHING, GRINDSTONE, STONECUTTER, LOOM, CARTOGRAPHY, BEACON, MERCHANT -> h == null || h == p;
            default -> false;
        };
    }

    // ------------------------------------------------------------------ ten times a second

    private void tick() {
        ticks++;
        if (all.isEmpty()) return;
        long t0 = System.nanoTime();
        for (var e : List.copyOf(all.entrySet())) {
            Player p = Bukkit.getPlayer(e.getKey());
            if (p != null) look(p, e.getValue());
        }
        if (ticks % 3 == 0) who();
        nanos += System.nanoTime() - t0;
        rounds++;
    }

    private int kind(Player p, Live l, InventoryView v) {
        if (l.mode != ON || !on("menu") || hidden(p)) return LiveMenus.NONE;
        int id = activity.client(p);
        if (id != ActivityNet.CONTAINER && id != ActivityNet.CRAFTS && id != ActivityNet.OWN && id != ActivityNet.SCREEN) return LiveMenus.NONE;
        Inventory top = v.getTopInventory();
        int k = LiveMenus.of(top.getType().name(), top instanceof org.bukkit.inventory.MountInventory);
        if (k == LiveMenus.INVENTORY) return id == ActivityNet.OWN ? k : id == ActivityNet.SCREEN ? LiveMenus.GENERIC : LiveMenus.NONE;
        return k;
    }

    private void look(Player p, Live l) {
        InventoryView v = p.getOpenInventory();
        int kind = kind(p, l, v);
        if (kind == LiveMenus.NONE) {
            if (l.kind != LiveMenus.NONE) close(p, l);
            return;
        }
        Inventory top = kind == LiveMenus.GENERIC ? null : v.getTopInventory();
        int rows = kind == LiveMenus.CHEST ? Math.max(1, Math.min(6, top.getSize() / 9))
                : kind == LiveMenus.MOUNT ? Math.max(0, Math.min(5, (top.getSize() - 2) / 3)) : 0;
        boolean fresh = kind != l.kind || rows != l.rows || top == null != (l.top == null) || top != null && !top.equals(l.top);
        if (fresh) {
            l.kind = kind;
            l.rows = rows;
            l.top = top;
            l.blank = top == null || !open(p, top);
            l.last = new ItemStack[LiveMenus.slots(kind, top == null ? 0 : top.getSize()) + 1];
            l.looks = new LiveLook[l.last.length];
            Arrays.fill(l.looks, LiveLook.EMPTY);
            l.flow = kind == LiveMenus.INVENTORY || l.blank || top.getLocation() == null ? null : new ItemFlow();
        }
        // who is there, and who of them may read
        long now = System.currentTimeMillis();
        Set<UUID> here = new HashSet<>();
        List<Player> newReaders = new ArrayList<>(0), readers = new ArrayList<>(0);
        for (Player o : p.getWorld().getPlayers()) {
            if (!sees(o, p, RANGE)) continue;
            here.add(o.getUniqueId());
            Seen s = l.viewers.get(o.getUniqueId());
            boolean items = !l.blank && mayRead(o, p) && sees(o, p, ITEM_RANGE);   // (a shop, a vault...: not their own rows either)
            boolean walkedUp = s == null;
            if (walkedUp) l.viewers.put(o.getUniqueId(), s = new Seen());
            if (walkedUp || fresh || s.items != items || now - s.told >= REPEAT_MS) {
                menu(o, p, kind, rows, (items ? 1 : 0) | (fresh ? 2 : 0) | (on("sounds") ? 4 : 0));
                s.told = now;
                if (walkedUp) {
                    cursorTo(o, p, l, 0);
                    plugin.hints().offer(o, "activity");
                }
            }
            if (items) (s.items && !fresh ? readers : newReaders).add(o);
            s.items = items;
        }
        if (here.size() != l.viewers.size()) l.viewers.entrySet().removeIf(e -> {
            if (here.contains(e.getKey())) return false;
            gone(e.getKey(), p);
            return true;
        });
        if (l.moved && now - l.cursorAt >= CURSOR_MS) cursor(p, l);
        if (readers.isEmpty() && newReaders.isEmpty()) {
            if (l.flow != null) l.flow = new ItemFlow();              // (nobody to show a flight to: start over when there is)
            return;
        }
        items(p, l, v, readers, newReaders);
    }

    private void items(Player p, Live l, InventoryView v, List<Player> readers, List<Player> newReaders) {
        if (l.kind == LiveMenus.GENERIC) return;
        int n = l.last.length - 1, own = l.kind == LiveMenus.INVENTORY ? 0 : n - 36;
        List<Integer> changed = new ArrayList<>(0);
        for (int i = 0; i <= n; i++) {
            ItemStack it = i == n ? v.getCursor() : i < own && l.blank ? null : v.getItem(i);
            if (it != null && it.isEmpty()) it = null;
            if (it == null ? l.last[i] == null : it.equals(l.last[i])) continue;
            l.last[i] = it == null ? null : it.clone();
            l.looks[i] = look(it);
            changed.add(i);
        }
        if (!changed.isEmpty()) for (Player o : readers) items(o, p, l, changed);
        if (!newReaders.isEmpty()) {
            List<Integer> full = new ArrayList<>();
            for (int i = 0; i <= n; i++) if (!l.looks[i].empty()) full.add(i);
            for (Player o : newReaders) items(o, p, l, full);
        }
        if (l.flow == null || changed.isEmpty()) {
            if (l.flow != null && !newReaders.isEmpty() && readers.isEmpty()) flights(l, own, n);    // the first look: what is where
            return;
        }
        List<ItemFlow.Move> moves = flights(l, own, n);
        if (moves.isEmpty() || !on("flying-items")) return;
        Location at = l.top.getLocation();
        if (at == null || !at.getWorld().equals(p.getWorld()) || at.distanceSquared(p.getLocation()) > 12 * 12) return;
        double x = at.getX(), y = at.getY() + 0.6, z = at.getZ();
        if (!(l.top.getHolder(false) instanceof DoubleChest) && !(l.top.getHolder(false) instanceof Entity)) {
            x = at.getBlockX() + 0.5;
            z = at.getBlockZ() + 0.5;
        } else if (l.top.getHolder(false) instanceof DoubleChest) {
            x += 0.5;
            z += 0.5;
        }
        double fx = x, fz = z;
        for (int i = 0; i < Math.min(MAX_FLIGHTS, moves.size()); i++) {
            ItemFlow.Move m = moves.get(i);
            LiveLook what = lookOf(l, m.kind());
            if (what == null) continue;
            for (Player o : readers) send(o, out -> {
                out.writeByte(4);
                out.writeInt(p.getEntityId());
                out.writeByte(m.toPlayer() ? 1 : 0);
                out.writeDouble(fx);
                out.writeDouble(y);
                out.writeDouble(fz);
                what.times(m.count()).write(out);
            });
        }
    }

    private static LiveLook lookOf(Live l, String kind) {
        for (LiveLook k : l.looks) if (!k.empty() && k.kind().equals(kind)) return k;
        return null;
    }

    private static List<ItemFlow.Move> flights(Live l, int own, int n) {
        Map<String, Integer> top = new HashMap<>(), mine = new HashMap<>();
        for (int i = 0; i < n; i++)
            if (!l.looks[i].empty()) (i < own ? top : mine).merge(l.looks[i].kind(), l.last[i].getAmount(), Integer::sum);
        return l.flow.step(top, mine, l.looks[n].empty() ? null : l.looks[n].kind());
    }

    /** What others may know of an item: see {@link LiveLook}. */
    static LiveLook look(ItemStack s) {
        if (s == null || s.isEmpty()) return LiveLook.EMPTY;
        String key = s.getType().getKey().getKey(), model = "";
        var m = s.getData(DataComponentTypes.ITEM_MODEL);
        if (m != null && !m.asString().equals("minecraft:" + key) && m.asString().length() <= 64) model = m.asString();
        Boolean glint = s.getData(DataComponentTypes.ENCHANTMENT_GLINT_OVERRIDE);
        var ench = s.getData(DataComponentTypes.ENCHANTMENTS);
        Integer max = s.getData(DataComponentTypes.MAX_DAMAGE), used = s.getData(DataComponentTypes.DAMAGE);
        int wear = max == null || used == null || max <= 0 || used <= 0 ? -1 : (int) Math.max(1, Math.min(254, used * 255L / max));
        var dye = s.getData(DataComponentTypes.DYED_COLOR);
        var potion = s.getData(DataComponentTypes.POTION_CONTENTS);
        int colour = dye != null ? dye.color().asRGB() : potion != null ? potion.computeEffectiveColor().asRGB() : -1;
        return new LiveLook(key, Math.min(127, s.getAmount()), model,
                glint != null ? glint : ench != null && !ench.enchantments().isEmpty(), wear, colour);
    }

    // ------------------------------------------------------------------ out

    private void send(Player to, QolNet.Writer body) {
        plugin.qolNet().send(to, o -> {
            o.writeByte(LIVE);
            body.write(o);
            bytes += o.size();
            if (plugin.testHooks().active()) sentTo.merge(to.getName(), (long) o.size(), Long::sum);
        });
    }

    private void menu(Player to, Player p, int kind, int rows, int flags) {
        send(to, o -> {
            o.writeByte(0);
            o.writeInt(p.getEntityId());
            o.writeByte(kind);
            o.writeByte(rows);
            o.writeByte(flags);
        });
    }

    private void items(Player to, Player p, Live l, List<Integer> slots) {
        if (slots.isEmpty()) return;
        int n = l.last.length - 1;
        send(to, o -> {
            o.writeByte(1);
            o.writeInt(p.getEntityId());
            o.writeByte(slots.size());
            for (int i : slots) {
                o.writeByte(i == n ? ON_CURSOR : i);
                l.looks[i].write(o);
            }
        });
    }

    private void cursor(Player p, Live l) {
        int clicks = l.clicks;
        l.clicks = 0;
        l.moved = false;
        l.cursorAt = System.currentTimeMillis();
        if (l.kind == LiveMenus.NONE) return;
        for (UUID u : l.viewers.keySet()) {
            Player o = Bukkit.getPlayer(u);
            if (o != null && sees(o, p, RANGE)) cursorTo(o, p, l, clicks);
        }
    }

    private void cursorTo(Player o, Player p, Live l, int clicks) {
        send(o, out -> {
            out.writeByte(2);
            out.writeInt(p.getEntityId());
            out.writeShort(l.x);
            out.writeShort(l.y);
            out.writeShort(l.ms);
            out.writeByte(clicks);
            out.writeByte(l.down);
        });
    }

    private void gone(UUID viewer, Player p) {
        Player o = Bukkit.getPlayer(viewer);
        if (o != null) menu(o, p, LiveMenus.NONE, 0, 0);
    }

    /** Their menu is closed for everyone who had it. */
    private void close(Player p, Live l) {
        for (UUID u : l.viewers.keySet()) gone(u, p);
        l.viewers.clear();
        l.kind = LiveMenus.NONE;
        l.top = null;
        l.flow = null;
        l.last = new ItemStack[0];                                // (their items aren't kept past the menu)
        l.looks = new LiveLook[0];
        l.clicks = 0;
        l.moved = false;
    }

    private void stopItems(UUID viewer, UUID of) {
        Live l = all.get(of);
        Seen s = l == null ? null : l.viewers.get(viewer);
        Player o = Bukkit.getPlayer(viewer), p = Bukkit.getPlayer(of);
        if (s == null || !s.items || o == null || p == null || mayRead(o, p)) return;
        s.items = false;
        menu(o, p, l.kind, l.rows, on("sounds") ? 4 : 0);
    }

    // ------------------------------------------------------------------ "name is typing" (the whole server: chat goes to everybody)

    private boolean typing(Player p, Live l) {
        return l.mode == ON && activity.client(p) == ActivityNet.CHAT && System.currentTimeMillis() - l.keysAt < TYPING_MS && !hidden(p);
    }

    private void who() {
        List<Player> typing = new ArrayList<>(0);
        if (on("typing-names")) for (var e : all.entrySet()) {
            Player p = Bukkit.getPlayer(e.getKey());
            if (p != null && typing(p, e.getValue())) typing.add(p);
        }
        long now = System.currentTimeMillis();
        for (var e : all.entrySet()) {
            Live l = e.getValue();
            if (typing.isEmpty() && l.who.isEmpty()) continue;
            Player o = Bukkit.getPlayer(e.getKey());
            if (o == null) continue;
            List<String> names = new ArrayList<>();
            if (watching(o) && activity.world(o)) for (Player p : typing) if (!p.equals(o) && o.canSee(p) && names.size() < 8) names.add(p.getName());
            names.sort(String.CASE_INSENSITIVE_ORDER);
            if (names.equals(l.who) && (names.isEmpty() || now - l.whoAt < WHO_REPEAT_MS)) continue;
            l.who = names;
            l.whoAt = now;
            send(o, out -> {
                out.writeByte(5);
                out.writeByte(names.size());
                for (String s : names) out.writeUTF(s);
            });
        }
    }

    // ------------------------------------------------------------------ the moments it ends, whatever the client says

    @EventHandler(priority = EventPriority.MONITOR)
    void onDeath(PlayerDeathEvent e) {
        stop(e.getEntity());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onWorld(PlayerChangedWorldEvent e) {
        stop(e.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onQuit(PlayerQuitEvent e) {
        stop(e.getPlayer());
        all.remove(e.getPlayer().getUniqueId());
        for (Live l : all.values()) l.viewers.remove(e.getPlayer().getUniqueId());
    }

    private void stop(Player p) {
        Live l = all.get(p.getUniqueId());
        if (l == null) return;
        close(p, l);
        l.keysAt = 0;
    }
}
