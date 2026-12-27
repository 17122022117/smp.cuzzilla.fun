package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.ShopItems;
import fun.cuzzilla.smp.polish.core.ShopRules;
import fun.cuzzilla.smp.polish.core.ShopState;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;

/**
 * An immutable snapshot of one chest shop for the experience side (docs/CHEST-SHOPS-PLAN.md, contract). Every ItemStack
 * in here is a fresh copy: changing it changes nothing, and none of them may ever be handed to a player (B makes display
 * copies through core/ShopLook). The derived numbers come from core/ShopRules, the same code the transaction uses.
 */
record ShopView(String id, UUID owner, String ownerName, ShopsApi.ShopKind kind,
                String world, int x, int y, int z, String bodyType,
                ItemStack sellTemplate, ItemStack payTemplate, long amount, long price, int termsRev,
                ItemStack[] stock, ItemStack[] till, long arriving, List<Listing> listings,
                boolean listed, boolean paused, boolean showLocation, boolean frozen, boolean lost,
                long sales, long itemsSold, long itemsBought, int strays,
                long salesLeft, long roomFor, long budgetFor, boolean tillFull,
                ShopState state) {

    /** One showcase listing: the stock slot it sells, its price (item + count), revision and fingerprint. */
    record Listing(String id, int slot, ItemStack item, ItemStack payItem, long price, int rev, String fingerprint) {
        // views are cached (red team 12-24 #4): every ItemStack handed out is a fresh copy, so no caller can change one
        @Override public ItemStack item() { return item == null ? null : item.clone(); }
        @Override public ItemStack payItem() { return payItem == null ? null : payItem.clone(); }
    }

    /** Builds a view. {@code item} turns a core stack into a fresh ItemStack (count included). */
    static ShopView of(ShopState s, Function<ShopItems.Stack, ItemStack> item, boolean frozen, int strays) {
        ShopState c = s.copy();
        ItemStack[] stock = new ItemStack[ShopState.SLOTS], till = new ItemStack[ShopState.SLOTS];
        for (int i = 0; i < ShopState.SLOTS; i++) {
            stock[i] = c.stock[i] == null ? null : item.apply(c.stock[i]);
            till[i] = c.till[i] == null ? null : item.apply(c.till[i]);
        }
        List<Listing> ls = new ArrayList<>();
        for (ShopState.Listing l : c.listings.values()) {
            ShopItems.Stack st = c.stock[l.slot()];
            if (st == null) continue;
            ls.add(new Listing(l.id(), l.slot(), item.apply(st), item.apply(l.pay()), l.price(), l.rev(), ShopRules.fingerprint(st)));
        }
        ls.sort(java.util.Comparator.comparingInt(Listing::slot));
        return new ShopView(c.id, c.owner, c.ownerName, ShopsApi.ShopKind.valueOf(c.kind.name()), c.world, c.x, c.y, c.z,
                c.bodyType, c.sellTemplate == null ? null : item.apply(c.sellTemplate),
                c.payTemplate == null ? null : item.apply(c.payTemplate), c.amount, c.price, c.termsRev, stock, till,
                c.arrivingCount(), List.copyOf(ls), c.listed, c.paused, c.showLocation, frozen, c.lost,
                c.sales, c.itemsSold, c.itemsBought, strays,
                ShopRules.salesLeft(c), ShopRules.roomFor(c), ShopRules.budgetFor(c), ShopRules.tillFull(c), c);
    }

    @Override public ItemStack[] stock() { return copy(stock); }
    @Override public ItemStack[] till() { return copy(till); }
    @Override public ItemStack sellTemplate() { return sellTemplate == null ? null : sellTemplate.clone(); }
    @Override public ItemStack payTemplate() { return payTemplate == null ? null : payTemplate.clone(); }
    @Override public ShopState state() { return state.copy(); }

    private static ItemStack[] copy(ItemStack[] a) {
        ItemStack[] o = new ItemStack[a.length];
        for (int i = 0; i < a.length; i++) o[i] = a[i] == null ? null : a[i].clone();
        return o;
    }

    /** The body block, or null when its world isn't loaded. */
    Block body() {
        World w = Bukkit.getWorld(world);
        return w == null ? null : w.getBlockAt(x, y, z);
    }

    /** Sell shop: "you can buy N" / buy shop: "you can sell N" for these 36 storage slots (a copy of the player's). */
    long maxFor(ShopItems.Stack[] storage) {
        return ShopRules.maxFor(state, storage);
    }

    /** Items in the stock (any kind). */
    long stockCount() { return ShopItems.total(state.stock); }

    /** Items in the till (any kind). */
    long tillCount() { return ShopItems.total(state.till); }
}
