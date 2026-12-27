package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class RaceVoteTest {
    @Test void mostVotesWinATieKeepsTheTrack() {
        RaceVote v = new RaceVote(List.of("a", "b", "c"), 100, 15);
        assertFalse(v.closed(101));
        assertFalse(v.vote("x", RaceVote.Choice.NEXT), "only the group votes");
        v.vote("a", RaceVote.Choice.NEXT);
        v.vote("b", RaceVote.Choice.SAME);
        assertEquals(RaceVote.Choice.SAME, v.result(), "a tie keeps the track");
        v.vote("b", RaceVote.Choice.NEXT);
        assertEquals(RaceVote.Choice.NEXT, v.result(), "a later vote replaces theirs");
        assertFalse(v.closed(101));
        v.vote("c", RaceVote.Choice.SAME);
        assertTrue(v.closed(101), "everyone voted");
        assertTrue(new RaceVote(List.of("a"), 0, 15).closed(15), "time's up");
        assertEquals(RaceVote.Choice.SAME, new RaceVote(List.of("a"), 0, 15).result(), "nobody voted");
        assertEquals(5, v.left(110), 1e-9);
    }

    @Test void nobodyWaitsForWhoeverLeft() {
        RaceVote v = new RaceVote(List.of("a", "b", "c"), 0, 25);
        v.vote("a", RaceVote.Choice.SAME);
        v.vote("b", RaceVote.Choice.NEXT);
        v.vote("c", RaceVote.Choice.NEXT);
        v.leave("c");
        assertEquals(RaceVote.Choice.SAME, v.result(), "their vote went with them");
        RaceVote w = new RaceVote(List.of("a", "b"), 0, 25);
        w.vote("a", RaceVote.Choice.SAME);
        assertFalse(w.closed(1));
        w.leave("b");
        assertTrue(w.closed(1));
        assertFalse(w.vote("b", RaceVote.Choice.SAME));
        w.leave("a");
        assertTrue(w.closed(1), "nobody left: over at once");
    }

    @Test void theNextTrackIsOpenAndHasRoomForEveryone() {
        List<RaceVote.Track> t = List.of(new RaceVote.Track("a", 8, true), new RaceVote.Track("sprint", 4, true),
                new RaceVote.Track("c", 8, true), new RaceVote.Track("busy", 8, false));
        assertEquals("sprint", RaceVote.track(t, "a", RaceVote.Choice.NEXT, 4));
        assertEquals("c", RaceVote.track(t, "a", RaceVote.Choice.NEXT, 5), "five don't fit on the sprint");
        assertEquals("a", RaceVote.track(t, "c", RaceVote.Choice.NEXT, 2), "past the busy one, round to the start");
        assertEquals("a", RaceVote.track(t, "a", RaceVote.Choice.SAME, 2));
        assertEquals("a", RaceVote.track(t.subList(0, 1), "a", RaceVote.Choice.NEXT, 2), "the only track");
        List<RaceVote.Track> full = List.of(new RaceVote.Track("a", 8, false), new RaceVote.Track("sprint", 4, true));
        assertEquals("a", RaceVote.track(full, "a", RaceVote.Choice.NEXT, 6), "nowhere else has room: here again");
    }
}
