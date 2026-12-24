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
        Bukkit.getScheduler().runTaskTimer(plugin, this::sendMarkers, 10, 10);
    }

    // ------------------------------------------------------------------ the client's maps (smp:qol 6 SHOPS)
    static final int SHOPS_MSG = 6, MAX_MARKERS = 300;
    private long markersVersion = 1;
    private final Map<java.util.UUID, String> sentMarkers = new HashMap<>();   // player -> "world#version" they have

    /**
     * Every half second: a helloed player whose list is stale (new connection, another dimension, a shop changed) gets
     * the listed, location-shown shops of their dimension (never a hidden one), nearest first, at most 300.
     */
    private void sendMarkers() {
        if (!ux.on()) return;
        if (mapDirty) { mapDirty = false; redrawMap(); }
        Map<String, List<ShopView>> byWorld = null;
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (plugin.qolNet() == null || !plugin.qolNet().helloed(p)) continue;
            String want = p.getWorld().getName() + "#" + markersVersion;
            if (want.equals(sentMarkers.get(p.getUniqueId()))) continue;
            if (byWorld == null) {
                byWorld = new HashMap<>();
                for (ShopView v : ux.api.all()) {
                    World w = Bukkit.getWorld(v.world());
                    if (w == null || !v.listed() || !v.showLocation() || v.lost() || !plugin.settings().play(w)) continue;
                    byWorld.computeIfAbsent(v.world(), k -> new ArrayList<>()).add(v);
                }
            }
            List<ShopView> l = new ArrayList<>(byWorld.getOrDefault(p.getWorld().getName(), List.of()));
            if (!plugin.settings().play(p.getWorld())) l.clear();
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

    private List<ShopView> listed(Player p) {
        List<ShopView> l = new ArrayList<>();
        for (ShopView v : ux.api.all()) if (v.listed() && !v.lost() && sameGroup(p, v)) l.add(v);
        return l;
    }

    void open(Player p, boolean mine) {
        if (!ux.on() || !plugin.settings().play(p.getWorld())) {
            ux.bar(p, "shops-ux-dir-off");
            return;
        }
        ShopUx.Menu m = new ShopUx.Menu(ShopUx.MenuType.DIRECTORY, p.getUniqueId(), null);
        m.mine = mine;
        m.inv = Bukkit.createInventory(m, ShopLayout.SIZE, ux.text(mine ? "shops-ux-dir-mine-title" : "shops-ux-dir-title"));
        render(p, m);
        ux.showMenu(p, m);
    }

    void rerender(ShopUx.Menu m) {
        Player p = Bukkit.getPlayer(m.viewer);
        if (p != null && ux.menuOf(p) == m) render(p, m);
    }

    private boolean mapDirty = true;

    /** A shop changed: the client maps and the web map catch up within half a second (one redraw per batch). */
    void changed(ShopsApi.ShopChange c) {
        mapDirty = true;
        markersVersion++;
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
        List<ShopView> es = entries(p, m.mine);
        m.page = ShopLayout.clampPage(m.page, es.size());
        Arrays.fill(m.shown, null);
        int from = m.page * ShopLayout.LIST_PAGE;
        for (int raw = 0; raw < ShopLayout.LIST_PAGE; raw++) {
            int i = from + raw;
            if (i >= es.size()) { m.inv.setItem(raw, null); continue; }
            ShopView v = es.get(i);
            m.inv.setItem(raw, m.mine ? mineIcon(v) : entryIcon(p, v));
            m.shown[raw] = v.id();
        }
        for (int raw = ShopLayout.LIST_PAGE; raw < ShopLayout.SIZE; raw++) m.inv.setItem(raw, ShopUx.pane());
        if (m.page > 0) m.inv.setItem(ShopLayout.L_PREV, ShopUx.buttonItem(Material.ARROW, "previous page", List.of()));
        if (m.page < ShopLayout.listPages(es.size()) - 1) m.inv.setItem(ShopLayout.L_NEXT, ShopUx.buttonItem(Material.ARROW, "next page", List.of()));
        m.inv.setItem(ShopLayout.L_ALL, ShopUx.buttonItem(Material.COMPASS, (m.mine ? "" : "▶ ") + "All shops", List.of()));
        m.inv.setItem(ShopLayout.L_MINE, ShopUx.buttonItem(Material.CHEST, (m.mine ? "▶ " : "") + "My shops", List.of()));
        String info = es.isEmpty() ? (m.mine ? "you have no shop yet" : "no shops listed yet")
                : es.size() + (es.size() == 1 ? " shop" : " shops");
        m.inv.setItem(ShopLayout.L_INFO, ShopUx.buttonItem(Material.OAK_SIGN, info, List.of(
                ShopUx.plain(m.mine ? "tap a shop to mark it · a lost one: tap to collect" : "tap a shop to mark it on your screen", Brand.IRON),
                ShopUx.plain("craft a Shop Sign (sign + gold ingot) to open one", Brand.IRON))));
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
            lore.add(ShopUx.plain("its chest is gone · tap to collect everything", Brand.EMBER));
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
    void redrawMap() {
        if (!Bukkit.getPluginManager().isPluginEnabled("squaremap")) return;
        try {
            Map<String, String> want = new HashMap<>();
            List<ShopView> shown = new ArrayList<>();
            for (ShopView v : ux.api.all()) {
                World w = Bukkit.getWorld(v.world());
                if (w == null || !v.listed() || !v.showLocation() || v.lost() || !plugin.settings().play(w)) continue;
                want.put(v.id(), v.world());
                shown.add(v);
            }
            for (Map.Entry<String, String> e : List.copyOf(pinned.entrySet())) {
                if (want.containsKey(e.getKey())) continue;
                World w = Bukkit.getWorld(e.getValue());
                if (w != null) ShopMarkers.clear(w, e.getKey());
                pinned.remove(e.getKey());
            }
            for (ShopView v : shown) {
                World w = Bukkit.getWorld(v.world());
                ShopMarkers.show(w, v.id(), v.x(), v.z(), ShopDisplays.text(v).top() + " · " + ShopDisplays.text(v).bottom());
                pinned.put(v.id(), v.world());
            }
        } catch (RuntimeException | LinkageError ex) {
            plugin.getLogger().fine("shops: web map layer unavailable: " + ex);
        }
    }

    Map<String, String> mapState() {
        return Map.copyOf(pinned);
    }

    // ------------------------------------------------------------------ the stats export (Discord /shops)
    /** Listed, not lost, in the season worlds (or the plot in the test phase): item, price, state, rough area; no names. */
    JsonArray export() {
        JsonArray out = new JsonArray();
        for (ShopView v : ux.api.all()) {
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
