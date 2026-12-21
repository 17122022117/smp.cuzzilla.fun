package fun.cuzzilla.smp.polish;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonParser;
import fun.cuzzilla.smp.polish.core.LoaderRules.Loader;
import java.io.File;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** What the features keep across restarts survives a save + load through a real file (review TEST-7 / REV-018). */
class PersistenceTest {
    private final Logger log = Logger.getLogger("test");

    private SafeYaml.Loaded roundTrip(org.bukkit.configuration.file.YamlConfiguration y, File dir) throws Exception {
        File f = new File(dir, "x.yml");
        SafeYaml.save(y, f);
        SafeYaml.Loaded l = SafeYaml.load(f, log);
        assertFalse(l.broken(), l.note());
        return l;
    }

    @Test void elevatorsKeepTheirPlacersEvenInWorldsWithDots(@TempDir File dir) throws Exception {
        Set<String> els = new LinkedHashSet<>(List.of("world:1:64:2", "my.world:1:70:2", "world:9:9:9"));
        Map<String, String> owners = new HashMap<>(Map.of("world:1:64:2", "a", "my.world:1:70:2", "b", "gone:0:0:0", "c"));
        Set<String> back = new LinkedHashSet<>();
        Map<String, String> ownersBack = new HashMap<>();
        Elevators.fromYaml(roundTrip(Elevators.toYaml(els, owners), dir).yaml(), back, ownersBack);
        assertEquals(els, back);
        assertEquals(Map.of("world:1:64:2", "a", "my.world:1:70:2", "b"), ownersBack, "placers kept; none for removed ones");
    }

    @Test void chunkLoadersAndLastSeenRoundTrip(@TempDir File dir) throws Exception {
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        Loader l1 = new Loader(a, "alex", "world", 1, 64, 2, 1000L), l2 = new Loader(b, "bo", "world_nether", -5, 30, 7, 2000L);
        Map<UUID, Long> seen = Map.of(a, 111L, b, 222L, UUID.randomUUID(), 333L);
        Map<String, Loader> back = new LinkedHashMap<>();
        Map<UUID, Long> seenBack = new HashMap<>();
        ChunkLoaders.fromYaml(roundTrip(ChunkLoaders.toYaml(List.of(l1, l2), seen), dir).yaml(), back, seenBack, log);
        assertEquals(Set.of(l1, l2), Set.copyOf(back.values()));
        assertEquals(Map.of(a, 111L, b, 222L), seenBack, "only owners that still have loaders");
    }

    @Test void aBadChunkLoaderEntryIsDroppedNotTheFile() {
        var y = new org.bukkit.configuration.file.YamlConfiguration();
        y.set("loaders.l0.owner", "not-a-uuid");
        UUID ok = UUID.randomUUID();
        y.set("loaders.l1.owner", ok.toString());
        y.set("loaders.l1.world", "world");
        Map<String, Loader> back = new LinkedHashMap<>();
        ChunkLoaders.fromYaml(y, back, new HashMap<>(), log);
        assertEquals(1, back.size());
        assertEquals(ok, back.values().iterator().next().owner());
    }

    @Test void mailboxesUnseenMailAndUnreadableMailRoundTrip(@TempDir File dir) throws Exception {
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        var box = new fun.cuzzilla.smp.polish.core.MailRules.Box(a, "alex", "world.v2", 3, 64, -9, 3);
        var d = new fun.cuzzilla.smp.polish.core.MailRules.Delivery("bo", 5, true, 1234L);
        Map<String, List<String>> bad = Map.of(b.toString(), List.of("not base64 !!", ""));
        var y = roundTrip(Mailboxes.toYaml(List.of(box), new HashMap<>(), Map.of(a, List.of(d), b, List.of()), bad), dir).yaml();
        Map<String, fun.cuzzilla.smp.polish.core.MailRules.Box> boxes = new LinkedHashMap<>();
        Map<UUID, org.bukkit.inventory.ItemStack[]> stored = new HashMap<>();
        Map<UUID, List<fun.cuzzilla.smp.polish.core.MailRules.Delivery>> unseen = new HashMap<>();
        Map<String, List<String>> unreadable = new HashMap<>();
        Mailboxes.fromYaml(y, boxes, stored, unseen, unreadable, log);
        assertEquals(List.of(box), List.copyOf(boxes.values()));
        assertEquals(List.of(d), unseen.get(a));
        assertFalse(unseen.containsKey(b), "an empty unseen list isn't written");
        assertEquals(bad.get(b.toString()), unreadable.get(b.toString()), "unreadable mail is kept as it was, never dropped");
        assertTrue(stored.isEmpty());
    }

    @Test void finaleKeepsOnlyTheSeasonsOneTimeSteps(@TempDir File dir) throws Exception {
        var y = roundTrip(Finale.toYaml(Set.of("fading", "gather", "preview:someone")), dir).yaml();
        assertEquals(List.of("fading", "gather"), y.getStringList("done"));
    }

    @Test void dropAndAnnouncePayloadsAreWhatTheBotParses() {
        var d = JsonParser.parseString(DiscordRelay.dropPayload("claimed", 812, -1204, 10, "bob")).getAsJsonObject();
        assertEquals("drop", d.get("type").getAsString());
        assertEquals("claimed", d.get("event").getAsString());
        assertEquals(812, d.get("x").getAsInt());
        assertEquals(-1204, d.get("z").getAsInt());
        assertEquals(10, d.get("unlock").getAsInt());
        assertEquals("bob", d.get("player").getAsString());
        assertFalse(JsonParser.parseString(DiscordRelay.dropPayload("gone", 1, 2, 0, null)).getAsJsonObject().has("player"),
                "no claimer: no player key (the bot then says nobody got to it)");
        var a = JsonParser.parseString(DiscordRelay.announcePayload("the signal is fading")).getAsJsonObject();
        assertEquals("announce", a.get("type").getAsString());
        assertEquals("the signal is fading", a.get("text").getAsString());
        assertFalse(a.has("everyone"), "smp-polish never asks for a ping");
    }
}
