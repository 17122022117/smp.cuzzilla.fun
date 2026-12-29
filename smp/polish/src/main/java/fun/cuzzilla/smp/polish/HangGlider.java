package fun.cuzzilla.smp.polish;

import com.destroystokyo.paper.event.player.PlayerElytraBoostEvent;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.Equippable;
import io.papermc.paper.datacomponent.item.Repairable;
import io.papermc.paper.registry.RegistryKey;
import io.papermc.paper.registry.keys.ItemTypeKeys;
import io.papermc.paper.registry.set.RegistrySet;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityToggleGlideEvent;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.persistence.PersistentDataType;

/**
 * Hang glider (owner 2026-12-10, mod-style pack): an early-game glider. It is an item with vanilla's glider + off-hand
 * equippable components, so vanilla 26.3 elytra flight works with it in the off hand (LivingEntity.canGlide checks every
 * equipment slot): jump, press Space in the air. The client predicts the flight like an elytra (smooth in the browser).
 * Weaker than an elytra: firework rockets don't boost it, 180 s of flight (1 durability per second), repaired with
 * leather in an anvil. Recipe: 3 leather over stick-string-stick over a stick.
 */
final class HangGlider implements Listener {
    static final NamespacedKey MODEL = new NamespacedKey("smp", "hang_glider");
    private final SmpPolish plugin;
    private final NamespacedKey tag, recipeKey;

    HangGlider(SmpPolish plugin) {
        this.plugin = plugin;
        this.tag = new NamespacedKey(plugin, "hang-glider");
        this.recipeKey = new NamespacedKey(plugin, "hang_glider");
        if (on()) {
            Bukkit.removeRecipe(recipeKey);
            ShapedRecipe r = new ShapedRecipe(recipeKey, item());
            r.shape("LLL", "SNS", " S ");
            r.setIngredient('L', Material.LEATHER);
            r.setIngredient('S', Material.STICK);
            r.setIngredient('N', Material.STRING);
            Bukkit.addRecipe(r);
        }
        plugin.testHooks().state("glider-item", a -> {
            Player p = Bukkit.getPlayerExact(a.trim());
            if (p != null) p.getInventory().setItemInOffHand(item());
            return Map.of("given", p != null);
        });
        plugin.testHooks().state("glider", a -> {
            Player p = Bukkit.getPlayerExact(a.trim());
            return p == null ? Map.of() : Map.of("gliding", p.isGliding(), "offhand", isGlider(p.getInventory().getItemInOffHand()),
                    "recipe", Bukkit.getRecipe(recipeKey) != null);
        });
    }

    boolean on() {
        return plugin.settings().on("mods.glider.enabled") && !plugin.settings().qolWorlds().isEmpty();
    }

    @SuppressWarnings("UnstableApiUsage")
    ItemStack item() {
        ItemStack s = new ItemStack(Material.PAPER);
        s.setData(DataComponentTypes.MAX_STACK_SIZE, 1);
        s.setData(DataComponentTypes.MAX_DAMAGE, plugin.settings().merged().getInt("mods.glider.seconds"));
        s.setData(DataComponentTypes.DAMAGE, 0);
        s.setData(DataComponentTypes.GLIDER);
        s.setData(DataComponentTypes.EQUIPPABLE, Equippable.equippable(EquipmentSlot.OFF_HAND).build());
        s.setData(DataComponentTypes.REPAIRABLE, Repairable.repairable(RegistrySet.keySet(RegistryKey.ITEM, ItemTypeKeys.LEATHER)));
        s.editMeta(m -> {
            m.displayName(Component.text("Hang Glider", Brand.GLOW).decoration(TextDecoration.ITALIC, false));
            m.lore(List.of(Component.text("in your off hand: jump, then Space in the air", Brand.IRON).decoration(TextDecoration.ITALIC, false),
                    Component.text("rockets don't boost it · repair with leather", Brand.IRON).decoration(TextDecoration.ITALIC, false)));
            m.setItemModel(MODEL);
            m.getPersistentDataContainer().set(tag, PersistentDataType.BYTE, (byte) 1);
        });
        return s;
    }

    boolean isGlider(ItemStack s) {
        return s != null && s.hasItemMeta() && s.getItemMeta().getPersistentDataContainer().has(tag, PersistentDataType.BYTE);
    }

    private boolean glidingOnGlider(Player p) {
        ItemStack chest = p.getInventory().getChestplate();
        boolean elytra = chest != null && chest.getType() == Material.ELYTRA && chest.getDurability() < Material.ELYTRA.getMaxDurability() - 1;
        return !elytra && isGlider(p.getInventory().getItemInOffHand());
    }

    @EventHandler
    void onJoin(PlayerJoinEvent e) {
        if (on()) e.getPlayer().discoverRecipe(recipeKey);
    }

    /** Not everyone crafts their own (a gift, a chest): the hand that holds one learns it too. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onHold(org.bukkit.event.player.PlayerItemHeldEvent e) {
        Player p = e.getPlayer();
        if (!plugin.hints().seen(p, "glider") && isGlider(p.getInventory().getItem(e.getNewSlot()))) plugin.hints().offer(p, "glider");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onCraft(CraftItemEvent e) {
        if (isGlider(e.getRecipe().getResult()) && e.getWhoClicked() instanceof Player p) plugin.hints().offerAfterScreen(p, "glider");
    }

    /** No rocket boosts on a glider: it stays a glider, the elytra stays the endgame. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onBoost(PlayerElytraBoostEvent e) {
        if (!glidingOnGlider(e.getPlayer())) return;
        e.setCancelled(true);
        e.setShouldConsume(false);
        plugin.messenger().send(e.getPlayer(), "glider-no-rockets", Messenger.Channel.ACTIONBAR);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onGlide(EntityToggleGlideEvent e) {
        if (e.getEntity() instanceof Player p && e.isGliding() && glidingOnGlider(p))
            plugin.testHooks().log("SMPGLIDER", Map.of("event", "glide", "player", p.getName()));
    }
}
