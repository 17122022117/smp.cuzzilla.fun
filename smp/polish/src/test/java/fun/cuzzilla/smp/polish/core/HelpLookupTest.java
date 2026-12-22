package fun.cuzzilla.smp.polish.core;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** "/help &lt;what a friend types&gt;" leads somewhere: the page, or the lines about that word; never a dead end for a real word. */
class HelpLookupTest {
    private static Map<String, List<String>> pages() {
        Map<String, List<String>> p = new LinkedHashMap<>();
        p.put("Guns", List.of("left-click fires, R reloads", "made at the Gunsmith's Bench: craft one",
                "ammo is crafted from copper + gunpowder + iron", "try every gun first in the fps deathmatch: pause menu"));
        p.put("Features", List.of("/help social: warps, vault, mailbox, radio", "/help guns: guns, attachments",
                "/help lucky: lucky blocks"));
        p.put("Social", List.of("/vault keeps 9 slots safe", "mailbox: craft one (recipe book)", "voice chat: hold V to talk",
                "radio: craft one; hold it + push-to-talk"));
        p.put("Lucky", List.of("craft: 4 gold blocks", "open: place it, then break it by hand"));
        return p;
    }

    private static HelpLookup.Hit find(String typed) {
        return HelpLookup.find(pages(), Map.of("chat", "Social", "pvp", "Guns"), "Features", typed);
    }

    @Test
    void aPageNameInAnyCaseIsThatPage() {
        assertEquals(new HelpLookup.Hit("Guns", List.of()), find("guns"));
        assertEquals(new HelpLookup.Hit("Guns", List.of()), find(" GUNS "));
        assertEquals(new HelpLookup.Hit("Features", List.of()), find("features"));
        assertEquals(new HelpLookup.Hit("Social", List.of()), find("/help social"));
    }

    @Test
    void aNearMissOfAPageNameIsThatPage() {
        assertEquals("Guns", find("gun").page());
        assertTrue(find("gun").wholePage());
        assertEquals("Lucky", find("luck").page());
        assertEquals("Lucky", find("lucky block").page());
        assertEquals("Lucky", find("lucky blocks").page());
        assertEquals("Features", find("feature").page());
    }

    @Test
    void anAliasNamesAPage() {
        assertEquals(new HelpLookup.Hit("Social", List.of()), find("chat"));
        assertEquals(new HelpLookup.Hit("Guns", List.of()), find("pvp"));
    }

    @Test
    void aWordFromAPageAnswersWithTheLinesAboutIt() {
        assertEquals(new HelpLookup.Hit("Social", List.of("mailbox: craft one (recipe book)")), find("mailbox"));
        assertEquals(new HelpLookup.Hit("Social", List.of("mailbox: craft one (recipe book)")), find("mail"));
        assertEquals(new HelpLookup.Hit("Social", List.of("mailbox: craft one (recipe book)")), find("mailboxes"));
        assertEquals(new HelpLookup.Hit("Social", List.of("radio: craft one; hold it + push-to-talk")), find("radio"));
        assertEquals(new HelpLookup.Hit("Social", List.of("radio: craft one; hold it + push-to-talk")), find("radios"));
        assertEquals(new HelpLookup.Hit("Social", List.of("voice chat: hold V to talk")), find("voice"));
        assertEquals("Guns", find("deathmatch").page());
        assertEquals(1, find("deathmatch").lines().size());
        assertEquals("Guns", find("fps").page());
        assertEquals("Guns", find("bench").page());
        assertEquals("Guns", find("gunsmith bench").page(), "a phrase falls back to its words");
    }

    @Test
    void aLineThatExplainsBeatsALineThatOnlyPointsSomewhere() {
        Map<String, List<String>> p = new LinkedHashMap<>();
        p.put("Guns", List.of("/help servers: try every gun first in the fps deathmatch"));
        p.put("Servers", List.of("pause menu, Server Links: the fps deathmatch (pick guns, then click Deploy)"));
        assertEquals("Servers", HelpLookup.find(p, Map.of(), "Features", "deathmatch").page());
        p.remove("Servers");
        assertEquals(new HelpLookup.Hit("Guns", List.of("/help servers: try every gun first in the fps deathmatch")),
                HelpLookup.find(p, Map.of(), "Features", "deathmatch"), "a pointer is still better than nothing");
    }

    @Test
    void theIndexPageIsNeverTheAnswerToAWord() {
        // "warps" is only on the features index here: no page explains it, so nothing (the caller points to the index)
        assertNull(find("warps"));
    }

    @Test
    void aWordAllOverAPageShowsTheWholePage() {
        Map<String, List<String>> p = new LinkedHashMap<>();
        p.put("Combat", List.of("hit a", "hit b", "hit c", "hit d"));
        HelpLookup.Hit h = HelpLookup.find(p, Map.of(), null, "hit");
        assertNotNull(h);
        assertTrue(h.wholePage());
    }

    @Test
    void nonsenseAndTinyWordsFindNothing() {
        assertNull(find("zzz"));
        assertNull(find("a"));
        assertNull(find("it"), "two letters would match half the lines");
        assertNull(find(""));
        assertNull(find(null));
        assertNull(find("/"));
    }
}
