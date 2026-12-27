package fun.cuzzilla.smp.polish;

import static org.junit.jupiter.api.Assertions.assertEquals;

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
        Map<UUID, Rec> all = new LinkedHashMap<>();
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
