package fun.cuzzilla.smp.polish.core;

import fun.cuzzilla.smp.polish.core.ShopItems.Stack;
import fun.cuzzilla.smp.polish.core.ShopState.Listing;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Chest shops: what a request would do, computed on COPIES (docs/CHEST-SHOPS-PLAN.md § 4 step 2). Pure: every
 * function takes the shop and the player's 36 storage slots and returns a {@link Plan} (the arrays after, the count)
 * or a refusal key. Nothing here changes its input. {@link ShopTxn} applies a plan only after checking it.
 * <p>
 * All quantity math is in {@code long}; terms are validated ({@link #termsOk}) before any use.
 */
public final class ShopRules {
    private ShopRules() {}

    // refusal keys (config.yml messages, "# --- shops: core messages")
    public static final String SOLD_OUT = "shop-sold-out";
    public static final String CANT_PAY = "shop-cant-pay";
    public static final String NO_ROOM = "shop-no-room";
    public static final String TILL_FULL = "shop-till-full";
    public static final String NO_BUDGET = "shop-no-budget";
    public static final String STOCK_FULL = "shop-stock-full";
    public static final String NOTHING_TO_SELL = "shop-nothing-to-sell";
    public static final String WRONG_ITEM = "shop-wrong-item";
    public static final String EMPTY_SLOT = "shop-empty-slot";
    public static final String NOT_FOR_TILL = "shop-not-for-till";
    public static final String LISTING_GONE = "shop-listing-gone";
    public static final String PRICE_CHANGED = "shop-price-changed";
    public static final String PAUSED = "shop-paused";
    public static final String BAD_TERMS = "shop-bad-terms";
    public static final String NOT_EMPTY = "shop-not-empty";
    public static final String ARRIVING = "shop-arriving";
    public static final String NO_SIGN = "shop-no-sign";
    public static final String TOO_BIG = "shop-too-big";
    public static final String WRONG_KIND = "shop-wrong-kind";

    /** The result of planning: n (sales, or items moved) and the slots after, or a refusal. */
    public record Plan(long n, Stack[] player, Stack[] stock, Stack[] till, Stack sign, Map<Integer, Listing> listings,
                       String refusal) {
        static Plan no(String key) { return new Plan(0, null, null, null, null, null, key); }
        public boolean ok() { return refusal == null; }
    }

    /** Terms a shop may run with: amount and price ≥ 1 and within the caps (also checked on load). */
    public static boolean termsOk(long amount, long price, Stack sell, Stack pay, int stacksCap) {
        if (pay == null || amount < 1 || price < 1) return false;
        if (price > (long) ShopItems.cap(pay) * stacksCap) return false;
        return sell == null || amount <= (long) ShopItems.cap(sell) * stacksCap;
    }

    // ------------------------------------------------------------------ derived numbers (displays)
    /** Sell shop: whole sales the stock holds. */
    public static long salesLeft(ShopState s) {
        if (s.kind != ShopState.Kind.SELL || s.sellTemplate == null || s.amount < 1) return 0;
        return ShopItems.count(s.stock, s.sellTemplate.kind()) / s.amount;
    }

    /** Buy shop: whole sales the stock has room for. */
    public static long roomFor(ShopState s) {
        if (s.kind != ShopState.Kind.BUY || s.sellTemplate == null || s.amount < 1) return 0;
        return ShopItems.room(s.stock, s.sellTemplate) / s.amount;
    }

    /** Buy shop: whole sales the till can pay for. */
    public static long budgetFor(ShopState s) {
        if (s.kind != ShopState.Kind.BUY || s.payTemplate == null || s.price < 1) return 0;
        return ShopItems.count(s.till, s.payTemplate.kind()) / s.price;
    }

    /** Sell shop / showcase: the till can't take one more payment (the shop is paused until the owner empties it). */
    public static boolean tillFull(ShopState s) {
        if (s.kind == ShopState.Kind.BUY || s.payTemplate == null) return false;
        if (s.kind == ShopState.Kind.SHOWCASE) {
            for (Listing l : s.listings.values()) if (ShopItems.room(s.till, l.pay()) >= l.price()) return false;
            return !s.listings.isEmpty();
        }
        return ShopItems.room(s.till, s.payTemplate) < s.price;
    }

    /** "You can buy N" (sell shop) / "you can sell N" (buy shop): the n a "max" request would get now. */
    public static long maxFor(ShopState s, Stack[] player) {
        Plan p = s.kind == ShopState.Kind.BUY ? sellToShop(s, player, Long.MAX_VALUE)
                : s.kind == ShopState.Kind.SELL ? buy(s, player, Long.MAX_VALUE) : null;
        return p == null || !p.ok() ? 0 : p.n();
    }

    /** A showcase listing's fingerprint: what exactly the slot holds now (kind + count). Views remember it. */
    public static String fingerprint(Stack s) {
        if (s == null) return "";
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest((s.kind() + ":" + s.count()).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(d, 0, 12);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // ------------------------------------------------------------------ buyers
    /** A buyer buys n sales from a sell shop: n·amount sell items to the player, n·price pay items to the till. */
    public static Plan buy(ShopState s, Stack[] player, long want) {
        if (s.kind != ShopState.Kind.SELL) return Plan.no(WRONG_KIND);
        if (s.paused) return Plan.no(PAUSED);
        long left = salesLeft(s);
        if (left < 1) return Plan.no(SOLD_OUT);
        long canPay = ShopItems.count(player, s.payTemplate.kind()) / s.price;
        if (canPay < 1) return Plan.no(CANT_PAY);
        long upper = Math.min(Math.min(want, left), canPay);
        upper = Math.min(upper, ShopItems.room(s.till, s.payTemplate) / s.price);   // the till only receives
        if (upper < 1) return Plan.no(TILL_FULL);
        Plan[] found = new Plan[1];
        long n = largest(upper, player, s.payTemplate.kind(), s.price, s.sellTemplate, s.amount, x -> {
            Stack[] p = ShopItems.copy(player), st = ShopItems.copy(s.stock), t = ShopItems.copy(s.till);
            ShopItems.take(p, s.payTemplate.kind(), x * s.price, ShopItems.PLAYER_TAKE_ORDER);
            if (ShopItems.put(t, s.payTemplate, x * s.price) > 0) return false;
            ShopItems.take(st, s.sellTemplate.kind(), x * s.amount, ShopItems.natural(st.length));
            if (ShopItems.put(p, s.sellTemplate, x * s.amount) > 0) return false;
            found[0] = new Plan(x, p, st, t, s.sign, s.listings, null);
            return true;
        });
        return n < 1 ? Plan.no(NO_ROOM) : found[0];
    }

    /**
     * The largest n in [1, upper] for which {@code fits} holds, where everything but the player's room is monotone
     * (checked by the caller's upper bound) and the player's room changes in steps: taking {@code removePer}·n of
     * {@code removeKind} (smallest stacks first) empties whole slots at known thresholds. Within one step the room
     * condition only gets worse with n, so the answer is one of a few candidates per step; each candidate is checked by
     * the full simulation ({@code fits}). 0 = none fits. If the removed and the gained item are the same kind, every n
     * is tried (pointless shops; still bounded by upper).
     */
    static long largest(long upper, Stack[] player, String removeKind, long removePer, Stack gain, long gainPer,
                        java.util.function.LongPredicate fits) {
        if (removeKind.equals(gain.kind())) {
            for (long n = upper; n >= 1; n--) if (fits.test(n)) return n;
            return 0;
        }
        java.util.List<Integer> counts = new java.util.ArrayList<>();
        for (Stack x : player) if (x != null && x.kind().equals(removeKind)) counts.add(x.count());
        java.util.Collections.sort(counts);
        long[] t = new long[counts.size() + 1];
        for (int j = 0; j < counts.size(); j++) t[j + 1] = t[j] + counts.get(j);
        long r0 = ShopItems.room(player, gain);
        int cap = ShopItems.cap(gain);
        java.util.TreeSet<Long> cand = new java.util.TreeSet<>();
        for (int j = 0; j < t.length; j++) {
            long start = Math.max(1, ceil(t[j], removePer));
            long end = j + 1 < t.length ? ceil(t[j + 1], removePer) - 1 : upper;
            long nmax = (r0 + (long) j * cap) / gainPer;
            long c = Math.min(Math.min(end, nmax), upper);
            if (c >= start) cand.add(c);
            if (start <= upper) cand.add(start);
        }
        cand.add(upper);
        for (Long c : cand.descendingSet()) if (c >= 1 && c <= upper && fits.test(c)) return c;
        return 0;
    }

    private static long ceil(long a, long b) {
        return (a + b - 1) / b;
    }

    /** A buyer buys one showcase listing (the whole stack in its slot) for the listing's price. */
    public static Plan buyListing(ShopState s, Stack[] player, String listingId, int rev, long price) {
        if (s.kind != ShopState.Kind.SHOWCASE) return Plan.no(WRONG_KIND);
        if (s.paused) return Plan.no(PAUSED);
        Listing l = null;
        for (Listing x : s.listings.values()) if (x.id().equals(listingId)) l = x;
        if (l == null || s.stock[l.slot()] == null) return Plan.no(LISTING_GONE);
        if (l.rev() != rev || l.price() != price) return Plan.no(PRICE_CHANGED);
        if (ShopItems.count(player, l.pay().kind()) < l.price()) return Plan.no(CANT_PAY);
        Stack[] p = ShopItems.copy(player), st = ShopItems.copy(s.stock), t = ShopItems.copy(s.till);
        Stack item = st[l.slot()];
        ShopItems.take(p, l.pay().kind(), l.price(), ShopItems.PLAYER_TAKE_ORDER);
        if (ShopItems.put(t, l.pay(), l.price()) > 0) return Plan.no(TILL_FULL);
        st[l.slot()] = null;
        if (ShopItems.put(p, item, item.count()) > 0) return Plan.no(NO_ROOM);
        Map<Integer, Listing> ls = new LinkedHashMap<>(s.listings);
        ls.remove(l.slot());
        return new Plan(1, p, st, t, s.sign, ls, null);
    }

    /** A seller sells n sales to a buy shop: n·amount items into the stock, n·price pay items from the till to them. */
    public static Plan sellToShop(ShopState s, Stack[] player, long want) {
        if (s.kind != ShopState.Kind.BUY) return Plan.no(WRONG_KIND);
        if (s.paused) return Plan.no(PAUSED);
        long budget = budgetFor(s);
        if (budget < 1) return Plan.no(NO_BUDGET);
        long room = roomFor(s);
        if (room < 1) return Plan.no(STOCK_FULL);
        long have = ShopItems.count(player, s.sellTemplate.kind()) / s.amount;
        if (have < 1) return Plan.no(NOTHING_TO_SELL);
        long upper = Math.min(Math.min(want, budget), Math.min(room, have));
        Plan[] found = new Plan[1];
        long n = largest(upper, player, s.sellTemplate.kind(), s.amount, s.payTemplate, s.price, x -> {
            Stack[] p = ShopItems.copy(player), st = ShopItems.copy(s.stock), t = ShopItems.copy(s.till);
            ShopItems.take(p, s.sellTemplate.kind(), x * s.amount, ShopItems.PLAYER_TAKE_ORDER);
            if (ShopItems.put(st, s.sellTemplate, x * s.amount) > 0) return false;
            ShopItems.take(t, s.payTemplate.kind(), x * s.price, ShopItems.natural(t.length));
            if (ShopItems.put(p, s.payTemplate, x * s.price) > 0) return false;
            found[0] = new Plan(x, p, st, t, s.sign, s.listings, null);
            return true;
        });
        return n < 1 ? Plan.no(NO_ROOM) : found[0];
    }

    // ------------------------------------------------------------------ the owner's taps
    /** Stock in from a player slot (all, or half rounded up): as many as fit. Sell/buy shops: only their item.
     *  A showcase: the whole stack goes into an empty slot and becomes a listing at the default price. */
    public static Plan stockIn(ShopState s, Stack[] player, int slot, boolean half, String newListingId) {
        if (slot < 0 || slot >= player.length || player[slot] == null) return Plan.no(EMPTY_SLOT);
        Stack it = player[slot];
        int want = half ? (it.count() + 1) / 2 : it.count();
        Stack[] p = ShopItems.copy(player), st = ShopItems.copy(s.stock);
        if (s.kind == ShopState.Kind.SHOWCASE) {
            int free = -1;
            for (int i = 0; i < st.length && free < 0; i++) if (st[i] == null) free = i;
            if (free < 0) return Plan.no(STOCK_FULL);
            st[free] = it.withCount(want);
            p[slot] = want == it.count() ? null : it.withCount(it.count() - want);
            Map<Integer, Listing> ls = new LinkedHashMap<>(s.listings);
            ls.put(free, new Listing(newListingId, free, s.payTemplate, s.price, 1));
            return new Plan(want, p, st, s.till, s.sign, ls, null);
        }
        if (!it.same(s.sellTemplate)) return Plan.no(WRONG_ITEM);
        long fit = Math.min(want, ShopItems.room(st, it));
        if (fit < 1) return Plan.no(STOCK_FULL);
        ShopItems.put(st, it, fit);
        p[slot] = fit == it.count() ? null : it.withCount((int) (it.count() - fit));
        return new Plan(fit, p, st, s.till, s.sign, s.listings, null);
    }

    /** Stock out of a shop slot (all, or half rounded up): as many as fit in the player's storage. */
    public static Plan stockOut(ShopState s, Stack[] player, int slot, boolean half) {
        if (slot < 0 || slot >= s.stock.length || s.stock[slot] == null) return Plan.no(EMPTY_SLOT);
        Stack it = s.stock[slot];
        int want = half ? (it.count() + 1) / 2 : it.count();
        Stack[] p = ShopItems.copy(player), st = ShopItems.copy(s.stock);
        long fit = Math.min(want, ShopItems.room(p, it));
        if (fit < 1) return Plan.no(NO_ROOM);
        ShopItems.put(p, it, fit);
        st[slot] = fit == it.count() ? null : it.withCount((int) (it.count() - fit));
        Map<Integer, Listing> ls = new LinkedHashMap<>(s.listings);
        Listing l = ls.get(slot);
        if (l != null) {
            if (st[slot] == null) ls.remove(slot);
            else ls.put(slot, new Listing(l.id(), slot, l.pay(), l.price(), l.rev() + 1));  // what it sells changed
        }
        return new Plan(fit, p, st, s.till, s.sign, ls, null);
    }

    /** Till in (a buy shop's budget): only the pay item, as many as fit. */
    public static Plan tillIn(ShopState s, Stack[] player, int slot, boolean half) {
        if (s.kind != ShopState.Kind.BUY) return Plan.no(NOT_FOR_TILL);
        if (slot < 0 || slot >= player.length || player[slot] == null) return Plan.no(EMPTY_SLOT);
        Stack it = player[slot];
        if (!it.same(s.payTemplate)) return Plan.no(WRONG_ITEM);
        int want = half ? (it.count() + 1) / 2 : it.count();
        Stack[] p = ShopItems.copy(player), t = ShopItems.copy(s.till);
        long fit = Math.min(want, ShopItems.room(t, it));
        if (fit < 1) return Plan.no(TILL_FULL);
        ShopItems.put(t, it, fit);
        p[slot] = fit == it.count() ? null : it.withCount((int) (it.count() - fit));
        return new Plan(fit, p, s.stock, t, s.sign, s.listings, null);
    }

    /** Till out of a till slot: as many as fit. */
    public static Plan tillOut(ShopState s, Stack[] player, int slot, boolean half) {
        if (slot < 0 || slot >= s.till.length || s.till[slot] == null) return Plan.no(EMPTY_SLOT);
        Stack it = s.till[slot];
        int want = half ? (it.count() + 1) / 2 : it.count();
        Stack[] p = ShopItems.copy(player), t = ShopItems.copy(s.till);
        long fit = Math.min(want, ShopItems.room(p, it));
        if (fit < 1) return Plan.no(NO_ROOM);
        ShopItems.put(p, it, fit);
        t[slot] = fit == it.count() ? null : it.withCount((int) (it.count() - fit));
        return new Plan(fit, p, s.stock, t, s.sign, s.listings, null);
    }

    /**
     * Close (and lost-shop collect): stock, then till, then the sign come back as far as they fit; what doesn't fit
     * stays. The sign only moves once stock and till are empty. n = items moved (0 = nothing fitted).
     */
    public static Plan close(ShopState s, Stack[] player) {
        Stack[] p = ShopItems.copy(player), st = ShopItems.copy(s.stock), t = ShopItems.copy(s.till);
        Map<Integer, Listing> ls = new LinkedHashMap<>(s.listings);
        long moved = 0;
        for (Stack[] from : new Stack[][]{st, t}) {
            for (int i = 0; i < from.length; i++) {
                Stack it = from[i];
                if (it == null) continue;
                long fit = Math.min(it.count(), ShopItems.room(p, it));
                if (fit < 1) continue;
                ShopItems.put(p, it, fit);
                from[i] = fit == it.count() ? null : it.withCount((int) (it.count() - fit));
                moved += fit;
                if (from == st) {
                    Listing l = ls.get(i);
                    if (l != null) {
                        if (from[i] == null) ls.remove(i);
                        else ls.put(i, new Listing(l.id(), i, l.pay(), l.price(), l.rev() + 1));
                    }
                }
            }
        }
        Stack sign = s.sign;
        if (sign != null && ShopItems.empty(st) && ShopItems.empty(t) && ShopItems.room(p, sign) >= sign.count()) {
            ShopItems.put(p, sign, sign.count());
            moved += sign.count();
            sign = null;
        }
        if (moved == 0) return Plan.no(s.holdsAnything() ? NO_ROOM : NOT_EMPTY);
        return new Plan(moved, p, st, t, sign, ls, null);
    }

    /** Break-empty: the sign goes back (the shop must hold nothing else); refused if it doesn't fit. */
    public static Plan signBack(ShopState s, Stack[] player) {
        if (!ShopItems.empty(s.stock) || !ShopItems.empty(s.till)) return Plan.no(NOT_EMPTY);
        if (!s.arriving.isEmpty()) return Plan.no(ARRIVING);
        Stack[] p = ShopItems.copy(player);
        if (s.sign != null && ShopItems.put(p, s.sign, s.sign.count()) > 0) return Plan.no(NO_ROOM);
        return new Plan(s.sign == null ? 0 : s.sign.count(), p, s.stock, s.till, null, s.listings, null);
    }

    /** Setup: one Shop Sign (kind {@code signKind}) leaves the player's storage (the held slot first). */
    public static Plan signIn(Stack[] player, String signKind, int heldSlot) {
        Stack[] p = ShopItems.copy(player);
        int slot = heldSlot >= 0 && heldSlot < p.length && p[heldSlot] != null && p[heldSlot].kind().equals(signKind) ? heldSlot : -1;
        for (int i = 0; i < p.length && slot < 0; i++) if (p[i] != null && p[i].kind().equals(signKind)) slot = i;
        if (slot < 0) return Plan.no(NO_SIGN);
        Stack sign = p[slot].withCount(1);
        p[slot] = p[slot].count() == 1 ? null : p[slot].withCount(p[slot].count() - 1);
        return new Plan(1, p, new Stack[ShopState.SLOTS], new Stack[ShopState.SLOTS], sign, Map.of(), null);
    }
}
