package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.GunsmithRules;
import io.papermc.paper.datacomponent.DataComponentTypes;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

/**
 * The attachment screen (docs/GUNS-PLAN.md § Attachments, step 5): first the gun's six slots (optic, muzzle, grip,
 * laser, stock, magazine) with what's on them, then everything that fits one slot. The deathmatch opens it for the
 * loadout gun (free); the Gunsmith's Bench for the gun in your hand (each fitting costs config
 * guns.attachments.cost.&lt;kind&gt;; taking it off or swapping it returns guns.attachments.refund of that). The result goes to a callback as the new "type=id;..." string.
 */
final class AttachMenu implements Listener {
    static final List<String> TYPES = List.of("scope", "muzzle", "grip", "laser", "stock", "extended_mag");
    private static final Map<String, String> LABEL = Map.of("scope", "Optic", "muzzle", "Muzzle", "grip", "Grip",
            "laser", "Laser", "stock", "Stock", "extended_mag", "Magazine");
    /** The tile for an empty slot of each type: a typical TaCZ attachment of that kind (its own slot icon). */
    private static final Map<String, String> ICON = Map.of("scope", "scope_acog_ta31", "muzzle", "muzzle_silencer_ursus",
            "grip", "grip_vertical_military", "laser", "laser_peq15", "stock", "stock_heavy_ctr", "extended_mag", "extended_mag_2");

    /** The "Attachments" button on the bench and in the deathmatch loadout menu. */
    static ItemStack button() {
        ItemStack it = new ItemStack(Material.IRON_NUGGET);
        it.setData(DataComponentTypes.ITEM_MODEL, new NamespacedKey("smp", "attachment/" + ICON.get("scope")));
        return it;
    }
    private final SmpPolish plugin;

    AttachMenu(SmpPolish plugin) {
        this.plugin = plugin;
    }

    /** Where the screen was opened from: what it edits (`live`: what's on it right now, null when it's gone) and whether
     *  a fitting costs anything. */
    record Target(String gun, String current, boolean free, Supplier<String> live, Consumer<String> apply) {}

    private static final class Menu implements InventoryHolder, LiveNet.Shown {
        Inventory inv;
        Target target;
        String type;                                        // null: the slot overview
        final Map<Integer, String> slots = new HashMap<>(); // slot -> type (overview) | attachment id | "" (none) | "<" (back)

        @Override
        public Inventory getInventory() {
            return inv;
        }
    }

    static Map<String, String> parse(String s) {
        Map<String, String> m = new LinkedHashMap<>();
        if (s == null) return m;
        for (String part : s.split(";")) {
            int eq = part.indexOf('=');
            if (eq > 0) m.put(part.substring(0, eq), part.substring(eq + 1));
        }
        return m;
    }

    static String join(Map<String, String> m) {
        List<String> parts = new ArrayList<>();
        for (String t : TYPES) if (m.containsKey(t)) parts.add(t + "=" + m.get(t));
        return String.join(";", parts);
    }

    /** "scope_acog_ta31" -> "ACOG TA31", "muzzle_silencer_ursus" -> "Silencer Ursus". */
    static String name(String id) {
        String s = id.replaceFirst("^(scope|sight|muzzle|grip|laser|stock)_", "");
        StringBuilder b = new StringBuilder();
        for (String w : s.split("_")) {
            if (w.isEmpty()) continue;
            if (b.length() > 0) b.append(' ');
            boolean code = w.length() <= 4 && w.chars().anyMatch(Character::isDigit) || w.length() <= 3;
            b.append(code ? w.toUpperCase(Locale.ROOT) : Character.toUpperCase(w.charAt(0)) + w.substring(1));
        }
        return b.toString();
    }

    /** The page `holder` shows, as something that opens it again (the deathmatch: died with it open); null: not ours. */
    Consumer<Player> reopener(InventoryHolder holder) {
        if (!(holder instanceof Menu h)) return null;
        return h.type == null ? p -> open(p, h.target) : p -> list(p, h, h.type);
    }

