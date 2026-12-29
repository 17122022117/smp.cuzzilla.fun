package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.ShopsApi.Kind;
import fun.cuzzilla.smp.polish.ShopsApi.Request;
import fun.cuzzilla.smp.polish.ShopsApi.Result;
import fun.cuzzilla.smp.polish.core.ShopText;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.Statistic;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.io.File;
import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;

/**
 * Chest shops: what the owner hears (docs/CHEST-SHOPS-PLAN.md § 3.6) plus the season numbers and the discovery hints.
 * <ul>
 * <li>Owner online: one chat line per shop per 5 s window ("3 sales: 3× Netherite Ingot, paid 36× Diamond · 2 left"),
 * a soft sound; "sold out" and "till full" once each until it changes.
 * <li>Owner away: counts per shop (never a log of who bought what) → one summary line on their next join.
 * <li>Per player: sales made (as an owner) and buys, for /stats and the stats page; the season firsts (first shop, first
 * sale) through Milestones' own rules.
 * </ul>
 * Its file ({@code shops-away.yml}) holds no items: losing it loses a notice, never a thing. "Sent back to you" isn't in
 * it: that one must not get lost, so the shop's own file says whether its owner has been told.
 */
final class ShopNotes implements Listener {
    static final long WINDOW_MS = 5000;

    private final SmpPolish plugin;
    private final ShopUx ux;
    private final File file;
    private final Map<String, ShopText.Batch> batches = new LinkedHashMap<>();       // shop id -> this window's sales
    private final Map<String, UUID> batchOwner = new HashMap<>();
    private final Map<UUID, ShopText.Away> away = new HashMap<>();
    private final Map<UUID, Set<String>> awayNotes = new HashMap<>();                 // "sold out" / "till full" while away
    private final Map<UUID, long[]> counters = new HashMap<>();                       // {sales as owner, buys}
    private final Map<String, Set<String>> flagged = new HashMap<>();                 // shop -> notes already sent
    private final Set<UUID> firstSalePending = new HashSet<>();
    private final Set<UUID> settled = new HashSet<>();                                // online, and past the welcome lines
    private boolean saveQueued;

    ShopNotes(SmpPolish plugin, ShopUx ux) {
        this.plugin = plugin;
        this.ux = ux;
        this.file = new File(plugin.getDataFolder(), "shops-away.yml");
        load();
        for (Player p : Bukkit.getOnlinePlayers()) settled.add(p.getUniqueId());
        Bukkit.getScheduler().runTaskTimer(plugin, this::flush, 20, 20);
        Bukkit.getScheduler().runTaskTimer(plugin, this::playHints, 1200, 1200);
    }

    // ------------------------------------------------------------------ after a committed request (ShopUx.run)
    void after(Player actor, Request req, Result r, ShopView before, ShopUx.Offer o) {
        ShopView after = r.after() != null ? r.after() : ux.api.view(req.shopId() == null ? "" : req.shopId());
        if (req.kind() == Kind.SETUP) {
            if (after != null) plugin.milestonesShop("shop", actor);
            return;
        }
        if (req.kind() != Kind.BUY && req.kind() != Kind.SELL_TO_SHOP || before == null || r.count() <= 0) return;
        ShopText.Kind kind = ShopDisplays.kind(before);
        String item, pay;
        long items, paid;
        if (req.listingId() != null && o != null) {          // a showcase listing: its own count and price
            item = before.listings().stream().filter(l -> l.id().equals(req.listingId())).findFirst()
                    .map(l -> ShopDisplays.name(l.item())).orElse("item");
            pay = o.listingPay();
            items = o.listingCount();
            paid = o.listingPrice();
        } else {
            item = before.sellTemplate() == null ? "item" : ShopDisplays.name(before.sellTemplate());
            pay = before.payTemplate() == null ? "item" : ShopDisplays.name(before.payTemplate());
            items = r.count() * before.amount();
            paid = r.count() * before.price();
        }
        UUID owner = before.owner();
        counters.computeIfAbsent(owner, k -> new long[2])[0] += r.count();
        counters.computeIfAbsent(actor.getUniqueId(), k -> new long[2])[1] += r.count();
        ShopText.Batch b = batches.get(before.id());
        if (b == null) {
            b = new ShopText.Batch(kind, item, pay, plugin.clock().millis());
            batches.put(before.id(), b);
            batchOwner.put(before.id(), owner);
        }
        b.add(items, paid);
        b.sales += (int) Math.min(Integer.MAX_VALUE, r.count() - 1);   // one request can be several sales (buy max)
        Player op = Bukkit.getPlayer(owner);
        if (op != null) {
            plugin.hints().offer(op, "shops-sold");
            plugin.milestonesShop("sale", op);
        } else {
            firstSalePending.add(owner);
        }
        queueSave();
    }

