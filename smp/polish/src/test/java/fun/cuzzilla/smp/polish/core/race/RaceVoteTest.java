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
}
