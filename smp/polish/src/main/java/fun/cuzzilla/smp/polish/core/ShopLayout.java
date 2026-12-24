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

    // ------------------------------------------------------------------ the quantity sliders (§ 3.1)
    /**
     * Amounts and prices are picked with one slider ("count", 1..stack size) plus, for items that stack above 1, a
     * second one ("+ stacks", 0-8): total = stacks × stack size + count, at most nine stacks (supervisor 12-24: a
     * single slider past 64 steps can't be hit on a phone, and prices must not stop at 64). An unstackable item has
     * one slider, 1-9.
     */
    public static final int MAX_STACKS = 9;

    /** The largest total for an item of this stack size (nine stacks). */
    public static long maxTotal(int stackSize) {
        return (long) Math.max(1, stackSize) * MAX_STACKS;
    }

    /** Is there a "+ stacks" slider for this item? */
    public static boolean stacksSlider(int stackSize) {
        return stackSize > 1;
    }

    /** The count slider's top: the stack size, or 9 for an item that doesn't stack. */
    public static int countMax(int stackSize) {
        return stackSize > 1 ? stackSize : MAX_STACKS;
    }

    /** Where the two sliders start for a total: {stacks, count} with count in 1..stack size. */
    public static int[] split(long total, int stackSize) {
        long t = Math.max(1, Math.min(maxTotal(stackSize), total));
        if (!stacksSlider(stackSize)) return new int[] {0, (int) t};
        int stacks = (int) ((t - 1) / stackSize);
        return new int[] {stacks, (int) (t - (long) stacks * stackSize)};
    }

    /**
     * The total from the two answers: null unless every number present is finite (a forged NaN / Infinity is refused,
     * never clamped into a real value), a missing "+ stacks" answer counts as 0 only when there is no such slider.
     * Values are rounded and clamped into their sliders' ranges, the total into 1..nine stacks.
     */
    public static Long total(Float count, Float stacks, int stackSize) {
        if (count == null || count.isNaN() || count.isInfinite()) return null;
        long c = Math.max(1, Math.min(countMax(stackSize), Math.round((double) count)));
        if (!stacksSlider(stackSize)) return c;
        if (stacks == null || stacks.isNaN() || stacks.isInfinite()) return null;
        long st = Math.max(0, Math.min(MAX_STACKS - 1, Math.round((double) stacks)));
        return Math.max(1, Math.min(maxTotal(stackSize), st * stackSize + c));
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
