package fun.cuzzilla.smp.polish.core;

/** The menus LiveNet can show, by number (the client's SmpLiveMenus holds the same list with textures and slot places). */
public final class LiveMenus {
    private LiveMenus() {}

    public static final int NONE = 0, INVENTORY = 1, CHEST = 2, DISPENSER = 3, CRAFTING = 4, FURNACE = 5, BLAST = 6, SMOKER = 7,
            BREWING = 8, ANVIL = 9, ENCHANTING = 10, GRINDSTONE = 11, SMITHING = 12, STONECUTTER = 13, LOOM = 14,
            CARTOGRAPHY = 15, HOPPER = 16, SHULKER = 17, VILLAGER = 18, BEACON = 19, CRAFTER = 20, MOUNT = 21, GENERIC = 22;
    /** The widest menu with its tabs and buttons fits in this many pixels round its corner. */
    private static final int REACH = 512;

    /** An InventoryType's name → the menu; anything new or odd gets the plain panel. */
    public static int of(String type, boolean mount) {
        if (mount) return MOUNT;
        return switch (type) {
            case "CRAFTING", "CREATIVE", "PLAYER" -> INVENTORY;
            case "CHEST", "ENDER_CHEST", "BARREL" -> CHEST;
            case "DISPENSER", "DROPPER" -> DISPENSER;
            case "WORKBENCH" -> CRAFTING;
            case "FURNACE" -> FURNACE;
            case "BLAST_FURNACE" -> BLAST;
            case "SMOKER" -> SMOKER;
            case "BREWING" -> BREWING;
            case "ANVIL" -> ANVIL;
            case "ENCHANTING" -> ENCHANTING;
            case "GRINDSTONE" -> GRINDSTONE;
            case "SMITHING", "SMITHING_NEW" -> SMITHING;
            case "STONECUTTER" -> STONECUTTER;
            case "LOOM" -> LOOM;
            case "CARTOGRAPHY" -> CARTOGRAPHY;
            case "HOPPER" -> HOPPER;
            case "SHULKER_BOX" -> SHULKER;
            case "MERCHANT" -> VILLAGER;
            case "BEACON" -> BEACON;
            case "CRAFTER" -> CRAFTER;
            default -> GENERIC;
        };
    }

    /** Slots of the whole view we look at: the container's own, then the player's 36 (their own inventory: all 46). */
    public static int slots(int kind, int top) {
        return switch (kind) {
            case NONE, GENERIC -> 0;
            case INVENTORY -> 46;
            default -> Math.min(top, 54) + 36;
        };
    }

    /** A cursor coordinate a real screen can have; anything else is dropped. */
    public static boolean plausible(int x, int y) {
        return x >= -REACH && x <= REACH && y >= -REACH && y <= REACH;
    }
}
