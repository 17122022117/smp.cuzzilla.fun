package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.SurvivalCars.Live;
import fun.cuzzilla.smp.polish.core.CarFit;
import fun.cuzzilla.smp.polish.core.CarPaint;
import fun.cuzzilla.smp.polish.core.GunsmithRules;
import fun.cuzzilla.smp.polish.core.RadioRules;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.DyeColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.block.Block;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

/**
 * The car's screens (docs/CARS-PLAN.md § Survival): the Car Workshop's menu (parts, cars, tyres, repair, paint), the car
 * menu (fuel, radio dial, seats, trunk) and the trunk.
 *
 * The trunk is one shared 9-slot inventory per car, like a chest: anyone near can open it, everyone looking at it sees
 * the same items. After every click its contents go into the registry (on disk) in the next tick, as the /vault does,
 * and again when it closes; the item that moved goes into the player's saved data in the same step. So a hard crash can
 * lose or double at most what one click moved within one tick (vanilla's own chest has a wider window: until the next
 * autosave).
 */
final class CarMenus implements Listener {
    static final int TRUNK = 9;
    private final SmpPolish plugin;
    private final SurvivalCars cars;

    CarMenus(SmpPolish plugin, SurvivalCars cars) {
        this.plugin = plugin;
        this.cars = cars;
    }

    static final class Trunk implements InventoryHolder, LiveNet.Shown {
        final Live l;
        Inventory inv;

        Trunk(Live l) {
            this.l = l;
        }

        @Override
        public Inventory getInventory() {
            return inv;
        }
    }

    private static final class Menu implements InventoryHolder, LiveNet.Shown {
        Inventory inv;
        final String kind;
        final Block workshop;
        final Live car;
        String tab = "cars";
        /** The car menu: does the driver change gear by hand (as this menu last set it)? */
        boolean byHand;
        final Map<Integer, String> slots = new HashMap<>();

        Menu(String kind, Block workshop, Live car) {
            this.kind = kind;
            this.workshop = workshop;
            this.car = car;
        }

        @Override
        public Inventory getInventory() {
            return inv;
        }
    }

    private static Component grey(String s) {
        return Component.text(s, NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false);
    }

    private static ItemStack button(Material m, String name, String... lore) {
        ItemStack it = new ItemStack(m);
        it.editMeta(x -> {
            x.itemName(Component.text(name, NamedTextColor.WHITE));
            List<Component> l = new ArrayList<>();
            for (String s : lore) l.add(grey(s));
            x.lore(l);
        });
        return it;
    }

    private void log(String event, Object... kv) {
        if (!plugin.testHooks().active()) return;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("event", event);
        for (int i = 0; i < kv.length; i += 2) m.put(String.valueOf(kv[i]), kv[i + 1]);
        plugin.testHooks().log("SMPCAR", m);
    }

    // ------------------------------------------------------------------ the trunk

    void trunk(Player p, Live l) {
        if (cars.trunkShut(p, l)) return;                // (in somebody's base: a container like the chests there)
        if (l.trunk != null && p.getOpenInventory().getTopInventory() == l.trunk.inv) {
            return;                                      // (a second click with it open: reopening closed it under them)
        }
        if (l.trunk == null) {
            Trunk t = new Trunk(l);
            t.inv = Bukkit.createInventory(t, TRUNK * 2, Component.text("Trunk"));
            ItemStack[] in = new ItemStack[TRUNK];
            for (int i = 0; i < TRUNK && i < l.e.trunk.length; i++) in[i] = l.e.trunk[i] == null ? null : ItemStack.deserializeBytes(l.e.trunk[i]);
            t.inv.setContents(in);
            l.trunk = t;
            refreshTrunk(l);
        }
        p.openInventory(l.trunk.inv);
        p.playSound(p.getLocation(), Sound.BLOCK_IRON_TRAPDOOR_OPEN, 0.8f, 0.9f);
        log("trunk-open", "car", l.e.id, "player", p.getName());
        cars.lid(l);
    }

    /** Is the lid open: someone has the trunk menu open. */
    boolean lidOpen(Live l) {
        return l.trunk != null && !l.trunk.inv.getViewers().isEmpty();
    }

