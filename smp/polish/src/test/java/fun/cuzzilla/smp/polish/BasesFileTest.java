package fun.cuzzilla.smp.polish;

import static org.junit.jupiter.api.Assertions.assertEquals;

import fun.cuzzilla.smp.polish.core.Alarm;
import fun.cuzzilla.smp.polish.core.Turrets;
import fun.cuzzilla.smp.polish.core.BaseBook.Base;
import fun.cuzzilla.smp.polish.core.BaseBook.Journal;
import fun.cuzzilla.smp.polish.core.BaseBook.Kind;
import fun.cuzzilla.smp.polish.core.BaseBook.Owed;
import fun.cuzzilla.smp.polish.core.BaseBook.Rec;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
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
}
