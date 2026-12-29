package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.CarRegistry;
import fun.cuzzilla.smp.polish.core.GunsmithRules;
import io.papermc.paper.datacomponent.DataComponentTypes;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.Tag;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.inventory.ShapelessRecipe;
import org.bukkit.persistence.PersistentDataType;

/**
 * Everything of a car that is an item (docs/CARS-PLAN.md § Survival): the parts, tyres and repair kits, the car itself,
 * and the wreckage a worthless copy turns into; and what things cost. Costs are config {@code cars.workshop}.
 *
 * All are paper or iron nuggets with our look, tagged in their PDC: they never feed a vanilla recipe ({@link SpecialItems})
 * and never count as a material here. A car item only names its car and generation: what it is worth is in the registry.
 */
final class CarParts {
    static final String TYRE = "tyre", KIT = "repair_kit";
    private final SmpPolish plugin;
    private final NamespacedKey partKey, carKey, genKey, wreckKey;
    final NamespacedKey tyreRecipe, kitRecipe;
    final Map<String, Map<String, Integer>> parts = new LinkedHashMap<>();
    private final Map<String, String> names = new LinkedHashMap<>(), models = new LinkedHashMap<>(), lore = new LinkedHashMap<>();

    CarParts(SmpPolish plugin) {
        this.plugin = plugin;
        partKey = new NamespacedKey(plugin, "car-part-item");
        carKey = new NamespacedKey(plugin, "car-id");
        genKey = new NamespacedKey(plugin, "car-gen");
        wreckKey = new NamespacedKey(plugin, "car-wreckage");
        tyreRecipe = new NamespacedKey(plugin, "car_tyre");
        kitRecipe = new NamespacedKey(plugin, "car_repair_kit");
        ConfigurationSection s = section("cars.workshop.parts");
        if (s != null) for (String id : s.getKeys(false)) {
            parts.put(id, counts(s.getConfigurationSection(id + ".cost")));
            names.put(id, s.getString(id + ".name", GunsmithRules.label(id)));
            models.put(id, s.getString(id + ".model", "minecraft:iron_nugget"));
            lore.put(id, s.getString(id + ".lore", "goes into a car at the Car Workshop"));
        }
    }

    /** The tyre and the kit are ordinary recipes too (the recipe book knows them once a workshop was made). */
    void recipes() {
        Bukkit.removeRecipe(tyreRecipe);
        Bukkit.removeRecipe(kitRecipe);
        ShapedRecipe t = new ShapedRecipe(tyreRecipe, part(TYRE, 1));
        t.shape(" K ", "KLK", " K ");
        t.setIngredient('K', Material.DRIED_KELP_BLOCK);
        t.setIngredient('L', Material.LEATHER);
        Bukkit.addRecipe(t);
        ShapelessRecipe k = new ShapelessRecipe(kitRecipe, part(KIT, 1));
        k.addIngredient(3, Material.IRON_INGOT);
        k.addIngredient(Material.REDSTONE);
        Bukkit.addRecipe(k);
    }

    // ------------------------------------------------------------------ config

    /** The private file's section if it has one, else the shipped one (Gunsmith does the same). */
    ConfigurationSection section(String path) {
        var c = plugin.settings().merged();
        ConfigurationSection own = c.getConfigurationSection(path);
        if (own != null && !own.getKeys(false).isEmpty()) return own;
        return c.getDefaults() == null ? own : c.getDefaults().getConfigurationSection(path);
    }

    static Map<String, Integer> counts(ConfigurationSection s) {
        Map<String, Integer> m = new LinkedHashMap<>();
        if (s != null) for (String k : s.getKeys(false)) m.put(k, s.getInt(k));
        return m;
    }

    /** What a car costs: its tier's chassis, engine and body (or its own, {@code cost}), a wheel per wheel, a seat per seat. */
    Map<String, Integer> cost(CarModels.Model m) {
        Map<String, Integer> c = new LinkedHashMap<>(counts(section("cars.workshop.tiers.t" + m.tier())));
        m.cost().forEach((k, n) -> {
            if (n > 0) c.merge(k, n, Integer::sum);
            else c.remove(k);                              // 0 = not this one (the quad's lighter chassis instead)
        });
        c.put("wheel", m.spec().wheels.length);
        c.put("seat", m.seats());
        return c;
    }

    Map<String, Integer> repairCost(int tier) {
        return counts(section("cars.workshop.repair.t" + tier));
    }

    // ------------------------------------------------------------------ items

    static Component line(String s) {
        return Component.text(s, Brand.IRON).decoration(TextDecoration.ITALIC, false);
    }

    ItemStack part(String id, int n) {
        if (!parts.containsKey(id)) return null;
        ItemStack it = new ItemStack(Material.IRON_NUGGET, Math.max(1, Math.min(64, n)));
        it.setData(DataComponentTypes.ITEM_MODEL, NamespacedKey.fromString(models.get(id)));
        it.editMeta(m -> {
            m.itemName(Component.text(names.get(id)));
            m.lore(List.of(line(lore.get(id))));
            m.getPersistentDataContainer().set(partKey, PersistentDataType.STRING, id);
        });
        return it;
    }

    String partOf(ItemStack it) {
        if (it == null || it.getType() != Material.IRON_NUGGET || !it.hasItemMeta()) return null;
        return it.getItemMeta().getPersistentDataContainer().get(partKey, PersistentDataType.STRING);
    }

