package fun.cuzzilla.smp.polish.core;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** The pure half of live activity: an item's look on the wire, which items changed hands, which menu is which. */
class LiveActivityTest {
    private static byte[] bytes(LiveLook l) throws IOException {
        var b = new ByteArrayOutputStream();
        l.write(new DataOutputStream(b));
        return b.toByteArray();
    }

    private static LiveLook again(LiveLook l) throws IOException {
        var in = new DataInputStream(new ByteArrayInputStream(bytes(l)));
        LiveLook r = LiveLook.read(in);
        assertEquals(-1, in.read(), "nothing left over");
        return r;
    }

    @Test void aLookComesBackAsItWent() throws IOException {
        for (LiveLook l : List.of(LiveLook.EMPTY, new LiveLook("dirt", 64, "", false, -1, -1),
                new LiveLook("diamond_sword", 1, "", true, 0, -1), new LiveLook("leather_boots", 1, "", false, 254, 0x123456),
                new LiveLook("paper", 3, "smp:gun/ak47", true, 7, 0)))
            assertEquals(l, again(l));
        assertArrayEquals(new byte[]{0, 0}, bytes(LiveLook.EMPTY), "an empty slot is two bytes");
        assertTrue(LiveLook.EMPTY.empty());
        assertFalse(new LiveLook("dirt", 1, "", false, -1, -1).empty());
    }

    @Test void oddNumbersAreClampedNotWrapped() throws IOException {
        LiveLook l = again(new LiveLook("dirt", 999, "", false, 4000, 0xFF123456));
        assertEquals(127, l.count());
        assertEquals(254, l.wear());
        assertEquals(-1, l.colour(), "a negative colour is none");
        assertEquals(1, new LiveLook("dirt", 9, "", false, -1, -1).times(-4).count());
        assertEquals(127, new LiveLook("dirt", 9, "", false, -1, -1).times(500).count());
    }

    @Test void theKindIgnoresAmountAndWearOnly() {
        LiveLook a = new LiveLook("bow", 1, "", false, 3, -1);
        assertEquals(a.kind(), new LiveLook("bow", 5, "", false, 90, -1).kind());
        assertNotEquals(a.kind(), new LiveLook("bow", 1, "", true, 3, -1).kind());
        assertNotEquals(a.kind(), new LiveLook("bow", 1, "smp:x", false, 3, -1).kind());
        assertNotEquals(a.kind(), new LiveLook("bow", 1, "", false, 3, 5).kind());
    }

    @Test void openingAChestIsNoMove() {
        assertEquals(List.of(), new ItemFlow().step(Map.of("dirt", 64), Map.of("stone", 3), null));
    }

    @Test void aShiftClickIsOneMoveEitherWay() {
        var f = new ItemFlow();
        f.step(Map.of("dirt", 64), Map.of(), null);
        assertEquals(List.of(new ItemFlow.Move("dirt", 64, true)), f.step(Map.of(), Map.of("dirt", 64), null));
        assertEquals(List.of(), f.step(Map.of(), Map.of("dirt", 64), null), "once");
        assertEquals(List.of(new ItemFlow.Move("dirt", 10, false)), f.step(Map.of("dirt", 10), Map.of("dirt", 54), null));
    }

    @Test void carriedOnTheCursorItIsAMoveWhenItLands() {
        var f = new ItemFlow();
        f.step(Map.of("dirt", 64), Map.of(), null);
        assertEquals(List.of(), f.step(Map.of(), Map.of(), "dirt"));
        assertEquals(List.of(), f.step(Map.of(), Map.of(), "dirt"));
        assertEquals(List.of(new ItemFlow.Move("dirt", 64, true)), f.step(Map.of(), Map.of("dirt", 64), null));
    }

    @Test void shuffledInsideTheChestOrThrownAwayItIsNone() {
        var f = new ItemFlow();
        f.step(Map.of("dirt", 64), Map.of(), null);
        f.step(Map.of(), Map.of(), "dirt");
        assertEquals(List.of(), f.step(Map.of("dirt", 64), Map.of(), null), "put back");
        f.step(Map.of(), Map.of(), "dirt");
        assertEquals(List.of(), f.step(Map.of(), Map.of(), null), "dropped on the ground");
        assertEquals(List.of(), f.step(Map.of(), Map.of("dirt", 64), null), "picked up later: not out of the chest");
    }

    @Test void hoppersAndOtherPlayersAreNotThisPlayersMoves() {
        var f = new ItemFlow();
        f.step(Map.of("dirt", 64), Map.of("dirt", 5), null);
        assertEquals(List.of(), f.step(Map.of("dirt", 60), Map.of("dirt", 5), null));
        assertEquals(List.of(), f.step(Map.of("dirt", 60), Map.of("dirt", 9), null), "the same four arriving otherwise are not this move");
    }

    @Test void everyMenuHasANumberAndOnlyKnownOnesHaveSlots() {
        assertEquals(LiveMenus.MOUNT, LiveMenus.of("CHEST", true));
        assertEquals(LiveMenus.GENERIC, LiveMenus.of("SOMETHING_NEW", false));
        String[] types = {"CRAFTING", "CHEST", "DISPENSER", "WORKBENCH", "FURNACE", "BLAST_FURNACE", "SMOKER", "BREWING", "ANVIL", "ENCHANTING",
                "GRINDSTONE", "SMITHING", "STONECUTTER", "LOOM", "CARTOGRAPHY", "HOPPER", "SHULKER_BOX", "MERCHANT", "BEACON", "CRAFTER"};
        for (int i = 0; i < types.length; i++) assertEquals(i + 1, LiveMenus.of(types[i], false), types[i]);
        assertEquals(LiveMenus.CHEST, LiveMenus.of("BARREL", false));
        assertEquals(LiveMenus.CHEST, LiveMenus.of("ENDER_CHEST", false));
        assertEquals(0, LiveMenus.slots(LiveMenus.NONE, 27));
        assertEquals(0, LiveMenus.slots(LiveMenus.GENERIC, 27));
        assertEquals(46, LiveMenus.slots(LiveMenus.INVENTORY, 5));
        assertEquals(63, LiveMenus.slots(LiveMenus.CHEST, 27));
        assertEquals(90, LiveMenus.slots(LiveMenus.CHEST, 5000));
    }

    @Test void aCursorFarOffAnyScreenIsRefused() {
        assertTrue(LiveMenus.plausible(0, 0));
        assertTrue(LiveMenus.plausible(-512, 512));
        assertFalse(LiveMenus.plausible(513, 0));
        assertFalse(LiveMenus.plausible(0, -513));
        assertFalse(LiveMenus.plausible(Short.MIN_VALUE, Short.MAX_VALUE));
    }
}
