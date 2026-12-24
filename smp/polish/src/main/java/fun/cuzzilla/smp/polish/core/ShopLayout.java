package fun.cuzzilla.smp.polish.core;

/**
 * Chest shops: where things sit in the shop menus and what the sliders allow (docs/CHEST-SHOPS-PLAN.md § 3.1-3.3,
 * 3.7). Pure, so every slot of every menu is unit-tested; the menus themselves are button menus that cancel every click
 * and turn it into a request (nothing is ever on the cursor).
 * <p>
 * Owner menu (54 slots): rows 1-5 show 45 storage slots of the chosen tab (Stock or Till; page 2 = slots 46-54), row 6
 * is the button row.
 */
public final class ShopLayout {
    private ShopLayout() {}

    public static final int SIZE = 54;
    public static final int VIEW = 45;            // storage slots shown per page
    public static final int STORAGE = 54;         // stock / till size

    public enum Tab { STOCK, TILL }

    /** The owner menu's button row (raw slots 45-53). */
    public enum Button { STOCK, TILL, PAGE, SETTINGS, STATUS, STRAYS, CLOSE, NONE }

    public static final int B_STOCK = 45, B_TILL = 46, B_PAGE = 47, B_SETTINGS = 49, B_STATUS = 50, B_STRAYS = 51, B_CLOSE = 53;

    public static Button button(int raw) {
        return switch (raw) {
            case B_STOCK -> Button.STOCK;
            case B_TILL -> Button.TILL;
            case B_PAGE -> Button.PAGE;
            case B_SETTINGS -> Button.SETTINGS;
            case B_STATUS -> Button.STATUS;
            case B_STRAYS -> Button.STRAYS;
            case B_CLOSE -> Button.CLOSE;
            default -> Button.NONE;
        };
    }

    public static int pages() { return (STORAGE + VIEW - 1) / VIEW; }

    /** The stock/till slot a top-row raw slot shows on a page, or -1 (the button row, or past the storage on page 2). */
    public static int storageSlot(int page, int raw) {
        if (raw < 0 || raw >= VIEW || page < 0 || page >= pages()) return -1;
        int s = page * VIEW + raw;
        return s < STORAGE ? s : -1;
    }

    /** The raw slot that shows storage slot s on that page, or -1 when it's on the other page. */
    public static int rawSlot(int page, int s) {
        if (s < 0 || s >= STORAGE) return -1;
        return s / VIEW == page ? s % VIEW : -1;
    }

    /** A bottom-inventory slot as the player's own storage index (0-8 hotbar, 9-35 main), or -1 (armour, off hand). */
    public static int playerSlot(int bottomSlot) {
        return bottomSlot >= 0 && bottomSlot < 36 ? bottomSlot : -1;
    }

    // ------------------------------------------------------------------ the setup sliders (§ 3.1)
    /** Amount per sale: 1-64, at most nine stacks of an item that stacks less (a sword: 1-9). */
    public static int amountMax(int stackSize) {
        return (int) Math.max(1, Math.min(64, (long) Math.max(1, stackSize) * 9));
    }

    /** Price: 1-64 of the payment item, at most nine stacks of one that stacks less. */
    public static int priceMax(int payStackSize) {
        return amountMax(payStackSize);
    }

    /**
     * A slider's answer: null unless it is a finite number (a forged NaN / Infinity is refused, never clamped into a
     * real value), then rounded and clamped into 1..max.
     */
    public static Long slider(Float raw, int max) {
        if (raw == null || raw.isNaN() || raw.isInfinite()) return null;
        long v = Math.round((double) raw);
        return Math.max(1, Math.min(Math.max(1, max), v));
    }

    // ------------------------------------------------------------------ paged lists (showcase, /shops)
    public static final int LIST_PAGE = 45;       // entries per page; row 6 = prev · info · next (+ tabs)
    public static final int L_PREV = 45, L_MINE = 47, L_INFO = 49, L_ALL = 51, L_NEXT = 53;

    public static int listPages(int n) {
        return Math.max(1, (Math.max(0, n) + LIST_PAGE - 1) / LIST_PAGE);
    }

    /** Entry index of a raw slot on a list page, or -1. */
    public static int listIndex(int page, int raw, int n) {
        if (raw < 0 || raw >= LIST_PAGE || page < 0) return -1;
        int i = page * LIST_PAGE + raw;
        return i < n ? i : -1;
    }

    public static int clampPage(int page, int n) {
        return Math.max(0, Math.min(listPages(n) - 1, page));
    }

    // ------------------------------------------------------------------ the buyer dialog (§ 3.2)
    /** What the "max" button says and whether the buy buttons are live. */
    public record Buttons(boolean canOne, boolean canMax, long max) {}

    public static Buttons buttons(long youCan) {
        long m = Math.max(0, youCan);
        return new Buttons(m >= 1, m >= 2, m);
    }
}
