package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.GunMath.Spec;
import fun.cuzzilla.smp.polish.core.GunsmithRules;
import io.papermc.paper.datacomponent.DataComponentTypes;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.Tag;
import org.bukkit.block.Block;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

/**
 * The Gunsmith's Bench menu (docs/GUNS-PLAN.md § survival): the bench block ({@link GunBench}) opens a menu of
 * gun parts and every survival gun, grouped by tier. Before the season starts a fletching table opens it too (the old
 * bench, owner 2026-12-21: fair to the test phase's benches), then fletching tables are vanilla again. Each entry lists what it costs and what you have; a click makes it
 * when nothing is missing. Recipes: config {@code guns.gunsmith} ({@link GunsmithRules}). Survival servers with guns on
 * only (not the deathmatch server, where every gun is free).
 *
 * Parts are stackable items on an iron-nugget base with a vanilla look ({@code model}), tagged in their PDC; like guns
 * and ammo they never feed a vanilla recipe (SpecialItems). Only plain items count as materials: anything carrying one
 * of our tags (ammo is an iron nugget too) is never eaten as a material.
 */
final class Gunsmith implements Listener {
    private final SmpPolish plugin;
    private final NamespacedKey partKey;
    private final Map<String, Map<String, Integer>> parts = new LinkedHashMap<>(), tiers = new LinkedHashMap<>(), classes = new LinkedHashMap<>();
    private final Map<String, String> partNames = new HashMap<>(), partModels = new HashMap<>();

    Gunsmith(SmpPolish plugin) {
        this.plugin = plugin;
        this.partKey = new NamespacedKey(plugin, "gun-part");
        load();
        plugin.testHooks().state("gunsmith", a -> {         // `state gunsmith <player>`: open the bench menu for them
            Player p = Bukkit.getPlayerExact(a.trim());
            if (p != null && on()) open(p);
            return Map.of("open", p != null && on(), "costs", costsForTest());
        });
        plugin.testHooks().state("gun-repair-cost", a -> Map.of("cost", repairCost(a.trim())));   // `state gun-repair-cost <gun>`
        plugin.testHooks().state("gun-part", a -> {          // `state gun-part <player> <part> [n]`
            String[] v = a.trim().split("\\s+");
            Player p = Bukkit.getPlayerExact(v[0]);
            ItemStack it = v.length > 1 ? part(v[1], v.length > 2 ? Integer.parseInt(v[2]) : 1) : null;
            if (p != null && it != null) p.getInventory().addItem(it);
            return Map.of("given", p != null && it != null);
        });
    }

    boolean on() {
        return plugin.guns().survival();
    }

    void load() {
        var c = plugin.settings().merged();
        parts.clear();
        tiers.clear();
        classes.clear();
        ConfigurationSection p = section("guns.gunsmith.parts");
        if (p != null) for (String id : p.getKeys(false)) {
            parts.put(id, counts(p.getConfigurationSection(id + ".cost")));
            partNames.put(id, p.getString(id + ".name", GunsmithRules.label(id)));
            partModels.put(id, p.getString(id + ".model", "minecraft:iron_nugget"));
        }
        read(section("guns.gunsmith.tiers"), tiers);
        read(section("guns.gunsmith.classes"), classes);
    }

    /**
     * A recipe section: the private file's if it has one, else the shipped one. (Bukkit hands back an EMPTY section for
     * a path only the defaults have once the private file has its own `guns:`; Guns.load works around the same.)
     */
    private ConfigurationSection section(String path) {
        var c = plugin.settings().merged();
        ConfigurationSection own = c.getConfigurationSection(path);
        if (own != null && !own.getKeys(false).isEmpty()) return own;
        return c.getDefaults() == null ? own : c.getDefaults().getConfigurationSection(path);
    }

    private static void read(ConfigurationSection s, Map<String, Map<String, Integer>> into) {
        if (s != null) for (String k : s.getKeys(false)) into.put(k, counts(s.getConfigurationSection(k)));
    }

    private static Map<String, Integer> counts(ConfigurationSection s) {
        Map<String, Integer> m = new LinkedHashMap<>();
        if (s != null) for (String k : s.getKeys(false)) m.put(k, s.getInt(k));
        return m;
    }

