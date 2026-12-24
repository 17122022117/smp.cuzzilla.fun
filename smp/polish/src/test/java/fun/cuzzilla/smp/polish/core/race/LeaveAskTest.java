package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.assertEquals;

import fun.cuzzilla.smp.polish.core.race.LeaveAsk.Answer;
import org.junit.jupiter.api.Test;

class LeaveAskTest {
    /** Our client: input edges, then the server's dismount attempt every tick while the key is down. */
    @Test void oneHeldPressOnlyAsksEvenOnALaggingServer() {
        LeaveAsk a = new LeaveAsk();
        a.input("p", true);
        assertEquals(Answer.ASK, a.attempt("p", 1000));
        for (long t = 1150; t <= 1900; t += 150) assertEquals(Answer.SAME_PRESS, a.attempt("p", t), "held at " + t);   // 150 ms ticks
        a.input("p", false);
    }

    @Test void aQuickDoubleTapLeaves() {
        LeaveAsk a = new LeaveAsk();
        a.input("p", true);
        assertEquals(Answer.ASK, a.attempt("p", 1000));
        assertEquals(Answer.SAME_PRESS, a.attempt("p", 1050));
        a.input("p", false);
        a.input("p", true);                                          // 100 ms later: a new press
        assertEquals(Answer.LEAVE, a.attempt("p", 1150));
    }

    @Test void aSecondPressTooLateAsksAgain() {
        LeaveAsk a = new LeaveAsk();
        a.input("p", true);
        assertEquals(Answer.ASK, a.attempt("p", 1000));
        a.input("p", false);
        a.input("p", true);
        assertEquals(Answer.ASK, a.attempt("p", 3200));
        a.input("p", false);
        a.input("p", true);
        assertEquals(Answer.LEAVE, a.attempt("p", 3700));
        assertEquals(Answer.ASK, a.attempt("q", 3700), "per player");
    }

    /** No input events (an exit message from the car protocol or the test bot): spaced attempts are presses. */
    @Test void withoutInputSpacedAttemptsArePresses() {
        LeaveAsk a = new LeaveAsk();
        assertEquals(Answer.ASK, a.attempt("p", 1000));
        assertEquals(Answer.SAME_PRESS, a.attempt("p", 1050));
        assertEquals(Answer.LEAVE, a.attempt("p", 1600));
    }
}
