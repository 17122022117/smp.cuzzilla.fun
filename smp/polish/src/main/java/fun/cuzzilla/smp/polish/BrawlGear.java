package fun.cuzzilla.smp.polish;

import io.papermc.paper.datacomponent.DataComponentTypes;
import fun.cuzzilla.smp.polish.core.brawl.Drops;
import fun.cuzzilla.smp.polish.core.brawl.Fighter;
import fun.cuzzilla.smp.polish.core.brawl.Kits;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.LeatherArmorMeta;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import java.util.Map;
import java.util.UUID;

/** Clothes and things of Brawl: the eight fighters' kits as items, masks, names. What is in a kit: {@link Kits}. */
final class BrawlGear {
    private static final PotionEffectType[] KIT_EFFECTS = {PotionEffectType.JUMP_BOOST, PotionEffectType.SPEED};

    final NamespacedKey dropKey, usesKey, kitKey;
    private final SmpPolish plugin;

    BrawlGear(SmpPolish plugin) {
        this.plugin = plugin;
        dropKey = new NamespacedKey(plugin, "brawl-drop");
        usesKey = new NamespacedKey(plugin, "brawl-uses");
        kitKey = new NamespacedKey(plugin, "brawl-kit");
    }

    /** Which falling item this is, or null. */
    Drops drop(ItemStack it) {
        String kind = it.getPersistentDataContainer().get(dropKey, PersistentDataType.STRING);
        return kind == null ? null : Drops.valueOf(kind);
    }

    String text(String group, String id) {
        String v = plugin.settings().merged().getString("brawl." + group + "." + id);   // (with a fallback here Bukkit skips the shipped config)
        return v == null ? id : v;
    }


    private ItemStack finish(ItemStack it, String tag, Map<String, Integer> enchants) {
        ItemMeta m = it.getItemMeta();
        m.setUnbreakable(true);
        enchants.forEach((k, l) -> {
            Enchantment en = Registry.ENCHANTMENT.get(NamespacedKey.minecraft(k));
            if (en != null) m.addEnchant(en, l, true);
        });
        m.getPersistentDataContainer().set(kitKey, PersistentDataType.STRING, tag);
        it.setItemMeta(m);
        it.unsetData(DataComponentTypes.USE_COOLDOWN);       // pearls one after the other, as in 1.4.7 (the game itself reads this too)
        return it;
    }

    private ItemStack leather(Material type, int rgb, Map<String, Integer> enchants) {
        ItemStack it = new ItemStack(type);
        LeatherArmorMeta m = (LeatherArmorMeta) it.getItemMeta();
        m.setColor(Color.fromRGB(rgb));
        it.setItemMeta(m);
        return finish(it, "worn", enchants);
    }

    /** Four are ordinary heads, four are faces from {@code brawl.masks} (the ids of their skin textures). */
    ItemStack mask(Fighter f) {
        Material head = switch (f) {
            case SKELETON -> Material.SKELETON_SKULL;
            case ZOMBIE -> Material.ZOMBIE_HEAD;
            case CREEPER -> Material.CREEPER_HEAD;
            case WITHER -> Material.WITHER_SKELETON_SKULL;
            default -> Material.PLAYER_HEAD;
        };
        ItemStack it = new ItemStack(head);
        String skin = plugin.settings().merged().getString("brawl.masks." + f.id());
        if (head == Material.PLAYER_HEAD && skin != null && !skin.isEmpty()) {
            try {
                var profile = Bukkit.createProfile(UUID.nameUUIDFromBytes(("brawl:" + f.id()).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
                var t = profile.getTextures();
                t.setSkin(java.net.URI.create("https://textures.minecraft.net/texture/" + skin).toURL());
                profile.setTextures(t);
                SkullMeta m = (SkullMeta) it.getItemMeta();
                m.setPlayerProfile(profile);
                it.setItemMeta(m);
            } catch (java.net.MalformedURLException | IllegalArgumentException e) {
                plugin.getLogger().warning("brawl: no mask for " + f.id() + ": " + e.getMessage());
            }
        }
        name(it, text("fighters", f.id()));
        return finish(it, "worn", Map.of());
    }

    static void name(ItemStack it, String name) {
        ItemMeta m = it.getItemMeta();
        m.displayName(Component.text(name, Brand.GLOW).decoration(TextDecoration.ITALIC, false));
        it.setItemMeta(m);
    }

    ItemStack item(Kits.Item i, Fighter f) {
        if (i.material().startsWith("splash_")) {
            boolean harm = i.material().startsWith("splash_harming");
            ItemStack it = potion(Material.SPLASH_POTION, harm ? new PotionEffect(PotionEffectType.INSTANT_DAMAGE, 1, 0)
                    : new PotionEffect(PotionEffectType.WITHER, 100, 0), harm ? 0x430a09 : 0x352a27, text("items", harm ? "harming" : "decay"));
            it.editMeta(m -> m.setMaxStackSize(64));
            it.setAmount(i.count());
            return finish(it, "kit", Map.of());
        }
        ItemStack it = new ItemStack(java.util.Objects.requireNonNull(Material.matchMaterial(i.material())), i.count());
        if (f == Fighter.CACTUS) name(it, text("items", "spine"));
        return finish(it, "kit", i.enchants());
    }

    static ItemStack potion(Material type, PotionEffect effect, int rgb, String name) {
        ItemStack it = new ItemStack(type);
        PotionMeta m = (PotionMeta) it.getItemMeta();
        m.addCustomEffect(effect, true);
        m.setColor(Color.fromRGB(rgb));
        it.setItemMeta(m);
        name(it, name);
        return it;
    }


    /** The whole kit on, into an empty inventory. */
    void dress(Player p, Fighter f) {
        Kits.Kit k = Kits.of(f);
        PlayerInventory inv = p.getInventory();
        for (int i = 0; i < k.hotbar().size(); i++) inv.setItem(i, item(k.hotbar().get(i), f));
        inv.setHelmet(mask(f));
        inv.setChestplate(leather(Material.LEATHER_CHESTPLATE, k.tunic(), k.tunicExtra()));
        inv.setLeggings(leather(Material.LEATHER_LEGGINGS, k.trousers(), Map.of()));
        inv.setBoots(leather(Material.LEATHER_BOOTS, k.boots(), Kits.BOOTS));
        inv.setHeldItemSlot(0);
        int[] levels = {k.jump(), k.speed()};
        for (int i = 0; i < levels.length; i++) {
            if (levels[i] > 0) p.addPotionEffect(new PotionEffect(KIT_EFFECTS[i], PotionEffect.INFINITE_DURATION, levels[i] - 1, false, false, false));
        }
    }
}
