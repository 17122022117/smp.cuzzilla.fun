package fun.cuzzilla.smp.polish;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.brigadier.tree.LiteralCommandNode;
import fun.cuzzilla.smp.polish.ShopsApi.Kind;
import fun.cuzzilla.smp.polish.ShopsApi.Request;
import fun.cuzzilla.smp.polish.ShopsApi.Result;
import fun.cuzzilla.smp.polish.ShopsApi.ShopKind;
import fun.cuzzilla.smp.polish.core.ShopLayout;
import fun.cuzzilla.smp.polish.core.ShopText;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.Listener;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.mojang.brigadier.Command.SINGLE_SUCCESS;

/**
 * Chest shops: where the shops are (docs/CHEST-SHOPS-PLAN.md § 3.7). {@code /shops} opens a menu of the listed shops
 * (shops with a shown location nearest first, with distance + direction + coordinates; hidden ones after them, by item:
 * item + price + stock only, no owner, no distance, and their order never follows distance), plus a "My shops" tab
 * (each own shop with its till, and "collect" for a lost one). Tapping a located shop marks it for a few seconds (the
 * ping marker: on screen and on both maps). The web map gets a squaremap layer "Shops" (located + listed only), the
 * stats export a {@code shops} block for Discord (no names at all).
 */
final class ShopDirectory implements Listener {
    private final SmpPolish plugin;
    private final ShopUx ux;
    private final Map<String, String> pinned = new HashMap<>();      // squaremap marker id -> world (what we drew)