    /** The item of a car in its present generation. */
    ItemStack car(CarRegistry.Entry e, CarModels.Model m) {
        ItemStack it = new ItemStack(Material.PAPER);
        it.setData(DataComponentTypes.MAX_STACK_SIZE, 1);
        // (fire, lava and cactus can't hurt it: SurvivalCars cancels every damage to a car item)
        double worst = 0;
        for (double w : e.wear) worst = Math.max(worst, w);
        double most = m == null ? Math.max(1, e.health) : m.health(), tank = m == null ? Math.max(1, e.fuel) : m.tank();
        int stored = 0;
        for (byte[] b : e.trunk) if (b != null) stored++;
        List<Component> l = new ArrayList<>();
        String kind = m == null ? null : fun.cuzzilla.smp.cars.physics.CarNames.kind(m.id());
        if (kind != null) l.add(line(kind));                      // (first, as CarItemNames puts it on older items)
        l.add(line((e.health <= 0 ? "wrecked" : "condition " + Math.max(1, (int) Math.round(100 * e.health / most)) + "%")
                + " · fuel " + (int) Math.round(100 * e.fuel / tank) + "% · tyres " + (int) Math.round(100 * (1 - Math.min(1, worst))) + "%"));
        if (stored > 0) l.add(line("trunk: " + stored + (stored == 1 ? " stack" : " stacks")));
        l.add(line("right-click the ground to park it: then it's yours"));
        l.add(line("anyone can drive it · only who parked it picks it up"));
        it.editMeta(x -> {
            x.displayName(Component.text(m == null ? "Car" : m.name(), Brand.GLOW).decoration(TextDecoration.ITALIC, false));
            x.lore(l);
            x.setItemModel(new NamespacedKey("smp", "car_t" + (m == null ? 1 : m.tier())));
            var pdc = x.getPersistentDataContainer();
            pdc.set(carKey, PersistentDataType.INTEGER, e.id);
            pdc.set(genKey, PersistentDataType.INTEGER, e.gen);
        });
        return it;
    }

    /** {car id, generation} of a car item, or null. */
    int[] carOf(ItemStack it) {
        if (it == null || it.getType() != Material.PAPER || !it.hasItemMeta()) return null;
        var pdc = it.getItemMeta().getPersistentDataContainer();
        Integer id = pdc.get(carKey, PersistentDataType.INTEGER), gen = pdc.get(genKey, PersistentDataType.INTEGER);
        return id == null || gen == null ? null : new int[] {id, gen};
    }

    ItemStack wreckage() {
        ItemStack it = new ItemStack(Material.PAPER);
        it.setData(DataComponentTypes.MAX_STACK_SIZE, 1);        // (as the car item: no 24 in a slot for a librarian's or a
        //                                                         cartographer's paper trade, audit 2026-12-22)
        it.editMeta(m -> {
            m.itemName(Component.text("Car wreckage"));
            m.lore(List.of(line("a copy of a car that is somewhere else"), line("worth nothing")));
            m.setItemModel(new NamespacedKey("smp", "car_wreckage"));
            m.getPersistentDataContainer().set(wreckKey, PersistentDataType.BYTE, (byte) 1);
        });
        return it;
    }

    boolean ours(ItemStack it) {
        return partOf(it) != null || carOf(it) != null || it != null && it.getType() == Material.PAPER && it.hasItemMeta()
                && it.getItemMeta().getPersistentDataContainer().has(wreckKey, PersistentDataType.BYTE);
    }

    // ------------------------------------------------------------------ paying

    String label(String key) {
        return names.getOrDefault(key, GunsmithRules.label(key));
    }

    /** Anything that carries one of our tags (a gun, ammo, a radio) is never taken as the plain material it is made on. */
    private boolean tagged(ItemStack it) {
        if (!it.hasItemMeta()) return false;
        for (NamespacedKey k : it.getItemMeta().getPersistentDataContainer().getKeys())
            if (k.getNamespace().equals(plugin.getName().toLowerCase(java.util.Locale.ROOT))) return true;
        return false;
    }

    private boolean matches(String key, ItemStack it) {
        if (it == null || it.isEmpty()) return false;
        if (parts.containsKey(key)) return key.equals(partOf(it));
        if (tagged(it)) return false;
        if (key.startsWith("#")) {
            Tag<Material> tag = Bukkit.getTag(Tag.REGISTRY_ITEMS, NamespacedKey.fromString(key.substring(1)), Material.class);
            return tag != null && tag.isTagged(it.getType());
        }
        return it.getType() == Material.matchMaterial(key);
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

    boolean has(Player p, Map<String, Integer> cost) {
        return GunsmithRules.missing(cost, have(p, cost)).isEmpty();
    }

    void sayMissing(Player p, Map<String, Integer> cost) {
        List<String> l = new ArrayList<>();
        GunsmithRules.missing(cost, have(p, cost)).forEach((k, n) -> l.add(n + " × " + label(k)));
        p.playSound(p.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, 0.6f, 0.7f);
        plugin.messenger().send(p, "gunsmith-missing", Messenger.Channel.ACTIONBAR, Placeholder.unparsed("list", String.join(", ", l)));
    }

    /** The caller has checked {@link #has} in the same tick. */
    void take(Player p, Map<String, Integer> cost) {
        var inv = p.getInventory();
        int size = inv.getStorageContents().length;
        cost.forEach((key, need) -> {
            int left = need;
            for (int i = 0; i < size && left > 0; i++) {
                ItemStack it = inv.getItem(i);
                if (!matches(key, it)) continue;
                int t = Math.min(left, it.getAmount());
                it.setAmount(it.getAmount() - t);
                inv.setItem(i, it.getAmount() > 0 ? it : null);
                left -= t;
            }
        });
    }
}
