package fun.cuzzilla.smp.polish.core;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Chest shops, the experience side (docs/CHEST-SHOPS-PLAN.md § 3): display copies, words, menu layout. */
class ShopUxCoreTest {

    // ------------------------------------------------------------------ ShopLook
    @Test
    void lookOnlyCopiesKeepTheLookAndNothingThatHoldsItemsOrText() {
        for (String k : List.of("minecraft:item_model", "minecraft:custom_model_data", "minecraft:enchantment_glint_override",
                "minecraft:dyed_color", "minecraft:trim", "minecraft:custom_name", "minecraft:profile",
                "minecraft:axolotl_variant", "minecraft:wolf_variant"))
            assertTrue(ShopLook.keep(k), k);
        for (String k : List.of("minecraft:container", "minecraft:bundle_contents", "minecraft:written_book_content",
                "minecraft:writable_book_content", "minecraft:lore", "minecraft:custom_data", "minecraft:attribute_modifiers",
                "minecraft:charged_projectiles", "minecraft:enchantments", "minecraft:stored_enchantments",
                "minecraft:damage", "minecraft:max_stack_size", "minecraft:food", "something:else_variant", "", "x"))
            assertFalse(ShopLook.keep(k), k);
        assertFalse(ShopLook.keep(null));
        for (String k : ShopLook.NEVER) assertFalse(ShopLook.KEEP.contains(k), "KEEP and NEVER overlap: " + k);
        assertTrue(ShopLook.keepPdc("smppolish:attachments"));
        assertFalse(ShopLook.keepPdc("smppolish:gun"));
        assertFalse(ShopLook.keepPdc("smp:shop-display"));
        assertFalse(ShopLook.keepPdc(null));
        assertEquals("smp:shop-display", ShopLook.MARKER);
    }

    @Test
    void enchantedItemsKeepTheirShine() {
        assertTrue(ShopLook.glint(true, null));
        assertFalse(ShopLook.glint(false, null));
        assertFalse(ShopLook.glint(true, false));
        assertTrue(ShopLook.glint(false, true));
    }

    @Test
    void bigItemsFallBackToLookOnlyCopiesWithinTheBudget() {
        int max = ShopLook.MENU_ITEM_MAX;
        boolean[] f = ShopLook.fullIcons(new int[] {100, max, max + 1, 0, -5});
        assertArrayEquals(new boolean[] {true, true, false, false, false}, f);
        int n = ShopLook.MENU_PAGE_BUDGET / max + 3;
        int[] same = new int[n];
        java.util.Arrays.fill(same, max);
        boolean[] g = ShopLook.fullIcons(same);
        int full = 0;
        for (boolean b : g) if (b) full++;
        assertEquals(ShopLook.MENU_PAGE_BUDGET / max, full, "the page budget caps the full icons");
        assertTrue(g[0] && !g[n - 1], "in slot order");
        // a small one after the budget ran out for big ones still fits when there is room
        boolean[] h = ShopLook.fullIcons(new int[] {ShopLook.MENU_PAGE_BUDGET - 10, max, 10});
        assertArrayEquals(new boolean[] {false, true, true}, h, "an icon over the per-item cap is never full");
        assertTrue(ShopLook.fullInDialog(ShopLook.DIALOG_ITEM_MAX));
        assertFalse(ShopLook.fullInDialog(ShopLook.DIALOG_ITEM_MAX + 1));
        assertFalse(ShopLook.fullInDialog(0));
    }

    @Test
    void contentsSummaryMergesNamesAndCapsLines() {
        assertTrue(ShopLook.summary(List.of()).isEmpty());
        assertTrue(ShopLook.summary(null).isEmpty());
        List<ShopLook.Inside> in = new ArrayList<>();
        in.add(new ShopLook.Inside("Diamond", 64));
        in.add(new ShopLook.Inside("Diamond", 10));
        in.add(new ShopLook.Inside("Book\u00a7c", 1));
        assertEquals(List.of("3 stacks inside", "74× Diamond", "1× Bookc"), ShopLook.summary(in));   // § goes (ItemCard.clean)
        assertEquals(List.of("1 stack inside", "1× item"), ShopLook.summary(List.of(new ShopLook.Inside("\u0007", 1))));
        List<ShopLook.Inside> many = new ArrayList<>();
        for (int i = 0; i < 27; i++) many.add(new ShopLook.Inside("Thing " + i, i + 1));
        many.add(new ShopLook.Inside("ghost", 0));
        many.add(null);
        List<String> s = ShopLook.summary(many);
        assertEquals("27 stacks inside", s.get(0));
        assertEquals("27× Thing 26", s.get(1), "largest first");
        assertEquals(ShopLook.SUMMARY_LINES + 2, s.size());
        assertEquals("and " + (27 - ShopLook.SUMMARY_LINES) + " more", s.get(s.size() - 1));
        assertEquals(1, ShopLook.contentsPages(0));
        assertEquals(1, ShopLook.contentsPages(ShopLook.CONTENTS_PAGE));
        assertEquals(3, ShopLook.contentsPages(27));
        assertEquals(1, ShopLook.contentsPages(-4));
    }

