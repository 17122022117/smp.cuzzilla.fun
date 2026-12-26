package fun.cuzzilla.smp.polish.core;

import static fun.cuzzilla.smp.polish.core.FriendBook.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** docs/FRIENDS-BASES-PLAN.md § 1-2, rule by rule. */
class FriendBookTest {
    private static final UUID A = new UUID(1, 1), B = new UUID(2, 2), C = new UUID(3, 3);
    private static final long T = 1_000_000_000L;
    private final FriendBook book = new FriendBook();

    private void friends(UUID a, UUID b) {
        assertEquals(Result.ASKED, book.ask(a, b, T));
        assertEquals(Result.FRIENDS, book.accept(b, a, T));
    }

    @Test void aRequestNeedsTheOthersYes() {
        assertEquals(Result.ASKED, book.ask(A, B, T));
        assertFalse(book.areFriends(A, B));
        assertFalse(book.shielded(A, B, T), "a request alone protects nobody");
        assertEquals(Result.NONE, book.accept(A, B, T), "the asker can't say yes for them");
        assertEquals(Result.NONE, book.accept(C, A, T), "nor can a third");
        assertEquals(Result.FRIENDS, book.accept(B, A, T));
        assertTrue(book.areFriends(A, B) && book.areFriends(B, A));
        assertEquals(Set.of(B), book.friendsOf(A));
        assertEquals(Result.ALREADY, book.accept(B, A, T), "a second click");
        assertEquals(Result.ALREADY, book.ask(A, B, T));
        assertEquals(Map.of(), book.incoming(B, T));
    }

    @Test void bothAskingMakesFriendsAtOnce() {
        book.ask(A, B, T);
        assertEquals(Result.FRIENDS, book.ask(B, A, T));
        assertTrue(book.areFriends(A, B));
        assertTrue(book.requests().isEmpty());
    }

    @Test void aRequestWaitsSevenDaysExactly() {
        book.ask(A, B, T);
        assertEquals(Result.PENDING, book.ask(A, B, T + REQUEST_MS - 1));
        assertEquals(Set.of(A), book.incoming(B, T + REQUEST_MS - 1).keySet());
        assertEquals(Set.of(), book.incoming(B, T + REQUEST_MS).keySet());
        assertEquals(Result.NONE, book.accept(B, A, T + REQUEST_MS));
        assertEquals(Result.ASKED, book.ask(B, A, T + REQUEST_MS), "an expired request doesn't count as theirs");
        assertFalse(book.areFriends(A, B));
    }

    @Test void refusedMeans24HoursForThatAskerOnly() {
        book.ask(A, B, T);
        assertEquals(Result.DENIED, book.deny(B, A, T));
        assertEquals(Result.NONE, book.deny(B, A, T));
        assertEquals(Result.REFUSED, book.ask(A, B, T + REFUSED_MS - 1));
        assertEquals(1, book.refusedFor(A, B, T + REFUSED_MS - 1));
        assertEquals(Result.ASKED, book.ask(A, C, T), "others can still be asked");
        assertEquals(Result.ASKED, book.ask(B, A, T), "whoever refused may ask themselves");
        assertEquals(Result.FRIENDS, book.ask(A, B, T), "... and then the refusal is no obstacle");
        book.end(A, B, T);
        assertEquals(Result.ASKED, book.ask(A, B, T), "nor afterwards");
    }

    @Test void afterADayTheyMayAskAgain() {
        book.ask(A, B, T);
        book.deny(B, A, T);
        assertEquals(Result.ASKED, book.ask(A, B, T + REFUSED_MS));
    }

    @Test void acceptAgainstWithdrawInEitherOrder() {
        book.ask(A, B, T);
        assertEquals(Result.WITHDRAWN, book.withdraw(A, B, T));
        assertEquals(Result.NONE, book.accept(B, A, T));
        assertFalse(book.areFriends(A, B));
        book.ask(A, B, T);
        assertEquals(Result.FRIENDS, book.accept(B, A, T));
        assertEquals(Result.NONE, book.withdraw(A, B, T), "too late to withdraw: friends now");
        assertTrue(book.areFriends(A, B));
    }

