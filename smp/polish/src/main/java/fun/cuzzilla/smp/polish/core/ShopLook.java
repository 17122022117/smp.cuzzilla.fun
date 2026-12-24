package fun.cuzzilla.smp.polish.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Chest shops: what a display copy of an item may carry (docs/CHEST-SHOPS-PLAN.md § 3.5, H-23, H-35). Display copies
 * are the floating item above a shop, menu icons and dialog item bodies: they are never handed to anyone, carry the
 * {@code smp:shop-display} marker and are swept wherever found. Pure rules here (component keys as strings, sizes in
 * bytes), so they are unit-tested without a server; {@code ShopDisplays} applies them to real ItemStacks.
 * <p>
 * Two kinds of copy:
 * <ul>
 * <li><b>look-only</b>: only what changes how the item looks (model, glint, dye, trim, name, head skin, banner, the
 * gun's attachments for its model). Never container or bundle contents, book pages, lore, attributes or plugin data
 * beyond the whitelist. The floating item always uses it; menus and dialogs use it for items over the size threshold.
 * <li><b>full</b>: the whole item plus the marker, so the buyer sees the real tooltip (enchantments, a gun's
 * attachments, a shulker's contents). Only under the size thresholds below: a showcase of shulkers full of big books
 * must not become a multi-megabyte menu packet (red team #17).
 * </ul>
 */
public final class ShopLook {
    private ShopLook() {}

    /** The marker every display copy carries (namespace smp, like the other built-in look keys). */
    public static final String MARKER = "smp:shop-display";

    /** Data components a look-only copy keeps: they only change the icon. */
    public static final Set<String> KEEP = Set.of(
            "minecraft:item_model", "minecraft:custom_model_data", "minecraft:enchantment_glint_override",
            "minecraft:dyed_color", "minecraft:trim", "minecraft:custom_name", "minecraft:item_name", "minecraft:rarity",
            "minecraft:profile", "minecraft:banner_patterns", "minecraft:base_color", "minecraft:potion_contents",
            "minecraft:firework_explosion", "minecraft:pot_decorations", "minecraft:dye", "minecraft:shulker_color",
            "minecraft:cushion_color", "minecraft:sheep_color", "minecraft:tropical_fish_pattern",
            "minecraft:tropical_fish_base_color", "minecraft:tropical_fish_pattern_color", "minecraft:wolf_collar",
            "minecraft:cat_collar", "minecraft:salmon_size", "minecraft:tooltip_style");

    /** Never, whatever a future version adds to {@link #KEEP} by a typo: these hold items, text or behaviour. */
    public static final Set<String> NEVER = Set.of(
            "minecraft:container", "minecraft:bundle_contents", "minecraft:charged_projectiles",
            "minecraft:writable_book_content", "minecraft:written_book_content", "minecraft:lore",
            "minecraft:attribute_modifiers", "minecraft:container_loot", "minecraft:block_data", "minecraft:recipes",
            "minecraft:lodestone_tracker", "minecraft:map_id", "minecraft:custom_data", "minecraft:sign_text_front",
            "minecraft:sign_text_back", "minecraft:sulfur_cube_content", "minecraft:use_remainder");

    /** Plugin data keys a look-only copy keeps: the gun renderer reads the attachments to build the model. */
    public static final Set<String> KEEP_PDC = Set.of("smppolish:attachments");

    /** Variant components (a bucket of axolotl, a spawn egg's look) are visual too. */
    public static boolean keep(String componentKey) {
        if (componentKey == null || NEVER.contains(componentKey)) return false;
        if (KEEP.contains(componentKey)) return true;
        return componentKey.startsWith("minecraft:") && componentKey.endsWith("_variant");
    }

    public static boolean keepPdc(String key) {
        return key != null && KEEP_PDC.contains(key);
    }

    /** A look-only copy of an enchanted item (or an enchanted book) keeps its shine without the enchantments. */
    public static boolean glint(boolean hasEnchantments, Boolean override) {
        return override != null ? override : hasEnchantments;
    }

    // ------------------------------------------------------------------ size thresholds (H-35)
    /** A menu icon is the full item only up to this many serialized bytes. */
    public static final int MENU_ITEM_MAX = 8 * 1024;
    /** All full icons of one menu page together; past it, the rest of the page shows look-only copies. */
    public static final int MENU_PAGE_BUDGET = 96 * 1024;
    /** The buyer dialog's item body is the full item up to this size, else the look-only copy + a summary. */
    public static final int DIALOG_ITEM_MAX = 32 * 1024;
    /** Lines of a contents summary before "and N more". */
    public static final int SUMMARY_LINES = 6;
    /** Items per page of the "contents" dialog (each one its own item body). */
    public static final int CONTENTS_PAGE = 9;

    /** Which icons of a page get the full item: in slot order, each under MENU_ITEM_MAX while the budget lasts. */
    public static boolean[] fullIcons(int[] bytes) {
        boolean[] full = new boolean[bytes.length];
        long used = 0;
        for (int i = 0; i < bytes.length; i++) {
            int b = bytes[i];
            if (b <= 0 || b > MENU_ITEM_MAX || used + b > MENU_PAGE_BUDGET) continue;
            full[i] = true;
            used += b;
        }
        return full;
    }

    public static boolean fullInDialog(int bytes) {
        return bytes > 0 && bytes <= DIALOG_ITEM_MAX;
    }

    /** One inside item for a summary: its plain name and count. */
    public record Inside(String name, int count) {}

    /**
     * The tooltip summary of a big item's contents: "27 stacks inside", then up to SUMMARY_LINES "12× Name" lines
     * (largest first, the same names merged), then "and N more". Names are cleaned (no control or formatting chars).
     */
    public static List<String> summary(List<Inside> inside) {
        List<String> out = new ArrayList<>();
        if (inside == null || inside.isEmpty()) return out;
        java.util.LinkedHashMap<String, Long> merged = new java.util.LinkedHashMap<>();
        for (Inside in : inside) {
            if (in == null || in.count() <= 0) continue;
            merged.merge(ItemCard.clean(in.name(), ItemCard.MAX_NAME).isEmpty() ? "item" : ItemCard.clean(in.name(), ItemCard.MAX_NAME),
                    (long) in.count(), Long::sum);
        }
        long stacks = inside.stream().filter(i -> i != null && i.count() > 0).count();
        out.add(stacks + (stacks == 1 ? " stack inside" : " stacks inside"));
        List<java.util.Map.Entry<String, Long>> rows = new ArrayList<>(merged.entrySet());
        rows.sort((a, b) -> Long.compare(b.getValue(), a.getValue()));
        for (int i = 0; i < rows.size(); i++) {
            if (i == SUMMARY_LINES) { out.add("and " + (rows.size() - SUMMARY_LINES) + " more"); break; }
            out.add(rows.get(i).getValue() + "× " + rows.get(i).getKey());
        }
        return out;
    }

    /** Pages of the contents dialog for n inside items (at least one page, even when empty). */
    public static int contentsPages(int n) {
        return Math.max(1, (Math.max(0, n) + CONTENTS_PAGE - 1) / CONTENTS_PAGE);
    }
}