    // ------------------------------------------------------------------ ShopText
    @Test
    void stacksAndNames() {
        assertEquals("12× Diamond", ShopText.stack(12, "Diamond"));
        assertEquals("1× item", ShopText.stack(1, " \u0000 "));
        assertEquals("0× Diamond", ShopText.stack(-3, "Diamond"));
    }

    @Test
    void compassDistanceAndArea() {
        assertEquals("N", ShopText.compass(0, -10));
        assertEquals("E", ShopText.compass(10, 0));
        assertEquals("S", ShopText.compass(0, 10));
        assertEquals("W", ShopText.compass(-10, 0));
        assertEquals("NE", ShopText.compass(10, -10));
        assertEquals("SW", ShopText.compass(-10, 10));
        assertEquals("NW", ShopText.compass(-10, -9));
        assertEquals("SE", ShopText.compass(7, 7));
        assertEquals("here", ShopText.compass(0, 0));
        assertEquals("40 m", ShopText.distance(41));
        assertEquals("0 m", ShopText.distance(-3));
        assertEquals("350 m", ShopText.distance(362));
        assertEquals("1.2 km", ShopText.distance(1234));
        assertEquals("near spawn", ShopText.area(100, -100));
        assertEquals("~600 NE of spawn", ShopText.area(430, -430));
        assertEquals("~1.2k NE of spawn", ShopText.area(850, -850));
        assertEquals("~3.0k W of spawn", ShopText.area(-3000, 20));
    }

    @Test
    void floatingTextFollowsTheStockAndGreysOut() {
        var k = ShopText.Kind.SELL;
        assertEquals(new ShopText.Display("1× Netherite Ingot · 12× Diamond", "5 left", true),
                ShopText.display(k, "Netherite Ingot", 1, "Diamond", 12, 5, 0, 0, false, false));
        assertEquals(new ShopText.Display("1× Netherite Ingot · 12× Diamond", "sold out", false),
                ShopText.display(k, "Netherite Ingot", 1, "Diamond", 12, 0, 0, 0, false, false));
        assertEquals("sold out · +12 arriving",
                ShopText.display(k, "Oak Log", 16, "Diamond", 1, 0, 0, 12, false, false).bottom());
        assertEquals(new ShopText.Display("1× Netherite Ingot · 12× Diamond", "paused", false),
                ShopText.display(k, "Netherite Ingot", 1, "Diamond", 12, 5, 0, 0, true, false));
        assertEquals("closed for a moment", ShopText.display(k, "a", 1, "b", 1, 5, 0, 0, true, true).bottom());
        var buy = ShopText.display(ShopText.Kind.BUY, "Wheat", 16, "Emerald", 1, 7, 0, 0, false, false);
        assertEquals(new ShopText.Display("buys 16× Wheat · pays 1× Emerald", "room for 7", true), buy);
        assertEquals("not buying right now", ShopText.display(ShopText.Kind.BUY, "Wheat", 16, "Emerald", 1, 0, 0, 0, false, false).bottom());
        assertEquals(new ShopText.Display("showcase · 3 items", "right-click to browse", true),
                ShopText.display(ShopText.Kind.SHOWCASE, null, 0, null, 0, 0, 3, 0, false, false));
        assertEquals("showcase · 1 item", ShopText.display(ShopText.Kind.SHOWCASE, null, 0, null, 0, 0, 1, 0, false, false).top());
        assertEquals(new ShopText.Display("showcase · 0 items", "sold out", false),
                ShopText.display(ShopText.Kind.SHOWCASE, null, 0, null, 0, 0, 0, 0, false, false));
    }

