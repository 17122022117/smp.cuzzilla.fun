package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.FontWidth;
import fun.cuzzilla.smp.polish.core.brawl.Drops;
import fun.cuzzilla.smp.polish.core.brawl.Fighter;
import fun.cuzzilla.smp.polish.core.brawl.Hits147;
import fun.cuzzilla.smp.polish.core.brawl.Kits;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What Brawl tells players about fighters and items is true, complete and fits. */
class BrawlTextsTest {
    private static final YamlConfiguration CONFIG = YamlConfiguration.loadConfiguration(
            new InputStreamReader(BrawlTextsTest.class.getResourceAsStream("/config.yml"), StandardCharsets.UTF_8));
    /** Blocks a jump effect clears, from 1.4.7's formula: II 2.5, IV 4.2, VI 6.1. */
    private static final Map<Integer, Integer> HEIGHT = Map.of(2, 2, 4, 4, 6, 6);

    private static List<String> about(Fighter f) {
        return CONFIG.getStringList("brawl.about." + f.id());
    }

    @Test
    void everyFighterHasThreeLinesThatFitBesideTheGame() {
        for (Fighter f : Fighter.values()) {
            assertEquals(3, about(f).size(), f.id());
            for (String l : about(f)) assertTrue(FontWidth.px(l) <= 165, f + ": too wide for a phone's sidebar: " + l + " (" + FontWidth.px(l) + " px)");
        }
    }

    @Test
    void theNumbersInThemAreTheKits() {
        for (Fighter f : Fighter.values()) {
            Kits.Kit k = Kits.of(f);
            assertEquals("jumps " + HEIGHT.get(k.jump()) + " blocks high", about(f).getLast(), f.id());
            String all = String.join(" ", about(f));
            int potions = k.hotbar().stream().filter(i -> i.material().startsWith("splash_")).mapToInt(Kits.Item::count).sum();
            assertEquals(potions > 0, all.contains(potions + " potions"), f + ": " + all);
            var m = java.util.regex.Pattern.compile("hits up to (\\d+)").matcher(all);
            if (m.find()) {
                Hits147.Weapon w = k.weapon(0);
                assertEquals(w.damage() + (int) (2.75 * w.sharpness()), Integer.parseInt(m.group(1)), f.id());
            }
        }
    }

    @Test
    void everyFallingItemSaysWhatItDoesTheFirstTime() {
        for (Drops d : Drops.values()) {
            String text = CONFIG.getString("messages.hint-brawl-" + d.kind());
            assertTrue(text != null && !text.isBlank(), "nothing about " + d);
        }
        assertTrue(CONFIG.getString("messages.hint-brawl-bomb").contains("you too"), "the bomb kills whoever throws it at their feet");
    }

    /** TAB's file is one for all servers: away from Brawl nothing may stand before a name. */
    @Test
    void nobodyHasATagWhereNoBrawlRuns() {
        assertEquals("", BrawlView.tag(java.util.UUID.randomUUID()));
    }
}
