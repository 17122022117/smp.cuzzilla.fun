package fun.cuzzilla.smp.polish;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fun.cuzzilla.smp.polish.core.Alarm;
import fun.cuzzilla.smp.polish.core.Turrets;
import fun.cuzzilla.smp.polish.core.BaseBook;
import fun.cuzzilla.smp.polish.core.BaseBook.Base;
import fun.cuzzilla.smp.polish.core.BaseBook.Journal;
import fun.cuzzilla.smp.polish.core.BaseBook.Kind;
import fun.cuzzilla.smp.polish.core.BaseBook.Owed;
import fun.cuzzilla.smp.polish.core.BaseBook.Rec;
import fun.cuzzilla.smp.polish.core.BaseShield;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

/** bases.yml: what goes in comes out, the open change and what is owed included (recovery decides from it). */
class BasesFileTest {
    @Test
    void everythingComesBackAsItWas() throws Exception {
        Rec before = new Rec("somebody", new Base("world", -4000, -60, 12, 0, 77), List.of(), 0, List.of("base-news-raid"), null);
        Rec open = new Rec("somebody", new Base("world", -4000, -60, 12, 1, 77),
                List.of(new Owed("a", Kind.MAILBOX, 0, "world:1:2:3", false), new Owed("b", Kind.BASE, 2, null, true)), 0,
                List.of("base-news-raid"), new Journal(9, before, "upgrade"));
        Rec waiting = new Rec("else", null, List.of(), 1_800_000_000_123L, List.of("base-news-fell"), null);
        Alarm alarm = Alarm.NONE.at("world_nether", -4010, 70, 20).withDm(Alarm.Dm.AWAY).withFriend(new UUID(5, 6), true).withFriend(new UUID(7, 8), true)
                .miss(3, 1_800_000_000_456L).withClosed(true);
        Turrets guns = Turrets.NONE.withStrangers(true).plus(new Turrets.One("world_nether", -4001, 71, 9, 256)).plus(new Turrets.One("world_nether", -4002, 71, 9, 0));
        Rec watched = before.withAlarm(alarm.withOn(false)).withTurrets(guns), moved = new Rec("moved", null, List.of(new Owed("c", Kind.ALARM, 0, null, true)), 0, List.of(), null)
                .withAlarm(alarm.down()).withTurrets(guns.down().withOn(false)).plus(new Owed("t", Kind.TURRET, 77, null, true)).plus(new Owed("r", Kind.ROUNDS, 90, null, true));
        Map<UUID, Rec> all = new LinkedHashMap<>();
        all.put(new UUID(9, 1), watched);
        all.put(new UUID(9, 2), moved);
        all.put(new UUID(9, 3), new Rec("open", null, List.of(), 0, List.of(), new Journal(3, watched, "down")));
        all.put(new UUID(1, 2), open);
        all.put(new UUID(3, 4), waiting);
        YamlConfiguration y = new YamlConfiguration();
        y.loadFromString(Bases.toYaml(all, Set.of("world:5:6:7")).saveToString());
        Map<UUID, Rec> back = new LinkedHashMap<>();
        Set<String> gone = new LinkedHashSet<>();
        Bases.fromYaml(y, back, gone);
        assertEquals(all, back);
        assertEquals(Set.of("world:5:6:7"), gone);
    }

    // ------------------------------------------------------------------ a file from a newer version (its jar was rolled back to this one)
    private static final UUID U = new UUID(1, 2);
    private static final String NEWER = """
            players:
              00000000-0000-0001-0000-000000000002:
                name: somebody
                base: {world: world, x: 1, y: 2, z: 3, level: 0, since: 77, roof: glass}
                owed:
                - {id: a, kind: FROM_LATER, level: 64, box: '', ready: true}
                - {id: b, kind: ALARM, level: 0, box: '', ready: true}
                - {id: c, kind: BASE, level: 1, box: '', ready: true, paint: red}
                shield: {jam-until: 5, jam-from: 6, free: true, rest-until: 0, wall: 3}
                alarm: {world: world, x: 4, y: 5, z: 6, 'on': true, dm: ALWAYS, siren: {loud: 2}}
                later-things:
                  'on': true
                  all:
                  - {world: world, x: 7, y: 8, z: 9, rounds: 12}
                  - {world: world, x: 10, y: 8, z: 9, rounds: 0}
            gone: []
            """;

    private static YamlConfiguration yaml(String s) throws Exception {
        YamlConfiguration y = new YamlConfiguration();
        y.loadFromString(s);
        return y;
    }

    private static Map<UUID, Rec> read(YamlConfiguration y) {
        Map<UUID, Rec> m = new LinkedHashMap<>();
        Bases.fromYaml(y, m, new LinkedHashSet<>());
        return m;
    }

    /** Everything in a file, whatever the order of its keys. */
    private static Object plain(Object o) {
        if (o instanceof ConfigurationSection c) return plain(c.getValues(false));
        if (o instanceof Map<?, ?> m) {
            Map<String, Object> t = new TreeMap<>();
            m.forEach((k, v) -> t.put(String.valueOf(k), plain(v)));
            return t;
        }
        return o instanceof List<?> l ? l.stream().map(BasesFileTest::plain).toList() : o;
    }