    /** A gun's bench cost (null = not craftable: deathmatch-only). */
    Map<String, Integer> cost(String gun) {
        Map<String, Object> raw = plugin.guns().raw(gun);
        Map<String, Integer> explicit = new LinkedHashMap<>();
        if (raw.get("cost") instanceof ConfigurationSection cs) explicit = counts(cs);
        else if (raw.get("cost") instanceof Map<?, ?> m) {                     // set live with /gun set? (plain map)
            for (Map.Entry<?, ?> v : m.entrySet()) if (v.getValue() instanceof Number n) explicit.put(String.valueOf(v.getKey()), n.intValue());
        }
        return GunsmithRules.cost(String.valueOf(raw.get("tier")), String.valueOf(raw.get("class")), tiers, classes, explicit);
    }

    private Map<String, Object> costsForTest() {
        Map<String, Object> out = new LinkedHashMap<>();
        for (String id : plugin.guns().specs().keySet()) {
            Map<String, Integer> c = cost(id);
            if (c != null) out.put(id, c);
        }
        parts.forEach((id, c) -> out.put("part:" + id, c));
        return out;
    }

    // ------------------------------------------------------------------ items

    ItemStack part(String id, int n) {
        if (!parts.containsKey(id)) return null;
        ItemStack it = new ItemStack(Material.IRON_NUGGET, Math.max(1, Math.min(64, n)));
        it.setData(DataComponentTypes.ITEM_MODEL, NamespacedKey.fromString(partModels.get(id)));
        it.editMeta(m -> {
            m.itemName(Component.text(partNames.get(id)));
            m.lore(List.of(Component.text("a gun part · made at the Gunsmith's Bench", NamedTextColor.GRAY)
                    .decoration(TextDecoration.ITALIC, false)));
            m.getPersistentDataContainer().set(partKey, PersistentDataType.STRING, id);
        });
        return it;
    }

    /** The part ids a tier's guns need (guns.gunsmith.tiers.<tier>), only those that are parts. */
    List<String> tierParts(String tier) {
        List<String> out = new java.util.ArrayList<>();
        Map<String, Integer> t = tiers.get(tier);
        if (t != null) for (String k : t.keySet()) if (parts.containsKey(k)) out.add(k);
        return out;
    }

    String partOf(ItemStack it) {
        if (it == null || it.getType() != Material.IRON_NUGGET || !it.hasItemMeta()) return null;
        return it.getItemMeta().getPersistentDataContainer().get(partKey, PersistentDataType.STRING);
    }

    boolean isPart(ItemStack it) {
        return partOf(it) != null;
    }

    /** Ours (a gun, ammo, a part, a glider…): never counted or taken as a plain material. */
    private boolean tagged(ItemStack it) {
        if (!it.hasItemMeta()) return false;
        for (NamespacedKey k : it.getItemMeta().getPersistentDataContainer().getKeys()) {
            if (k.getNamespace().equals(plugin.getName().toLowerCase(java.util.Locale.ROOT))) return true;
        }
        return false;
    }

    private boolean matches(String key, ItemStack it) {
        if (it == null || it.getType().isAir()) return false;
        if (parts.containsKey(key)) return key.equals(partOf(it));
        if (tagged(it)) return false;
        if (key.startsWith("#")) {
            Tag<Material> tag = Bukkit.getTag(Tag.REGISTRY_ITEMS, NamespacedKey.fromString(key.substring(1)), Material.class);
            return tag != null && tag.isTagged(it.getType());
        }
        Material m = Material.matchMaterial(key);
        return m != null && it.getType() == m;
    }

    Map<String, Integer> have(Player p, Map<String, Integer> cost) {
        Map<String, Integer> h = new LinkedHashMap<>();
        for (String key : cost.keySet()) {
            int n = 0;
            for (ItemStack it : p.getInventory().getStorageContents()) if (matches(key, it)) n += it.getAmount();
            h.put(key, n);
        }
        return h;
    }

    private void take(Player p, Map<String, Integer> cost) {
        var inv = p.getInventory();
        int size = inv.getStorageContents().length;
        cost.forEach((key, need) -> {
            int left = need;
            for (int i = 0; i < size && left > 0; i++) {
                ItemStack it = inv.getItem(i);
                if (!matches(key, it)) continue;
                int t = Math.min(left, it.getAmount());
                it.setAmount(it.getAmount() - t);
                inv.setItem(i, it.getAmount() > 0 ? it : null);     // slot by slot: the held gun stays attached
                left -= t;
            }
        });
    }

    private String label(String key) {
        return parts.containsKey(key) ? partNames.get(key) : GunsmithRules.label(key);
    }

    // ------------------------------------------------------------------ the menu