    /** Sold out / till full: once each per shop until it changes back. */
    void changed(ShopsApi.ShopChange c) {
        ShopView v = c.after();
        if (v == null) { flagged.remove(c.shopId()); return; }
        if (v.lost()) {
            Player op = c.type() == ShopsApi.ChangeType.LOST ? Bukkit.getPlayer(v.owner()) : null;
            if (op != null) tellSentBack(op);
            return;                                           // (nothing to sell in, nothing sold out)
        }
        Set<String> f = flagged.computeIfAbsent(c.shopId(), k -> new HashSet<>());
        note(v, f, "soldout", v.kind() == ShopsApi.ShopKind.SELL && v.salesLeft() == 0
                || v.kind() == ShopsApi.ShopKind.BUY && Math.min(v.roomFor(), v.budgetFor()) == 0);
        note(v, f, "tillfull", v.tillFull());
    }

    private void note(ShopView v, Set<String> f, String what, boolean now) {
        if (!now) { f.remove(what); return; }
        if (!f.add(what) || v.sales() == 0) return;          // a brand-new empty shop isn't "sold out"
        Player op = Bukkit.getPlayer(v.owner());
        String key = "shops-ux-note-" + what + (v.kind() == ShopsApi.ShopKind.BUY ? "-buy" : "");
        if (op != null) {
            plugin.messenger().send(op, key, Messenger.Channel.CHAT, ShopUx.ph("shop", where(v)));
        } else {
            awayNotes.computeIfAbsent(v.owner(), k -> new HashSet<>()).add(what);
            queueSave();
        }
    }

    /** Their shops that a base owner sent back: one line each, once. Said first, then written down in the shop's own file:
     *  a crash in between says it twice, it is never lost. (While nothing can be written, e.g. a backup, it waits.) */
    void tellSentBack(Player p) {
        for (ShopView v : ux.api.untold(p.getUniqueId())) {
            plugin.messenger().send(p, "shops-ux-note-sentback", Messenger.Channel.CHAT, ShopUx.ph("shop", where(v)));
            ux.api.told(v.id());
        }
    }

    static String where(ShopView v) {
        String item = v.sellTemplate() == null ? "showcase" : ShopDisplays.name(v.sellTemplate());
        return item + " at " + v.x() + " " + v.y() + " " + v.z();
    }

    /** Every second: windows older than 5 s become one chat line (or the away summary when the owner left). */
    private void flush() {
        for (UUID u : settled) if (Bukkit.getPlayer(u) instanceof Player p) tellSentBack(p);
        long now = plugin.clock().millis();
        for (String id : java.util.List.copyOf(batches.keySet())) {
            ShopText.Batch b = batches.get(id);
            if (now - b.since < WINDOW_MS) continue;
            batches.remove(id);
            UUID owner = batchOwner.remove(id);
            Player op = owner == null ? null : Bukkit.getPlayer(owner);
            ShopView v = ux.api.view(id);
            if (op != null) {
                String left = v == null ? "" : v.kind() == ShopsApi.ShopKind.BUY ? "room for " + Math.min(v.roomFor(), v.budgetFor())
                        : v.kind() == ShopsApi.ShopKind.SHOWCASE ? v.listings().size() + " left" : ShopDisplays.left(v) + " left";
                plugin.messenger().send(op, "shops-ux-sales", Messenger.Channel.CHAT, ShopUx.ph("what", b.what()), ShopUx.ph("left", left));
                op.playSound(op.getLocation(), Sound.BLOCK_NOTE_BLOCK_CHIME, 0.4f, 1.8f);
            } else if (owner != null) {
                away.computeIfAbsent(owner, k -> new ShopText.Away()).add(id, b.sales, b.items);
                queueSave();
            }
        }
    }

