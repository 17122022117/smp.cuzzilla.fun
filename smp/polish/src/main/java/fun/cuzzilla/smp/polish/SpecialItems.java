package fun.cuzzilla.smp.polish;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import com.destroystokyo.paper.event.player.PlayerRecipeBookClickEvent;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.inventory.CraftingInventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Recipe;
import org.bukkit.inventory.RecipeChoice;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.inventory.ShapelessRecipe;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.event.block.CrafterCraftEvent;

/**
 * Our special items sit on vanilla bases (glider: paper, elevator: smooth stone, chunk loader: lodestone, Gunsmith's
 * Bench: polished deepslate), and vanilla recipes only look at the material: a glider in a crafting grid worked as
 * paper, an elevator in the stonecutter became two slabs. An expensive item gone without a word (review MODS-14). The crafting result is blanked and the stonecutter
 * output can't be taken while one of them is an ingredient; our own recipes never take them, so nothing real is lost.
 * The redstone Crafter skips PrepareItemCraftEvent: it gets its own check (2026-12-16 audit: 9 rounds of ammo or gun
 * parts, iron-nugget based, became an iron ingot; a grenade, a firework star, went into a rocket).
 *
 * The recipe book's "fill the grid" has the same blind spot (hard-test phase, 2026-12-21): it takes the first stack of
 * the right material, so with rounds or a gun part ahead of the real iron nuggets it put a round into the pistol-rounds
 * recipe and the grid showed no result. When one of our items could be picked for the clicked recipe, the fill is done
 * here instead, from plain items only ({@link #onBook}).
 */
final class SpecialItems implements Listener {
    private final SmpPolish plugin;
    private final Predicate<ItemStack> special;
    /** Recipes of ours that are made of our own items (a TV's parts); they ask for exactly those. */
    private final Predicate<Recipe> ours;