    @Test void nobodyIsTheirOwnFriend() {
        assertEquals(Result.SELF, book.ask(A, A, T));
        book.putFriends(A, A);
        book.putRequest(new Ask(A, A), T);
        assertFalse(book.areFriends(A, A));
        assertTrue(book.requests().isEmpty());
        assertFalse(book.shielded(A, A, T), "your own TNT still hurts you");
        assertFalse(book.areFriends(null, A) || book.areFriends(A, null) || book.shielded(null, A, T));
    }

    @Test void openRequestsAreBounded() {
        for (int i = 0; i < MAX_OUT; i++) assertEquals(Result.ASKED, book.ask(A, new UUID(9, i), T));
        assertEquals(Result.FULL, book.ask(A, B, T));
        assertEquals(Result.ASKED, book.ask(B, A, T), "being asked is not limited by it");
        assertEquals(Result.FRIENDS, book.ask(A, B, T));
        book.withdraw(A, new UUID(9, 0), T);
        assertEquals(Result.ASKED, book.ask(A, C, T));
    }

    @Test void friendsOfFriendsGetNothing() {
        friends(A, B);
        friends(B, C);
        assertFalse(book.areFriends(A, C));
        assertFalse(book.shielded(A, C, T));
    }

    @Test void endingItBringsFriendlyFireBackTenSecondsLater() {
        friends(A, B);
        assertTrue(book.shielded(A, B, T) && book.shielded(B, A, T));
        assertEquals(Result.ENDED, book.end(A, B, T));
        assertEquals(Result.NONE, book.end(B, A, T), "both pressed it: the second finds nothing to end");
        assertFalse(book.areFriends(A, B));
        assertTrue(book.shielded(A, B, T + GRACE_MS - 1) && book.shielded(B, A, T + GRACE_MS - 1));
        assertFalse(book.shielded(A, B, T + GRACE_MS) || book.shielded(B, A, T + GRACE_MS));
    }

    @Test void friendlyFireIsOnOnlyWhileBothWantIt() {
        friends(A, B);
        friends(A, C);
        assertEquals(Set.of(), book.set(Switch.FIRE, A, true, T));
        assertTrue(book.shielded(A, B, T + GRACE_MS) && book.shielded(B, A, T + GRACE_MS), "one switch changes nothing");
        assertEquals(Set.of(A), book.set(Switch.FIRE, B, true, T));
        assertTrue(book.shielded(A, B, T + GRACE_MS - 1), "no hit in the second the other flips theirs");
        assertFalse(book.shielded(A, B, T + GRACE_MS));
        assertTrue(book.shielded(A, C, T + GRACE_MS), "the third friend didn't agree to anything");
        assertEquals(Set.of(B), book.set(Switch.FIRE, A, false, T + GRACE_MS));
        assertTrue(book.shielded(A, B, T + GRACE_MS), "either one ends it");
        assertEquals(Set.of(), book.set(Switch.FIRE, A, false, T), "no change, nobody to tell");
    }

    @Test void endingAFriendshipIsNoWayOutOfAFightBothAgreedTo() {
        friends(A, B);
        book.set(Switch.FIRE, A, true, T);
        book.set(Switch.FIRE, B, true, T);
        long later = T + GRACE_MS;
        book.end(A, B, later);
        assertFalse(book.shielded(A, B, later));
    }

    @Test void theSwitchesMeanNothingBetweenStrangers() {
        book.set(Switch.FIRE, A, true, T);
        assertFalse(book.shielded(A, B, T));
        book.set(Switch.HIDE, A, true, T);
        assertTrue(book.on(Switch.HIDE, A) && !book.on(Switch.HIDE, B) && !book.on(Switch.QUIET, A));
    }

    @Test void newsKeepsOnlyTheLastThingAndIsToldOnce() {
        book.tell(A, B, News.FRIENDS);
        book.tell(A, B, News.ENDED);
        assertEquals(Map.of(B, News.ENDED), book.takeNews(A));
        assertEquals(Map.of(), book.takeNews(A));
    }

    @Test void pruneDropsOnlyWhatRanOut() {
        friends(A, B);
        book.ask(A, C, T);
        book.ask(new UUID(7, 7), A, T + 5);
        book.deny(A, new UUID(7, 7), T + 5);
        book.end(A, B, T);
        book.prune(T + GRACE_MS);
        assertTrue(book.graces().isEmpty());
        assertEquals(1, book.requests().size());
        assertEquals(1, book.refusals().size());
        book.prune(T + REQUEST_MS);
        assertTrue(book.requests().isEmpty() && book.refusals().isEmpty());
    }
}
