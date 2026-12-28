package fun.cuzzilla.smp.polish;

import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Chest shops (docs/CHEST-SHOPS-PLAN.md): the one interface between the core (worker A: holds, moves, protects and
 * persists items) and the experience (worker B: everything players see and touch).
 * <p>
 * <b>{@link #run} is the only code path that moves items between a shop and a player</b> (plan § 4). Everything else
 * here only reads. All methods are main-thread only.
 */
interface ShopsApi {
    /** Display copies (menu icons, dialog bodies, floating items) carry this PDC marker; A's sweep deletes any it finds
     *  in an inventory (H-23/H-36). B sets it through core/ShopLook. */
    NamespacedKey DISPLAY_MARKER = new NamespacedKey("smp", "shop-display");

    /** The live shop whose body is this block (position AND the body's PDC shop id), else null. */
    ShopView at(Block b);

    /** An immutable snapshot of one shop (live, lost or frozen), or null. */
    ShopView view(String shopId);

    /** Every shop that isn't ended (incl. lost / frozen ones), for /shops, the maps and the export. */
    List<ShopView> all();

    /** The shops of one owner (not ended). */
    List<ShopView> of(UUID owner);

    /** Shops of this owner that were sent back to them and that they haven't been told of, if that can be written down
     *  now: say it, then {@link #told}. */
    List<ShopView> untold(UUID owner);

    void told(String shopId);

    /** A one-time nonce for this player's next request on this shop (per session; dropped on quit). */
    long issueNonce(Player p, String shopId);

    /** THE ONLY item mover (plan § 4). Main thread. Never throws to callers: every refusal is a Result with a key. */
    Result run(Player p, Request r);

    /** Fired in the same tick after every committed change, freeze/thaw, arrival, setup, end and lost shop. */
    void onChange(Consumer<ShopChange> l);

    /** B: what a right-click on a shop body opens (A has already denied the body's own screen, any mode, both hands). */
    void setOpener(Opener o);

    /** B: what a Shop Sign right-click on an eligible chest/barrel starts (A ran {@link #canSetUp} first). */
    void setSetupStarter(SetupStarter s);

    /** The setup checks of plan § 3.1 step 1 (re-run inside SETUP). ok() or a refusal key. */
    Result canSetUp(Player p, Block b);

    /** A fresh Shop Sign (the tool: crafted from a sign + a gold ingot). */
    ItemStack shopSignItem();

    /** Is this stack a Shop Sign? */
    boolean isShopSign(ItemStack s);

    /** "You can buy N" (sell shop) / "you can sell N" (buy shop) for this player right now (their 36 storage slots),
     *  computed by the same planner as the transaction (the commit computes it again). */
    long maxFor(Player p, ShopView shop);

    /** Is this block a registered shop body (live or lost-but-standing)? For other features' guards. */
    boolean isBody(Block b);

    // ------------------------------------------------------------------ types
    enum Kind {
        BUY,            // a buyer buys from a sell shop, or a listing from a showcase
        SELL_TO_SHOP,   // a seller sells to a buy shop
        STOCK_IN, STOCK_OUT, TILL_IN, TILL_OUT,   // owner menu taps
        SETUP,          // the Shop Sign goes in, the shop exists
        SETTINGS,       // terms / flags / a listing's price (moves no items)
        CLOSE,          // everything back to the owner (what fits); the shop ends when empty
        COLLECT_LOST,   // the same for a lost shop, from anywhere ("My shops → collect")
        POP_STRAYS      // items that got into the body itself: spilled at the body (never into a player)
    }

    enum ShopKind { SELL, BUY, SHOWCASE }

    /**
     * One request. Unused fields are 0 / null. {@code want}: 1, or {@link Long#MAX_VALUE} for "max".
     * Showcase buys carry listingId + listingRev + listingPrice (the price the buyer saw).
     * Owner taps: {@code playerSlot} (0-35, a storage slot) for *_IN, {@code shopSlot} (0-53) for *_OUT, {@code half}
     * for a right click.
     */
    record Request(Kind kind, String shopId, long nonce, int termsRev,
                   String listingId, int listingRev, long listingPrice,
                   long want,
                   int playerSlot, int shopSlot, boolean half,
                   SetupSpec setup, SettingsSpec settings) {
        static Request buy(String shopId, long nonce, int termsRev, long want) {
            return new Request(Kind.BUY, shopId, nonce, termsRev, null, 0, 0, want, -1, -1, false, null, null);
        }
        static Request buyListing(String shopId, long nonce, int termsRev, String listingId, int listingRev, long price) {
            return new Request(Kind.BUY, shopId, nonce, termsRev, listingId, listingRev, price, 1, -1, -1, false, null, null);
        }
        static Request sell(String shopId, long nonce, int termsRev, long want) {
            return new Request(Kind.SELL_TO_SHOP, shopId, nonce, termsRev, null, 0, 0, want, -1, -1, false, null, null);
        }
        static Request tap(Kind k, String shopId, long nonce, int playerSlot, int shopSlot, boolean half) {
            return new Request(k, shopId, nonce, 0, null, 0, 0, 0, playerSlot, shopSlot, half, null, null);
        }
        static Request setup(long nonce, SetupSpec s) {
            return new Request(Kind.SETUP, null, nonce, 0, null, 0, 0, 0, -1, -1, false, s, null);
        }
        static Request settings(String shopId, long nonce, SettingsSpec s) {
            return new Request(Kind.SETTINGS, shopId, nonce, 0, null, 0, 0, 0, -1, -1, false, null, s);
        }
        static Request simple(Kind k, String shopId, long nonce) {
            return new Request(k, shopId, nonce, 0, null, 0, 0, 0, -1, -1, false, null, null);
        }
    }

    /** SETUP: the nonce comes from {@code issueNonce(p, "setup")}. Templates are serialized ItemStacks (count ignored).
     *  A showcase has no sellTemplate; its payTemplate + price are the default price of new listings. */
    record SetupSpec(Block body, ShopKind kind, byte[] sellTemplate, byte[] payTemplate, long amount, long price,
                     boolean showLocation) {}

    /** SETTINGS: null = unchanged. amount/price bump the terms revision; the listing fields change one showcase
     *  listing's price (bumping that listing's revision). */
    record SettingsSpec(Long amount, Long price, Boolean listed, Boolean paused, Boolean showLocation,
                        String listingId, byte[] listingPayTemplate, Long listingPrice) {}

    /** ok + count, or a refusal: a Messenger key (A's keys under "# --- shops: core messages") with its placeholders.
     *  {@code after} = the shop after the request (null if it doesn't exist any more, e.g. after an ok CLOSE).
     *  <p>{@code count} on success:
     *  <ul>
     *  <li>BUY, SELL_TO_SHOP: the number of SALES (each = amount × item for price × payment); a showcase listing buy = 1</li>
     *  <li>STOCK_IN, STOCK_OUT, TILL_IN, TILL_OUT, POP_STRAYS: the number of ITEMS moved</li>
     *  <li>CLOSE, COLLECT_LOST: the number of ITEMS handed back (stock + till + the sign)</li>
     *  <li>SETUP: 1 (the sign went in); SETTINGS: 0</li>
     *  </ul>
     *  {@link ShopChange#count()} means the same for its kind; ARRIVED / STOCKED_FROM_ARRIVING count items. */
    record Result(boolean ok, String messageKey, Map<String, String> placeholders, long count, ShopView after) {
        static Result refused(String key) { return new Result(false, key, Map.of(), 0, null); }
        static Result refused(String key, Map<String, String> ph, ShopView after) { return new Result(false, key, ph, 0, after); }
        static Result done(String key, long count, ShopView after) { return new Result(true, key, Map.of(), count, after); }
    }

    /** What happened to a shop (fired in the same tick). {@code after} null = the shop ended. */
    record ShopChange(String shopId, ChangeType type, ShopView after, UUID actor, Kind kind, long count) {}

    enum ChangeType { CREATED, COMMITTED, SETTINGS, ARRIVED, STOCKED_FROM_ARRIVING, ENDED, LOST, FROZEN, THAWED, STRAYS }

    @FunctionalInterface interface Opener { void open(Player p, ShopView shop); }

    @FunctionalInterface interface SetupStarter { void start(Player p, Block body); }

    /** B's shop screens (owner menu, showcase menu, picker, /shops) implement this on their InventoryHolder, so step 0
     *  treats them as "the shop's own screen" and not as another open screen to refuse. */
    interface ShopScreen extends org.bukkit.inventory.InventoryHolder {}
}
