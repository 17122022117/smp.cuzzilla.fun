package fun.cuzzilla.smp.polish;

import com.destroystokyo.paper.event.player.PlayerPickupExperienceEvent;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.Equippable;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.inventory.PrepareAnvilEvent;
import org.bukkit.event.inventory.PrepareGrindstoneEvent;
import org.bukkit.event.inventory.PrepareSmithingEvent;
import org.bukkit.event.inventory.SmithItemEvent;
import org.bukkit.event.player.PlayerItemBreakEvent;
import org.bukkit.event.player.PlayerItemDamageEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.RecipeChoice;
import org.bukkit.inventory.SmithingInventory;
import org.bukkit.inventory.SmithingTransformRecipe;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.persistence.PersistentDataType;

/**
 * Armored elytra (owner 2026-12): a chestplate with an elytra inside. Smithing table: netherite ingot + chestplate +
 * elytra; a grindstone takes them apart again for XP levels. The chestplate stays itself (armour, enchantments, trim,
 * wear) and gains vanilla's glider component, so flight is vanilla's and the client predicts it. The whole elytra is
 * stored in the item: flying wears it and not the chestplate, its own Unbreaking and Mending count, and it comes back
 * exactly as it is (also when the chestplate breaks). Worn-out wings take the glider component away until repaired.
 */
final class ArmoredElytra implements Listener {
    private static final List<String> MATERIALS = List.of("LEATHER", "COPPER", "CHAINMAIL", "IRON", "GOLDEN", "DIAMOND", "NETHERITE");
    private static final String LORE = "elytra inside";
    private final SmpPolish plugin;
    private final NamespacedKey wings, recipeKey;
    private final Set<UUID> hurtNow = new HashSet<>();

    ArmoredElytra(SmpPolish plugin) {
        this.plugin = plugin;
        this.wings = new NamespacedKey(plugin, "armored-elytra");
        this.recipeKey = new NamespacedKey(plugin, "armored_elytra");
        if (on()) {
            List<Material> chests = MATERIALS.stream().map(m -> Material.getMaterial(m + "_CHESTPLATE")).filter(m -> m != null).toList();
            Bukkit.removeRecipe(recipeKey);
            Bukkit.addRecipe(new SmithingTransformRecipe(recipeKey, new ItemStack(Material.NETHERITE_CHESTPLATE),
                    new RecipeChoice.MaterialChoice(Material.NETHERITE_INGOT), new RecipeChoice.MaterialChoice(chests),
                    new RecipeChoice.MaterialChoice(Material.ELYTRA)));
            Bukkit.getScheduler().runTaskTimer(plugin, this::wearWings, 20, 20);
            Bukkit.getScheduler().runTaskTimer(plugin, hurtNow::clear, 1, 1);
        }
        plugin.testHooks().state("armored", a -> {
            Player p = Bukkit.getPlayerExact(a.trim());
            ItemStack c = p == null ? null : p.getInventory().getChestplate();
            ItemStack w = wingsOf(c);
            return w == null ? Map.of("armored", false) : Map.of("armored", true, "gliding", p.isGliding(),
                    "canGlide", c.hasData(DataComponentTypes.GLIDER), "wingsDamage", damage(w), "chestDamage", damage(c),
                    "wings", w.getEnchantments().toString(), "chest", c.getEnchantments().toString(), "levels", p.getLevel());
        });
        plugin.testHooks().state("armored-item", a -> {   // `state armored-item <player> <slot> [chest material]`: what the smithing table makes
            String[] v = a.trim().split("\\s+");
            Player p = Bukkit.getPlayerExact(v[0]);
            Material m = Material.matchMaterial(v.length > 2 ? v[2] : "diamond_chestplate");
            if (p == null || v.length < 2 || m == null) return Map.of("given", false);
            ItemStack chest = new ItemStack(m);
            chest.addEnchantment(org.bukkit.enchantments.Enchantment.PROTECTION, 4);
            ItemStack elytra = new ItemStack(Material.ELYTRA);
            elytra.addEnchantment(org.bukkit.enchantments.Enchantment.UNBREAKING, 3);
            p.getInventory().setItem(Integer.parseInt(v[1]), dress(chest, elytra));
            return Map.of("given", true);
        });
    }

    private boolean on() {
        return plugin.settings().on("mods.armored-elytra.enabled") && !plugin.settings().qolWorlds().isEmpty();
    }

    private int splitLevels() {
        return Math.max(0, plugin.settings().merged().getInt("mods.armored-elytra.split-levels"));
    }

    boolean isArmored(ItemStack s) {
        return s != null && !s.isEmpty() && s.getPersistentDataContainer().has(wings, PersistentDataType.BYTE_ARRAY);
    }

    /** The elytra inside, or null. */
    private ItemStack wingsOf(ItemStack s) {
        return isArmored(s) ? ItemStack.deserializeBytes(s.getPersistentDataContainer().get(wings, PersistentDataType.BYTE_ARRAY)) : null;
    }