    @Test
    void saleBatchesAndTheAwaySummary() {
        var b = new ShopText.Batch(ShopText.Kind.SELL, "Netherite Ingot", "Diamond", 0);
        b.add(1, 12);
        assertEquals("1 sale: 1× Netherite Ingot, paid 12× Diamond", b.what());
        b.add(2, 24);
        assertEquals("2 sales: 3× Netherite Ingot, paid 36× Diamond", b.what());
        var buy = new ShopText.Batch(ShopText.Kind.BUY, "Wheat", "Emerald", 0);
        buy.add(16, 1);
        assertEquals("1 sale: bought 16× Wheat for 1× Emerald", buy.what());
        var a = new ShopText.Away();
        assertTrue(a.empty());
        a.add("s1", 1, 4);
        assertEquals("1 sale in 1 shop", a.what());
        a.add("s1", 9, 9);
        a.add("s2", 4, 4);
        a.add("s3", 0, 0);
        a.add("s4", -2, -2);
        assertEquals("14 sales in 2 shops", a.what());
        assertFalse(a.empty());
        assertEquals(14, a.sales());
        assertEquals(4, a.raw().size());
    }

    @Test
    void directoryNeverOrdersHiddenShopsByDistance() {
        var near = new ShopText.Entry("a", true, 10, 0, "Zinc", true);
        var far = new ShopText.Entry("b", true, 900, 0, "Apple", true);
        var soldOutNear = new ShopText.Entry("c", true, 1, 0, "Apple", false);
        var hiddenNear = new ShopText.Entry("d", false, 1, 1, "Zebra", true);
        var hiddenFar = new ShopText.Entry("e", false, 5000, 0, "Apple", true);
        var hiddenSold = new ShopText.Entry("f", false, 0, 0, "Aardvark", false);
        var hiddenTwin = new ShopText.Entry("g", false, 9, 9, "Apple", true);
        var out = ShopText.order(List.of(hiddenNear, soldOutNear, far, hiddenSold, near, hiddenFar, hiddenTwin));
        assertEquals(List.of("a", "b", "c", "e", "g", "d", "f"), out.stream().map(ShopText.Entry::id).toList());
    }

    // ------------------------------------------------------------------ ShopLayout
    @Test
    void ownerMenuSlotsMapOntoTheStorage() {
        assertEquals(2, ShopLayout.pages());
        assertEquals(0, ShopLayout.storageSlot(0, 0));
        assertEquals(44, ShopLayout.storageSlot(0, 44));
        assertEquals(-1, ShopLayout.storageSlot(0, 45), "the button row is no storage");
        assertEquals(45, ShopLayout.storageSlot(1, 0));
        assertEquals(53, ShopLayout.storageSlot(1, 8));
        assertEquals(-1, ShopLayout.storageSlot(1, 9), "page 2 shows 9 slots");
        assertEquals(-1, ShopLayout.storageSlot(2, 0));
        assertEquals(-1, ShopLayout.storageSlot(0, -1));
        for (int page = 0; page < 2; page++)
            for (int raw = 0; raw < 45; raw++) {
                int s = ShopLayout.storageSlot(page, raw);
                if (s >= 0) assertEquals(raw, ShopLayout.rawSlot(page, s));
            }
        assertEquals(-1, ShopLayout.rawSlot(0, 50));
        assertEquals(-1, ShopLayout.rawSlot(0, 54));
        assertEquals(-1, ShopLayout.rawSlot(0, -1));
        assertEquals(ShopLayout.Button.STOCK, ShopLayout.button(45));
        assertEquals(ShopLayout.Button.TILL, ShopLayout.button(46));
        assertEquals(ShopLayout.Button.PAGE, ShopLayout.button(47));
        assertEquals(ShopLayout.Button.SETTINGS, ShopLayout.button(49));
        assertEquals(ShopLayout.Button.STATUS, ShopLayout.button(50));
        assertEquals(ShopLayout.Button.STRAYS, ShopLayout.button(51));
        assertEquals(ShopLayout.Button.CLOSE, ShopLayout.button(53));
        assertEquals(ShopLayout.Button.NONE, ShopLayout.button(48));
        assertEquals(ShopLayout.Button.NONE, ShopLayout.button(3));
        assertEquals(0, ShopLayout.playerSlot(0));
        assertEquals(35, ShopLayout.playerSlot(35));
        assertEquals(-1, ShopLayout.playerSlot(36), "armour is never touched");
        assertEquals(-1, ShopLayout.playerSlot(40), "nor the off hand");
        assertEquals(-1, ShopLayout.playerSlot(-1));
    }