    private static final class Menu implements InventoryHolder, LiveNet.Shown {
        Inventory inv;
        final Map<Integer, String> slots = new HashMap<>();   // slot -> "part:<id>" | "gun:<id>"

        @Override
        public Inventory getInventory() {
            return inv;
        }
    }

    /** Which bench block each player's menu was last opened from (the test hook and nothing else opens it blockless). */
    private final Map<java.util.UUID, Block> openedAt = new HashMap<>();

    /** The menu from a bench block: it closes when that block is broken, like a crafting table's screen. */
    void open(Player p, Block bench) {
        open(p);
        openedAt.put(p.getUniqueId(), bench);
    }

    /** The bench at `b` is gone: whoever still has its menu (or an attachment screen opened from it) open loses the screen. */
    void benchGone(Block b) {
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (!b.equals(openedAt.get(p.getUniqueId()))) continue;
            openedAt.remove(p.getUniqueId());
            InventoryHolder top = p.getOpenInventory().getTopInventory().getHolder();
            if (top instanceof Menu || plugin.attachMenu().reopener(top) != null) p.closeInventory();
        }
    }

    @EventHandler
    void onQuitBench(org.bukkit.event.player.PlayerQuitEvent e) {
        openedAt.remove(e.getPlayer().getUniqueId());
    }

    void open(Player p) {
        openedAt.remove(p.getUniqueId());
        Menu h = new Menu();
        h.inv = Bukkit.createInventory(h, 54, Component.text("Gunsmith's Bench"));
        fill(p, h);
        p.openInventory(h.inv);
        plugin.hints().firstTime(p, "bench-opened");                 // (Nudges: then the free arena is worth a word)
        plugin.testHooks().log("SMPGUNSMITH", Map.of("event", "open", "player", p.getName()));
    }

    /** Row 0: parts (+ the help book at the end). Then each tier starts on a new row: t1, t2, t3. */
    private void fill(Player p, Menu h) {
        h.inv.clear();
        h.slots.clear();
        int slot = 0;
        for (String id : parts.keySet()) {
            if (slot >= 8) break;
            h.inv.setItem(slot, entry(p, part(id, 1), parts.get(id)));
            h.slots.put(slot++, "part:" + id);
        }
        ItemStack held = p.getInventory().getItemInMainHand();
        if (plugin.guns().isGun(held) && held.hasData(DataComponentTypes.MAX_DAMAGE)) {
            ItemStack fix = new ItemStack(Material.ANVIL);
            int dmg = held.hasData(DataComponentTypes.DAMAGE) ? held.getData(DataComponentTypes.DAMAGE) : 0;
            int max = held.getData(DataComponentTypes.MAX_DAMAGE);
            fix.editMeta(m -> {
                m.itemName(Component.text("Repair: " + plugin.guns().name(plugin.guns().gunOf(held)), NamedTextColor.WHITE));
                m.lore(List.of(grey("the gun in your hand · " + (max - dmg) + " / " + max + " shots left")));
            });
            if (dmg > 0) h.inv.setItem(7, entry(p, fix, repairCost(plugin.guns().gunOf(held))));
            else {                                              // like new: nothing to pay for (it took the materials anyway)
                fix.editMeta(m -> {
                    List<Component> lore = new ArrayList<>(m.lore());
                    lore.add(grey("like new: nothing to repair"));
                    m.lore(lore);
                });
                h.inv.setItem(7, fix);
            }
            h.slots.put(7, "repair:");
        }
        if (plugin.guns().isGun(held) && !plugin.guns().fitting(plugin.guns().gunOf(held)).isEmpty()) {
            ItemStack mods = AttachMenu.button();
            mods.editMeta(m -> {
                m.itemName(Component.text("Attachments: " + plugin.guns().name(plugin.guns().gunOf(held)), NamedTextColor.WHITE));
                m.lore(List.of(grey("optics, silencers, grips, lasers, stocks, longer mags"), grey("for the gun in your hand")));
            });
            h.inv.setItem(6, mods);
            h.slots.put(6, "attach:");
        }
        ItemStack help = new ItemStack(Material.BOOK);
        help.editMeta(m -> {
            m.itemName(Component.text("How it works", NamedTextColor.WHITE));
            m.lore(List.of(grey("parts first, then guns: click to make one"), grey("tier 1: iron · tier 2: the Nether · tier 3: netherite"),
                    grey("hold a gun here to repair it or fit attachments"), grey("ammo: crafting table (gunpowder) · /help guns"),
                    grey("try any of them for free: pause menu, Server Links, fps deathmatch")));
        });
        h.inv.setItem(8, help);
        int row = 1;
        for (String tier : List.of("t1", "t2", "t3")) {
            int col = 0;
            for (Map.Entry<String, Spec> e : plugin.guns().specs().entrySet()) {
                if (!e.getValue().tier().equals(tier)) continue;
                Map<String, Integer> c = cost(e.getKey());
                if (c == null) continue;
                if (col == 9) { row++; col = 0; }
                int s = row * 9 + col++;
                if (s >= 54) break;
                h.inv.setItem(s, entry(p, plugin.guns().item(e.getKey()), c));
                h.slots.put(s, "gun:" + e.getKey());
            }
            if (col > 0) row++;
        }
        int g = 53;                                                     // grenades: the last slots, right to left
        for (int i = Grenades.KINDS.size() - 1; i >= 0; i--) {
            String kind = Grenades.KINDS.get(i);
            Map<String, Integer> c = grenadeCost(kind);
            if (c.isEmpty() || h.slots.containsKey(g)) continue;
            h.inv.setItem(g, entry(p, plugin.grenades().item(kind, 1), c));
            h.slots.put(g--, "grenade:" + kind);
        }
    }

    private Map<String, Integer> grenadeCost(String kind) {
        return counts(section("guns.grenades." + kind + ".cost"));
    }

    private static Component grey(String s) {
        return Component.text(s, NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false);
    }

    private ItemStack entry(Player p, ItemStack shown, Map<String, Integer> cost) {
        Map<String, Integer> have = have(p, cost);
        Map<String, Integer> missing = GunsmithRules.missing(cost, have);
        shown.editMeta(m -> {
            List<Component> lore = new ArrayList<>(m.hasLore() ? m.lore() : List.of());
            lore.add(Component.empty());
            lore.add(Component.text("Needs", NamedTextColor.WHITE).decoration(TextDecoration.ITALIC, false));
            cost.forEach((k, n) -> {
                boolean ok = have.get(k) >= n;
                lore.add(Component.text((ok ? " ✔ " : " ✘ ") + n + " × " + label(k), ok ? NamedTextColor.GREEN : NamedTextColor.RED)
                        .append(ok ? Component.empty() : Component.text("  (" + have.get(k) + ")", NamedTextColor.DARK_GRAY))
                        .decoration(TextDecoration.ITALIC, false));
            });
            lore.add(missing.isEmpty() ? Component.text("click to make", NamedTextColor.GREEN).decoration(TextDecoration.ITALIC, false)
                    : grey("missing " + missing.size() + (missing.size() == 1 ? " thing" : " things")));
            m.lore(lore);
        });
        return shown;
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    void onClick(InventoryClickEvent e) {
        if (!(e.getInventory().getHolder() instanceof Menu h)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player p) || e.getClickedInventory() != e.getInventory()) return;
        String what = h.slots.get(e.getRawSlot());
        if (what == null || !GunsmithRules.makes(e.getClick().name())) return;
        if (what.equals("repair:")) {
            repair(p, h);
            return;
        }
        if (what.equals("attach:")) {
            String gun = plugin.guns().gunOf(p.getInventory().getItemInMainHand());
            if (gun == null) return;
            plugin.attachMenu().open(p, new AttachMenu.Target(gun, plugin.guns().attachments(p.getInventory().getItemInMainHand()), false,
                    () -> {
                        ItemStack hand = p.getInventory().getItemInMainHand();
                        return gun.equals(plugin.guns().gunOf(hand)) ? plugin.guns().attachments(hand) : null;
                    },
                    now -> {
                        ItemStack hand = p.getInventory().getItemInMainHand();
                        if (!gun.equals(plugin.guns().gunOf(hand))) return;
                        plugin.guns().setAttachments(hand, now);
                        p.getInventory().setItemInMainHand(hand);
                    }));
            return;
        }
        boolean isPart = what.startsWith("part:"), isGrenade = what.startsWith("grenade:");
        String id = what.substring(what.indexOf(':') + 1);
        Map<String, Integer> cost = isPart ? parts.get(id) : isGrenade ? grenadeCost(id) : cost(id);
        if (cost == null) return;
        Map<String, Integer> missing = GunsmithRules.missing(cost, have(p, cost));
        if (!missing.isEmpty()) {
            p.playSound(p.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, 0.6f, 0.7f);
            List<String> names = new ArrayList<>();
            missing.forEach((k, n) -> names.add(n + " × " + label(k)));
            plugin.messenger().send(p, "gunsmith-missing", Messenger.Channel.ACTIONBAR, Placeholder.unparsed("list", String.join(", ", names)));
            return;
        }
        take(p, cost);
        ItemStack made = isPart ? part(id, 1) : isGrenade ? plugin.grenades().item(id, 1) : plugin.guns().item(id);
        for (ItemStack left : p.getInventory().addItem(made).values()) p.getWorld().dropItem(p.getLocation(), left);
        p.playSound(p.getLocation(), Sound.BLOCK_SMITHING_TABLE_USE, 0.8f, isPart ? 1.3f : 0.9f);
        String name = isPart ? partNames.get(id) : isGrenade
                ? net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(made.getItemMeta().itemName())
                : plugin.guns().name(id);
        plugin.messenger().send(p, "gunsmith-made", Messenger.Channel.ACTIONBAR, Placeholder.unparsed("item", name));
        plugin.testHooks().log("SMPGUNSMITH", Map.of("event", "made", "player", p.getName(), "item", what));
        if (!isPart && !isGrenade) plugin.hints().offerAfterScreen(p, "gun");
        fill(p, h);
    }

    /** Take a cost from the player's inventory if it's all there (else say what's missing). */
    boolean pay(Player p, Map<String, Integer> cost) {
        Map<String, Integer> missing = GunsmithRules.missing(cost, have(p, cost));
        if (!missing.isEmpty()) {
            List<String> names = new ArrayList<>();
            missing.forEach((k, n) -> names.add(n + " × " + label(k)));
            p.playSound(p.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, 0.6f, 0.7f);
            plugin.messenger().send(p, "gunsmith-missing", Messenger.Channel.ACTIONBAR, Placeholder.unparsed("list", String.join(", ", names)));
            return false;
        }
        take(p, cost);
        return true;
    }

    /** Materials back into the inventory (what doesn't fit drops at their feet); "any planks" come back as oak. */
    void give(Player p, Map<String, Integer> items) {
        items.forEach((key, n) -> {
            Material m = key.equals("#planks") ? Material.OAK_PLANKS : Material.matchMaterial(key);
            if (m == null) {
                plugin.getLogger().warning("gunsmith: can't give back " + key);
                return;
            }
            for (ItemStack left : p.getInventory().addItem(new ItemStack(m, n)).values()) p.getWorld().dropItem(p.getLocation(), left);
        });
    }

    /** Repair cost by the gun's tier (guns.gunsmith.repair.t1/t2/t3): a tier-3 gun costs more to fix than a pistol. */
    Map<String, Integer> repairCost(String gun) {
        var spec = gun == null ? null : plugin.guns().specs().get(gun);   // (merged config + an explicit default skips the defaults)
        String tier = spec == null ? "t1" : spec.tier();
        Map<String, Integer> c = counts(section("guns.gunsmith.repair." + tier));
        if (c.isEmpty()) c = counts(section("guns.gunsmith.repair.t1"));
        return c.isEmpty() ? Map.of("barrel", 1) : c;
    }

    private void repair(Player p, Menu h) {
        ItemStack held = p.getInventory().getItemInMainHand();
        String gun = plugin.guns().gunOf(held);
        if (gun == null) return;
        if (!plugin.guns().damaged(held)) {                           // like new: take nothing
            p.playSound(p.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, 0.6f, 0.7f);
            plugin.messenger().send(p, "gunsmith-like-new", Messenger.Channel.ACTIONBAR, Placeholder.unparsed("item", plugin.guns().name(gun)));
            return;
        }
        Map<String, Integer> cost = repairCost(gun);
        Map<String, Integer> missing = GunsmithRules.missing(cost, have(p, cost));
        if (!missing.isEmpty()) {
            List<String> names = new ArrayList<>();
            missing.forEach((k, n) -> names.add(n + " × " + label(k)));
            p.playSound(p.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, 0.6f, 0.7f);
            plugin.messenger().send(p, "gunsmith-missing", Messenger.Channel.ACTIONBAR, Placeholder.unparsed("list", String.join(", ", names)));
            return;
        }
        take(p, cost);
        ItemStack fresh = p.getInventory().getItemInMainHand();      // take() rewrote the inventory: re-read, write back
        plugin.guns().repair(fresh);
        p.getInventory().setItemInMainHand(fresh);
        p.playSound(p.getLocation(), Sound.BLOCK_ANVIL_USE, 0.7f, 1.2f);
        plugin.messenger().send(p, "gunsmith-repaired", Messenger.Channel.ACTIONBAR, Placeholder.unparsed("item", plugin.guns().name(gun)));
        plugin.testHooks().log("SMPGUNSMITH", Map.of("event", "repaired", "player", p.getName(), "item", gun));
        fill(p, h);
    }

    // a gun is only ever repaired at the bench: no anvil / grindstone merging, no enchanting
    @EventHandler(priority = EventPriority.HIGHEST)
    void onAnvil(org.bukkit.event.inventory.PrepareAnvilEvent e) {
        for (ItemStack s : e.getInventory().getContents())
            if (plugin.guns().isGun(s) || isPart(s)) { e.setResult(null); return; }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    void onGrindstone(com.destroystokyo.paper.event.inventory.PrepareResultEvent e) {
        if (e.getInventory().getType() != org.bukkit.event.inventory.InventoryType.GRINDSTONE) return;
        for (ItemStack s : e.getInventory().getContents())
            if (plugin.guns().isGun(s) || isPart(s)) { e.setResult(null); return; }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    void onEnchant(org.bukkit.event.enchantment.PrepareItemEnchantEvent e) {
        if (plugin.guns().isGun(e.getItem())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    void onDrag(InventoryDragEvent e) {
        if (e.getInventory().getHolder() instanceof Menu) e.setCancelled(true);
    }

    // ------------------------------------------------------------------ the bench + discovery

    /** The old bench: a fletching table, only until the season starts (config guns.gunsmith.fletching-until-season). */
    boolean fletchingIsBench() {
        return on() && plugin.settings().merged().getBoolean("guns.gunsmith.fletching-until-season")
                && plugin.settings().season().day(java.time.Instant.ofEpochMilli(plugin.clock().millis())) == 0;
    }

    @EventHandler(priority = EventPriority.HIGH)
    void onBench(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || !fletchingIsBench()) return;
        Block b = e.getClickedBlock();
        if (b == null || b.getType() != Material.FLETCHING_TABLE) return;
        Player p = e.getPlayer();
        if (p.isSneaking() && e.getItem() != null) return;                    // sneak + item: place it, like vanilla
        e.setCancelled(true);
        if (e.getHand() != EquipmentSlot.HAND) return;
        open(p, b);
        plugin.hints().offerAfterScreen(p, "gun-bench-moved");
    }

    // The old bench goes like the real one: when the fletching table is broken, blown up, burnt or pushed away, the
    // menu opened from it closes (it used to stay open on thin air; the real bench's menu already closed).
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onFletchingBreak(org.bukkit.event.block.BlockBreakEvent e) {
        if (e.getBlock().getType() == Material.FLETCHING_TABLE) benchGone(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onFletchingBurn(org.bukkit.event.block.BlockBurnEvent e) {
        if (e.getBlock().getType() == Material.FLETCHING_TABLE) benchGone(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onFletchingExplode(org.bukkit.event.entity.EntityExplodeEvent e) {
        for (Block b : e.blockList()) if (b.getType() == Material.FLETCHING_TABLE) benchGone(b);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onFletchingBlockExplode(org.bukkit.event.block.BlockExplodeEvent e) {
        for (Block b : e.blockList()) if (b.getType() == Material.FLETCHING_TABLE) benchGone(b);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onFletchingPushed(org.bukkit.event.block.BlockPistonExtendEvent e) {
        for (Block b : e.getBlocks()) if (b.getType() == Material.FLETCHING_TABLE) benchGone(b);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onFletchingPulled(org.bukkit.event.block.BlockPistonRetractEvent e) {
        for (Block b : e.getBlocks()) if (b.getType() == Material.FLETCHING_TABLE) benchGone(b);
    }

    /** The first gunpowder (creepers), or the first gun thing picked up, is when guns become possible: say where they're
     *  made, once (the bench's recipe is in the recipe book). */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onPickup(EntityPickupItemEvent e) {
        if (!on() || !(e.getEntity() instanceof Player p)) return;
        ItemStack it = e.getItem().getItemStack();
        if (it.getType() == Material.GUNPOWDER || plugin.guns().isGun(it) || plugin.guns().isAmmo(it) || isPart(it))
            plugin.hints().offer(p, "gunsmith");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onHold(PlayerItemHeldEvent e) {
        if (on() && plugin.guns().isGun(e.getPlayer().getInventory().getItem(e.getNewSlot()))) plugin.hints().offer(e.getPlayer(), "gun");
    }
}
