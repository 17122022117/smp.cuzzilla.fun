package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.ShopLook;
import fun.cuzzilla.smp.polish.core.ShopText;
import io.papermc.paper.datacomponent.DataComponentTypes;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Chest shops, what players see of a shop in the world (docs/CHEST-SHOPS-PLAN.md § 3.5): the floating item + text above
 * it, the display copies menus and dialogs use (core/ShopLook), and the look-at panel line.
 * <p>
 * The floating displays are <b>non-persistent</b> entities: spawned when the shop's chunk loads (or the shop is made),
 * removed when it unloads, never saved, so a crash can't leave an orphan. They are rewritten in the same tick as every
 * shop change ({@link #update}), so they always say what the stock really holds.
 */
final class ShopDisplays implements Listener {
    static final NamespacedKey LOOK = new NamespacedKey("smp", "shop-look");   // on the display entities: the shop id

    private final SmpPolish plugin;
    private final ShopsApi api;
    /** shop id -> where it is (from the views; kept current by every change). */
    private final Map<String, String[]> where = new HashMap<>();
    /** shop id -> its two display entities (item, text) while its chunk is loaded. */
    private final Map<String, UUID[]> live = new HashMap<>();

    ShopDisplays(SmpPolish plugin, ShopsApi api) {
        this.plugin = plugin;
        this.api = api;
        for (ShopView v : api.all()) remember(v);
        for (World w : Bukkit.getWorlds())
            for (Chunk c : w.getLoadedChunks()) spawnIn(w, c.getX(), c.getZ());
    }

    // ------------------------------------------------------------------ display copies (H-23, H-35)
    /** The marker on every display copy: A's sweep deletes such a stack wherever it turns up. */
    static ItemStack mark(ItemStack it) {
        it.editMeta(m -> m.getPersistentDataContainer().set(ShopsApi.DISPLAY_MARKER, PersistentDataType.BYTE, (byte) 1));
        return it;
    }

    static boolean marked(ItemStack it) {
        return it != null && !it.isEmpty() && it.hasItemMeta()
                && it.getItemMeta().getPersistentDataContainer().has(ShopsApi.DISPLAY_MARKER, PersistentDataType.BYTE);
    }

    /** Only the look: model, glint, dye, trim, name, head, banner, a gun's attachments (core/ShopLook). Count 1. */
    static ItemStack lookOnly(ItemStack src) {
        ItemStack c = ItemStack.of(src.getType());
        c.copyDataFrom(src, t -> ShopLook.keep(t.key().asString()));
        boolean ench = !src.getEnchantments().isEmpty() || src.hasData(DataComponentTypes.STORED_ENCHANTMENTS);
        if (ShopLook.glint(ench, src.getData(DataComponentTypes.ENCHANTMENT_GLINT_OVERRIDE)))
            c.setData(DataComponentTypes.ENCHANTMENT_GLINT_OVERRIDE, true);
        if (src.hasItemMeta()) {
            var from = src.getItemMeta().getPersistentDataContainer();
            c.editMeta(m -> {
                for (NamespacedKey k : from.getKeys()) {
                    if (!ShopLook.keepPdc(k.asString())) continue;
                    String v = from.get(k, PersistentDataType.STRING);
                    if (v != null) m.getPersistentDataContainer().set(k, PersistentDataType.STRING, v);
                }
            });
        }
        return mark(c);
    }

    /** The whole item (its real tooltip) + the marker. Only under the size thresholds (callers check). */
    static ItemStack full(ItemStack src) {
        return mark(src.clone());
    }

    static int bytes(ItemStack it) {
        try {
            return it == null || it.isEmpty() ? 0 : it.serializeAsBytes().length;
        } catch (RuntimeException e) {
            return Integer.MAX_VALUE;
        }
    }

    /** The plain name players read ("Netherite Ingot", or the custom name). */
    static String name(ItemStack it) {
        if (it == null || it.isEmpty()) return "item";
        var card = ItemChat.card(it);
        return card == null ? "item" : card.name();
    }

    /** The contents summary lines of a container / bundle item, empty when it holds nothing (H-35). */
    static List<String> contents(ItemStack it) {
        List<ShopLook.Inside> in = new ArrayList<>();
        for (ItemStack c : inside(it)) in.add(new ShopLook.Inside(name(c), c.getAmount()));
        return ShopLook.summary(in);
    }

    static List<ItemStack> inside(ItemStack it) {
        List<ItemStack> out = new ArrayList<>();
        if (it == null) return out;
        var cont = it.getData(DataComponentTypes.CONTAINER);
        if (cont != null) for (ItemStack c : cont.contents()) if (c != null && !c.isEmpty()) out.add(c);
        var bundle = it.getData(DataComponentTypes.BUNDLE_CONTENTS);
        if (bundle != null) for (ItemStack c : bundle.contents()) if (c != null && !c.isEmpty()) out.add(c);
        return out;
    }

    // ------------------------------------------------------------------ the shop's numbers in words
    static ShopText.Kind kind(ShopView v) {
        return ShopText.Kind.valueOf(v.kind().name());
    }

    static long left(ShopView v) {
        return switch (v.kind()) {
            case SELL -> v.tillFull() ? 0 : v.salesLeft();
            case BUY -> Math.min(v.roomFor(), v.budgetFor());
            case SHOWCASE -> v.listings().size();
        };
    }

    static ShopText.Display text(ShopView v) {
        String item = v.sellTemplate() == null ? null : name(v.sellTemplate());
        String pay = v.payTemplate() == null ? "item" : name(v.payTemplate());
        boolean paused = v.paused() || v.tillFull() && v.kind() != ShopsApi.ShopKind.BUY;
        return ShopText.display(kind(v), item, v.amount(), pay, v.price(), left(v), v.listings().size(), v.arriving(),
                paused, v.frozen());
    }

    // ------------------------------------------------------------------ floating displays
    private void remember(ShopView v) {
        if (v == null) return;
        where.put(v.id(), new String[] {v.world(), Integer.toString(v.x()), Integer.toString(v.y()), Integer.toString(v.z())});
    }

    /** The same tick as every change: rewrite (or spawn, or remove) this shop's floating display. */
    void update(String shopId, ShopView after) {
        if (after == null || after.lost()) {
            remove(shopId);
            where.remove(shopId);
            return;
        }
        remember(after);
        World w = Bukkit.getWorld(after.world());
        if (w == null || !w.isChunkLoaded(after.x() >> 4, after.z() >> 4)) return;
        draw(w, after);
    }

    private void draw(World w, ShopView v) {
        ShopText.Display d = text(v);
        ItemStack icon = v.kind() == ShopsApi.ShopKind.SHOWCASE
                ? (v.listings().isEmpty() ? new ItemStack(org.bukkit.Material.CHEST) : v.listings().get(0).item())
                : v.sellTemplate();
        ItemStack look = lookOnly(icon == null ? new ItemStack(org.bukkit.Material.CHEST) : icon);
        Component line = Component.text(d.top(), d.live() ? Brand.TEXT : Brand.IRON).appendNewline()
                .append(Component.text(d.bottom(), d.live() ? Brand.GLOW : Brand.IRON));
        Display.Brightness bright = new Display.Brightness(d.live() ? 15 : 5, d.live() ? 15 : 5);
        ItemDisplay item = entity(v.id(), 0, ItemDisplay.class);
        TextDisplay label = entity(v.id(), 1, TextDisplay.class);
        if (item == null) {
            item = w.spawn(new Location(w, v.x() + 0.5, v.y() + 1.3, v.z() + 0.5), ItemDisplay.class, e -> {
                e.setPersistent(false);
                e.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.GROUND);
                e.setBillboard(Display.Billboard.VERTICAL);
                e.setTransformation(new Transformation(new Vector3f(), new AxisAngle4f(), new Vector3f(0.7f, 0.7f, 0.7f), new AxisAngle4f()));
                e.setViewRange(0.4f);
                e.getPersistentDataContainer().set(LOOK, PersistentDataType.STRING, v.id());
            });
        }
        if (label == null) {
            label = w.spawn(new Location(w, v.x() + 0.5, v.y() + 1.75, v.z() + 0.5), TextDisplay.class, e -> {
                e.setPersistent(false);
                e.setBillboard(Display.Billboard.CENTER);
                // small enough to read whole from the counter (the terms are a long line); 0.5 = 16 blocks with our
                // default graphics preset, which halves entity distances (0.25 vanished at 8: seen 12-26)
                e.setTransformation(new Transformation(new Vector3f(), new AxisAngle4f(), new Vector3f(0.55f, 0.55f, 0.55f), new AxisAngle4f()));
                e.setViewRange(0.5f);
                e.setShadowed(true);
                e.getPersistentDataContainer().set(LOOK, PersistentDataType.STRING, v.id());
            });
        }
        if (!look.equals(item.getItemStack())) item.setItemStack(look);
        if (!bright.equals(item.getBrightness())) item.setBrightness(bright);
        if (!line.equals(label.text())) label.text(line);
        live.put(v.id(), new UUID[] {item.getUniqueId(), label.getUniqueId()});
    }

    private <T extends Entity> T entity(String shopId, int i, Class<T> type) {
        UUID[] ids = live.get(shopId);
        if (ids == null) return null;
        Entity e = Bukkit.getEntity(ids[i]);
        return type.isInstance(e) && e.isValid() ? type.cast(e) : null;
    }

    private void remove(String shopId) {
        UUID[] ids = live.remove(shopId);
        if (ids == null) return;
        for (UUID u : ids) {
            Entity e = Bukkit.getEntity(u);
            if (e != null) e.remove();
        }
    }

    private void spawnIn(World w, int cx, int cz) {
        for (Map.Entry<String, String[]> e : List.copyOf(where.entrySet())) {
            String[] p = e.getValue();
            if (!p[0].equals(w.getName()) || Integer.parseInt(p[1]) >> 4 != cx || Integer.parseInt(p[3]) >> 4 != cz) continue;
            ShopView v = api.view(e.getKey());
            if (v != null && !v.lost()) draw(w, v);
        }
    }

    /** Entities are in: drop strays of ours (a reload), then draw the shops of this chunk. */
    @EventHandler(priority = EventPriority.MONITOR)
    void onEntitiesLoad(EntitiesLoadEvent e) {
        for (Entity en : e.getEntities())
            if (en.getPersistentDataContainer().has(LOOK, PersistentDataType.STRING) && !ours(en)) en.remove();
        Chunk c = e.getChunk();
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (c.isLoaded()) spawnIn(c.getWorld(), c.getX(), c.getZ());
        });
    }

    private boolean ours(Entity en) {
        for (UUID[] ids : live.values()) if (ids[0].equals(en.getUniqueId()) || ids[1].equals(en.getUniqueId())) return true;
        return false;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onUnload(ChunkUnloadEvent e) {
        String w = e.getWorld().getName();
        int cx = e.getChunk().getX(), cz = e.getChunk().getZ();
        for (Map.Entry<String, String[]> en : List.copyOf(where.entrySet())) {
            String[] p = en.getValue();
            if (p[0].equals(w) && Integer.parseInt(p[1]) >> 4 == cx && Integer.parseInt(p[3]) >> 4 == cz) remove(en.getKey());
        }
    }

    void shutdown() {
        for (String id : List.copyOf(live.keySet())) remove(id);
    }

    /** Test reset (with A's "shops" reset, which drops shops without change events): every display goes. */
    void reset() {
        shutdown();
        where.clear();
    }

    // ------------------------------------------------------------------ the look-at panel (LookNet)
    /** The panel's lines for a shop body, or null when the block is no live shop. */
    List<String> lookLines(org.bukkit.block.Block b) {
        ShopView v = api.at(b);
        if (v == null) return null;
        ShopText.Display d = text(v);
        List<String> out = new ArrayList<>();
        out.add("Shop · " + d.top());
        out.add(d.bottom() + " · " + ShopText.clean(v.ownerName()) + "'s shop");
        return out;
    }

    // ------------------------------------------------------------------ test hooks
    /** Every drawn display: shop id -> {item model/type, the text, the brightness}. */
    Map<String, Object> state() {
        Map<String, Object> m = new LinkedHashMap<>();
        for (String id : live.keySet()) {
            ItemDisplay item = entity(id, 0, ItemDisplay.class);
            TextDisplay label = entity(id, 1, TextDisplay.class);
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("item", item == null ? "" : item.getItemStack().getType().name());
            e.put("marked", item != null && marked(item.getItemStack()));
            e.put("text", label == null ? "" : PlainTextComponentSerializer.plainText().serialize(label.text()));
            e.put("bright", item == null || item.getBrightness() == null ? -1 : item.getBrightness().getBlockLight());
            e.put("persistent", item != null && item.isPersistent() || label != null && label.isPersistent());
            ShopView v = api.view(id);                       // the core's own numbers, for tests to compare the text with
            if (v != null) {
                e.put("kind", v.kind().name());
                e.put("stock", v.stockCount());
                e.put("till", v.tillCount());
                e.put("amount", v.amount());
                e.put("price", v.price());
                e.put("arriving", v.arriving());
                e.put("listings", v.listings().size());
                e.put("paused", v.paused());
                e.put("frozen", v.frozen());
                e.put("x", v.x()); e.put("y", v.y()); e.put("z", v.z());
            }
            m.put(id, e);
        }
        return m;
    }
}