    @Test
    void quantitiesAreACountPlusStacksAndRefuseForgedNumbers() {
        assertEquals(576, ShopLayout.maxTotal(64));
        assertEquals(9, ShopLayout.maxTotal(1));
        assertEquals(9, ShopLayout.maxTotal(0));
        assertTrue(ShopLayout.stacksSlider(16));
        assertFalse(ShopLayout.stacksSlider(1));
        assertEquals(64, ShopLayout.countMax(64));
        assertEquals(9, ShopLayout.countMax(1));
        assertEquals(12L, ShopLayout.total(12f, 0f, 64));
        assertEquals(64L + 64 * 2, ShopLayout.total(64f, 2f, 64));
        assertEquals(576L, ShopLayout.total(64f, 8f, 64), "nine stacks at most");
        assertEquals(576L, ShopLayout.total(9e9f, 9e9f, 64), "clamped into the sliders");
        assertEquals(1L, ShopLayout.total(-5f, -5f, 64));
        assertEquals(16L * 3 + 1, ShopLayout.total(1f, 3f, 16));
        assertEquals(16L, ShopLayout.total(64f, 0f, 16), "the count slider stops at the stack size");
        assertEquals(7L, ShopLayout.total(7f, null, 1), "an unstackable item has no stacks slider");
        assertEquals(9L, ShopLayout.total(70f, 3f, 1));
        assertNull(ShopLayout.total(Float.NaN, 0f, 64));
        assertNull(ShopLayout.total(Float.POSITIVE_INFINITY, 0f, 64));
        assertNull(ShopLayout.total(3f, Float.NaN, 64));
        assertNull(ShopLayout.total(3f, Float.NEGATIVE_INFINITY, 64));
        assertNull(ShopLayout.total(3f, null, 64), "a missing stacks answer for a stacking item is refused");
        assertNull(ShopLayout.total(null, 0f, 64));
        assertEquals(12L, ShopLayout.total(12.4f, 0f, 64));
        // split is total's inverse for every total
        for (int stack : new int[] {1, 16, 64})
            for (long t = 1; t <= ShopLayout.maxTotal(stack); t++) {
                int[] at = ShopLayout.split(t, stack);
                assertTrue(at[1] >= 1 && at[1] <= ShopLayout.countMax(stack) && at[0] >= 0 && at[0] < ShopLayout.MAX_STACKS);
                assertEquals(t, ShopLayout.total((float) at[1], (float) at[0], stack));
            }
        assertArrayEquals(new int[] {0, 1}, ShopLayout.split(0, 64));
        assertArrayEquals(new int[] {8, 64}, ShopLayout.split(9999, 64));
    }

    @Test
    void listPagesAndBuyButtons() {
        assertEquals(1, ShopLayout.listPages(0));
        assertEquals(1, ShopLayout.listPages(45));
        assertEquals(2, ShopLayout.listPages(46));
        assertEquals(1, ShopLayout.listPages(-1));
        assertEquals(46, ShopLayout.listIndex(1, 1, 50));
        assertEquals(-1, ShopLayout.listIndex(1, 5, 50));
        assertEquals(-1, ShopLayout.listIndex(0, 45, 50));
        assertEquals(-1, ShopLayout.listIndex(-1, 0, 50));
        assertEquals(-1, ShopLayout.listIndex(0, -1, 50));
        assertEquals(1, ShopLayout.clampPage(7, 50));
        assertEquals(0, ShopLayout.clampPage(-2, 50));
        assertEquals(new ShopLayout.Buttons(false, false, 0), ShopLayout.buttons(0));
        assertEquals(new ShopLayout.Buttons(false, false, 0), ShopLayout.buttons(-3));
        assertEquals(new ShopLayout.Buttons(true, false, 1), ShopLayout.buttons(1));
        assertEquals(new ShopLayout.Buttons(true, true, 7), ShopLayout.buttons(7));
    }
}