    private static int damage(ItemStack s) {
        Integer d = s.getData(DataComponentTypes.DAMAGE);
        return d == null ? 0 : d;
    }

    private static int max(ItemStack s) {
        Integer m = s.getData(DataComponentTypes.MAX_DAMAGE);
        return m == null ? 0 : m;
    }

    /** Vanilla: an elytra stops flying at its last point of durability and never breaks. */
    private static boolean worn(ItemStack elytra) {
        return max(elytra) > 0 && damage(elytra) >= max(elytra) - 1;
    }

    /** Put `elytra` into `chest` (changed in place): also after the chest became another material. */
    @SuppressWarnings("UnstableApiUsage")
    private ItemStack dress(ItemStack chest, ItemStack elytra) {
        chest.resetData(DataComponentTypes.EQUIPPABLE);
        Equippable eq = chest.getData(DataComponentTypes.EQUIPPABLE);
        if (eq != null && eq.assetId() != null)
            chest.setData(DataComponentTypes.EQUIPPABLE, eq.toBuilder().assetId(Key.key("smp", "winged_" + eq.assetId().value())).build());
        if (worn(elytra)) chest.unsetData(DataComponentTypes.GLIDER);
        else chest.setData(DataComponentTypes.GLIDER);
        chest.editPersistentDataContainer(c -> c.set(wings, PersistentDataType.BYTE_ARRAY, elytra.serializeAsBytes()));
        int left = max(elytra) == 0 ? 100 : Math.max(0, Math.round(100f * (max(elytra) - 1 - damage(elytra)) / (max(elytra) - 1)));
        List<Component> lore = plainLore(chest);
        lore.add(Component.text(LORE + " · " + (worn(elytra) ? "worn out: repair it" : left + "%") , Brand.IRON)
                .decoration(TextDecoration.ITALIC, false));
        chest.lore(lore);
        return chest;
    }

    /** The lore without our line. */
    private static List<Component> plainLore(ItemStack s) {
        List<Component> out = new ArrayList<>();
        if (s.lore() != null) for (Component c : s.lore())
            if (!PlainTextComponentSerializer.plainText().serialize(c).startsWith(LORE)) out.add(c);
        return out;
    }

    private ItemStack undress(ItemStack armored) {
        ItemStack c = armored.clone();
        c.resetData(DataComponentTypes.EQUIPPABLE);
        c.resetData(DataComponentTypes.GLIDER);
        c.editPersistentDataContainer(d -> d.remove(wings));
        List<Component> lore = plainLore(c);
        c.lore(lore.isEmpty() ? null : lore);
        return c;
    }

    // ------------------------------------------------------------------ how to (owner 12-22: the ingot slot was missed)

    /** The ingot goes in the slot vanilla keeps for an upgrade template: easy to miss. Said once, when it matters. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onElytraPickup(org.bukkit.event.entity.EntityPickupItemEvent e) {
        if (on() && e.getEntity() instanceof Player p && e.getItem().getItemStack().getType() == Material.ELYTRA)
            plugin.hints().offer(p, "armored-elytra-how");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onSmithingOpen(org.bukkit.event.inventory.InventoryOpenEvent e) {
        if (on() && e.getInventory().getType() == org.bukkit.event.inventory.InventoryType.SMITHING
                && e.getPlayer() instanceof Player p && p.getInventory().contains(Material.ELYTRA))
            plugin.hints().offer(p, "armored-elytra-how");
    }

    // ------------------------------------------------------------------ putting together

    @EventHandler(priority = EventPriority.HIGH)
    void onSmith(PrepareSmithingEvent e) {
        SmithingInventory inv = e.getInventory();
        ItemStack base = inv.getInputEquipment(), add = inv.getInputMineral(), result = e.getResult();
        if (result == null || base == null) return;
        if (add != null && add.getType() == Material.ELYTRA) {
            e.setResult(!on() || isArmored(base) ? null : dress(base.asOne(), add.asOne()));
        } else if (isArmored(base)) {                  // netherite upgrade or a trim: the wings stay
            e.setResult(dress(result.clone(), wingsOf(base)));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onSmithed(SmithItemEvent e) {
        ItemStack add = e.getInventory().getInputMineral();
        if (add == null || add.getType() != Material.ELYTRA || !(e.getWhoClicked() instanceof Player p)) return;
        plugin.hints().offerAfterScreen(p, "armored-elytra", Placeholder.unparsed("levels", Integer.toString(splitLevels())));
        plugin.testHooks().log("SMPARMORED", Map.of("event", "combined", "player", p.getName()));
    }

    /** A second armored chestplate in an anvil would be used up with the elytra inside it. */
    @EventHandler(priority = EventPriority.HIGHEST)
    void onAnvil(PrepareAnvilEvent e) {
        if (isArmored(e.getInventory().getItem(1))) e.setResult(null);
    }

