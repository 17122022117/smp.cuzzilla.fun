package fun.cuzzilla.smp.polish;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import fun.cuzzilla.smp.cars.physics.CarNames;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.BundleContents;
import io.papermc.paper.datacomponent.item.ItemContainerContents;
import io.papermc.paper.event.player.PlayerInventorySlotChangeEvent;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.IntFunction;
import java.util.regex.Pattern;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BookMeta;
import org.bukkit.persistence.PersistentDataType;

/**
 * Car items from before 2026-12-29 carry the name the private pack gave the car; since then a car has one name, ours ({@link CarNames}).
 * Such an item is put right where somebody meets it: at login, when it comes into an inventory, when a chest, vault, mailbox, trunk or
 * grave is opened, when a chunk with it on the ground or in a frame loads; also inside a shulker box or a bundle. The chest shops see every
 * item through {@link #fresh} (their canonical form), so stock stored under the old name and an item under the new one are the same item.
 * Nothing but the name and the line with the kind changes; an item somebody named on an anvil is left alone altogether. The letters that
 * came with a returned car name it too ("Your ... fell out of the world").
 */
final class CarItemNames implements Listener {
    /** The sender of the letters the server writes (a player's name can't have dots). */
    static final String SERVER = "smp.cuzzilla.fun";
    private static final NamespacedKey CAR = new NamespacedKey("smppolish", "car-id");

    /** Car number → model id, from the registry; before it is read (the shops load first) and for unknown numbers null: the name tells. */
    static IntFunction<String> models = n -> null;
    private static Map<String, String> old;
    /** Tests only (`state garage-old off`): leave everything as it is. */
    static boolean asBefore;

    private final SmpPolish plugin;

    CarItemNames(SmpPolish plugin) {
        this.plugin = plugin;
        Bukkit.getPluginManager().registerEvents(this, plugin);
    }

    // ------------------------------------------------------------------ what it should say

    /** The pack's own names → model id, read from the private geometry (never written down here); only to recognise old items by. */
    static Map<String, String> old(File geometry) {
        Map<String, String> m = new TreeMap<>();
        try {
            JsonObject cars = JsonParser.parseString(Files.readString(geometry.toPath())).getAsJsonObject().getAsJsonObject("cars");
            for (Map.Entry<String, JsonElement> e : cars.entrySet()) {
                JsonElement d = e.getValue().getAsJsonObject().get("display");
                if (d != null && d.isJsonPrimitive() && CarNames.idOf(d.getAsString()) == null) m.put(d.getAsString(), e.getKey());
            }
        } catch (IOException | RuntimeException e) {
            return Map.of();                                     // (no geometry, no cars: nothing to recognise)
        }
        return m;
    }

    private static Map<String, String> old() {
        if (old == null) old = old(CarModels.file());
        return old;
    }

    /** The model of a car item by its registry entry, else by the name on it; null = no telling, it stays as it is. */
    static String model(String byNumber, String name, Map<String, String> old) {
        if (byNumber != null) return byNumber;
        String id = CarNames.idOf(name);
        return id != null ? id : old.get(name);
    }

    /** A server letter's page with our names in it. */
    static String letter(String page, Map<String, String> old) {
        for (var e : old.entrySet())
            page = Pattern.compile("\\b([Yy]our) " + Pattern.quote(e.getKey()) + "(?![\\w-])").matcher(page)
                    .replaceAll(r -> r.group(1) + " " + java.util.regex.Matcher.quoteReplacement(CarNames.name(e.getValue())));
        return page;
    }

    // ------------------------------------------------------------------ items

    /** The item as it is written today; the very same object when there is nothing to change. */
    static ItemStack fresh(ItemStack it) {
        if (it == null || it.isEmpty() || asBefore) return it;
        if (it.getType() == Material.PAPER) return car(it);
        if (it.getType() == Material.WRITTEN_BOOK) return book(it);
        ItemContainerContents box = it.getData(DataComponentTypes.CONTAINER);
        if (box != null) {
            List<ItemStack> in = inside(box.contents());
            if (in == null) return it;
            ItemStack c = it.clone();
            c.setData(DataComponentTypes.CONTAINER, ItemContainerContents.containerContents(in));
            return c;
        }
        BundleContents bundle = it.getData(DataComponentTypes.BUNDLE_CONTENTS);
        if (bundle != null) {
            List<ItemStack> in = inside(bundle.contents());
            if (in == null) return it;
            ItemStack c = it.clone();
            c.setData(DataComponentTypes.BUNDLE_CONTENTS, BundleContents.bundleContents(in));
            return c;
        }
        return it;
    }