    SpecialItems(SmpPolish plugin, Predicate<ItemStack> special, Predicate<Recipe> ours) {
        this.plugin = plugin;
        this.special = special;
        this.ours = ours;
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    void onPrepare(PrepareItemCraftEvent e) {
        if (e.getRecipe() != null && ours.test(e.getRecipe())) return;
        for (ItemStack s : e.getInventory().getMatrix()) {
            if (s != null && special.test(s)) {
                e.getInventory().setResult(null);
                if (e.getView().getPlayer() instanceof Player p)
                    plugin.testHooks().log("SMPSPECIAL", Map.of("event", "craft-blocked", "player", p.getName()));
                return;
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    void onStonecutter(InventoryClickEvent e) {
        if (e.getView().getTopInventory().getType() != InventoryType.STONECUTTER) return;
        ItemStack in = e.getView().getTopInventory().getItem(0);
        // the result slot (1) of the stonecutter while a special item is its input
        if (e.getRawSlot() == 1 && in != null && special.test(in)) {
            e.setCancelled(true);
            if (e.getWhoClicked() instanceof Player p)
                plugin.testHooks().log("SMPSPECIAL", Map.of("event", "cut-blocked", "player", p.getName()));
        }
    }

    /**
     * The cartography table only looks at the material too: a map + "paper" makes the bigger map and eats the paper,
     * and a radio or a hang glider is paper (hard-test phase 2026-12-22: a radio shift-clicked into the table was gone
     * with the next click). The result (slot 2) can't be taken while either input is one of ours.
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    void onCartography(InventoryClickEvent e) {
        if (e.getView().getTopInventory().getType() != InventoryType.CARTOGRAPHY || e.getRawSlot() != 2) return;
        for (int i = 0; i < 2; i++) {
            ItemStack in = e.getView().getTopInventory().getItem(i);
            if (in != null && special.test(in)) {
                e.setCancelled(true);
                if (e.getWhoClicked() instanceof Player p)
                    plugin.testHooks().log("SMPSPECIAL", Map.of("event", "map-blocked", "player", p.getName()));
                return;
            }
        }
    }

    // a special item on a base that burns (the lucky block is wool) is never fuel: shift-clicking it with a furnace
    // open puts it in the fuel slot, and a hopper feeds it there too
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    void onFuel(org.bukkit.event.inventory.FurnaceBurnEvent e) {
        if (special.test(e.getFuel())) {
            e.setCancelled(true);
            plugin.testHooks().log("SMPSPECIAL", Map.of("event", "fuel-blocked",
                    "at", e.getBlock().getX() + "," + e.getBlock().getY() + "," + e.getBlock().getZ()));
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    void onCrafter(CrafterCraftEvent e) {
        if (!(e.getBlock().getState() instanceof org.bukkit.block.Crafter c) || ours.test(e.getRecipe())) return;
        for (ItemStack s : c.getInventory().getContents()) {
            if (s != null && special.test(s)) {
                e.setCancelled(true);
                plugin.testHooks().log("SMPSPECIAL", Map.of("event", "crafter-blocked",
                        "at", e.getBlock().getX() + "," + e.getBlock().getY() + "," + e.getBlock().getZ()));
                return;
            }
        }
    }

    // ------------------------------------------------------------------ the recipe book's fill

    /** Vanilla's own rule for what the book may take (Inventory.isUsableForCrafting): not worn, enchanted or renamed. */
    private static boolean usable(ItemStack s) {
        if (s == null || s.getType().isAir()) return false;
        if (!s.hasItemMeta()) return true;
        var m = s.getItemMeta();
        return !(m instanceof Damageable d && d.hasDamage()) && !m.hasEnchants() && !m.hasCustomName();
    }

    /** The clicked recipe as one choice per grid cell (null: empty), or null when it's not a plain shaped/shapeless one
     *  or doesn't fit the grid (vanilla deals with those). */
    static List<RecipeChoice> cells(Recipe r, int width, int height) {
        RecipeChoice[] out = new RecipeChoice[width * height];
        if (r instanceof ShapedRecipe sr) {
            String[] shape = sr.getShape();
            if (shape.length > height) return null;
            Map<Character, RecipeChoice> map = sr.getChoiceMap();
            for (int row = 0; row < shape.length; row++) {
                if (shape[row].length() > width) return null;
                for (int col = 0; col < shape[row].length(); col++) out[row * width + col] = map.get(shape[row].charAt(col));
            }
        } else if (r instanceof ShapelessRecipe sl) {
            List<RecipeChoice> list = sl.getChoiceList();
            if (list.size() > out.length) return null;
            for (int n = 0; n < list.size(); n++) out[n] = list.get(n);
        } else {
            return null;
        }
        return java.util.Arrays.asList(out);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onBook(PlayerRecipeBookClickEvent e) {
        Player p = e.getPlayer();
        if (!(p.getOpenInventory().getTopInventory() instanceof CraftingInventory grid)) return;
        ItemStack[] matrix = grid.getMatrix();
        int width = matrix.length == 4 ? 2 : matrix.length == 9 ? 3 : 0;
        if (width == 0) return;
        Recipe clicked = Bukkit.getRecipe(e.getRecipe());
        if (clicked != null && this.ours.test(clicked)) return;  // (made of our items: vanilla's fill takes exactly those)
        List<RecipeChoice> cells = cells(clicked, width, width);
        if (cells == null) return;
        var inv = p.getInventory();
        boolean ours = false;                                  // could vanilla pick one of our items for this recipe?
        List<ItemStack> candidates = new ArrayList<>(java.util.Arrays.asList(inv.getStorageContents()));   // (with nulls)
        candidates.addAll(java.util.Arrays.asList(matrix));
        for (ItemStack s : candidates) {
            if (s == null || !special.test(s) || !usable(s)) continue;
            for (RecipeChoice c : cells) if (c != null && c.test(s)) ours = true;
        }
        if (!ours) return;                                     // nothing of ours in the way: vanilla's fill
        e.setCancelled(true);
        // how many sets: the same recipe already laid out gets one more per click (like vanilla), Shift fills up
        int had = 64;
        for (int n = 0; n < matrix.length; n++) {
            boolean filled = matrix[n] != null && !matrix[n].getType().isAir();
            if (filled != (cells.get(n) != null) || (filled && (special.test(matrix[n]) || !cells.get(n).test(matrix[n])))) had = 0;
            else if (filled) had = Math.min(had, matrix[n].getAmount());
        }
        int want = e.isMakeAll() ? 64 : had + 1;
        // the grid's things go back first; if they don't fit, nothing moves
        for (int n = 0; n < matrix.length; n++) {
            if (matrix[n] == null || matrix[n].getType().isAir()) continue;
            Map<Integer, ItemStack> left = inv.addItem(matrix[n]);
            matrix[n] = left.isEmpty() ? null : left.get(0);
        }
        boolean cleared = java.util.Arrays.stream(matrix).allMatch(java.util.Objects::isNull);
        int sets = 0;
        while (cleared && sets < want) {
            // one whole set or nothing: choose a source slot per cell on a scratch count first
            ItemStack[] store = inv.getStorageContents();
            int[] take = new int[store.length];
            int[] from = new int[matrix.length];
            boolean ok = true;
            for (int n = 0; n < matrix.length && ok; n++) {
                RecipeChoice c = cells.get(n);
                if (c == null) continue;
                from[n] = -1;
                for (int i = 0; i < store.length; i++) {
                    ItemStack s = store[i];
                    if (s == null || s.getAmount() - take[i] <= 0 || special.test(s) || !usable(s) || !c.test(s)) continue;
                    if (matrix[n] != null && (!matrix[n].isSimilar(s) || matrix[n].getAmount() >= matrix[n].getMaxStackSize())) continue;
                    from[n] = i;
                    take[i]++;
                    break;
                }
                ok = from[n] >= 0;
            }
            if (!ok) break;
            for (int n = 0; n < matrix.length; n++) {
                if (cells.get(n) == null) continue;
                ItemStack s = inv.getItem(from[n]);
                if (matrix[n] == null) {
                    matrix[n] = s.asOne();
                } else {
                    matrix[n].setAmount(matrix[n].getAmount() + 1);
                }
                s.setAmount(s.getAmount() - 1);
                inv.setItem(from[n], s.getAmount() > 0 ? s : null);
            }
            sets++;
        }
        grid.setMatrix(matrix);
        p.updateInventory();
        plugin.testHooks().log("SMPSPECIAL", Map.of("event", "book-fill", "player", p.getName(), "sets", sets));
    }
}