    ShopDirectory(SmpPolish plugin, ShopUx ux) {
        this.plugin = plugin;
        this.ux = ux;
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 10, 10);
    }

    // ------------------------------------------------------------------ coalesced refresh (red team 4 + 5)
    // A hopper-fed shop changes every few ticks. Nothing here reacts per change: a change only marks the directory dirty,
    // and a half-second tick refreshes at most once a second from ONE snapshot of all shops (urgently, i.e. on the next
    // tick, when a change can take a location off the maps: settings, ended, lost). Each consumer then acts only when
    // what IT shows changed: a world's marker list (clients), a squaremap pin, an open /shops page.
    static final int SHOPS_MSG = 6, MAX_MARKERS = 300;
    static final long REFRESH_MS = 1000;
    private boolean dirty = true, urgent = true;
    private long lastRefresh;
    private int refreshes;                                                    // test probe: how often it ran
    private List<ShopView> snapshot = List.of();
    private Map<String, List<ShopView>> markersByWorld = Map.of();            // listed + location shown + not lost
    private Map<String, ShopView> onMapsNow = Map.of();                       // the same, by id
    private final Map<String, String> worldSig = new HashMap<>();             // world -> its marker list, as sent
    private final Map<String, Long> worldVersion = new HashMap<>();
    private final Map<java.util.UUID, String> sentMarkers = new HashMap<>();  // player -> "world#version" they have
    private final Map<String, String> pinnedSig = new HashMap<>();            // squaremap id -> what its pin shows

    /** A shop changed: refresh soon (see above). */
    void changed(ShopsApi.ShopChange c) {
        dirty = true;
        if (ShopUx.urgent(c)) urgent = true;
        else if (c.after() != null && onMaps(c.after()) != onMapsNow.containsKey(c.shopId())) urgent = true;   // any other way on/off a map
    }

    private void tick() {
        if (!ux.on()) return;
        long now = plugin.clock().millis();
        if (dirty && (urgent || now - lastRefresh >= REFRESH_MS)) refresh(now);
        sendMarkers();
    }

    private void refresh(long now) {
        dirty = false;
        urgent = false;
        lastRefresh = now;
        refreshes++;
        snapshot = List.copyOf(ux.api.all());
        Map<String, List<ShopView>> byWorld = new HashMap<>();
        for (ShopView v : snapshot) if (onMaps(v)) byWorld.computeIfAbsent(v.world(), k -> new ArrayList<>()).add(v);
        markersByWorld = byWorld;
        Map<String, ShopView> on = new HashMap<>();
        for (List<ShopView> l : byWorld.values()) for (ShopView v : l) on.put(v.id(), v);
        onMapsNow = on;
        java.util.Set<String> worlds = new java.util.HashSet<>(worldSig.keySet());
        worlds.addAll(byWorld.keySet());
        for (String w : worlds) {
            StringBuilder sig = new StringBuilder();
            for (ShopView v : byWorld.getOrDefault(w, List.of())) sig.append(markerLine(v)).append('\n');
            if (!sig.toString().equals(worldSig.get(w))) {
                worldSig.put(w, sig.toString());
                worldVersion.merge(w, 1L, Long::sum);
            }
        }
        redrawMap();
        for (ShopUx.Menu m : ux.directoryMenus()) rerender(m);
    }

    private boolean onMaps(ShopView v) {
        World w = Bukkit.getWorld(v.world());
        return w != null && v.listed() && v.showLocation() && !v.lost() && plugin.settings().play(w);
    }

    private static String markerLine(ShopView v) {
        ShopText.Display d = ShopDisplays.text(v);
        String label = d.top();
        return v.id() + "|" + v.x() + "|" + v.z() + "|" + d.live() + "|" + (label.length() > 48 ? label.substring(0, 47) + "…" : label);
    }

    // ------------------------------------------------------------------ the client's maps (smp:qol 6 SHOPS)
    /**
     * Every half second: a helloed player whose list is stale (new connection, another dimension, that dimension's list
     * changed) gets the listed, location-shown shops of their dimension (never a hidden one), nearest first, at most 300.
     */
    private void sendMarkers() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (plugin.qolNet() == null || !plugin.qolNet().helloed(p)) continue;
            String world = p.getWorld().getName();
            String want = world + "#" + worldVersion.getOrDefault(world, 0L);
            if (want.equals(sentMarkers.get(p.getUniqueId()))) continue;
            List<ShopView> l = plugin.settings().play(p.getWorld())
                    ? new ArrayList<>(markersByWorld.getOrDefault(world, List.of())) : new ArrayList<>();
            double px = p.getX(), pz = p.getZ();
            l.sort(java.util.Comparator.comparingDouble(v -> Math.hypot(v.x() - px, v.z() - pz)));
            List<ShopView> send = l.size() > MAX_MARKERS ? l.subList(0, MAX_MARKERS) : l;
            sentMarkers.put(p.getUniqueId(), want);
            plugin.qolNet().send(p, o -> {
                o.writeByte(SHOPS_MSG);
                o.writeShort(send.size());
                for (ShopView v : send) {
                    ShopText.Display d = ShopDisplays.text(v);
                    String label = d.top();
                    o.writeInt(v.x());
                    o.writeInt(v.z());
                    o.writeByte(d.live() ? 1 : 0);
                    o.writeUTF(label.length() > 48 ? label.substring(0, 47) + "…" : label);
                }
            });
        }
        sentMarkers.keySet().removeIf(u -> Bukkit.getPlayer(u) == null);
    }

    int refreshes() { return refreshes; }

    /** Test reset: the next tick works everything out again (the core's own reset fires no change). */
    void reset() {
        dirty = true;
        urgent = true;
    }

    private int renders, builds;                       // test probes: /shops pages that changed / that were worked out

    int renders() { return renders; }

    int builds() { return builds; }

    /** Test hook: what each player was last sent. */
    Map<String, String> markerState() {
        Map<String, String> m = new HashMap<>();
        sentMarkers.forEach((u, v) -> { Player p = Bukkit.getPlayer(u); if (p != null) m.put(p.getName(), v); });
        return m;
    }

    LiteralCommandNode<CommandSourceStack> node() {
        return Commands.literal("shops")
                .requires(s -> s.getSender().hasPermission("smppolish.shops") && s.getExecutor() instanceof Player)
                .executes(c -> {
                    open((Player) c.getSource().getExecutor(), false);
                    return SINGLE_SUCCESS;
                })
                .build();
    }

    /** Same group of worlds as the player (the season vs the test plot): shops elsewhere aren't listed. */
    private boolean sameGroup(Player p, ShopView v) {
        World w = Bukkit.getWorld(v.world());
        return w != null && plugin.settings().play(w) && plugin.settings().testPlot(w) == plugin.settings().testPlot(p.getWorld());
    }

    /** The last snapshot (at most a second old), or a fresh one before the first refresh. */
    private List<ShopView> current() {
        if (lastRefresh == 0) refresh(plugin.clock().millis());
        return snapshot;
    }

    private List<ShopView> listed(Player p) {
        List<ShopView> l = new ArrayList<>();
        for (ShopView v : current()) if (v.listed() && !v.lost() && sameGroup(p, v)) l.add(v);
        return l;
    }

    void open(Player p, boolean mine) {
        if (!ux.on() || !plugin.settings().play(p.getWorld())) {
            ux.bar(p, "shops-ux-dir-off");
            return;
        }
        if (dirty) refresh(plugin.clock().millis());                 // opening (a player's tap) always shows the latest
        ShopUx.Menu m = new ShopUx.Menu(ShopUx.MenuType.DIRECTORY, p.getUniqueId(), null);
        m.mine = mine;
        m.inv = Bukkit.createInventory(m, ShopLayout.SIZE, ux.text(mine ? "shops-ux-dir-mine-title" : "shops-ux-dir-title"));
        render(p, m);
        ux.showMenu(p, m);
    }

    /** An open /shops page catches up; only slots whose item really changed are written (and sent). */
    void rerender(ShopUx.Menu m) {
        Player p = Bukkit.getPlayer(m.viewer);
        if (p != null && ux.menuOf(p) == m) render(p, m);
    }

    private List<ShopView> entries(Player p, boolean mine) {
        if (mine) {
            List<ShopView> l = new ArrayList<>(ux.api.of(p.getUniqueId()));
            l.sort((a, b) -> Boolean.compare(b.lost(), a.lost()));     // lost ones first: they need a tap
            return l;
        }
        List<ShopView> all = listed(p);
        Map<String, ShopView> byId = new HashMap<>();
        List<ShopText.Entry> es = new ArrayList<>();
        Location at = p.getLocation();
        for (ShopView v : all) {
            byId.put(v.id(), v);
            boolean located = v.showLocation() && v.world().equals(p.getWorld().getName());
            String item = v.sellTemplate() == null ? "showcase" : ShopDisplays.name(v.sellTemplate());
            es.add(new ShopText.Entry(v.id(), located, v.x() + 0.5 - at.getX(), v.z() + 0.5 - at.getZ(), item,
                    ShopDisplays.left(v) > 0 && !v.paused() && !v.frozen()));
        }
        List<ShopView> out = new ArrayList<>();
        for (ShopText.Entry e : ShopText.order(es)) out.add(byId.get(e.id()));
        return out;
    }

    private void render(Player p, ShopUx.Menu m) {
        builds++;
        List<ShopView> es = entries(p, m.mine);
        m.page = ShopLayout.clampPage(m.page, es.size());
        ItemStack[] want = new ItemStack[ShopLayout.SIZE];
        String[] ids = new String[ShopLayout.SIZE];
        int from = m.page * ShopLayout.LIST_PAGE;
        for (int raw = 0; raw < ShopLayout.LIST_PAGE; raw++) {
            int i = from + raw;
            if (i >= es.size()) continue;
            ShopView v = es.get(i);
            want[raw] = m.mine ? mineIcon(v) : entryIcon(p, v);
            ids[raw] = v.id();
        }
        for (int raw = ShopLayout.LIST_PAGE; raw < ShopLayout.SIZE; raw++) want[raw] = ShopUx.pane();
        if (m.page > 0) want[ShopLayout.L_PREV] = ShopUx.buttonItem(Material.ARROW, "previous page", List.of());
        if (m.page < ShopLayout.listPages(es.size()) - 1) want[ShopLayout.L_NEXT] = ShopUx.buttonItem(Material.ARROW, "next page", List.of());
        want[ShopLayout.L_ALL] = ShopUx.buttonItem(Material.COMPASS, (m.mine ? "" : "▶ ") + "All shops", List.of());
        want[ShopLayout.L_MINE] = ShopUx.buttonItem(Material.CHEST, (m.mine ? "▶ " : "") + "My shops", List.of());
        String info = es.isEmpty() ? (m.mine ? "you have no shop yet" : "no shops listed yet")
                : es.size() + (es.size() == 1 ? " shop" : " shops");
        want[ShopLayout.L_INFO] = ShopUx.buttonItem(Material.OAK_SIGN, info, List.of(
                ShopUx.plain(m.mine ? "tap a shop to mark it · a lost one: tap to collect" : "tap a shop to mark it on your screen", Brand.IRON),
                ShopUx.plain("craft a Shop Sign (sign + gold ingot) to open one", Brand.IRON)));
        boolean any = false;
        for (int raw = 0; raw < ShopLayout.SIZE; raw++) {
            m.shown[raw] = raw < ShopLayout.LIST_PAGE ? ids[raw] : null;
            ItemStack had = m.inv.getItem(raw);
            if (java.util.Objects.equals(had == null || had.isEmpty() ? null : had, want[raw])) continue;
            m.inv.setItem(raw, want[raw]);
            any = true;
        }
        if (any) renders++;
    }

    private static ItemStack baseIcon(ShopView v) {
        ItemStack src = v.kind() == ShopKind.SHOWCASE
                ? (v.listings().isEmpty() ? new ItemStack(Material.CHEST) : v.listings().get(0).item())
                : v.sellTemplate();
        return ShopDisplays.lookOnly(src == null ? new ItemStack(Material.CHEST) : src);
    }

    /** "All shops": item + price + stock; owner, distance, direction and coordinates only for located shops. */
    private ItemStack entryIcon(Player p, ShopView v) {
        ItemStack icon = baseIcon(v);
        ShopText.Display d = ShopDisplays.text(v);
        List<Component> lore = new ArrayList<>();
        lore.add(ShopUx.plain(d.bottom(), d.live() ? Brand.GLOW : Brand.IRON));
        boolean located = v.showLocation() && v.world().equals(p.getWorld().getName());
        if (located) {
            double dx = v.x() + 0.5 - p.getX(), dz = v.z() + 0.5 - p.getZ();
            lore.add(ShopUx.plain(ShopText.distance(Math.hypot(dx, dz)) + " " + ShopText.compass(dx, dz) + " · x " + v.x() + " · z " + v.z(), Brand.IRON));
            lore.add(ShopUx.plain(ShopText.clean(v.ownerName()) + "'s shop · tap to mark it", Brand.IRON));
        } else if (v.showLocation()) {
            lore.add(ShopUx.plain(ShopText.clean(v.ownerName()) + "'s shop · in another dimension", Brand.IRON));
        } else {
            lore.add(ShopUx.plain("the owner keeps its location to themselves", Brand.IRON));
        }
        icon.editMeta(m -> {
            m.displayName(ShopUx.plain(d.top(), Brand.TEXT));
            m.lore(lore);
        });
        return icon;
    }

    private ItemStack mineIcon(ShopView v) {
        ItemStack icon = baseIcon(v);
        List<Component> lore = new ArrayList<>();
        if (v.lost()) {
            lore.add(ShopUx.plain((v.state().evicted ? "sent back to you" : "its chest is gone") + " · tap to collect everything", Brand.EMBER));
        } else {
            ShopText.Display d = ShopDisplays.text(v);
            lore.add(ShopUx.plain(d.bottom(), d.live() ? Brand.GLOW : Brand.IRON));
            if (v.tillCount() > 0) lore.add(ShopUx.plain("till: " + v.tillCount() + " items" + (v.kind() == ShopKind.BUY ? " (budget)" : " waiting"), Brand.EMBER));
            lore.add(ShopUx.plain("x " + v.x() + " · y " + v.y() + " · z " + v.z() + (v.listed() ? "" : " · not listed")
                    + (v.showLocation() ? "" : " · location hidden"), Brand.IRON));
        }
        String top = ShopDisplays.text(v).top();
        icon.editMeta(m -> {
            m.displayName(ShopUx.plain(top, Brand.TEXT));
            m.lore(lore);
        });
        return icon;
    }

    void click(Player p, ShopUx.Menu m, int raw) {
        if (raw == ShopLayout.L_PREV) { m.page--; render(p, m); return; }
        if (raw == ShopLayout.L_NEXT) { m.page++; render(p, m); return; }
        if (raw == ShopLayout.L_MINE && !m.mine) { m.mine = true; m.page = 0; render(p, m); return; }
        if (raw == ShopLayout.L_ALL && m.mine) { m.mine = false; m.page = 0; render(p, m); return; }
        if (raw < 0 || raw >= ShopLayout.LIST_PAGE || m.shown[raw] == null) return;
        ShopView v = ux.api.view(m.shown[raw]);
        if (v == null) { render(p, m); return; }
        if (m.mine && v.lost() && p.getUniqueId().equals(v.owner())) {
            Result r = ux.run(p, Request.simple(Kind.COLLECT_LOST, v.id(), ux.api.issueNonce(p, v.id())), v, null);
            ux.say(p, r);
            render(p, m);
            return;
        }
        boolean mineShop = p.getUniqueId().equals(v.owner());
        if (!mineShop && (!v.showLocation() || !v.world().equals(p.getWorld().getName()))) return;   // hidden: nothing to mark
        if (mineShop && !v.world().equals(p.getWorld().getName())) return;
        p.closeInventory();
        PingNet.mark(plugin, p, v.x(), v.y() + 1, v.z(), "shop: " + ShopDisplays.text(v).top());
        ux.bar(p, "shops-ux-dir-marked");
    }

    // ------------------------------------------------------------------ the web map (squaremap layer "Shops")
    /** Pins exactly the shops on the maps; a pin is (re)drawn only when what it shows changed, removed when it left. */
    void redrawMap() {
        if (!Bukkit.getPluginManager().isPluginEnabled("squaremap")) return;
        try {
            Map<String, ShopView> want = new HashMap<>();
            for (List<ShopView> l : markersByWorld.values()) for (ShopView v : l) want.put(v.id(), v);
            for (Map.Entry<String, String> e : List.copyOf(pinned.entrySet())) {
                ShopView v = want.get(e.getKey());
                if (v != null && v.world().equals(e.getValue())) continue;
                World w = Bukkit.getWorld(e.getValue());
                if (w != null) ShopMarkers.clear(w, e.getKey());
                pinned.remove(e.getKey());
                pinnedSig.remove(e.getKey());
            }
            for (ShopView v : want.values()) {
                ShopText.Display d = ShopDisplays.text(v);
                String tip = d.top() + " · " + d.bottom();
                String sig = v.x() + "|" + v.z() + "|" + tip;
                if (sig.equals(pinnedSig.get(v.id()))) continue;
                ShopMarkers.show(Bukkit.getWorld(v.world()), v.id(), v.x(), v.z(), tip);
                pinned.put(v.id(), v.world());
                pinnedSig.put(v.id(), sig);
            }
        } catch (RuntimeException | LinkageError ex) {
            plugin.getLogger().fine("shops: web map layer unavailable: " + ex);
        }
    }

    Map<String, String> mapState() {
        return Map.copyOf(pinned);
    }

    /** Test probe: what squaremap's layer itself holds, per world (empty without squaremap). */
    Map<String, List<String>> layerState() {
        Map<String, List<String>> m = new HashMap<>();
        if (!Bukkit.getPluginManager().isPluginEnabled("squaremap")) return m;
        try {
            for (World w : Bukkit.getWorlds()) {
                List<String> keys = ShopMarkers.layerKeys(w);
                if (!keys.isEmpty()) m.put(w.getName(), keys);
            }
        } catch (RuntimeException | LinkageError ex) {
            m.put("error", List.of(String.valueOf(ex)));
        }
        return m;
    }

    // ------------------------------------------------------------------ the stats export (Discord /shops)
    /** Listed, not lost, in the season worlds (or the plot in the test phase): item, price, state, rough area; no names. */
    /** The Discord / stats page rows (StatsExport, every few minutes): from the last snapshot. */
    JsonArray export() {
        JsonArray out = new JsonArray();
        for (ShopView v : current()) {
            World w = Bukkit.getWorld(v.world());
            if (w == null || !v.listed() || v.lost() || !plugin.settings().play(w)) continue;
            if (v.kind() == ShopKind.SHOWCASE) {
                for (ShopView.Listing l : v.listings()) out.add(row(v, w, "showcase", ShopDisplays.name(l.item()),
                        l.item().getAmount(), ShopDisplays.name(l.payItem()), l.price(), 1));
                continue;
            }
            if (v.sellTemplate() == null || v.payTemplate() == null) continue;
            out.add(row(v, w, v.kind() == ShopKind.BUY ? "buy" : "sell", ShopDisplays.name(v.sellTemplate()),
                    v.amount(), ShopDisplays.name(v.payTemplate()), v.price(), ShopDisplays.left(v)));
        }
        return out;
    }

    private static JsonObject row(ShopView v, World w, String kind, String item, long count, String pay,
                                  long price, long left) {
        JsonObject o = new JsonObject();
        o.addProperty("kind", kind);
        o.addProperty("item", item);
        o.addProperty("count", count);
        o.addProperty("pay", pay);
        o.addProperty("price", price);
        String state = v.frozen() ? "closed" : v.paused() || v.tillFull() && v.kind() != ShopKind.BUY ? "paused"
                : left <= 0 ? "sold out" : "open";
        o.addProperty("state", state);
        o.addProperty("left", Math.max(0, left));
        if (v.showLocation()) {
            Location spawn = w.getSpawnLocation();
            String area = switch (w.getEnvironment()) {
                case NETHER -> "in the nether";
                case THE_END -> "in the end";
                default -> ShopText.area(v.x() - spawn.getX(), v.z() - spawn.getZ());
            };
            o.addProperty("area", area);
        }
        return o;
    }
}