    /** null = nothing in there changes. */
    private static List<ItemStack> inside(List<ItemStack> all) {
        List<ItemStack> out = null;
        for (int i = 0; i < all.size(); i++) {
            ItemStack f = fresh(all.get(i));
            if (f == all.get(i) || f == null) continue;
            if (out == null) out = new ArrayList<>(all);
            out.set(i, f);
        }
        return out;
    }

    private static ItemStack car(ItemStack it) {
        Integer number = it.getPersistentDataContainer().get(CAR, PersistentDataType.INTEGER);
        if (number == null) return it;
        var meta = it.getItemMeta();
        // ours is written in our green, upright; an anvil's name has neither: that one is the player's
        if (!(meta.displayName() instanceof TextComponent n) || !Brand.GLOW.equals(n.color()) || n.decoration(TextDecoration.ITALIC) != TextDecoration.State.FALSE)
            return it;
        String id = model(models.apply(number), n.content(), old());
        if (id == null) return it;
        String kind = CarNames.kind(id);
        List<Component> lore = meta.lore();
        boolean says = kind == null || lore != null && !lore.isEmpty() && kind.equals(PlainTextComponentSerializer.plainText().serialize(lore.get(0)));
        if (says && n.content().equals(CarNames.name(id))) return it;
        meta.displayName(n.content(CarNames.name(id)));
        if (!says) {
            List<Component> l = new ArrayList<>(List.of(CarParts.line(kind)));
            if (lore != null) l.addAll(lore);
            meta.lore(l);
        }
        ItemStack c = it.clone();
        c.setItemMeta(meta);
        return c;
    }

    private static ItemStack book(ItemStack it) {
        if (old().isEmpty() || !(it.getItemMeta() instanceof BookMeta m) || !SERVER.equals(m.getAuthor())) return it;
        List<Component> pages = new ArrayList<>(m.pages());
        boolean any = false;
        for (int i = 0; i < pages.size(); i++) {
            String was = PlainTextComponentSerializer.plainText().serialize(pages.get(i)), now = letter(was, old());
            if (was.equals(now)) continue;
            pages.set(i, Component.text(now));
            any = true;
        }
        if (!any) return it;
        ItemStack c = it.clone();
        c.editMeta(BookMeta.class, x -> x.pages(pages));
        return c;
    }

    // ------------------------------------------------------------------ where somebody meets them

    private static void freshen(Inventory inv) {
        ItemStack[] all = inv.getContents();
        for (int i = 0; i < all.length; i++) {
            ItemStack f = fresh(all[i]);
            if (f != all[i]) inv.setItem(i, f);
        }
    }

    @EventHandler
    void onJoin(PlayerJoinEvent e) {
        freshen(e.getPlayer().getInventory());
        freshen(e.getPlayer().getEnderChest());
    }

    /** Picked up, bought, taken out of anything: whatever way it came. On the next tick, whatever lies in that slot then. */
    @EventHandler
    void onSlot(PlayerInventorySlotChangeEvent e) {
        ItemStack in = e.getNewItemStack();
        if (fresh(in) == in) return;
        Player p = e.getPlayer();
        int slot = e.getSlot();
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (!p.isOnline()) return;                            // (their next login)
            ItemStack now = p.getInventory().getItem(slot), f = fresh(now);
            if (f != now) p.getInventory().setItem(slot, f);
        });
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onOpen(InventoryOpenEvent e) {
        freshen(e.getInventory());
    }

    @EventHandler
    void onEntities(EntitiesLoadEvent e) {
        for (Entity x : e.getEntities()) {
            if (x instanceof Item i) {
                ItemStack was = i.getItemStack(), f = fresh(was);
                if (f != was) i.setItemStack(f);
            } else if (x instanceof ItemFrame fr) {
                ItemStack was = fr.getItem(), f = fresh(was);
                if (f != was) fr.setItem(f, false);
            }
        }
    }
}