    /**
     * The second row: the tenth slot is the trunk place (a saloon's: "Climb in" when free, who is in there when not),
     * the rest blank. Nothing can be put there: every slot holds a one-item button (a shift-click finds no room).
     */
    void refreshTrunk(Live l) {
        if (l.trunk == null) return;
        int t = l.b.trunk();
        Player in = t < 0 ? null : l.b.riders[t];
        for (int i = TRUNK; i < TRUNK * 2; i++) {
            ItemStack it = i == TRUNK && t >= 0
                    ? in == null ? button(Material.OAK_TRAPDOOR, "Climb in", "lie down in the trunk · sneak to get out")
                    : button(Material.PLAYER_HEAD, in.getName() + " is in there", "they get out by sneaking")
                    : button(Material.GRAY_STAINED_GLASS_PANE, " ");
            it.editMeta(x -> {
                x.setMaxStackSize(1);
                x.getPersistentDataContainer().set(FILLER, org.bukkit.persistence.PersistentDataType.BYTE, (byte) 1);
            });
            l.trunk.inv.setItem(i, it);
        }
    }

    private static final org.bukkit.NamespacedKey FILLER = new org.bukkit.NamespacedKey("smppolish", "trunk_button");

    /** The second row is buttons only: the tenth slot climbs in, nothing moves. */
    @EventHandler(priority = EventPriority.LOW)
    void onTrunkButton(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder(false) instanceof Trunk t)) return;
        boolean button = e.getClickedInventory() == e.getView().getTopInventory() && e.getSlot() >= TRUNK;
        ItemStack cur = e.getCurrentItem();
        boolean filler = cur != null && cur.hasItemMeta() && cur.getItemMeta().getPersistentDataContainer().has(FILLER);
        if (button || filler || e.getAction() == org.bukkit.event.inventory.InventoryAction.COLLECT_TO_CURSOR) e.setCancelled(true);
        if (button && e.getSlot() == TRUNK && e.getWhoClicked() instanceof Player p && t.l.b.trunk() >= 0 && t.l.b.riders[t.l.b.trunk()] == null) {
            Bukkit.getScheduler().runTask(plugin, () -> {
                p.closeInventory();
                cars.climbIn(p, t.l);
            });
        }
    }

    @EventHandler(priority = EventPriority.LOW)
    void onTrunkButtonDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder(false) instanceof Trunk && e.getRawSlots().stream().anyMatch(s -> s >= TRUNK && s < TRUNK * 2))
            e.setCancelled(true);
    }

    /** The trunk's contents into the registry entry (not yet on disk). */
    void sync(Live l) {
        if (l.trunk == null) return;
        ItemStack[] c = l.trunk.inv.getContents();
        if (l.e.trunk.length != TRUNK) l.e.trunk = Arrays.copyOf(l.e.trunk, TRUNK);
        for (int i = 0; i < TRUNK; i++) l.e.trunk[i] = c[i] == null || c[i].isEmpty() ? null : c[i].serializeAsBytes();
    }

    private void written(Live l, HumanEntity who) {
        sync(l);
        cars.saveWith(who);                              // (next tick, once however many clicks this tick)
    }

    /** Everyone out of it, contents written into the entry (the caller saves). */
    void closeTrunk(Live l) {
        if (l.trunk == null) return;
        Trunk t = l.trunk;
        sync(l);
        for (HumanEntity h : List.copyOf(t.inv.getViewers())) h.closeInventory();
        sync(l);
        l.trunk = null;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onTrunkClick(InventoryClickEvent e) {
        if (e.getView().getTopInventory().getHolder(false) instanceof Trunk t) Bukkit.getScheduler().runTask(plugin, () -> {
            if (t.l.trunk == t) written(t.l, e.getWhoClicked());
        });
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onTrunkDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder(false) instanceof Trunk t) Bukkit.getScheduler().runTask(plugin, () -> {
            if (t.l.trunk == t) written(t.l, e.getWhoClicked());
        });
    }

    /** Car items don't go into a trunk (a car in its own trunk would vanish with it). */
    @EventHandler(priority = EventPriority.HIGH)
    void onTrunkPut(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder(false) instanceof Trunk)) return;
        ItemStack moving = e.getClick().isShiftClick() ? e.getCurrentItem()
                : e.getClick() == org.bukkit.event.inventory.ClickType.NUMBER_KEY ? e.getWhoClicked().getInventory().getItem(e.getHotbarButton())
                : e.getClick() == org.bukkit.event.inventory.ClickType.SWAP_OFFHAND ? e.getWhoClicked().getInventory().getItemInOffHand()
                : e.getCursor();
        boolean intoTrunk = e.getClick().isShiftClick() ? e.getClickedInventory() != e.getView().getTopInventory()
                : e.getClickedInventory() == e.getView().getTopInventory();
        if (intoTrunk && moving != null && cars.parts().carOf(moving) != null) e.setCancelled(true);
        if (intoTrunk && moving != null && !moving.isEmpty() && !e.isCancelled() && e.getView().getTopInventory().getHolder(false) instanceof Trunk t
                && trunkBytes(t.l) - leaving(e) + moving.serializeAsBytes().length > TRUNK_BYTES) {
            e.setCancelled(true);                       // (every trunk is in cars.yml, written whole: a shulker of full books
            if (e.getWhoClicked() instanceof Player p)  //  is megabytes, nine of them stalled every save)
                plugin.messenger().send(p, "car-trunk-heavy", Messenger.Channel.ACTIONBAR);
            cars.log("trunk-heavy", "how", e.getClick().name(), "player", e.getWhoClicked().getName());
        }
        if (e.getClick() == org.bukkit.event.inventory.ClickType.SWAP_OFFHAND && e.getClickedInventory() == e.getView().getTopInventory()
                && cars.parts().carOf(e.getWhoClicked().getInventory().getItemInOffHand()) != null) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH)
    void onTrunkDragIn(InventoryDragEvent e) {
        if (!(e.getView().getTopInventory().getHolder(false) instanceof Trunk t) || e.getRawSlots().stream().noneMatch(s -> s < TRUNK)) return;
        if (cars.parts().carOf(e.getOldCursor()) != null) e.setCancelled(true);
        else if (trunkBytes(t.l) + e.getOldCursor().serializeAsBytes().length > TRUNK_BYTES) {
            e.setCancelled(true);
            if (e.getWhoClicked() instanceof Player p) plugin.messenger().send(p, "car-trunk-heavy", Messenger.Channel.ACTIONBAR);
            cars.log("trunk-heavy", "how", "DRAG", "player", e.getWhoClicked().getName());
        }
    }

    /** What a click into a trunk slot takes out of it as it puts something in (a swap): an over-full trunk still empties. */
    private static int leaving(InventoryClickEvent e) {
        ItemStack out = e.getClick().isShiftClick() ? null : e.getCurrentItem();
        return out == null || out.isEmpty() ? 0 : out.serializeAsBytes().length;
    }

    /** The most a trunk holds, serialized (cars.yml carries every trunk, whole, on every write). */
    static final int TRUNK_BYTES = 1 << 20;

    /** What the trunk holds now, serialized (the open inventory, which may be ahead of the entry). */
    static int trunkBytes(Live l) {
        int n = 0;
        if (l.trunk != null) {
            for (int i = 0; i < TRUNK; i++) {
                ItemStack it = l.trunk.inv.getItem(i);
                if (it != null && !it.isEmpty()) n += it.serializeAsBytes().length;
            }
        } else {
            for (byte[] b : l.e.trunk) if (b != null) n += b.length;
        }
        return n;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onClose(InventoryCloseEvent e) {
        if (e.getInventory().getHolder(false) instanceof Trunk t && t.l.trunk == t) {
            written(t.l, e.getPlayer());
            e.getPlayer().getWorld().playSound(e.getPlayer().getLocation(), Sound.BLOCK_IRON_TRAPDOOR_CLOSE, SoundCategory.BLOCKS, 0.8f, 0.9f);
            // the Trunk stays as long as the car (closeTrunk lets go of it): letting go here when the last viewer closed
            // made a reopen on top of an open view an orphan screen (audit 2026-12-22: taken = still in the trunk)
            Bukkit.getScheduler().runTask(plugin, () -> cars.lid(t.l));
        }
    }

    /** Walked away from it, or it drove off: the trunk closes. */
    void tick() {
        for (Live l : List.copyOf(cars.live())) {
            if (l.trunk == null) continue;
            Location at = l.at();
            for (HumanEntity h : List.copyOf(l.trunk.inv.getViewers()))
                if (h.getWorld() != at.getWorld() || h.getLocation().distanceSquared(at) > 8 * 8) h.closeInventory();
        }
    }

    void leftCar(Player p) {
        if (p.getOpenInventory().getTopInventory().getHolder(false) instanceof Menu m && m.car != null) p.closeInventory();
    }

    @EventHandler
    void onQuit(PlayerQuitEvent e) {
        e.getPlayer().closeInventory();
    }

    // ------------------------------------------------------------------ the car menu (R while seated)

    void car(Player p, Live l) {
        Menu h = new Menu("car", null, l);
        h.byHand = CarNet.byHand(l.b);
        h.inv = Bukkit.createInventory(h, 27, Component.text(l.m.name()));
        fillCar(p, h);
        p.openInventory(h.inv);
        log("menu", "car", l.e.id, "player", p.getName());
    }

    private void fillCar(Player p, Menu h) {
        Live l = h.car;
        h.inv.clear();
        h.slots.clear();
        int fuel = (int) Math.round(100 * l.fuel() / l.m.tank());
        double worst = 0;
        for (int i = 0; i < l.e.wear.length; i++) worst = Math.max(worst, l.wear(i));
        put(h, 0, button(Material.COAL, "Fuel " + fuel + "%", "click with coal, charcoal, a coal block", "or a blaze rod on the cursor to fill up"), "fuel");
        put(h, 1, button(l.wrecked() ? Material.BLAZE_POWDER : Material.IRON_INGOT,
                l.wrecked() ? "Wrecked" : "Condition " + Math.round(100 * l.e.health / l.m.health()) + "%", "a repair kit from the Car Workshop fixes it"), "");
        put(h, 2, button(Material.DRIED_KELP_BLOCK, "Tyres " + Math.round(100 * (1 - Math.min(1, worst))) + "%",
                "new tyres: the Car Workshop, or right-click", "a wheel with a tyre"), "");
        put(h, 4, button(Material.CHEST, "Trunk", "9 slots · anyone can open it"), "trunk");
        int ch = l.e.radio;
        put(h, 6, button(Material.NOTE_BLOCK, ch == 0 ? "Radio off" : "Radio: channel " + ch, "click: −1 · right-click: +1", "shift: ∓10 · everyone inside hears it"), "radio");
        if (l.b.riders[0] == p)                                  // (the driver's own choice: their client sends it)
            put(h, 3, button(h.byHand ? Material.LEVER : Material.COMPARATOR, "Gearbox: " + (h.byHand ? "manual" : "automatic"),
                    h.byHand ? "you change gear · click: automatic" : "it changes gear for you · click: manual"), "gearbox");
        put(h, 7, button(Material.BARRIER, "Radio off", "turns the car radio off"), "radio-off");
        if (plugin.howTo().get("car") != null) put(h, 8, button(Material.BOOK, "How it works", "seats, trunk, keys: click"), "how");
        for (int i = 0; i < l.b.normal && i < 9; i++) {        // (not the trunk place: that is the trunk menu's)
            Player r = l.b.riders[i];
            String name = i == 0 ? "Driver's seat" : "Seat " + (i + 1);
            if (r == null) put(h, 18 + i, i == 0 ? button(Material.LEVER, "Take the wheel", "the driver's seat is free: click to drive")
                    : button(Material.OAK_STAIRS, name, "free: click to move here"), "seat:" + i);
            else put(h, 18 + i, button(r == p ? Material.LIME_DYE : Material.PLAYER_HEAD, name, r == p ? "you" : r.getName()), "");
        }
    }

    private static void put(Menu h, int slot, ItemStack it, String what) {
        h.inv.setItem(slot, it);
        if (!what.isEmpty()) h.slots.put(slot, what);
    }

    // ------------------------------------------------------------------ the workshop

    void workshop(Player p, Block at) {
        if (!cars.on() || !plugin.settings().play(p.getWorld())) {
            plugin.messenger().send(p, "car-not-here", Messenger.Channel.ACTIONBAR);
            return;
        }
        Menu h = new Menu("workshop", at, null);
        h.inv = Bukkit.createInventory(h, 54, Component.text("Car Workshop"));
        fillWorkshop(p, h);
        p.openInventory(h.inv);
        log("workshop-open", "player", p.getName(), "tab", h.tab);
    }

    double reach() {
        return Math.max(2, plugin.settings().merged().getDouble("cars.workshop.reach", 6));
    }

    private Live nearest(Menu h) {
        List<Live> near = cars.near(h.workshop.getLocation().add(0.5, 0.5, 0.5), reach());
        return near.isEmpty() ? null : near.getFirst();
    }

    private static final List<String> TABS = List.of("parts", "cars", "tyres", "repair", "paint");
    private static final Material[] TAB_ICON = {Material.IRON_INGOT, Material.MINECART, Material.DRIED_KELP_BLOCK, Material.ANVIL, Material.CYAN_DYE};

    private void fillWorkshop(Player p, Menu h) {
        h.inv.clear();
        h.slots.clear();
        for (int i = 0; i < TABS.size(); i++) {
            String t = TABS.get(i);
            ItemStack b = button(TAB_ICON[i], Character.toUpperCase(t.charAt(0)) + t.substring(1), t.equals(h.tab) ? "open" : "click to open");
            if (t.equals(h.tab)) b.editMeta(m -> m.setEnchantmentGlintOverride(true));
            put(h, i, b, "tab:" + t);
        }
        put(h, 8, button(Material.BOOK, "How it works", "make the parts, then the car: click it", "tier 1: iron · tier 2: the Nether · tier 3: diamonds",
                "tyres, repair, paint: bring the car within " + (int) reach() + " blocks", "/help cars"), "");
        int s = 9;
        switch (h.tab) {
            case "parts" -> {
                for (String id : cars.parts().parts.keySet()) {
                    if (s >= 54) break;
                    put(h, s++, entry(p, cars.parts().part(id, 1), cars.parts().parts.get(id)), "part:" + id);
                }
            }
            case "cars" -> {
                for (int tier = 1; tier <= 3; tier++) {
                    s = 9 * (1 + (tier - 1) * 2);
                    for (CarModels.Model m : cars.models().all.values()) {
                        if (m.tier() != tier || s >= 9 * (3 + (tier - 1) * 2)) continue;
                        ItemStack it = button(Material.PAPER, m.name(), m.kind() + " · tier " + m.tier() + " · " + m.seats() + (m.seats() == 1 ? " seat" : " seats"),
                                "health " + Math.round(m.health()) + " · tank " + Math.round(m.tank()) + " units");
                        it.editMeta(x -> x.setItemModel(new org.bukkit.NamespacedKey("smp", "car_t" + m.tier())));
                        put(h, s++, entry(p, it, cars.parts().cost(m)), "car:" + m.id());
                    }
                }
            }
            case "tyres" -> {
                Live l = nearest(h);
                if (l == null) put(h, 22, none(), "");
                else {
                    int worn = Integer.bitCount(cars.wornMask(l));
                    StringBuilder dots = new StringBuilder();
                    for (int i = 0; i < l.e.wear.length; i++) dots.append(i > 0 ? " " : "").append(Math.round(100 * (1 - Math.min(1, l.wear(i))))).append('%');
                    ItemStack it = button(Material.DRIED_KELP_BLOCK, "New tyres for the " + l.m.name(), "tyres: " + dots, worn == 0 ? "all fine" : worn + " worn: the old ones are gone");
                    put(h, 22, worn == 0 ? it : entry(p, it, Map.of(fun.cuzzilla.smp.polish.CarParts.TYRE, worn)), worn == 0 ? "" : "tyres:" + l.e.id);
                }
            }
            case "repair" -> {
                Live l = nearest(h);
                if (l == null) put(h, 22, none(), "");
                else if (l.e.health >= l.m.health()) put(h, 22, button(Material.ANVIL, "The " + l.m.name() + " isn't damaged"), "");
                else put(h, 22, entry(p, button(Material.ANVIL, "Full repair: " + l.m.name(), "condition " + Math.round(100 * Math.max(0, l.e.health) / l.m.health()) + "% → 100%"),
                        repair(l)), "repair:" + l.e.id);
            }
            case "paint" -> {
                Live l = nearest(h);
                if (l == null) put(h, 22, none(), "");
                else {
                    List<CarFit.Paint> paints = l.m.fit().paints();
                    for (int i = 0; i < paints.size() && s < 54; i++) {
                        CarFit.Paint c = paints.get(i);
                        ItemStack it = button(dyeNear(c), GunsmithRules.label(c.name()), i == l.e.paint ? "its colour now" : "hold the dye nearest to it and click");
                        if (i == l.e.paint) it.editMeta(m -> m.setEnchantmentGlintOverride(true));
                        put(h, s++, it, "paint:" + l.e.id);
                    }
                }
            }
            default -> { }
        }
    }

    private ItemStack none() {
        return button(Material.STRUCTURE_VOID, "No car here", "bring the car within " + (int) reach() + " blocks of the workshop");
    }

    private Map<String, Integer> repair(Live l) {
        Map<String, Integer> c = cars.parts().repairCost(l.m.tier());
        return c.isEmpty() ? Map.of("iron_ingot", 4) : c;
    }

    /** The dye whose colour is nearest a paint (the icon). */
    private static Material dyeNear(CarFit.Paint c) {
        DyeColor best = DyeColor.WHITE;
        double d = Double.MAX_VALUE;
        for (DyeColor y : DyeColor.values()) {
            var rgb = y.getColor();
            double e = Math.pow(rgb.getRed() - c.r(), 2) + Math.pow(rgb.getGreen() - c.g(), 2) + Math.pow(rgb.getBlue() - c.b(), 2);
            if (e < d) {
                d = e;
                best = y;
            }
        }
        return Material.valueOf(best.name() + "_DYE");
    }

    private ItemStack entry(Player p, ItemStack shown, Map<String, Integer> cost) {
        Map<String, Integer> have = cars.parts().have(p, cost);
        Map<String, Integer> missing = GunsmithRules.missing(cost, have);
        shown.editMeta(m -> {
            List<Component> lore = new ArrayList<>(m.hasLore() ? m.lore() : List.of());
            lore.add(Component.empty());
            lore.add(Component.text("Needs", NamedTextColor.WHITE).decoration(TextDecoration.ITALIC, false));
            cost.forEach((k, n) -> {
                boolean ok = have.get(k) >= n;
                lore.add(Component.text((ok ? " ✔ " : " ✘ ") + n + " × " + cars.parts().label(k), ok ? NamedTextColor.GREEN : NamedTextColor.RED)
                        .append(ok ? Component.empty() : Component.text("  (" + have.get(k) + ")", NamedTextColor.DARK_GRAY))
                        .decoration(TextDecoration.ITALIC, false));
            });
            lore.add(missing.isEmpty() ? Component.text("click", NamedTextColor.GREEN).decoration(TextDecoration.ITALIC, false)
                    : grey("missing " + missing.size() + (missing.size() == 1 ? " thing" : " things")));
            m.lore(lore);
        });
        return shown;
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    void onClick(InventoryClickEvent e) {
        if (!(e.getInventory().getHolder(false) instanceof Menu h)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player p) || e.getClickedInventory() != e.getInventory()) return;
        String what = h.slots.get(e.getRawSlot());
        if (what == null) return;
        if (h.car != null) carClick(p, h, what, e);
        else workshopClick(p, h, what);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    void onDrag(InventoryDragEvent e) {
        if (e.getInventory().getHolder(false) instanceof Menu) e.setCancelled(true);
    }

    private void carClick(Player p, Menu h, String what, InventoryClickEvent e) {
        Live l = h.car;
        if (cars.live().stream().noneMatch(x -> x == l) || plugin.carNet().ridden(p) != l.b) {
            p.closeInventory();
            return;
        }
        switch (what) {
            case "trunk" -> {
                cars.menus().trunk(p, l);
                return;
            }
            case "fuel" -> {
                ItemStack cur = e.getCursor();
                if (cur.isEmpty()) return;
                ItemStack keep = p.getInventory().getItemInMainHand();     // (refuel reads the hand: the cursor stands in for it)
                p.getInventory().setItemInMainHand(cur);
                p.setItemOnCursor(null);
                cars.refuel(p, l);
                ItemStack left = p.getInventory().getItemInMainHand();
                p.getInventory().setItemInMainHand(keep);
                p.setItemOnCursor(left.isEmpty() ? null : left);
            }
            case "radio" -> {
                int step = (e.isShiftClick() ? 10 : 1) * (e.isRightClick() ? 1 : -1);
                cars.tune(l, l.e.radio == 0 ? RadioRules.MIN : RadioRules.tune(l.e.radio, step));
                plugin.messenger().send(p, "car-radio", Messenger.Channel.ACTIONBAR, Placeholder.unparsed("ch", String.valueOf(l.e.radio)));
            }
            case "gearbox" -> {
                if (l.b.riders[0] != p) break;
                h.byHand = !h.byHand;
                plugin.carNet().box(p, h.byHand);
                log("gearbox", "car", l.e.id, "player", p.getName(), "manual", h.byHand);
            }
            case "how" -> {
                plugin.howTo().open(p, "car", x -> {                 // (it takes the menu's place; back to it if they still sit in the car)
                    HowTo.dismiss(x);
                    if (plugin.carNet().ridden(x) == l.b) car(x, l);
                });
                return;
            }
            case "radio-off" -> {
                cars.tune(l, 0);
                plugin.messenger().send(p, "car-radio-off", Messenger.Channel.ACTIONBAR);
            }
            default -> {
                if (what.startsWith("seat:")) {
                    int seat = Integer.parseInt(what.substring(5));
                    p.closeInventory();
                    plugin.carNet().enter(p, l.b, seat);
                    return;
                }
            }
        }
        fillCar(p, h);
    }

    private void workshopClick(Player p, Menu h, String what) {
        if (!h.workshop.getWorld().equals(p.getWorld()) || p.getLocation().distanceSquared(h.workshop.getLocation().add(0.5, 0.5, 0.5)) > 8 * 8
                || !plugin.carWorkshop().isWorkshop(h.workshop)) {
            p.closeInventory();
            return;
        }
        int colon = what.indexOf(':');
        String kind = what.substring(0, colon), id = what.substring(colon + 1);
        switch (kind) {
            case "tab" -> {
                h.tab = id;
                p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.4f, 1.2f);
            }
            case "part" -> {
                Map<String, Integer> cost = cars.parts().parts.get(id);
                if (cost == null) return;
                if (!cars.parts().has(p, cost)) {
                    cars.parts().sayMissing(p, cost);
                    return;
                }
                cars.parts().take(p, cost);
                for (ItemStack left : p.getInventory().addItem(cars.parts().part(id, 1)).values()) p.getWorld().dropItem(p.getLocation(), left);
                p.saveData();
                p.playSound(p.getLocation(), Sound.BLOCK_SMITHING_TABLE_USE, 0.8f, 1.3f);
                plugin.messenger().send(p, "gunsmith-made", Messenger.Channel.ACTIONBAR, Placeholder.unparsed("item", cars.parts().label(id)));
                log("part", "player", p.getName(), "part", id);
            }
            case "car" -> {
                CarModels.Model m = cars.models().all.get(id);
                if (m == null) return;
                Map<String, Integer> cost = cars.parts().cost(m);
                if (!cars.parts().has(p, cost)) {
                    cars.parts().sayMissing(p, cost);
                    return;
                }
                cars.parts().take(p, cost);
                if (cars.build(p, m) == null) {                      // the registry couldn't be written: the parts go back
                    for (var c : cost.entrySet()) {
                        ItemStack back = cars.parts().part(c.getKey(), c.getValue());
                        if (back == null) back = new ItemStack(java.util.Objects.requireNonNullElse(Material.matchMaterial(c.getKey()), Material.IRON_INGOT), c.getValue());
                        for (ItemStack left : p.getInventory().addItem(back).values()) p.getWorld().dropItem(p.getLocation(), left);
                    }
                    plugin.messenger().send(p, "car-save-failed", Messenger.Channel.ACTIONBAR);
                    return;
                }
                p.playSound(p.getLocation(), Sound.BLOCK_ANVIL_USE, 0.8f, 0.9f);
                plugin.messenger().send(p, "car-built", Messenger.Channel.ACTIONBAR, Placeholder.unparsed("car", m.name()));
                p.closeInventory();
                return;
            }
            case "tyres" -> {
                Live l = carNear(p, h, id);
                if (l == null) return;
                int mask = cars.wornMask(l), n = Integer.bitCount(mask);
                if (n == 0) {
                    plugin.messenger().send(p, "car-tyres-none", Messenger.Channel.ACTIONBAR);
                    break;
                }
                Map<String, Integer> cost = Map.of(CarParts.TYRE, n);
                if (!cars.parts().has(p, cost)) {
                    cars.parts().sayMissing(p, cost);
                    return;
                }
                cars.parts().take(p, cost);
                cars.newTyres(l, mask);
                p.saveData();
                plugin.messenger().send(p, "car-tyres-new", Messenger.Channel.ACTIONBAR, Placeholder.unparsed("n", String.valueOf(n)));
                log("tyres", "car", l.e.id, "player", p.getName(), "n", n);
            }
            case "repair" -> {
                Live l = carNear(p, h, id);
                if (l == null || l.e.health >= l.m.health()) break;
                Map<String, Integer> cost = repair(l);
                if (!cars.parts().has(p, cost)) {
                    cars.parts().sayMissing(p, cost);
                    return;
                }
                cars.parts().take(p, cost);
                cars.heal(l, l.m.health());
                p.saveData();
                plugin.messenger().send(p, "car-repaired", Messenger.Channel.ACTIONBAR, Placeholder.unparsed("pct", "100"));
                log("repaired", "car", l.e.id, "player", p.getName(), "health", l.e.health, "at", "workshop");
            }
            case "paint" -> {
                Live l = carNear(p, h, id);
                if (l == null) return;
                paint(p, l);
            }
            default -> { }
        }
        fillWorkshop(p, h);
    }

    private Live carNear(Player p, Menu h, String id) {
        Live l = nearest(h);
        if (l == null || !String.valueOf(l.e.id).equals(id)) {
            plugin.messenger().send(p, "car-none-near", Messenger.Channel.ACTIONBAR, Placeholder.unparsed("n", String.valueOf((int) reach())));
            fillWorkshop(p, h);
            return null;
        }
        return l;
    }

    /** One dye from the hand picks the model's colour nearest to it (docs/CARS-PLAN.md § Extras). */
    private void paint(Player p, Live l) {
        ItemStack hand = p.getInventory().getItemInMainHand();
        DyeColor dye = hand.getType().name().endsWith("_DYE") && !hand.hasItemMeta() ? dyeOf(hand.getType()) : null;
        if (dye == null) {
            plugin.messenger().send(p, "car-paint-dye", Messenger.Channel.ACTIONBAR);
            return;
        }
        var rgb = dye.getColor();
        int i = CarPaint.nearest(l.m.fit().paints(), rgb.getRed(), rgb.getGreen(), rgb.getBlue());
        if (i < 0) {
            plugin.messenger().send(p, "car-paint-none", Messenger.Channel.ACTIONBAR);
            return;
        }
        if (i == l.e.paint) {
            plugin.messenger().send(p, "car-paint-same", Messenger.Channel.ACTIONBAR);
            return;
        }
        hand.setAmount(hand.getAmount() - 1);
        p.getInventory().setItemInMainHand(hand.getAmount() > 0 ? hand : null);
        cars.paint(l, i);
        p.saveData();
        plugin.messenger().send(p, "car-painted", Messenger.Channel.ACTIONBAR, Placeholder.unparsed("paint", GunsmithRules.label(l.m.fit().paints().get(i).name())));
        log("painted", "car", l.e.id, "player", p.getName(), "paint", i, "dye", dye.name());
    }

    private static DyeColor dyeOf(Material m) {
        try {
            return DyeColor.valueOf(m.name().substring(0, m.name().length() - 4));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
