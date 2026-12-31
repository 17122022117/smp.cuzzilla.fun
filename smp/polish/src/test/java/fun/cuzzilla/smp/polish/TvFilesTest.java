package fun.cuzzilla.smp.polish;

import static org.junit.jupiter.api.Assertions.*;

import fun.cuzzilla.smp.polish.core.TvBook.Journal;
import fun.cuzzilla.smp.polish.core.TvBook.Rec;
import fun.cuzzilla.smp.polish.core.TvBook.Tv;
import fun.cuzzilla.smp.polish.core.TvBook.Who;
import fun.cuzzilla.smp.polish.core.TvLink;
import fun.cuzzilla.smp.polish.core.TvPlay;
import fun.cuzzilla.smp.polish.core.TvSpot;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

/** tvs.yml and tvs-playing.yml: what goes in comes out, an open change included (recovery decides from it). */
class TvFilesTest {
    private static YamlConfiguration again(YamlConfiguration y) throws Exception {
        YamlConfiguration z = new YamlConfiguration();
        z.loadFromString(y.saveToString());
        return z;
    }

    @Test void everyTvComesBackAsItWas() throws Exception {
        Tv small = new Tv("a", TvSpot.at("world", -4000, -60, 12, TvSpot.Face.WEST, 3, 2), 0, Who.ME);
        Tv owed = new Tv("b", null, 4, Who.FRIENDS, false);
        Map<UUID, Rec> all = new LinkedHashMap<>();
        all.put(new UUID(1, 2), new Rec("somebody", List.of(small.with(small.spot().resized(16, 9), 4), owed), new Journal(9, List.of(small, owed), "upgrade")));
        all.put(new UUID(3, 4), new Rec("else", List.of(owed), null));
        assertEquals(all, Tvs.fromYaml(again(Tvs.toYaml(all))));
    }

    @Test void aFileFromBeforeTheVoteSwitchHasVotingOn() throws Exception {
        Tv t = new Tv("a", TvSpot.at("world", 1, 2, 3, TvSpot.Face.WEST, 3, 2), 0, Who.ME, false);
        String old = Tvs.toYaml(Map.of(new UUID(1, 2), new Rec("x", List.of(t), null))).saveToString();
        assertTrue(old.contains("voting: false"));
        YamlConfiguration y = new YamlConfiguration();
        y.loadFromString(old.replaceAll("(?m)^.*voting:.*\n", ""));
        assertTrue(Tvs.fromYaml(y).get(new UUID(1, 2)).tvs().get(0).voting());
    }

    @Test void whatPlaysComesBackAsItWas() throws Exception {
        TvPlay p = new TvPlay();
        UUID u = new UUID(5, 6);
        p.add(new TvLink.Source(TvLink.Kind.YOUTUBE, "aqz-KE-bpKQ", 30), "a: \"title\" # 1", "c", u, "ann", 5, 5, 1000);
        p.add(new TvLink.Source(TvLink.Kind.YOUTUBE, "eRsGyueVLvQ", 0), "2", "c", u, "ann", 5, 5, 1000);
        p.length(u, p.current().n(), 635_000);
        p.lock(true);
        TvPlay q = TvNet.fromYaml(again(TvNet.toYaml(Map.of("x", p, "empty", new TvPlay())))).get("x");
        assertEquals(p.current(), q.current());
        assertEquals(p.queue(), q.queue());
        assertEquals(p.clock(), q.clock());
        assertEquals(635_000, q.lengthMs());
        assertTrue(q.locked());
    }

    @Test void somebodyElsesTitleIsOnePlainLine() {
        assertEquals("a b c", TvNet.clean(" a\n\tb\u202e \u00a7c\u0007 ").replace("\u00a7", "!"));
        assertEquals(100, TvNet.clean("x".repeat(500)).length());
        assertEquals("1:02:03", TvNet.time(3_723_999));
        assertEquals("0:07", TvNet.time(7_000));
    }
}