    @EventHandler
    void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        Bukkit.getScheduler().runTaskLater(plugin, () -> {   // after the welcome lines (Mailboxes waits 80)
            if (!p.isOnline()) return;
            UUID u = p.getUniqueId();
            settled.add(u);                                  // (what was sent back: flush, within a second)
            ShopText.Away a = away.remove(u);
            Set<String> n = awayNotes.remove(u);
            boolean tills = ux.api.of(u).stream().anyMatch(v -> v.tillCount() > 0 && v.kind() != ShopsApi.ShopKind.BUY);
            if (a != null && !a.empty())
                plugin.messenger().send(p, tills ? "shops-ux-away-tills" : "shops-ux-away", Messenger.Channel.CHAT, ShopUx.ph("what", a.what()));
            if (n != null && !n.isEmpty())
                plugin.messenger().send(p, "shops-ux-away-notes", Messenger.Channel.CHAT,
                        ShopUx.ph("what", String.join(" · ", n.stream().sorted().map(x -> x.equals("soldout") ? "a shop sold out"
                                : "a till is full").toList())));
            if (firstSalePending.remove(u)) plugin.milestonesShop("sale", p);
            if (a != null || n != null) queueSave();
        }, 100);
    }

    @EventHandler
    void onQuit(PlayerQuitEvent e) { settled.remove(e.getPlayer().getUniqueId()); }

    // ------------------------------------------------------------------ hints (owner rule: once, never in the face)
    /** After an hour of play: craft a Shop Sign (only for players without a shop). */
    private void playHints() {
        if (!ux.on()) return;
        int after = plugin.settings().merged().getInt("shops.hint-after-minutes", 60);
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (!plugin.settings().play(p.getWorld()) || plugin.hints().seen(p, "shops")) continue;
            if (!ux.api.of(p.getUniqueId()).isEmpty()) continue;
            if (p.getStatistic(Statistic.PLAY_ONE_MINUTE) / 1200 >= after) plugin.hints().offer(p, "shops");
        }
    }

    void playHintsNow() { playHints(); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onCraft(CraftItemEvent e) {
        if (ux.api.isShopSign(e.getRecipe().getResult()) && e.getWhoClicked() instanceof Player p)
            plugin.hints().offerAfterScreen(p, "shops-crafted");
    }

    // ------------------------------------------------------------------ numbers
    long sales(UUID u) { long[] c = counters.get(u); return c == null ? 0 : c[0]; }
    long buys(UUID u) { long[] c = counters.get(u); return c == null ? 0 : c[1]; }

    // ------------------------------------------------------------------ persistence (no items in here)
    private void load() {
        SafeYaml.Loaded l = SafeYaml.load(file, plugin.getLogger());
        if (l.broken()) return;                              // only notices and counters: start fresh, the file is kept aside
        YamlConfiguration y = l.yaml();
        ConfigurationSection a = y.getConfigurationSection("away");
        if (a != null) for (String k : a.getKeys(false)) {
            try {
                ShopText.Away x = new ShopText.Away();
                ConfigurationSection s = a.getConfigurationSection(k);
                for (String shop : s.getKeys(false)) x.add(shop, s.getLong(shop + ".sales"), s.getLong(shop + ".items"));
                away.put(UUID.fromString(k), x);
            } catch (RuntimeException ex) {
                plugin.getLogger().log(Level.WARNING, "shops-away.yml: unreadable summary " + k, ex);
            }
        }
        ConfigurationSection n = y.getConfigurationSection("notes");
        if (n != null) for (String k : n.getKeys(false)) {
            try { awayNotes.put(UUID.fromString(k), new HashSet<>(n.getStringList(k))); } catch (RuntimeException ignored) { }
        }
        ConfigurationSection c = y.getConfigurationSection("counters");
        if (c != null) for (String k : c.getKeys(false)) {
            try { counters.put(UUID.fromString(k), new long[] {c.getLong(k + ".sales"), c.getLong(k + ".buys")}); } catch (RuntimeException ignored) { }
        }
        for (String k : y.getStringList("first-sale-pending")) {
            try { firstSalePending.add(UUID.fromString(k)); } catch (RuntimeException ignored) { }
        }
    }

    private void queueSave() {
        if (saveQueued) return;
        saveQueued = true;
        Bukkit.getScheduler().runTaskLater(plugin, () -> { saveQueued = false; save(); }, 40);
    }

    void save() {
        YamlConfiguration y = new YamlConfiguration();
        away.forEach((u, a) -> a.raw().forEach((shop, v) -> {
            y.set("away." + u + "." + shop + ".sales", v[0]);
            y.set("away." + u + "." + shop + ".items", v[1]);
        }));
        awayNotes.forEach((u, n) -> y.set("notes." + u, n.stream().sorted().toList()));
        counters.forEach((u, c) -> { y.set("counters." + u + ".sales", c[0]); y.set("counters." + u + ".buys", c[1]); });
        y.set("first-sale-pending", firstSalePending.stream().map(UUID::toString).sorted().toList());
        try {
            SafeYaml.save(y, file);
        } catch (IOException ex) {
            plugin.getLogger().log(Level.WARNING, "could not save " + file, ex);
        }
    }

    void reset() {
        batches.clear(); batchOwner.clear(); away.clear(); awayNotes.clear(); counters.clear(); flagged.clear();
        firstSalePending.clear();
        save();
    }

    /** Test hook: end every open window now (the e2e doesn't wait 5 s per check). */
    void flushNow() {
        long now = plugin.clock().millis();
        Map<String, ShopText.Batch> copy = new LinkedHashMap<>(batches);
        batches.clear();
        copy.forEach((id, b) -> {
            ShopText.Batch aged = new ShopText.Batch(b.kind, b.item, b.pay, now - WINDOW_MS);
            aged.sales = b.sales; aged.items = b.items; aged.paid = b.paid;
            batches.put(id, aged);
        });
        flush();
    }
}