    void open(Player p, Target t) {
        Menu h = new Menu();
        h.target = t;
        h.inv = Bukkit.createInventory(h, 27, Component.text("Attachments · " + plugin.guns().name(t.gun())));
        overview(p, h);
        p.openInventory(h.inv);
    }

    private static ItemStack iconOf(String type) {
        ItemStack it = new ItemStack(Material.IRON_NUGGET);
        it.setData(DataComponentTypes.ITEM_MODEL, new NamespacedKey("smp", "attachment/" + ICON.get(type)));
        return it;
    }

    private ItemStack attachmentItem(String id, List<Component> lore) {
        ItemStack it = new ItemStack(Material.IRON_NUGGET);
        it.setData(DataComponentTypes.ITEM_MODEL, new NamespacedKey("smp", "attachment/" + id));
        it.editMeta(m -> {
            m.itemName(Component.text(name(id)));
            m.lore(lore);
        });
        return it;
    }

    private static Component grey(String s) {
        return Component.text(s, NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false);
    }

    private void overview(Player p, Menu h) {
        h.type = null;
        h.inv.clear();
        h.slots.clear();
        Map<String, String> cur = parse(h.target.current());
        int slot = 10;
        for (String type : TYPES) {
            long n = plugin.guns().fitting(h.target.gun()).stream().filter(id -> type.equals(plugin.guns().attachType(id))).count();
            ItemStack icon = cur.containsKey(type) ? attachmentItem(cur.get(type), List.of()) : iconOf(type);
            icon.editMeta(m -> {
                m.itemName(Component.text(LABEL.get(type) + (cur.containsKey(type) ? ": " + name(cur.get(type)) : ""),
                        n == 0 ? NamedTextColor.DARK_GRAY : NamedTextColor.WHITE));
                m.lore(List.of(grey(n == 0 ? "nothing fits this gun" : n + " fit · click to choose")));
            });
            h.inv.setItem(slot, icon);
            if (n > 0) h.slots.put(slot, type);
            slot++;
        }
    }

    private void list(Player p, Menu h, String type) {
        Menu next = new Menu();
        next.target = h.target;
        next.type = type;
        List<String> ids = new ArrayList<>();
        for (String id : plugin.guns().fitting(h.target.gun())) if (type.equals(plugin.guns().attachType(id))) ids.add(id);
        ids.sort(String::compareTo);
        int rows = 6;                                       // one size: 45 places, the most any slot of any gun needs
        next.inv = Bukkit.createInventory(next, rows * 9, Component.text(LABEL.get(type) + " · " + plugin.guns().name(h.target.gun())));
        String on = parse(h.target.current()).get(type);
        ItemStack arrow = new ItemStack(Material.ARROW);
        arrow.editMeta(m -> m.itemName(Component.text("back")));
        next.inv.setItem(0, arrow);
        next.slots.put(0, "<");
        ItemStack none = new ItemStack(Material.BARRIER);
        Map<String, Integer> back = on == null ? Map.of() : refund(type, h.target);
        none.editMeta(m -> {
            m.itemName(Component.text(on == null ? "Nothing fitted" : "Remove " + name(on)));
            if (!back.isEmpty()) m.lore(List.of(grey("gives back " + list(back))));
        });
        next.inv.setItem(1, none);
        next.slots.put(1, "");
        Map<String, Integer> cost = cost(type, h.target);
        int slot = 9;
        for (String id : ids) {
            if (slot >= rows * 9) break;
            List<Component> lore = new ArrayList<>();
            lore.add(grey(effects(id)));
            String vision = thermal(plugin.guns().attachVision(id));
            if (vision != null) {
                lore.add(Component.text(vision, NamedTextColor.AQUA).decoration(TextDecoration.ITALIC, false));
                lore.add(grey("thermal: shows living things, even in the dark"));
            }
            if (id.equals(on)) lore.add(Component.text("fitted", NamedTextColor.GREEN).decoration(TextDecoration.ITALIC, false));
            else if (!cost.isEmpty()) {
                lore.add(grey("costs " + list(cost)));
                if (!back.isEmpty()) lore.add(grey("the old one gives back " + list(back)));
            }
            next.inv.setItem(slot, attachmentItem(id, lore));
            next.slots.put(slot++, id);
        }
        p.openInventory(next.inv);
    }

