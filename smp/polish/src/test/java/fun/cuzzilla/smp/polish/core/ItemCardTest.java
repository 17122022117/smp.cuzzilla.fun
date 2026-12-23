package fun.cuzzilla.smp.polish.core;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ItemCardTest {
    @Test void aNormalItem() {
        var c = ItemCard.of("Diamond Sword", "rare", 1, List.of("Sharpness V", "Unbreaking III"), List.of(), "durability 1500 / 1561");
        assertEquals("Diamond Sword", c.name());
        assertEquals("rare", c.rarity());
        assertEquals(List.of("Sharpness V", "Unbreaking III", "durability 1500 / 1561"), c.lines());
        assertEquals(c, ItemCard.decode(ItemCard.encode(c)));
    }

    @Test void giantAndOddDataIsCapped() {
        String huge = "x".repeat(5000);
        List<String> lore = new ArrayList<>(Collections.nCopies(500, "line " + huge));
        List<String> ench = new ArrayList<>();
        for (int i = 0; i < 40; i++) ench.add("Ench " + i);
        var c = ItemCard.of("§cEvil\u0000\u202E name " + huge, "legendary", 5000, ench, lore, null);
        assertEquals(ItemCard.MAX_NAME, c.name().codePointCount(0, c.name().length()));
        assertTrue(c.name().startsWith("cEvil name"), c.name());
        assertEquals("common", c.rarity(), "an unknown rarity falls back");
        assertEquals("× 99", c.lines().get(0));
        assertEquals("and 32 more enchantments", c.lines().get(1 + ItemCard.MAX_ENCHANTS));
        assertEquals(1 + ItemCard.MAX_ENCHANTS + 1 + ItemCard.MAX_LORE, c.lines().size());
        for (String l : c.lines()) assertTrue(l.length() <= ItemCard.MAX_LINE, l);
        String code = ItemCard.encode(c);
        assertNotNull(code);
        assertTrue(code.length() <= ItemCard.MAX_CODE);
        assertEquals(c, ItemCard.decode(code));
    }

    @Test void blankNamesAndBadCodes() {
        assertEquals("item", ItemCard.of("  \u0007 ", "epic", 1, List.of(), List.of(), "").name());
        for (String bad : new String[] {null, "", "!!!", "a".repeat(ItemCard.MAX_CODE + 1),
                ItemCard.encode(new ItemCard.Card("x", "common", List.of())).replace("Y", "*")})
            assertNull(ItemCard.decode(bad), String.valueOf(bad));
        // forged codes: wrong rarity, empty name, too many lines
        var b64 = java.util.Base64.getUrlEncoder().withoutPadding();
        assertNull(ItemCard.decode(b64.encodeToString("mythic\u001fName".getBytes())));
        assertNull(ItemCard.decode(b64.encodeToString("rare\u001f   ".getBytes())));
        assertNull(ItemCard.decode(b64.encodeToString("rare".getBytes())));
        String many = "rare\u001fName" + "\u001fl".repeat(100);
        assertEquals(ItemCard.MAX_LINES, ItemCard.decode(b64.encodeToString(many.getBytes())).lines().size());
        assertNull(ItemCard.encode(new ItemCard.Card("n", "rare", Collections.nCopies(40, "y".repeat(64)))), "over the code cap");
        assertNull(ItemCard.decode("####"));
        assertNull(ItemCard.decode("a"), "not valid base64 length");
    }

    @Test void romanNumerals() {
        assertEquals("V", ItemCard.roman(5));
        assertEquals("X", ItemCard.roman(10));
        assertEquals("255", ItemCard.roman(255));
        assertEquals("0", ItemCard.roman(0));
    }
}
