package fun.cuzzilla.smp.polish.core;

import fun.cuzzilla.smp.polish.core.TvLink.Kind;
import fun.cuzzilla.smp.polish.core.TvLink.Problem;
import fun.cuzzilla.smp.polish.core.TvLink.Source;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TvCoreTest {
    private static void ok(String link, Kind k, String id, int start) {
        assertEquals(new TvLink.Parsed(new Source(k, id, start), null), TvLink.parse(link), link);
    }

    private static void no(String link, Problem p) {
        assertEquals(new TvLink.Parsed(null, p), TvLink.parse(link), link);
    }

    @Test void everyWayPeoplePasteAVideo() {
        String id = "aqz-KE-bpKQ";
        ok("https://www.youtube.com/watch?v=" + id, Kind.YOUTUBE, id, 0);
        ok("  youtube.com/watch?app=desktop&v=" + id + "&list=PLx&t=1m30s ", Kind.YOUTUBE, id, 90);
        ok("https://youtu.be/" + id + "?si=abc&t=75", Kind.YOUTUBE, id, 75);
        ok("https://m.youtube.com/shorts/" + id, Kind.YOUTUBE, id, 0);
        ok("https://www.youtube.com/live/" + id + "?feature=share", Kind.YOUTUBE, id, 0);
        ok("HTTPS://WWW.YouTube.com/watch?v=" + id + "#x", Kind.YOUTUBE, id, 0);
    }

    @Test void nothingElseGetsThrough() {
        no("", Problem.EMPTY);
        no(null, Problem.EMPTY);
        no("never gonna give you up", Problem.NOT_A_LINK);
        no("aqz-KE-bpKQ", Problem.NOT_A_LINK);
        no("javascript:alert(1)//youtube.com/watch?v=aqz-KE-bpKQ", Problem.NOT_A_LINK);
        no("data:text/html,x", Problem.NOT_A_LINK);
        no("https://user@youtube.com/watch?v=aqz-KE-bpKQ", Problem.NOT_A_LINK);
        no("https://youtube.com:99/watch?v=aqz-KE-bpKQ", Problem.NOT_A_LINK);
        no("https://youtube.com.evil.example/watch?v=aqz-KE-bpKQ", Problem.OTHER_SITE);
        no("https://notyoutube.com/watch?v=aqz-KE-bpKQ", Problem.OTHER_SITE);
        no("https://evil.example/youtube.com/watch?v=aqz-KE-bpKQ", Problem.OTHER_SITE);
        no("https://www.twitch.tv/some_channel", Problem.OTHER_SITE);        // not yet: Twitch refuses our port (docs/TV-PLAN.md)
        no("https://youtube.com/@someone", Problem.NO_VIDEO);
        no("https://youtube.com/watch", Problem.NO_VIDEO);
        no("https://youtube.com/watch?v=aqz-KE-bpK", Problem.NO_VIDEO);
        no("https://youtube.com/watch?v=aqz-KE-bpKQ\"><script>", Problem.NO_VIDEO);
        no("https://youtu.be/aqz-KE-bpKQ%22", Problem.NO_VIDEO);
        no("https://youtu.be/" + "a".repeat(400), Problem.NOT_A_LINK);
        assertThrows(IllegalArgumentException.class, () -> new Source(Kind.YOUTUBE, "../../../etc", 0));
    }

    @Test void oddStartTimesAreTheBeginning() {
        assertEquals(3723, TvLink.seconds("1h2m3s"));
        assertEquals(90, TvLink.seconds("90s"));
        assertEquals(0, TvLink.seconds("-5"));
        assertEquals(0, TvLink.seconds("99h"));
        assertEquals(0, TvLink.seconds("999999999999999"));
        assertEquals(0, TvLink.seconds("abc"));
    }

    @Test void theClockRunsOnlyWhilePlaying() {
        TvClock c = TvClock.start(60_000, 1000);
        assertEquals(65_000, c.position(6000));
        TvClock p = c.pause(6000);
        assertEquals(65_000, p.position(99_000));
        assertSame(p, p.pause(99_000));
        assertEquals(66_000, p.play(100_000).position(101_000));
        assertEquals(10_000, c.seek(10_000, 6000).position(6000));
        assertEquals(60_000, c.position(0));                               // a clock that ran backwards never rewinds
        assertEquals(65_000, c.input(1).input(TvClock.VIDEO).position(6000));  // the console and back: the video went on
        assertFalse(TvClock.off(10_000, 11_500));
        assertTrue(TvClock.off(10_000, 11_501));
    }
}
