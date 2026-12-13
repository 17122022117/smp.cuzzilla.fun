package fun.cuzzilla.smp.polish;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class CombatTagTest {
    @Test void theItemTypeIsPartOfTheTag() {
        // smithing copies the whole component patch (our tag included): a netherite result must not match the diamond tag
        assertNotEquals(Combat.tagValue("h", "diamond_sword", true), Combat.tagValue("h", "netherite_sword", true));
        assertNotEquals(Combat.tagValue("h", "diamond_axe", false), Combat.tagValue("h", "netherite_axe", false));
        assertNotEquals(Combat.tagValue("h", "iron_sword", false), Combat.tagValue("h", "iron_sword", true), "block flag");
        assertNotEquals(Combat.tagValue("a", "iron_sword", false), Combat.tagValue("b", "iron_sword", false), "config hash");
        assertEquals(Combat.tagValue("h", "iron_sword", true), Combat.tagValue("h", "iron_sword", true));
    }
}