    private static Map<?, ?> player(Map<UUID, Rec> all) throws Exception {
        return (Map<?, ?>) plain(yaml(Bases.toYaml(all, List.of()).saveToString()).getConfigurationSection("players." + U));
    }

    private static List<String> ids(Map<?, ?> player) {
        return player.get("owed") instanceof List<?> l ? l.stream().map(o -> String.valueOf(((Map<?, ?>) o).get("id"))).sorted().toList() : List.of();
    }

    @Test
    void whatANewerVersionWroteStaysAsItIs() throws Exception {
        Map<UUID, Rec> recs = read(yaml(NEWER));
        Rec r = recs.get(U);
        assertEquals(List.of("b"), r.owed().stream().map(Owed::id).toList(), "only what this version can hand out whole is owed here");
        assertEquals(77, r.base().since());
        Map<?, ?> was = (Map<?, ?>) plain(yaml(NEWER).getConfigurationSection("players." + U)), now = player(recs);
        assertEquals(List.of("a", "b", "c"), ids(now));
        assertEquals(Set.copyOf((List<?>) was.get("owed")), Set.copyOf((List<?>) now.get("owed")));
        for (Object k : was.keySet()) if (!k.equals("owed")) assertEquals(was.get(k), now.get(k), k.toString());
        assertEquals(was.keySet(), now.keySet());
    }

    @Test
    void itStaysThroughEveryChangeOfTheRecord() throws Exception {
        Map<UUID, Rec> disk = new LinkedHashMap<>();
        BaseBook book = new BaseBook(all -> { disk.clear(); disk.putAll(all); }, s -> { throw new AssertionError(s); });
        book.load(read(yaml(NEWER)), u -> 0);
        Object things = player(book.all()).get("later-things");
        assertTrue(book.change(U, r -> r.withName("x").minus("b").plus(new Owed("d", Kind.CHARGE, 0, null, true)).withNoBaseUntil(5).tell("n")
                .withShield(BaseShield.NONE).withAlarm(Alarm.NONE).withBase(r.base().withLevel(2))));
        Map<?, ?> now = player(disk);
        assertEquals(List.of("a", "c", "d"), ids(now));
        assertEquals(things, now.get("later-things"));
        assertEquals("glass", ((Map<?, ?>) now.get("base")).get("roof"), "the same base, only bigger");
        assertEquals(Map.of("wall", 3), now.get("shield"));
        // the base falls, everything this version owed is handed over: the rest still waits for its own version
        assertTrue(book.change(U, r -> r.withBase(null).withOwed(List.of()).withNoBaseUntil(0).withNews(List.of())));
        now = player(disk);
        assertEquals(List.of("a", "c"), ids(now));
        assertEquals(things, now.get("later-things"));
        assertFalse(now.containsKey("base"), "(half a base would make the file unreadable)");
        // and a new base has nothing of the old one
        assertTrue(book.change(U, r -> r.withBase(new Base("world", 1, 2, 3, 0, 99))));
        assertFalse(((Map<?, ?>) player(disk).get("base")).containsKey("roof"));
        assertEquals(disk, read(yaml(Bases.toYaml(disk, List.of()).saveToString())), "read once more: the same");
    }

    /** The newer version died in the middle of a change with items; the player's own file decides which record it is. */
    @Test
    void anOpenChangeOfANewerVersionIsSettledWithEverythingInIt() throws Exception {
        String open = """
            players:
              00000000-0000-0001-0000-000000000002:
                name: somebody
                later-things: {'on': true, all: [{world: world, x: 7, y: 8, z: 9, rounds: 12}]}
                journal:
                  pseq: 4
                  op: turret-place
                  before:
                    name: somebody
                    owed:
                    - {id: a, kind: FROM_LATER, level: 12, box: '', ready: true}
            """;
        for (long saved : new long[]{4, 3}) {
            BaseBook book = new BaseBook(all -> {}, s -> { throw new AssertionError(s); });
            book.load(read(yaml(open)), u -> saved);
            Map<?, ?> now = player(book.all());
            assertEquals(saved == 4, now.containsKey("later-things"));
            assertEquals(saved == 4 ? List.of() : List.of("a"), ids(now), "one of the two, never both, never none");
        }
    }

    @Test
    void aDamagedFileIsStillRefused() {
        for (String bad : new String[]{"{id: a, level: 1, box: '', ready: true}", "{id: a, kind: '', level: 1, box: '', ready: true}", "{id: a, kind: 7, level: 1, box: '', ready: true}",
                "{id: a, kind: '#!x', level: 1, box: '', ready: true}", "{kind: FROM_LATER, level: 1, box: '', ready: true}", "{id: a, kind: BASE, box: '', ready: true}"})
            assertThrows(RuntimeException.class, () -> read(yaml("players:\n  " + U + ":\n    owed:\n    - " + bad + "\n")), bad);
        assertThrows(RuntimeException.class, () -> read(yaml("players:\n  " + U + ":\n    base: {x: 1, y: 2, z: 3, roof: glass}\n")), "a base in no world");
        assertThrows(RuntimeException.class, () -> read(yaml("players:\n  nobody:\n    name: x\n")));
    }
}
