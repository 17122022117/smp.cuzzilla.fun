package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.ShopsApi.Kind;
import fun.cuzzilla.smp.polish.ShopsApi.Request;
import fun.cuzzilla.smp.polish.ShopsApi.Result;
import fun.cuzzilla.smp.polish.ShopsApi.SettingsSpec;
import fun.cuzzilla.smp.polish.ShopsApi.SetupSpec;
import fun.cuzzilla.smp.polish.ShopsApi.ShopKind;
import fun.cuzzilla.smp.polish.core.ShopLayout;
import fun.cuzzilla.smp.polish.core.ShopLook;
import fun.cuzzilla.smp.polish.core.ShopText;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.dialog.DialogResponseView;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.input.SingleOptionDialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Chest shops, everything players see and touch (worker B; docs/CHEST-SHOPS-PLAN.md § 3): the setup flow, the buyer
 * dialogs, the showcase menu, the owner's menu, settings, close; /shops lives in {@link ShopDirectory}, the floating
 * displays in {@link ShopDisplays}, notifications in {@link ShopNotes}.
 * <p>
 * <b>Nothing here moves an item.</b> Every tap becomes a {@link Request} for {@link ShopsApi#run}, the one transaction
 * (plan § 4), which re-reads the real contents and decides. The menus are button menus: every click and drag in them,
 * top or bottom, is cancelled first and then interpreted. Dialog answers are callbacks bound to the player they were
 * made for, to one offer (with a one-time nonce from {@link ShopsApi#issueNonce}) and are used once; a forged or
 * replayed answer finds no offer and does nothing. Slider numbers are refused unless finite (ShopLayout.total).
 */
final class ShopUx implements Listener {
    private static final ClickCallback.Options ONCE = ClickCallback.Options.builder().uses(1).lifetime(Duration.ofMinutes(10)).build();
    private static final Material[] CURRENCIES = {Material.DIAMOND, Material.EMERALD, Material.IRON_INGOT, Material.GOLD_INGOT,
            Material.NETHERITE_INGOT, Material.COPPER_INGOT, Material.LAPIS_LAZULI, Material.REDSTONE, Material.COAL};

    final SmpPolish plugin;
    final ShopsApi api;
    final ShopDisplays displays;
    final ShopNotes notes;
    final ShopDirectory directory;

    // ------------------------------------------------------------------ per-session state (dropped on quit)
    /** One open dialog offer per player: what its buttons may ask for. Replaced by every new dialog. */
    record Offer(String what, String shopId, long nonce, int termsRev, String listingId, int listingRev, long listingPrice,
                 int listingCount, String listingPay) {}

    /** A setup in progress: which body, what kind, the picked templates (1-count copies, never real items). */
    static final class Setup {
        final Block body;
        final ShopKind kind;
        ItemStack sell, pay;
        Setup(Block body, ShopKind kind) { this.body = body; this.kind = kind; }
    }

    enum MenuType { PICK, OWNER, BROWSE, DIRECTORY }

    /** Every shop screen: a button menu. Holds no items; remembers what each slot showed. */
    static final class Menu implements ShopsApi.ShopScreen {
        final MenuType type;
        final UUID viewer;
        final String shopId;               // OWNER / BROWSE
        ShopLayout.Tab tab = ShopLayout.Tab.STOCK;
        int page;
        boolean mine;                       // DIRECTORY: the "My shops" tab
        final String[] shown = new String[ShopLayout.SIZE];   // fingerprint of the stack / listing / shop id per raw slot
        Inventory inv;
        Menu(MenuType type, UUID viewer, String shopId) { this.type = type; this.viewer = viewer; this.shopId = shopId; }
        @Override public Inventory getInventory() { return inv; }
    }

    private final Map<UUID, Offer> offers = new HashMap<>();
    private final Map<UUID, Setup> setups = new HashMap<>();
    private final Map<UUID, Menu> menus = new HashMap<>();
    private final Map<UUID, String> lastLine = new HashMap<>();     // the result line the next dialog shows on top
    final Map<String, Integer> ignored = new LinkedHashMap<>();       // forged / stale answers, by why (tests)

    ShopUx(SmpPolish plugin, ShopsApi api) {
        this.plugin = plugin;
        this.api = api;
        this.displays = new ShopDisplays(plugin, api);
        this.notes = new ShopNotes(plugin, this);
        this.directory = new ShopDirectory(plugin, this);
        api.setOpener(this::open);
        api.setSetupStarter(this::startSetup);
        api.onChange(this::changed);
        Bukkit.getPluginManager().registerEvents(displays, plugin);
        Bukkit.getPluginManager().registerEvents(notes, plugin);
        Bukkit.getPluginManager().registerEvents(directory, plugin);
        if (plugin.lookNet() != null) plugin.lookNet().shopLines = this::lookLines;
        Bukkit.getScheduler().runTaskTimer(plugin, this::flushMenus, 10, 10);
        hooks();
    }

    boolean on() {
        return plugin.settings().on("shops.enabled");
    }

    // ------------------------------------------------------------------ text helpers
    Component text(String key, TagResolver... v) {
        Component c = plugin.messenger().render(key, Messenger.Channel.ACTIONBAR, v);
        return c == null ? Component.text(key) : c;
    }

    static TagResolver ph(String k, Object v) { return Placeholder.unparsed(k, String.valueOf(v)); }

    void bar(Player p, String key, TagResolver... v) {
        plugin.messenger().send(p, key, Messenger.Channel.ACTIONBAR, v);
    }

    /** A refusal or a result from the core, in the action bar (its placeholders unparsed: they can hold names). */
    void say(Player p, Result r) {
        if (r == null || r.messageKey() == null || r.messageKey().isEmpty()) return;
        bar(p, r.messageKey(), resolvers(r));
    }

    static TagResolver[] resolvers(Result r) {
        List<TagResolver> l = new ArrayList<>();
        if (r.placeholders() != null) r.placeholders().forEach((k, v) -> l.add(Placeholder.unparsed(k, String.valueOf(v))));
        return l.toArray(TagResolver[]::new);
    }

    static Component plain(String s, TextColor c) {
        return Component.text(s, c).decoration(TextDecoration.ITALIC, false);
    }

    static String priceLine(ShopView v) {
        String item = v.sellTemplate() == null ? "item" : ShopDisplays.name(v.sellTemplate());
        String pay = v.payTemplate() == null ? "item" : ShopDisplays.name(v.payTemplate());
        return ShopText.stack(v.amount(), item) + " for " + ShopText.stack(v.price(), pay);
    }

    private void log(String event, Player p, Map<String, Object> extra) {
        if (!plugin.testHooks().active()) return;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("event", event);
        m.put("player", p == null ? "" : p.getName());
        m.putAll(extra);
        plugin.testHooks().log("SMPSHOPUX", m);
    }

    // ------------------------------------------------------------------ dialogs: shared plumbing
    /**
     * A dialog button's action. The answer counts only from the player it was made for (Paper's callback map is
     * global: a callback id handed to another client must do nothing, H-20), and only while this exact offer is the
     * player's current one (a replayed or old answer finds another offer or none, H-19). The offer is used up by the
     * first answer: Buy 1, Buy max and Cancel of one dialog share it.
     */
    private DialogAction act(Player p, Offer o, java.util.function.BiConsumer<Player, DialogResponseView> then) {
        UUID id = p.getUniqueId();
        return DialogAction.customClick((view, audience) -> answer(id, o, audience, view, then), ONCE);
    }

    /** The gate every dialog answer passes (package-private: the e2e and the unit tests drive it). */
    void answer(UUID id, Offer o, Audience audience, DialogResponseView view, java.util.function.BiConsumer<Player, DialogResponseView> then) {
        if (!(audience instanceof Player who) || !who.getUniqueId().equals(id)) {
            ignored.merge("foreign", 1, Integer::sum);
            log("ignored", audience instanceof Player x ? x : null, Map.of("why", "foreign"));
            return;
        }
        if (offers.get(id) != o) {
            ignored.merge("stale", 1, Integer::sum);
            log("ignored", who, Map.of("why", "stale"));
            dismiss(who);                                   // never leave the client waiting for an answer
            return;
        }
        offers.remove(id);
        then.accept(who, view);
    }

    private Offer offer(Player p, String what, ShopView v) {
        long nonce = api.issueNonce(p, v == null ? "setup" : v.id());
        Offer o = new Offer(what, v == null ? null : v.id(), nonce, v == null ? 0 : v.termsRev(), null, 0, 0, 0, null);
        offers.put(p.getUniqueId(), o);
        return o;
    }

    private Offer listingOffer(Player p, String what, ShopView v, ShopView.Listing l) {
        long nonce = api.issueNonce(p, v.id());
        Offer o = new Offer(what, v.id(), nonce, v.termsRev(), l.id(), l.rev(), l.price(), l.item().getAmount(),
                ShopDisplays.name(l.payItem()));
        offers.put(p.getUniqueId(), o);
        return o;
    }

    private static DialogBase.Builder base(Component title, List<io.papermc.paper.registry.data.dialog.body.DialogBody> body) {
        // WAIT_FOR_RESPONSE + an answer every time (a new dialog, a menu, or dismiss): the Mailboxes lesson (a CLOSE
        // could race the next screen on a slow client and lose it)
        return DialogBase.builder(title).canCloseWithEscape(true).pause(false)
                .afterAction(DialogBase.DialogAfterAction.WAIT_FOR_RESPONSE).body(body);
    }

    /**
     * Ends the client's "waiting for response" without a new screen: an empty dialog cleared in the same tick
     * (Mailboxes.dismiss: a clear alone doesn't end the waiting screen).
     */
    void dismiss(Player p) {
        p.showDialog(Dialog.create(f -> f.empty()
                .base(DialogBase.builder(Component.empty()).canCloseWithEscape(true).build())
                .type(DialogType.notice())));
        p.closeDialog();
    }

    private ActionButton button(Component label, int width, DialogAction a) {
        return ActionButton.builder(label).width(width).action(a).build();
    }

    /** The item as a dialog body: the full item (real tooltip) under the size threshold, else the look + a summary. */
    private List<io.papermc.paper.registry.data.dialog.body.DialogBody> itemBody(ItemStack it, int count) {
        List<io.papermc.paper.registry.data.dialog.body.DialogBody> out = new ArrayList<>();
        if (it == null) return out;
        boolean full = ShopLook.fullInDialog(ShopDisplays.bytes(it));
        ItemStack show = full ? ShopDisplays.full(it) : ShopDisplays.lookOnly(it);
        show.setAmount(Math.max(1, Math.min(show.getMaxStackSize(), count)));
        out.add(DialogBody.item(show).showTooltip(true).showDecorations(true).build());
        if (!full) {
            List<String> sum = ShopDisplays.contents(it);
            if (!sum.isEmpty()) out.add(DialogBody.plainMessage(plain(String.join("\n", sum), Brand.IRON), 250));
        }
        return out;
    }

    private boolean tradeMode(Player p) {
        GameMode g = p.getGameMode();
        return g == GameMode.SURVIVAL || g == GameMode.ADVENTURE;
    }

    // ------------------------------------------------------------------ right-click on a shop body
    /** A's interact listener calls this after denying the body's own screen. */
    void open(Player p, ShopView v) {
        if (!on() || v == null) return;
        if (!tradeMode(p)) { bar(p, "shops-ux-mode"); return; }            // H-28
        lastLine.remove(p.getUniqueId());
        if (p.getUniqueId().equals(v.owner())) { openOwner(p, v.id()); return; }
        plugin.hints().offer(p, "shops-look");
        if (v.kind() == ShopKind.SHOWCASE) openBrowse(p, v.id(), 0);
        else showBuyer(p, v);
    }

    // ------------------------------------------------------------------ buyers (§ 3.2)
    void showBuyer(Player p, ShopView v) {
        boolean buy = v.kind() == ShopKind.BUY;
        Offer o = offer(p, buy ? "sell" : "buy", v);
        long can = v.frozen() || v.paused() ? 0 : api.maxFor(p, v);
        ShopLayout.Buttons b = ShopLayout.buttons(can);
        List<io.papermc.paper.registry.data.dialog.body.DialogBody> body = new ArrayList<>();
        String last = lastLine.remove(p.getUniqueId());
        if (last != null) body.add(DialogBody.plainMessage(plain(last, Brand.GLOW), 250));
        body.addAll(itemBody(v.sellTemplate(), (int) Math.min(64, v.amount())));
        String item = v.sellTemplate() == null ? "item" : ShopDisplays.name(v.sellTemplate());
        String pay = v.payTemplate() == null ? "item" : ShopDisplays.name(v.payTemplate());
        TagResolver[] r = {ph("item", ShopText.stack(v.amount(), item)), ph("pay", ShopText.stack(v.price(), pay)),
                ph("left", buy ? Math.min(v.roomFor(), v.budgetFor()) : ShopDisplays.left(v)), ph("can", can),
                ph("budget", v.budgetFor()), ph("room", v.roomFor()), ph("owner", ShopText.clean(v.ownerName()))};
        body.add(DialogBody.plainMessage(text(buy ? "shops-ux-buyer-sell-terms" : "shops-ux-buyer-terms", r), 250));
        String state = v.frozen() ? "shops-ux-buyer-frozen" : v.paused() || ShopDisplays.left(v) == 0 && !buy ? (v.paused() ? "shops-ux-buyer-paused" : "shops-ux-buyer-soldout")
                : can == 0 ? (buy ? "shops-ux-buyer-sell-cant" : "shops-ux-buyer-cant") : (buy ? "shops-ux-buyer-sell-can" : "shops-ux-buyer-can");
        if (buy && !v.frozen() && !v.paused() && Math.min(v.roomFor(), v.budgetFor()) == 0) state = "shops-ux-buyer-notbuying";
        body.add(DialogBody.plainMessage(text(state, r), 250));
        List<ActionButton> buttons = new ArrayList<>();
        if (b.canOne()) buttons.add(button(text(buy ? "shops-ux-sell-one" : "shops-ux-buy-one", r), 100,
                act(p, o, (who, view) -> trade(who, o, 1))));
        if (b.canMax()) buttons.add(button(text(buy ? "shops-ux-sell-max" : "shops-ux-buy-max", r), 100,
                act(p, o, (who, view) -> trade(who, o, Long.MAX_VALUE))));
        ActionButton cancel = button(text("shops-ux-cancel"), 100, act(p, o, (who, view) -> dismiss(who)));
        Component title = text("shops-ux-buyer-title", r);
        Dialog d = Dialog.create(f -> f.empty().base(base(title, body).build())
                .type(buttons.isEmpty() ? DialogType.notice(cancel) : DialogType.multiAction(buttons, cancel, 2)));
        p.showDialog(d);
        log("buyer-dialog", p, Map.of("shop", v.id(), "can", can, "buttons", buttons.size()));
    }

    /** Buy 1 / Buy max / Sell 1 / Sell max: one request; the dialog comes back with the new numbers (and a new nonce). */
    private void trade(Player p, Offer o, long want) {
        ShopView before = api.view(o.shopId());
        Request req = "sell".equals(o.what()) ? Request.sell(o.shopId(), o.nonce(), o.termsRev(), want)
                : Request.buy(o.shopId(), o.nonce(), o.termsRev(), want);
        Result r = run(p, req, before, null);
        ShopView after = r.after() != null ? r.after() : api.view(o.shopId());
        if (r.ok()) {
            p.playSound(p.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.6f, 1.4f);
            lastLine.put(p.getUniqueId(), plainOf(r));
        } else if (r.messageKey() != null) lastLine.put(p.getUniqueId(), plainOf(r));
        if (after == null || after.lost() || !tradeMode(p) || !p.isOnline()) {
            dismiss(p);
            say(p, r);
            return;
        }
        showBuyer(p, after);
    }

    private String plainOf(Result r) {
        Component c = plugin.messenger().render(r.messageKey(), Messenger.Channel.ACTIONBAR, resolvers(r));
        return c == null ? r.messageKey() : net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(c);
    }

    /**
     * The one door to the core. Everything after a request (notes, stats, hints, milestones) happens here, from the
     * request B made and the result A gave; the displays follow A's change events.
     */
    Result run(Player p, Request req, ShopView before, Offer o) {
        if (req.kind() == Kind.COLLECT_LOST) notes.tellSentBack(p);      // (before it is empty: the line says where to collect)
        Result r;
        try {
            r = api.run(p, req);
        } catch (RuntimeException ex) {                      // the core never throws; if it ever did, nothing moved here
            plugin.getLogger().log(java.util.logging.Level.SEVERE, "shops: run threw", ex);
            r = Result.refused("shop-frozen");
        }
        if (r == null) r = Result.refused("shop-frozen");
        Map<String, Object> l = new LinkedHashMap<>();
        l.put("kind", req.kind().name());
        l.put("shop", String.valueOf(req.shopId()));
        l.put("ok", r.ok());
        l.put("key", String.valueOf(r.messageKey()));
        l.put("count", r.count());
        log("run", p, l);
        if (r.ok()) notes.after(p, req, r, before, o);
        return r;
    }

    // ------------------------------------------------------------------ showcase: the buyer's menu (§ 3.2)
    void openBrowse(Player p, String shopId, int page) {
        ShopView v = api.view(shopId);
        if (v == null) return;
        Menu m = new Menu(MenuType.BROWSE, p.getUniqueId(), shopId);
        m.page = ShopLayout.clampPage(page, v.listings().size());
        m.inv = Bukkit.createInventory(m, ShopLayout.SIZE, text("shops-ux-browse-title", ph("owner", ShopText.clean(v.ownerName()))));
        renderBrowse(m, v);
        showMenu(p, m);
    }

    private void renderBrowse(Menu m, ShopView v) {
        List<ShopView.Listing> ls = v.listings();
        m.page = ShopLayout.clampPage(m.page, ls.size());
        Arrays.fill(m.shown, null);
        int from = m.page * ShopLayout.LIST_PAGE, n = Math.min(ShopLayout.LIST_PAGE, Math.max(0, ls.size() - from));
        int[] bytes = new int[n];
        for (int i = 0; i < n; i++) bytes[i] = ShopDisplays.bytes(ls.get(from + i).item());
        boolean[] full = ShopLook.fullIcons(bytes);
        for (int raw = 0; raw < ShopLayout.LIST_PAGE; raw++) {
            if (raw >= n) { m.inv.setItem(raw, null); continue; }
            ShopView.Listing l = ls.get(from + raw);
            ItemStack icon = icon(l.item(), full[raw]);
            List<Component> lore = new ArrayList<>(loreOf(icon));
            lore.add(plain("price: " + ShopText.stack(l.price(), ShopDisplays.name(l.payItem())), Brand.EMBER));
            lore.add(plain(v.frozen() || v.paused() ? "not for sale right now" : "tap to buy", Brand.IRON));
            icon.lore(lore);
            m.inv.setItem(raw, icon);
            m.shown[raw] = l.id() + "#" + l.rev() + "#" + l.fingerprint();
        }
        for (int raw = ShopLayout.LIST_PAGE; raw < ShopLayout.SIZE; raw++) m.inv.setItem(raw, pane());
        if (m.page > 0) m.inv.setItem(ShopLayout.L_PREV, buttonItem(Material.ARROW, "previous page", List.of()));
        if (m.page < ShopLayout.listPages(ls.size()) - 1) m.inv.setItem(ShopLayout.L_NEXT, buttonItem(Material.ARROW, "next page", List.of()));
        m.inv.setItem(ShopLayout.L_INFO, buttonItem(Material.OAK_SIGN, ShopText.clean(v.ownerName()) + "'s showcase",
                List.of(plain(ls.isEmpty() ? "nothing for sale right now" : ls.size() + (ls.size() == 1 ? " item" : " items") + " · tap one to buy", Brand.IRON))));
    }

    private void browseClick(Player p, Menu m, int raw) {
        ShopView v = api.view(m.shopId);
        if (v == null) { p.closeInventory(); return; }
        if (raw == ShopLayout.L_PREV) { m.page--; renderBrowse(m, v); return; }
        if (raw == ShopLayout.L_NEXT) { m.page++; renderBrowse(m, v); return; }
        if (raw < 0 || raw >= ShopLayout.LIST_PAGE || m.shown[raw] == null) return;
        String seen = m.shown[raw];
        ShopView.Listing l = v.listings().stream().filter(x -> seen.equals(x.id() + "#" + x.rev() + "#" + x.fingerprint())).findFirst().orElse(null);
        if (l == null) {                                     // the slot changed under the tap (H-22): show the truth, buy nothing
            renderBrowse(m, v);
            bar(p, "shop-listing-gone");
            return;
        }
        showListing(p, v, l);
    }

    /** The confirm dialog: the exact listing (id + revision + price the buyer saw), [Buy] [Back]. */
    void showListing(Player p, ShopView v, ShopView.Listing l) {
        Offer o = listingOffer(p, "listing", v, l);
        List<io.papermc.paper.registry.data.dialog.body.DialogBody> body = new ArrayList<>();
        String last = lastLine.remove(p.getUniqueId());
        if (last != null) body.add(DialogBody.plainMessage(plain(last, Brand.GLOW), 250));
        body.addAll(itemBody(l.item(), l.item().getAmount()));
        TagResolver[] r = {ph("item", ShopText.stack(l.item().getAmount(), ShopDisplays.name(l.item()))),
                ph("pay", ShopText.stack(l.price(), ShopDisplays.name(l.payItem()))), ph("owner", ShopText.clean(v.ownerName()))};
        body.add(DialogBody.plainMessage(text("shops-ux-listing-terms", r), 250));
        List<ActionButton> buttons = new ArrayList<>();
        if (!v.frozen() && !v.paused())
            buttons.add(button(text("shops-ux-listing-buy", r), 100, act(p, o, (who, view) -> buyListing(who, o))));
        ActionButton back = button(text("shops-ux-back"), 100, act(p, o, (who, view) -> openBrowse(who, o.shopId(), 0)));
        Dialog d = Dialog.create(f -> f.empty().base(base(text("shops-ux-buyer-title", r), body).build())
                .type(buttons.isEmpty() ? DialogType.notice(back) : DialogType.multiAction(buttons, back, 2)));
        p.closeInventory();
        p.showDialog(d);
        log("listing-dialog", p, Map.of("shop", v.id(), "listing", l.id()));
    }

    private void buyListing(Player p, Offer o) {
        ShopView before = api.view(o.shopId());
        Result r = run(p, Request.buyListing(o.shopId(), o.nonce(), o.termsRev(), o.listingId(), o.listingRev(), o.listingPrice()), before, o);
        if (r.ok()) p.playSound(p.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.6f, 1.4f);
        say(p, r);
        ShopView after = r.after() != null ? r.after() : api.view(o.shopId());
        if (after == null || after.lost() || !tradeMode(p)) { dismiss(p); return; }
        openBrowse(p, after.id(), 0);                        // back to the list with the new contents
    }

    // ------------------------------------------------------------------ the owner's menu (§ 3.3)
    void openOwner(Player p, String shopId) {
        ShopView v = api.view(shopId);
        if (v == null) return;
        if (!tradeMode(p)) { bar(p, "shops-ux-mode"); return; }
        Menu m = new Menu(MenuType.OWNER, p.getUniqueId(), shopId);
        m.inv = Bukkit.createInventory(m, ShopLayout.SIZE, text("shops-ux-owner-title", ph("kind", kindWord(v))));
        renderOwner(m, v);
        showMenu(p, m);
        log("owner-menu", p, Map.of("shop", shopId));
    }

    static String kindWord(ShopView v) {
        return switch (v.kind()) { case SELL -> "sell shop"; case BUY -> "buy shop"; case SHOWCASE -> "showcase"; };
    }

    /** One storage slot's fingerprint: what exactly it holds (an owner's tap on a slot that changed takes nothing). */
    static String key(ItemStack it) {
        if (it == null || it.isEmpty()) return "";
        return it.getAmount() + ":" + Arrays.hashCode(it.serializeAsBytes());
    }

    void renderOwner(Menu m, ShopView v) {
        ItemStack[] store = m.tab == ShopLayout.Tab.STOCK ? v.stock() : v.till();
        int[] bytes = new int[ShopLayout.VIEW];
        for (int raw = 0; raw < ShopLayout.VIEW; raw++) {
            int s = ShopLayout.storageSlot(m.page, raw);
            bytes[raw] = s < 0 ? 0 : ShopDisplays.bytes(store[s]);
        }
        boolean[] full = ShopLook.fullIcons(bytes);
        Map<Integer, ShopView.Listing> bySlot = new HashMap<>();
        for (ShopView.Listing l : v.listings()) bySlot.put(l.slot(), l);
        for (int raw = 0; raw < ShopLayout.VIEW; raw++) {
            int s = ShopLayout.storageSlot(m.page, raw);
            ItemStack it = s < 0 ? null : store[s];
            if (s < 0) { m.inv.setItem(raw, pane()); m.shown[raw] = null; continue; }
            if (it == null || it.isEmpty()) { m.inv.setItem(raw, null); m.shown[raw] = ""; continue; }
            ItemStack icon = icon(it, full[raw]);
            icon.setAmount(Math.max(1, Math.min(icon.getMaxStackSize(), it.getAmount())));
            ShopView.Listing l = m.tab == ShopLayout.Tab.STOCK ? bySlot.get(s) : null;
            if (l != null) {
                List<Component> lore = new ArrayList<>(loreOf(icon));
                lore.add(plain("price: " + ShopText.stack(l.price(), ShopDisplays.name(l.payItem())), Brand.EMBER));
                lore.add(plain("tap: set the price or take it out", Brand.IRON));
                icon.lore(lore);
            }
            m.inv.setItem(raw, icon);
            m.shown[raw] = key(it);
        }
        boolean stock = m.tab == ShopLayout.Tab.STOCK;
        for (int raw = ShopLayout.VIEW; raw < ShopLayout.SIZE; raw++) m.inv.setItem(raw, pane());
        m.inv.setItem(ShopLayout.B_STOCK, tabItem(Material.CHEST, "Stock", stock, stockLore(v)));
        m.inv.setItem(ShopLayout.B_TILL, tabItem(Material.GOLD_INGOT, "Till", !stock, tillLore(v)));
        m.inv.setItem(ShopLayout.B_PAGE, buttonItem(Material.ARROW, m.page == 0 ? "page 2 (slots 46-54)" : "page 1 (slots 1-45)", List.of()));
        m.inv.setItem(ShopLayout.B_SETTINGS, buttonItem(Material.COMPARATOR, "Settings",
                List.of(plain(priceLineOrShowcase(v), Brand.IRON), plain("price, listing, pause, location", Brand.IRON))));
        m.inv.setItem(ShopLayout.B_STATUS, buttonItem(Material.OAK_SIGN, status(v),
                List.of(plain(v.sales() + (v.sales() == 1 ? " sale so far" : " sales so far"), Brand.IRON))));
        if (v.strays() > 0)
            m.inv.setItem(ShopLayout.B_STRAYS, buttonItem(Material.HOPPER, v.strays() + " items got into the chest itself",
                    List.of(plain("tap: pop them out at the shop (not stock)", Brand.IRON))));
        m.inv.setItem(ShopLayout.B_CLOSE, buttonItem(Material.BARRIER, "Close shop",
                List.of(plain("everything comes back to you", Brand.IRON), plain("(what doesn't fit stays in the shop)", Brand.IRON))));
    }

    private static String priceLineOrShowcase(ShopView v) {
        if (v.kind() != ShopKind.SHOWCASE) return priceLine(v);
        return "new items cost " + ShopText.stack(v.price(), v.payTemplate() == null ? "item" : ShopDisplays.name(v.payTemplate()));
    }

    private static String status(ShopView v) {
        if (v.frozen()) return "closed for a moment";
        if (v.paused()) return "paused";
        if (v.tillFull()) return "paused: till full";
        if (v.kind() == ShopKind.BUY) return Math.min(v.roomFor(), v.budgetFor()) == 0 ? "not buying: add budget or room" : "buying · room for " + Math.min(v.roomFor(), v.budgetFor());
        if (v.kind() == ShopKind.SHOWCASE) return v.listings().isEmpty() ? "empty: tap items below to show them" : v.listings().size() + " for sale";
        return v.salesLeft() == 0 ? "sold out: tap items below to stock" : v.salesLeft() + " sales left";
    }

    private static List<Component> stockLore(ShopView v) {
        List<Component> l = new ArrayList<>();
        l.add(plain(v.stockCount() + " items", Brand.IRON));
        if (v.arriving() > 0) l.add(plain("+" + v.arriving() + " arriving (stock after the next save)", Brand.IRON));
        l.add(plain(v.kind() == ShopKind.BUY ? "what you bought · tap to take" : "tap your items below to put them in", Brand.IRON));
        return l;
    }

    private static List<Component> tillLore(ShopView v) {
        List<Component> l = new ArrayList<>();
        l.add(plain(v.tillCount() + " items", Brand.IRON));
        l.add(plain(v.kind() == ShopKind.BUY ? "your budget · tap payment items below to add" : "what buyers paid · tap to take", Brand.IRON));
        return l;
    }

    private void ownerClick(Player p, Menu m, InventoryClickEvent e) {
        ShopView v = api.view(m.shopId);
        if (v == null || v.lost()) { p.closeInventory(); return; }
        ClickType c = e.getClick();
        boolean half = c == ClickType.RIGHT || c == ClickType.SHIFT_RIGHT;
        int raw = e.getRawSlot();
        boolean top = raw >= 0 && raw < ShopLayout.SIZE;
        if (top && raw >= ShopLayout.VIEW) { ownerButton(p, m, v, raw); return; }
        if (top) {
            int s = ShopLayout.storageSlot(m.page, raw);
            if (s < 0 || m.shown[raw] == null || m.shown[raw].isEmpty()) return;
            ItemStack[] store = m.tab == ShopLayout.Tab.STOCK ? v.stock() : v.till();
            if (!m.shown[raw].equals(key(store[s]))) { renderOwner(m, v); return; }   // changed under the tap: take nothing
            if (v.kind() == ShopKind.SHOWCASE && m.tab == ShopLayout.Tab.STOCK) {
                ShopView.Listing l = v.listings().stream().filter(x -> x.slot() == s).findFirst().orElse(null);
                if (l != null) { showListingPrice(p, v, l); return; }
            }
            Kind k = m.tab == ShopLayout.Tab.STOCK ? Kind.STOCK_OUT : Kind.TILL_OUT;
            tap(p, m, v, Request.tap(k, v.id(), api.issueNonce(p, v.id()), -1, s, half));
            return;
        }
        if (e.getClickedInventory() != e.getView().getBottomInventory()) return;
        int ps = ShopLayout.playerSlot(e.getSlot());
        if (ps < 0) return;
        ItemStack held = p.getInventory().getItem(ps);
        if (held == null || held.isEmpty()) return;
        Kind k = m.tab == ShopLayout.Tab.STOCK ? Kind.STOCK_IN : Kind.TILL_IN;
        tap(p, m, v, Request.tap(k, v.id(), api.issueNonce(p, v.id()), ps, -1, half));
    }

    private void tap(Player p, Menu m, ShopView v, Request req) {
        Result r = run(p, req, v, null);
        if (r.ok()) p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.3f, req.kind().name().endsWith("_IN") ? 1.2f : 1.6f);
        else say(p, r);
        ShopView after = r.after() != null ? r.after() : api.view(v.id());
        if (after != null && menus.get(p.getUniqueId()) == m) renderOwner(m, after);   // the same tick (changed() too)
    }

    private void ownerButton(Player p, Menu m, ShopView v, int raw) {
        switch (ShopLayout.button(raw)) {
            case STOCK -> { m.tab = ShopLayout.Tab.STOCK; renderOwner(m, v); }
            case TILL -> { m.tab = ShopLayout.Tab.TILL; renderOwner(m, v); }
            case PAGE -> { m.page = 1 - m.page; renderOwner(m, v); }
            case SETTINGS -> showSettings(p, v);
            case STRAYS -> {
                if (v.strays() <= 0) return;
                Result r = run(p, Request.simple(Kind.POP_STRAYS, v.id(), api.issueNonce(p, v.id())), v, null);
                say(p, r);
                ShopView after = api.view(v.id());
                if (after != null && menus.get(p.getUniqueId()) == m) renderOwner(m, after);
            }
            case CLOSE -> showClose(p, v);
            default -> { }
        }
    }

    // ------------------------------------------------------------------ settings, listing price, close
    void showSettings(Player p, ShopView v) {
        Offer o = offer(p, "settings", v);
        boolean showcase = v.kind() == ShopKind.SHOWCASE;
        int payStack = v.payTemplate() == null ? 64 : v.payTemplate().getMaxStackSize();
        int sellStack = v.sellTemplate() == null ? 64 : v.sellTemplate().getMaxStackSize();
        List<DialogInput> in = new ArrayList<>();
        if (!showcase) qty(in, "amount", text("shops-ux-amount"), sellStack, v.amount());
        qty(in, "price", text(showcase ? "shops-ux-default-price" : "shops-ux-price",
                ph("pay", v.payTemplate() == null ? "item" : ShopDisplays.name(v.payTemplate()))), payStack, v.price());
        in.add(DialogInput.bool("listed", text("shops-ux-listed")).initial(v.listed()).build());
        in.add(DialogInput.bool("location", text("shops-ux-location")).initial(v.showLocation()).build());
        in.add(DialogInput.bool("paused", text("shops-ux-paused")).initial(v.paused()).build());
        List<io.papermc.paper.registry.data.dialog.body.DialogBody> body = new ArrayList<>(itemBody(
                showcase ? v.payTemplate() : v.sellTemplate(), 1));
        body.add(DialogBody.plainMessage(text("shops-ux-settings-body"), 250));
        ActionButton save = button(text("shops-ux-save"), 100, act(p, o, (who, view) -> saveSettings(who, o, view, showcase,
                sellStack, payStack)));
        ActionButton back = button(text("shops-ux-back"), 100, act(p, o, (who, view) -> openOwner(who, o.shopId())));
        Dialog d = Dialog.create(f -> f.empty().base(base(text("shops-ux-settings-title"), body).inputs(in).build())
                .type(DialogType.confirmation(save, back)));     // both in the footer: never scrolled away
        p.closeInventory();
        p.showDialog(d);
    }

    /** A quantity: the count slider, plus "+ stacks" (0-8) for an item that stacks above 1 (ShopLayout.total). */
    void qty(List<DialogInput> in, String key, Component label, int stackSize, long initial) {
        int[] at = ShopLayout.split(initial, stackSize);
        in.add(DialogInput.numberRange(key + "_n", label, 1f, ShopLayout.countMax(stackSize)).step(1f).initial((float) at[1])
                .width(250).labelFormat("%s: %s").build());
        if (ShopLayout.stacksSlider(stackSize))
            in.add(DialogInput.numberRange(key + "_s", text("shops-ux-stacks", ph("n", stackSize)), 0f, ShopLayout.MAX_STACKS - 1)
                    .step(1f).initial((float) at[0]).width(250).labelFormat("%s: %s").build());
    }

    static Long qty(DialogResponseView view, String key, int stackSize) {
        return ShopLayout.total(view.getFloat(key + "_n"), view.getFloat(key + "_s"), stackSize);
    }

    private void saveSettings(Player p, Offer o, DialogResponseView view, boolean showcase, int sellStack, int payStack) {
        ShopView v = api.view(o.shopId());
        if (v == null) { dismiss(p); return; }
        Long amount = showcase ? null : qty(view, "amount", sellStack);
        Long price = qty(view, "price", payStack);
        if (!showcase && amount == null || price == null) {   // a forged NaN / Infinity / missing number: refused whole
            ignored.merge("bad-number", 1, Integer::sum);
            log("ignored", p, Map.of("why", "bad-number"));
            bar(p, "shops-ux-bad-number");
            openOwner(p, o.shopId());
            return;
        }
        Boolean listed = view.getBoolean("listed"), location = view.getBoolean("location"), paused = view.getBoolean("paused");
        SettingsSpec s = new SettingsSpec(
                amount != null && amount != v.amount() ? amount : null,
                price != v.price() ? price : null,
                listed != null && listed != v.listed() ? listed : null,
                paused != null && paused != v.paused() ? paused : null,
                location != null && location != v.showLocation() ? location : null,
                null, null, null);
        if (s.amount() == null && s.price() == null && s.listed() == null && s.paused() == null && s.showLocation() == null) {
            openOwner(p, o.shopId());
            return;
        }
        Result r = run(p, Request.settings(o.shopId(), o.nonce(), s), v, o);
        say(p, r);
        openOwner(p, o.shopId());
    }

    /** Showcase: the owner taps a listing: its price (count + "pay with"), or take it out. */
    void showListingPrice(Player p, ShopView v, ShopView.Listing l) {
        Offer o = listingOffer(p, "listing-price", v, l);
        ItemStack hand = p.getInventory().getItemInMainHand();
        boolean handOk = hand != null && !hand.isEmpty() && !ShopDisplays.marked(hand) && !api.isShopSign(hand)
                && !hand.isSimilar(l.payItem());
        List<SingleOptionDialogInput.OptionEntry> opts = new ArrayList<>();
        opts.add(SingleOptionDialogInput.OptionEntry.create("current", plain(ShopDisplays.name(l.payItem()), Brand.TEXT), true));
        if (handOk) opts.add(SingleOptionDialogInput.OptionEntry.create("hand", plain(ShopDisplays.name(hand) + " (in your hand)", Brand.TEXT), false));
        if (v.payTemplate() != null && !v.payTemplate().isSimilar(l.payItem()))
            opts.add(SingleOptionDialogInput.OptionEntry.create("default", plain(ShopDisplays.name(v.payTemplate()) + " (the shop's default)", Brand.TEXT), false));
        byte[] handBytes = handOk ? one(hand) : null;
        byte[] defBytes = v.payTemplate() == null ? null : one(v.payTemplate());
        // the sliders follow the current pay item; another pick is read with its own stack size (clamped to it)
        int curStack = l.payItem().getMaxStackSize();
        List<DialogInput> in = new ArrayList<>();
        qty(in, "price", text("shops-ux-listing-count"), curStack, l.price());
        if (opts.size() > 1) in.add(DialogInput.singleOption("pay", text("shops-ux-pay-with"), opts).width(250).build());
        List<io.papermc.paper.registry.data.dialog.body.DialogBody> body = new ArrayList<>(itemBody(l.item(), l.item().getAmount()));
        in.add(DialogInput.bool("take", text("shops-ux-take-out")).initial(false).build());
        ActionButton save = button(text("shops-ux-save"), 100, act(p, o, (who, view) -> {
            if (Boolean.TRUE.equals(view.getBoolean("take"))) {   // "take it out" ticked: back to your inventory
                ShopView now = api.view(o.shopId());
                if (now == null) { dismiss(who); return; }
                Result r = run(who, Request.tap(Kind.STOCK_OUT, o.shopId(), o.nonce(), -1, l.slot(), false), now, o);
                say(who, r);
                openOwner(who, o.shopId());
                return;
            }
            String pick = view.getText("pay");
            byte[] pay = "hand".equals(pick) ? handBytes : "default".equals(pick) ? defBytes : null;
            int stack = "hand".equals(pick) && handOk ? hand.getMaxStackSize()
                    : "default".equals(pick) && v.payTemplate() != null ? v.payTemplate().getMaxStackSize() : curStack;
            Long price = ShopLayout.total(view.getFloat("price_n"),
                    ShopLayout.stacksSlider(curStack) ? view.getFloat("price_s") : Float.valueOf(0f), stack);
            if (price == null || pick != null && !List.of("current", "hand", "default").contains(pick)
                    || "hand".equals(pick) && handBytes == null || "default".equals(pick) && defBytes == null) {
                ignored.merge("bad-number", 1, Integer::sum);
                bar(who, "shops-ux-bad-number");
                openOwner(who, o.shopId());
                return;
            }
            Result r = run(who, Request.settings(o.shopId(), o.nonce(), new SettingsSpec(null, null, null, null, null,
                    o.listingId(), pay, price)), api.view(o.shopId()), o);
            say(who, r);
            openOwner(who, o.shopId());
        }));
        ActionButton back = button(text("shops-ux-back"), 100, act(p, o, (who, view) -> openOwner(who, o.shopId())));
        Dialog d = Dialog.create(f -> f.empty().base(base(text("shops-ux-listing-price-title"), body).inputs(in).build())
                .type(DialogType.confirmation(save, back)));     // both in the footer: never scrolled away
        p.closeInventory();
        p.showDialog(d);
    }

    /** A 1-count serialized copy: a template, never a real item (the player's stack never leaves its slot). */
    static byte[] one(ItemStack it) {
        ItemStack c = it.clone();
        c.setAmount(1);
        return c.serializeAsBytes();
    }

    void showClose(Player p, ShopView v) {
        Offer o = offer(p, "close", v);
        List<io.papermc.paper.registry.data.dialog.body.DialogBody> body = List.of(DialogBody.plainMessage(
                text("shops-ux-close-body", ph("stock", v.stockCount()), ph("till", v.tillCount())), 250));
        ActionButton yes = button(text("shops-ux-close-yes"), 100, act(p, o, (who, view) -> close(who, o)));
        ActionButton back = button(text("shops-ux-back"), 100, act(p, o, (who, view) -> openOwner(who, o.shopId())));
        Dialog d = Dialog.create(f -> f.empty().base(base(text("shops-ux-close-title"), body).build())
                .type(DialogType.confirmation(yes, back)));
        p.closeInventory();
        p.showDialog(d);
    }

    private void close(Player p, Offer o) {
        ShopView v = api.view(o.shopId());
        if (v == null) { dismiss(p); return; }
        Result r = run(p, Request.simple(Kind.CLOSE, o.shopId(), o.nonce()), v, o);
        ShopView after = api.view(o.shopId());
        if (r.ok() && after == null) {
            dismiss(p);
            plugin.messenger().send(p, "shops-ux-closed", Messenger.Channel.CHAT);
            p.playSound(p.getLocation(), Sound.BLOCK_CHEST_CLOSE, 0.6f, 1.0f);
            return;
        }
        if (r.ok()) bar(p, "shops-ux-close-partial");
        else say(p, r);
        if (after != null) openOwner(p, after.id());
        else dismiss(p);
    }

    // ------------------------------------------------------------------ setup (§ 3.1)
    /** A's Shop Sign listener calls this after canSetUp said yes. */
    void startSetup(Player p, Block body) {
        if (!on()) return;
        if (!tradeMode(p)) { bar(p, "shops-ux-mode"); return; }
        setups.remove(p.getUniqueId());
        Offer o = offer(p, "kind", null);
        List<io.papermc.paper.registry.data.dialog.body.DialogBody> b = List.of(DialogBody.plainMessage(text("shops-ux-kind-body"), 250));
        List<ActionButton> kinds = new ArrayList<>();
        for (ShopKind k : ShopKind.values()) {
            String w = k.name().toLowerCase(java.util.Locale.ROOT);
            kinds.add(ActionButton.builder(text("shops-ux-kind-" + w)).tooltip(text("shops-ux-kind-" + w + "-tip")).width(100)
                    .action(act(p, o, (who, view) -> picked(who, body, k))).build());
        }
        ActionButton cancel = button(text("shops-ux-cancel"), 100, act(p, o, (who, view) -> dismiss(who)));
        Dialog d = Dialog.create(f -> f.empty().base(base(text("shops-ux-kind-title"), b).build())
                .type(DialogType.multiAction(kinds, cancel, 3)));
        p.showDialog(d);
        log("setup-kind", p, Map.of("x", body.getX(), "y", body.getY(), "z", body.getZ()));
    }

    private void picked(Player p, Block body, ShopKind k) {
        Result ok = api.canSetUp(p, body);
        if (!ok.ok()) { dismiss(p); say(p, ok); return; }
        Setup s = new Setup(body, k);
        setups.put(p.getUniqueId(), s);
        openPicker(p, s);
    }

    /** The picker: tap the item in your own inventory (nothing moves: a 1-count copy is remembered). */
    void openPicker(Player p, Setup s) {
        Menu m = new Menu(MenuType.PICK, p.getUniqueId(), null);
        boolean paying = s.kind == ShopKind.SHOWCASE || s.sell != null;
        String step = paying ? (s.kind == ShopKind.BUY ? "shops-ux-pick-pay-buy" : "shops-ux-pick-pay")
                : (s.kind == ShopKind.BUY ? "shops-ux-pick-want" : "shops-ux-pick-sell");
        m.inv = Bukkit.createInventory(m, 27, text(step + "-title"));
        for (int i = 0; i < 27; i++) m.inv.setItem(i, pane());
        m.inv.setItem(4, buttonItem(Material.OAK_SIGN, plainText(step), List.of(plain("tap it in your inventory below", Brand.IRON),
                plain("nothing leaves your inventory", Brand.IRON))));
        if (s.sell != null) {
            ItemStack shown = ShopDisplays.lookOnly(s.sell);
            shown.lore(List.of(plain(s.kind == ShopKind.BUY ? "you want this" : "you sell this", Brand.IRON)));
            m.inv.setItem(0, shown);
        }
        if (paying) for (int i = 0; i < CURRENCIES.length; i++) {
            ItemStack c = ShopDisplays.mark(new ItemStack(CURRENCIES[i]));
            c.lore(List.of(plain("or tap one of these", Brand.IRON)));
            m.inv.setItem(9 + i, c);
            m.shown[9 + i] = CURRENCIES[i].name();
        }
        m.inv.setItem(22, buttonItem(Material.BARRIER, "Cancel", List.of()));
        showMenu(p, m);
    }

    private String plainText(String key) {
        return net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(text(key));
    }

    private void pickClick(Player p, Menu m, InventoryClickEvent e) {
        Setup s = setups.get(p.getUniqueId());
        if (s == null) { p.closeInventory(); return; }
        int raw = e.getRawSlot();
        ItemStack chosen = null;
        if (raw >= 0 && raw < 27) {
            if (raw == 22) { setups.remove(p.getUniqueId()); p.closeInventory(); return; }
            if (m.shown[raw] != null) chosen = new ItemStack(Material.valueOf(m.shown[raw]));
        } else if (e.getClickedInventory() == e.getView().getBottomInventory()) {
            int ps = ShopLayout.playerSlot(e.getSlot());
            if (ps < 0) return;
            ItemStack it = p.getInventory().getItem(ps);
            if (it == null || it.isEmpty()) return;
            if (ShopDisplays.marked(it) || api.isShopSign(it)) { bar(p, "shops-ux-pick-not-that"); return; }
            chosen = it.clone();
        }
        if (chosen == null) return;
        chosen.setAmount(1);
        boolean paying = s.kind == ShopKind.SHOWCASE || s.sell != null;
        if (!paying) { s.sell = chosen; openPicker(p, s); return; }
        if (s.sell != null && s.sell.isSimilar(chosen)) { bar(p, "shops-ux-pick-same"); return; }
        s.pay = chosen;
        showTerms(p, s);
    }

    /** The sliders: amount per sale + price + "show location", then [Open shop]. */
    void showTerms(Player p, Setup s) {
        Offer o = offer(p, "setup", null);
        boolean showcase = s.kind == ShopKind.SHOWCASE;
        int sellStack = showcase ? 1 : s.sell.getMaxStackSize();
        int payStack = s.pay.getMaxStackSize();
        List<DialogInput> in = new ArrayList<>();
        if (!showcase) qty(in, "amount", text(s.kind == ShopKind.BUY ? "shops-ux-amount-buy" : "shops-ux-amount"), sellStack, 1);
        qty(in, "price", text(showcase ? "shops-ux-default-price" : "shops-ux-price", ph("pay", ShopDisplays.name(s.pay))), payStack, 1);
        in.add(DialogInput.bool("location", text("shops-ux-location")).initial(true).build());
        List<io.papermc.paper.registry.data.dialog.body.DialogBody> body = new ArrayList<>(itemBody(showcase ? s.pay : s.sell, 1));
        body.add(DialogBody.plainMessage(text(showcase ? "shops-ux-terms-showcase" : s.kind == ShopKind.BUY ? "shops-ux-terms-buy" : "shops-ux-terms-sell",
                ph("item", s.sell == null ? "" : ShopDisplays.name(s.sell)), ph("pay", ShopDisplays.name(s.pay))), 250));
        ActionButton open = button(text("shops-ux-open"), 120, act(p, o, (who, view) -> openShop(who, o, s, view, sellStack, payStack)));
        ActionButton cancel = button(text("shops-ux-cancel"), 100, act(p, o, (who, view) -> { setups.remove(who.getUniqueId()); dismiss(who); }));
        Dialog d = Dialog.create(f -> f.empty().base(base(text("shops-ux-terms-title"), body).inputs(in).build())
                .type(DialogType.confirmation(open, cancel)));   // both in the footer: never scrolled away
        p.closeInventory();
        p.showDialog(d);
    }

    private void openShop(Player p, Offer o, Setup s, DialogResponseView view, int sellStack, int payStack) {
        if (setups.get(p.getUniqueId()) != s) { dismiss(p); return; }
        setups.remove(p.getUniqueId());
        boolean showcase = s.kind == ShopKind.SHOWCASE;
        Long amount = showcase ? Long.valueOf(1) : qty(view, "amount", sellStack);
        Long price = qty(view, "price", payStack);
        Boolean loc = view.getBoolean("location");
        if (amount == null || price == null) {
            ignored.merge("bad-number", 1, Integer::sum);
            log("ignored", p, Map.of("why", "bad-number"));
            dismiss(p);
            bar(p, "shops-ux-bad-number");
            return;
        }
        SetupSpec spec = new SetupSpec(s.body, s.kind, showcase ? null : one(s.sell), one(s.pay), amount, price, loc == null || loc);
        Result r = run(p, Request.setup(o.nonce(), spec), null, o);
        if (!r.ok()) { dismiss(p); say(p, r); return; }
        p.playSound(p.getLocation(), Sound.BLOCK_NOTE_BLOCK_CHIME, 0.7f, 1.3f);
        ShopView v = r.after() != null ? r.after() : api.at(s.body);
        plugin.messenger().send(p, "shops-ux-opened", Messenger.Channel.CHAT);
        if (v != null) openOwner(p, v.id());                 // straight to stocking: tap your items below
        else dismiss(p);
    }

    // ------------------------------------------------------------------ menus: shared
    void showMenu(Player p, Menu m) {
        menus.put(p.getUniqueId(), m);
        p.openInventory(m.inv);
    }

    Menu menuOf(Player p) {
        Menu m = menus.get(p.getUniqueId());
        if (m == null) return null;
        InventoryHolder h = p.getOpenInventory().getTopInventory().getHolder(false);
        return h == m ? m : null;
    }

    static ItemStack pane() {
        ItemStack it = new ItemStack(Material.GRAY_STAINED_GLASS_PANE);
        it.editMeta(m -> m.setHideTooltip(true));
        return ShopDisplays.mark(it);
    }

    static ItemStack buttonItem(Material mat, String name, List<Component> lore) {
        ItemStack it = new ItemStack(mat);
        it.editMeta(m -> {
            m.displayName(plain(name, Brand.GLOW));
            m.lore(lore);
        });
        return ShopDisplays.mark(it);
    }

    private static ItemStack tabItem(Material mat, String name, boolean selected, List<Component> lore) {
        ItemStack it = buttonItem(mat, (selected ? "▶ " : "") + name, lore);
        if (selected) it.editMeta(m -> m.setEnchantmentGlintOverride(true));
        return it;
    }

    /** A menu icon of a real stack: full under the size budget, else the look + a contents summary. */
    static ItemStack icon(ItemStack it, boolean full) {
        ItemStack icon = full ? ShopDisplays.full(it) : ShopDisplays.lookOnly(it);
        if (!full) {
            List<Component> lore = new ArrayList<>();
            for (String s : ShopDisplays.contents(it)) lore.add(plain(s, Brand.IRON));
            if (!lore.isEmpty()) icon.lore(lore);
        }
        return icon;
    }

    static List<Component> loreOf(ItemStack it) {
        List<Component> l = it.lore();
        return l == null ? List.of() : l;
    }

    // ------------------------------------------------------------------ clicks: every one cancelled, then read
    @EventHandler(priority = EventPriority.LOWEST)
    void onClick(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder(false) instanceof Menu m)) return;
        e.setCancelled(true);                                // first, always: nothing in a shop menu is a vanilla move
        if (!(e.getWhoClicked() instanceof Player p) || !p.getUniqueId().equals(m.viewer) || menus.get(p.getUniqueId()) != m) return;
        ClickType c = e.getClick();
        if (c != ClickType.LEFT && c != ClickType.RIGHT && c != ClickType.SHIFT_LEFT && c != ClickType.SHIFT_RIGHT) return;
        if (!tradeMode(p)) { p.closeInventory(); return; }
        switch (m.type) {
            case PICK -> pickClick(p, m, e);
            case OWNER -> ownerClick(p, m, e);
            case BROWSE -> browseClick(p, m, e.getRawSlot());
            case DIRECTORY -> directory.click(p, m, e.getRawSlot());
        }
    }

    /** The belt to the braces: whatever another listener did, a click in a shop menu stays cancelled. */
    @EventHandler(priority = EventPriority.HIGHEST)
    void onClickLast(InventoryClickEvent e) {
        if (e.getView().getTopInventory().getHolder(false) instanceof Menu) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    void onDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder(false) instanceof Menu) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    void onDragLast(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder(false) instanceof Menu) e.setCancelled(true);
    }

    /**
     * DECISIONS "Custom menus survive being opened again": a reopen closes the view first (OPEN_NEW) and opens it in the
     * same call, so the bookkeeping is dropped a tick later and only if that player isn't viewing this menu any more.
     */
    @EventHandler(priority = EventPriority.MONITOR)
    void onClose(InventoryCloseEvent e) {
        if (!(e.getInventory().getHolder(false) instanceof Menu m) || !(e.getPlayer() instanceof Player p)) return;
        Bukkit.getScheduler().runTask(plugin, () -> {
            // (a setup in progress stays: the terms dialog follows the picker, a new right-click starts over)
            if (menus.get(p.getUniqueId()) == m && p.getOpenInventory().getTopInventory().getHolder(false) != m)
                menus.remove(p.getUniqueId());
        });
    }

    @EventHandler
    void onQuit(PlayerQuitEvent e) {
        UUID u = e.getPlayer().getUniqueId();
        offers.remove(u);
        setups.remove(u);
        menus.remove(u);
        lastLine.remove(u);
    }

    /** H-28: a game mode change closes every shop view and offer of that player. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onMode(PlayerGameModeChangeEvent e) {
        Player p = e.getPlayer();
        UUID u = p.getUniqueId();
        boolean had = offers.remove(u) != null | setups.remove(u) != null;
        Menu m = menus.remove(u);
        if (m != null && p.getOpenInventory().getTopInventory().getHolder(false) == m) p.closeInventory();
        if (had) Bukkit.getScheduler().runTask(plugin, () -> { if (p.isOnline()) p.closeDialog(); });
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onDeath(org.bukkit.event.entity.PlayerDeathEvent e) {
        UUID u = e.getPlayer().getUniqueId();
        offers.remove(u);
        setups.remove(u);
        menus.remove(u);
    }

    // ------------------------------------------------------------------ change events (same tick)
    /**
     * Every change, the same tick: the floating display (cheap: only what changed is written). Open owner / showcase
     * menus of that shop: at once for the player who acted and for settings / ended / lost (privacy, H-22 fingerprints
     * keep any delayed view safe), else coalesced into the next half-second tick (a hopper-fed shop changes every few
     * ticks). /shops pages, markers and the web map: ShopDirectory's coalesced refresh.
     */
    private void changed(ShopsApi.ShopChange c) {
        try {
            boolean now = urgent(c), every = "*".equals(c.shopId());       // "*": frozen / thawed, every shop
            if (every) for (ShopView v : api.all()) displays.update(v.id(), v);    // (rare: an op or a backup)
            else displays.update(c.shopId(), c.after());
            for (Map.Entry<UUID, Menu> en : List.copyOf(menus.entrySet())) {
                Menu m = en.getValue();
                if (m.type == MenuType.DIRECTORY || !(every || Objects.equals(m.shopId, c.shopId()))) continue;
                if (now || en.getKey().equals(c.actor())) renderShopMenu(en.getKey(), m);
                else pendingMenus.add(en.getKey());
            }
            notes.changed(c);
            directory.changed(c);
        } catch (RuntimeException ex) {
            plugin.getLogger().log(java.util.logging.Level.WARNING, "shops: a display update failed", ex);
        }
    }

    /**
     * A change that can take a shop (or its location) off someone's screen or flip what a tap would do: settings
     * (listed, location, paused, price), created / ended / lost / recovered, frozen / thawed. Shown at once, never batched.
     */
    static boolean urgent(ShopsApi.ShopChange c) {
        return c.after() == null || c.after().lost() || c.kind() == ShopsApi.Kind.SETTINGS || c.kind() == ShopsApi.Kind.SETUP
                || c.kind() == ShopsApi.Kind.COLLECT_LOST || switch (c.type()) {
                    case SETTINGS, CREATED, ENDED, LOST, FROZEN, THAWED -> true;
                    default -> false;
                };
    }

    private final java.util.Set<UUID> pendingMenus = new java.util.HashSet<>();
    int menuRenders;                                                     // test probe

    private void renderShopMenu(UUID viewer, Menu m) {
        pendingMenus.remove(viewer);
        Player p = Bukkit.getPlayer(viewer);
        if (p == null || p.getOpenInventory().getTopInventory().getHolder(false) != m) return;
        ShopView v = api.view(m.shopId);
        if (v == null || v.lost()) { p.closeInventory(); return; }
        menuRenders++;
        if (m.type == MenuType.OWNER) renderOwner(m, v);
        else if (m.type == MenuType.BROWSE) renderBrowse(m, v);
    }

    private void flushMenus() {
        for (UUID u : List.copyOf(pendingMenus)) {
            Menu m = menus.get(u);
            if (m == null) pendingMenus.remove(u);
            else renderShopMenu(u, m);
        }
    }

    List<Menu> directoryMenus() {
        List<Menu> l = new ArrayList<>();
        for (Menu m : menus.values()) if (m.type == MenuType.DIRECTORY) l.add(m);
        return l;
    }

    List<String> lookLines(Player p, Block b) {
        if (!on()) return null;
        List<String> l = displays.lookLines(b);
        if (l != null) {
            ShopView v = api.at(b);
            if (v != null && !p.getUniqueId().equals(v.owner())) plugin.hints().offer(p, "shops-look");
        }
        return l;
    }

    void shutdown() {
        for (Map.Entry<UUID, Menu> en : List.copyOf(menus.entrySet())) {
            Player p = Bukkit.getPlayer(en.getKey());
            if (p != null && p.getOpenInventory().getTopInventory().getHolder(false) == en.getValue()) p.closeInventory();
        }
        for (UUID u : List.copyOf(offers.keySet())) { Player p = Bukkit.getPlayer(u); if (p != null) p.closeDialog(); }
        menus.clear();
        offers.clear();
        setups.clear();
        displays.shutdown();
        notes.save();
    }

    // ------------------------------------------------------------------ test hooks
    private void hooks() {
        TestHooks t = plugin.testHooks();
        t.state("shops-ux", a -> {                           // shops-ux <player>: their open shop screen, offer, setup
            Player p = Bukkit.getPlayerExact(a.trim());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("ignored", ignored);
            if (p == null) return m;
            Menu menu = menuOf(p);
            m.put("menu", menu == null ? "" : menu.type.name());
            if (menu != null) {
                m.put("shop", String.valueOf(menu.shopId));
                m.put("tab", menu.tab.name());
                m.put("page", menu.page);
                List<Map<String, Object>> slots = new ArrayList<>();
                for (int i = 0; i < menu.inv.getSize(); i++) {
                    ItemStack it = menu.inv.getItem(i);
                    if (it == null || it.isEmpty()) continue;
                    Map<String, Object> s = new LinkedHashMap<>(TestHooks.item(it));
                    s.put("slot", i);
                    s.put("marked", ShopDisplays.marked(it));
                    slots.add(s);
                }
                m.put("slots", slots);
            }
            Offer o = offers.get(p.getUniqueId());
            m.put("offer", o == null ? "" : o.what());
            m.put("setup", setups.containsKey(p.getUniqueId()));
            return m;
        });
        t.state("shops-displays", a -> displays.state());
        t.state("shops-maps", a -> Map.of("web", directory.mapState(), "client", directory.markerState(), "layer", directory.layerState(),
                "refreshes", directory.refreshes(), "pages", directory.renders(), "builds", directory.builds(), "menuRenders", menuRenders));
        t.state("shops-flush", a -> { notes.flushNow(); return Map.of("ok", true); });
        t.state("shops-look", a -> {                         // shops-look <player> x y z: the look-at panel lines
            String[] s = a.trim().split("\\s+");
            Player p = Bukkit.getPlayerExact(s[0]);
            if (p == null) return Map.of("error", "no such player");
            List<String> l = lookLines(p, p.getWorld().getBlockAt(Integer.parseInt(s[1]), Integer.parseInt(s[2]), Integer.parseInt(s[3])));
            return Map.of("lines", l == null ? List.of() : l);
        });
        t.state("shops-hint-clock", a -> {                   // shops-hint-clock <player> <minutes>: playtime, then the check
            String[] v = a.trim().split("\\s+");
            Player p = Bukkit.getPlayerExact(v[0]);
            if (p == null) return Map.of("error", "no such player");
            p.setStatistic(org.bukkit.Statistic.PLAY_ONE_MINUTE, Integer.parseInt(v[1]) * 1200);
            notes.playHintsNow();
            return Map.of("ok", true);
        });
        t.state("shops-open", a -> {                         // shops-open <player>: /shops
            Player p = Bukkit.getPlayerExact(a.trim());
            if (p != null) directory.open(p, false);
            return Map.of("ok", p != null);
        });
        t.reset("shops-ux", () -> {
            for (Map.Entry<UUID, Menu> en : List.copyOf(menus.entrySet())) {
                Player p = Bukkit.getPlayer(en.getKey());
                if (p != null) p.closeInventory();
            }
            menus.clear(); offers.clear(); setups.clear(); lastLine.clear(); ignored.clear();
            pendingMenus.clear();
            notes.reset();
            displays.reset();
            directory.reset();
        });
    }
}