    /** TaCZ's tooltip for a thermal sight (tooltip.tacz.attachment.thermal_imaging.*); null for any other optic. */
    static String thermal(String mode) {
        if (mode == null) return null;
        return switch (mode) {
            case "THERMAL_WHITE_HOT" -> "+ White Hot Thermal Imaging";
            case "THERMAL_BLACK_HOT" -> "+ Black Hot Thermal Imaging";
            case "THERMAL_IRONBOW" -> "+ Ironbow Thermal Imaging";
            default -> null;
        };
    }

    /** "recoil -15%": what the config's multipliers do. */
    private String effects(String id) {
        List<String> out = new ArrayList<>();
        plugin.guns().mods(id).forEach((k, v) -> {
            if (Math.abs(v - 1) < 1e-6) return;
            out.add(k.replace("-", " ") + " " + (v > 1 ? "+" : "") + Math.round((v - 1) * 100) + "%");
        });
        return out.isEmpty() ? "looks only" : String.join(" · ", out);
    }

    /** "1 × Iron Ingot, 1 × Glass Pane" */
    private static String list(Map<String, Integer> items) {
        List<String> out = new ArrayList<>();
        items.forEach((k, v) -> out.add(v + " × " + GunsmithRules.label(k)));
        return String.join(", ", out);
    }

    private Map<String, Integer> refund(String type, Target t) {
        return GunsmithRules.refund(cost(type, t), plugin.settings().merged().getDouble("guns.attachments.refund", 0.5));
    }

    private Map<String, Integer> cost(String type, Target t) {
        if (t.free()) return Map.of();
        Map<String, Integer> m = new LinkedHashMap<>();
        var c = plugin.settings().merged();
        ConfigurationSection s = c.getConfigurationSection("guns.attachments.cost." + type);
        if ((s == null || s.getKeys(false).isEmpty()) && c.getDefaults() != null)
            s = c.getDefaults().getConfigurationSection("guns.attachments.cost." + type);
        if (s != null) for (String k : s.getKeys(false)) m.put(k, s.getInt(k));
        return m;
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    void onClick(InventoryClickEvent e) {
        if (!(e.getInventory().getHolder() instanceof Menu h)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player p) || e.getClickedInventory() != e.getInventory()) return;
        String what = h.slots.get(e.getRawSlot());
        if (what == null || !GunsmithRules.makes(e.getClick().name())) return;   // a real click, not a key over a tile
        if (h.type == null) {                                        // overview: open a slot's list
            list(p, h, what);
            return;
        }
        if (what.equals("<")) {
            open(p, h.target);
            return;
        }
        if (!h.target.current().equals(h.target.live().get())) {     // another gun by now: nothing to pay or give back
            p.closeInventory();
            return;
        }
        Map<String, String> cur = parse(h.target.current());
        String old = cur.get(h.type);
        if (what.isEmpty()) {
            if (old == null) return;
            cur.remove(h.type);
        } else {
            if (what.equals(cur.get(h.type))) return;
            Map<String, Integer> cost = cost(h.type, h.target);
            if (!cost.isEmpty() && !plugin.gunsmith().pay(p, cost)) return;
            cur.put(h.type, what);
        }
        String now = join(cur);
        h.target.apply().accept(now);
        if (old != null) plugin.gunsmith().give(p, refund(h.type, h.target));
        if (thermal(plugin.guns().attachVision(what)) != null) plugin.hints().offerAfterScreen(p, "thermal");
        p.playSound(p.getLocation(), Sound.BLOCK_SMITHING_TABLE_USE, 0.6f, 1.4f);
        plugin.testHooks().log("SMPATTACH", Map.of("player", p.getName(), "gun", h.target.gun(), "now", now));
        open(p, new Target(h.target.gun(), now, h.target.free(), h.target.live(), h.target.apply()));
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    void onDrag(InventoryDragEvent e) {
        if (e.getInventory().getHolder() instanceof Menu) e.setCancelled(true);
    }
}
