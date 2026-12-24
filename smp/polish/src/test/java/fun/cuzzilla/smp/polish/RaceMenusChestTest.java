package fun.cuzzilla.smp.polish;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** The chest form of the racing menus (a seated player, race.menus.seated-dialogs off): buttons framed 7 to a row, the exit item in the last row. */
class RaceMenusChestTest {

    @Test
    void theChestFormFramesItsButtonsAndPutsTheExitBelow() {
        assertEquals(10, RaceMenus.chestSlot(0), "first button: second row, second column");
        assertEquals(11, RaceMenus.chestSlot(1), "restart and reset side by side, first");
        assertEquals(16, RaceMenus.chestSlot(6));
        assertEquals(19, RaceMenus.chestSlot(7), "7 to a row");
        assertEquals(3, RaceMenus.chestRows(1), "frame, buttons, exit");
        assertEquals(3, RaceMenus.chestRows(7));
        assertEquals(4, RaceMenus.chestRows(8));
        assertEquals(6, RaceMenus.chestRows(40), "never more than a double chest");
    }
}