    // ------------------------------------------------------------------ taking apart (grindstone)

    @EventHandler(priority = EventPriority.HIGHEST)
    void onGrind(PrepareGrindstoneEvent e) {
        ItemStack a = e.getInventory().getItem(0), b = e.getInventory().getItem(1);
        if (!isArmored(a) && !isArmored(b)) return;
        boolean alone = a == null || a.isEmpty() || b == null || b.isEmpty();
        ItemStack out = alone ? undress(isArmored(a) ? a : b) : null;
        if (out != null) {
            List<Component> lore = plainLore(out);
            lore.add(Component.text("+ the elytra · " + splitLevels() + " levels", Brand.GLOW).decoration(TextDecoration.ITALIC, false));
            out.lore(lore);
        }
        e.setResult(out);
    }

    /** Done by hand: vanilla would strip the enchantments' XP out of it and only hand over one item. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    void onGrindTake(InventoryClickEvent e) {
        var top = e.getView().getTopInventory();
        if (top.getType() != InventoryType.GRINDSTONE || e.getRawSlot() != 2 || !(e.getWhoClicked() instanceof Player p)) return;
        ItemStack a = top.getItem(0), b = top.getItem(1);
        if (!isArmored(a) && !isArmored(b)) return;
        e.setCancelled(true);
        if (a != null && !a.isEmpty() && b != null && !b.isEmpty()) return;
        int cost = p.getGameMode() == GameMode.CREATIVE ? 0 : splitLevels();
        if (p.getLevel() < cost) {
            plugin.messenger().send(p, "armored-elytra-levels", Messenger.Channel.ACTIONBAR, Placeholder.unparsed("levels", Integer.toString(cost)));
            return;
        }
        ItemStack armored = isArmored(a) ? a : b;
        ItemStack elytra = wingsOf(armored), chest = undress(armored);
        top.setItem(0, null);
        top.setItem(1, null);
        p.giveExpLevels(-cost);
        p.give(chest, elytra);                         // what doesn't fit drops at their feet
        p.playSound(p.getLocation(), Sound.BLOCK_GRINDSTONE_USE, SoundCategory.BLOCKS, 1f, 1f);
        plugin.testHooks().log("SMPARMORED", Map.of("event", "split", "player", p.getName(), "levels", cost));
        Bukkit.getScheduler().runTask(plugin, p::updateInventory);
    }

    // ------------------------------------------------------------------ wear

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onHurt(EntityDamageEvent e) {
        if (e.getEntity() instanceof Player p && p.isGliding()) hurtNow.add(p.getUniqueId());
    }

    /** Vanilla wears the item that glides, here the chestplate: that wear goes to the wings (wearWings). Real hits still count. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onWear(PlayerItemDamageEvent e) {
        Player p = e.getPlayer();
        if (p.isGliding() && !hurtNow.contains(p.getUniqueId()) && isArmored(e.getItem())) e.setCancelled(true);
    }

    /** One point a second in the air, like vanilla, less with the elytra's own Unbreaking. */
    private void wearWings() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (!p.isGliding() || p.getGameMode() == GameMode.CREATIVE) continue;
            ItemStack chest = p.getInventory().getChestplate(), w = wingsOf(chest);
            if (w == null || worn(w) || w.hasData(DataComponentTypes.UNBREAKABLE)) continue;
            if (ThreadLocalRandom.current().nextInt(w.getEnchantmentLevel(Enchantment.UNBREAKING) + 1) != 0) continue;
            w.setData(DataComponentTypes.DAMAGE, damage(w) + 1);
            p.getInventory().setChestplate(dress(chest, w));
            if (worn(w)) {
                p.playSound(p.getLocation(), Sound.ENTITY_ITEM_BREAK, SoundCategory.PLAYERS, 1f, 1f);
                plugin.messenger().send(p, "armored-elytra-worn", Messenger.Channel.ACTIONBAR);
            }
        }
    }

    /** Mending on the wings: an orb repairs them first (2 points per XP, like vanilla), the rest goes on as usual. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onXp(PlayerPickupExperienceEvent e) {
        Player p = e.getPlayer();
        ItemStack chest = p.getInventory().getChestplate(), w = wingsOf(chest);
        if (w == null || damage(w) == 0 || w.getEnchantmentLevel(Enchantment.MENDING) == 0) return;
        int xp = e.getExperienceOrb().getExperience(), fix = Math.min(damage(w), xp * 2);
        w.setData(DataComponentTypes.DAMAGE, damage(w) - fix);
        p.getInventory().setChestplate(dress(chest, w));
        e.getExperienceOrb().setExperience(Math.max(0, xp - (fix + 1) / 2));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onBreak(PlayerItemBreakEvent e) {
        ItemStack w = wingsOf(e.getBrokenItem());
        if (w != null) e.getPlayer().give(w);
    }
}
