package fun.cuzzilla.smp.polish.core.brawl;

import fun.cuzzilla.smp.polish.core.brawl.Effect.Place;
import fun.cuzzilla.smp.polish.core.brawl.Match.Phase;
import fun.cuzzilla.smp.polish.core.brawl.Match.Rules;
import fun.cuzzilla.smp.polish.core.brawl.Match.Seat;
import fun.cuzzilla.smp.polish.core.brawl.Match.State;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;

import static org.junit.jupiter.api.Assertions.*;

/** The course of a round. The first block is everything the 1.4.7 original gets wrong (measured on it, see the lab's PLAN 1.6). */
class MatchTest {
    static final UUID A = new UUID(0, 1), B = new UUID(0, 2), C = new UUID(0, 3), D = new UUID(0, 4), E = new UUID(0, 5);
    final Match m = new Match(Rules.DEFAULT, new Random(7));
    final List<Effect> all = new ArrayList<>();
    final Map<UUID, Place> at = new HashMap<>();

    void run(int ticks) {
        for (int i = 0; i < ticks; i++) {
            m.tick();
            take();
        }
    }

    void take() {
        for (Effect e : m.drain()) {
            all.add(e);
            if (e instanceof Effect.Move v) at.put(v.who(), v.place());
        }
    }

    State state(UUID id) {
        return m.seat(id) == null ? null : m.seat(id).state();
    }

    long said(String key) {
        return all.stream().filter(e -> e instanceof Effect.Say s && s.key().equals(key)).count();
    }

    boolean said(String key, UUID who) {
        return all.stream().anyMatch(e -> e instanceof Effect.Say s && s.key().equals(key) && who.equals(s.who()));
    }

    boolean told(UUID to, String key) {
        return all.stream().anyMatch(e -> e instanceof Effect.Tell t && t.to().equals(to) && t.key().equals(key));
    }

    void ready(UUID id, int colour, Fighter f) {
        m.join(id);
        m.colour(id, colour);
        m.fighter(id, f);
        take();
        assertEquals(State.READY, state(id));
    }

    /** These players, colours 1.., all in the fight on arena 0. */
    void fight(UUID... ids) {
        for (int i = 0; i < ids.length; i++) ready(ids[i], i + 1, Fighter.values()[i]);
        m.arena(ids[0], 0);
        run(Rules.DEFAULT.gatherTicks() + Rules.DEFAULT.podiumTicks() + 60 + 2);
        assertEquals(Phase.FIGHT, m.phase());
        for (UUID id : ids) assertEquals(State.FIGHT, state(id));
    }

    /** Loses this many lives, coming back in between. */
    void lose(UUID id, int lives) {
        for (int i = 0; i < lives; i++) {
            for (int t = 0; t < 200 && state(id) == State.DOWN; t++) run(1);
            assertEquals(State.FIGHT, state(id));
            m.died(id);
            run(1);
        }
    }

    // ------------------------------------------------------------------ what breaks in the original

    @Test void lastTwoFallTogetherIsADrawAndEverybodyGetsBack() {
        fight(A, B);
        lose(A, 4);
        lose(B, 4);
        run(100);
        m.died(A);
        m.died(B);          // the same tick
        run(200);
        assertEquals(1, said("draw"));
        assertEquals(0, said("winner"));
        assertEquals(Phase.LOBBY, m.phase());
        assertEquals(Place.LOBBY, at.get(A));
        assertEquals(Place.LOBBY, at.get(B));
    }

    @Test void quittingInTheMiddleStillEndsTheRound() {
        fight(A, B, C);
        m.quit(A, false);
        run(1);
        lose(B, 5);
        run(Rules.DEFAULT.awayAloneTicks() + 100);
        assertTrue(said("winner", C), "the last one standing wins although somebody left");
        assertEquals(Phase.LOBBY, m.phase());
        assertNull(m.seat(A));
    }

    @Test void theOnlyOpponentQuitsAndDoesNotComeBack() {
        fight(A, B);
        m.quit(A, false);
        run(Rules.DEFAULT.awayAloneTicks() - 10);
        assertEquals(Phase.FIGHT, m.phase(), "there is time to come back");
        run(200);
        assertTrue(said("winner", B));
        assertEquals(Phase.LOBBY, m.phase());
    }

    @Test void everybodyQuitsAndTheNextOneFindsAWorkingLobby() {
        fight(A, B);
        m.quit(A, false);
        m.quit(B, false);
        run(5);
        assertEquals(Phase.LOBBY, m.phase());
        ready(C, 1, Fighter.BLAZE);
    }

    @Test void aLateJoinerCannotPullAnybodyOutOfTheFight() {
        fight(A, B);
        m.join(C);
        take();
        assertEquals(State.WATCH, state(C));
        assertEquals(Place.ABOVE, at.get(C));
        assertTrue(told(C, "late"));
        m.colour(C, 3);
        m.fighter(C, Fighter.WITHER);
        m.arena(C, 4);
        run(300);
        assertEquals(Phase.FIGHT, m.phase());
        assertEquals(0, m.arena());
        assertEquals(State.FIGHT, state(A));
        assertEquals(State.FIGHT, state(B));
        assertEquals(State.WATCH, state(C));
    }

    @Test void deathInTheFighterRoomLeavesAWayOn() {
        m.join(A);
        m.colour(A, 1);
        m.died(A);
        take();
        assertEquals(State.COLOUR, state(A));
        assertEquals(Place.FIGHTERS, at.get(A), "back where he can go on, not in front of his own closed door");
        m.fighter(A, Fighter.SPIDER);
        take();
        assertEquals(State.READY, state(A));
        assertEquals(Place.ARENAS, at.get(A));
    }

    @Test void twoOnOneColourPlate() {
        m.join(A);
        m.join(B);
        m.colour(A, 1);
        m.colour(B, 1);      // the same tick
        take();
        assertEquals(State.COLOUR, state(A));
        assertEquals(State.LOBBY, state(B));
        assertTrue(told(B, "taken"));
        assertEquals(Place.LOBBY, at.get(B), "not left standing in front of the closed door");
        m.colour(B, 2);
        assertEquals(State.COLOUR, state(B));
    }

    @Test void twoOnOneFighterPlateBothGetTheirGear() {
        m.join(A);
        m.join(B);
        m.colour(A, 1);
        m.colour(B, 2);
        m.fighter(A, Fighter.ENDERMAN);
        m.fighter(B, Fighter.ENDERMAN);
        take();
        for (UUID id : List.of(A, B)) {
            assertEquals(State.READY, state(id));
            assertEquals(1, all.stream().filter(e -> e instanceof Effect.Dress d && d.who().equals(id)).count());
        }
    }

    @Test void gearNeverRunsDry() {
        for (int round = 0; round < 200; round++) {
            all.clear();
            m.join(A);
            m.colour(A, 1);
            m.fighter(A, Fighter.CREEPER);
            take();
            assertEquals(1, all.stream().filter(e -> e instanceof Effect.Dress).count(), "round " + round);
            m.quit(A, false);
            take();
        }
    }

    @Test void aColourIsFreeAgainWhenItsOwnerLeaves() {
        m.join(A);
        m.join(B);
        m.colour(A, 1);
        m.quit(A, false);
        m.colour(B, 1);
        assertEquals(State.COLOUR, state(B));
        assertEquals(B, m.holder(1));
    }

    @Test void choosingTwiceIsOneFighterNotTwo() {
        m.join(A);
        m.colour(A, 1);
        m.fighter(A, Fighter.ZOMBIE);
        m.fighter(A, Fighter.SPIDER);
        take();
        assertEquals(Fighter.SPIDER, m.seat(A).fighter());
        assertTrue(all.stream().filter(e -> e instanceof Effect.Dress).count() >= 1, "Dress replaces everything (Effect)");
    }

    @Test void nobodyFightsWithoutGear() {
        ready(A, 1, Fighter.ZOMBIE);
        ready(B, 2, Fighter.ZOMBIE);
        m.join(C);
        m.colour(C, 3);                       // still choosing when the button is pressed
        m.arena(A, 1);
        run(Rules.DEFAULT.gatherOthersTicks() + 2);
        assertEquals(Phase.PODIUM, m.phase());
        assertEquals(State.PODIUM, state(C), "a colour says: I want to play");
        assertNotNull(m.seat(C).fighter());
        assertTrue(all.contains(new Effect.Dress(C, m.seat(C).fighter(), false)), "and is dressed");
        for (UUID id : List.of(A, B, C)) assertEquals(5, m.seat(id).lives());
    }

    /** Four beginners, one is quick: that one must not shut the others out of the mode's very first round. */
    @Test void theQuickestOneDoesNotShutTheOthersOut() {
        ready(A, 1, Fighter.ZOMBIE);
        for (UUID id : List.of(B, C, D)) m.join(id);
        m.colour(B, 2);
        m.colour(C, 3);
        m.arena(A, 0);
        run(29 * 20);
        assertEquals(Phase.GATHER, m.phase(), "half a minute to look at eight strangers");
        assertTrue(told(B, "random-soon") && told(C, "random-soon"));
        assertFalse(told(A, "random-soon") || told(D, "random-soon"));
        run(25);
        assertEquals(Phase.PODIUM, m.phase());
        for (UUID id : List.of(A, B, C)) assertEquals(State.PODIUM, state(id));
        assertNotEquals(m.seat(B).fighter(), m.seat(C).fighter(), "random, but no double while there are free ones");
        assertNotEquals(Fighter.ZOMBIE, m.seat(B).fighter());
        assertTrue(told(B, "random"));
        assertEquals(State.WATCH, state(D), "never said they want to play");
    }

    /** How many ticks from the button to the podium. */
    int waited(UUID who) {
        m.arena(who, 0);
        for (int t = 1; t < 2000; t++) {
            run(1);
            if (m.phase() == Phase.PODIUM) return t;
        }
        return -1;
    }

    @Test void theCountdownSaysHowLongAndForWhom() {
        ready(A, 1, Fighter.ZOMBIE);
        m.join(B);
        m.join(C);
        assertEquals(-1, m.startsIn());
        assertTrue(m.waitingFor().isEmpty());
        m.arena(A, 0);
        assertEquals(200, m.startsIn());
        assertEquals(List.of(B, C), m.waitingFor());
        m.colour(B, 2);
        run(20);
        assertEquals(580, m.startsIn(), 1);
        assertEquals(List.of(B), m.waitingFor(), "a colour without a fighter counts, the lobby only until its ten seconds are over");
        m.fighter(B, Fighter.SPIDER);
        run(200);
        assertEquals(-1, m.startsIn());
    }

    @Test void somebodyIdleInTheLobbyHoldsUpOneRoundOnly() {
        ready(A, 1, Fighter.ZOMBIE);
        ready(B, 2, Fighter.BLAZE);
        m.join(D);
        assertEquals(200, waited(A), 1, "ten seconds to step on a colour");
        for (int round = 0; round < 2; round++) {
            run(Rules.DEFAULT.podiumTicks() + 62);
            lose(B, 5);
            run(200);
            assertEquals(State.LOBBY, state(D));
            m.again(A);
            m.again(B);
            assertEquals(Rules.DEFAULT.gatherTicks(), waited(A), 1, "D stood there through a whole wait already");
        }
    }

    @Test void theIdleOneCountsAgainAfterSteppingOnAColour() {
        ready(A, 1, Fighter.ZOMBIE);
        ready(B, 2, Fighter.BLAZE);
        m.join(D);
        waited(A);
        run(Rules.DEFAULT.podiumTicks() + 62);
        lose(B, 5);
        run(200);
        m.again(A);
        m.again(B);
        m.colour(D, 3);
        m.back(D);                            // changed their mind: may still come, so the ten seconds count again
        assertEquals(200, waited(A), 1);
        assertEquals(State.WATCH, state(D));
    }

    @Test void aColourDuringTheShortWaitMakesItTheLongOne() {
        ready(A, 1, Fighter.ZOMBIE);
        m.join(B);
        m.join(C);
        m.arena(A, 0);
        run(190);
        m.colour(B, 2);
        all.clear();
        run(1);
        assertEquals(1, said("get-ready"), "the new time is said");
        run(300);
        assertEquals(Phase.GATHER, m.phase());
        m.fighter(B, Fighter.SPIDER);
        run(Rules.DEFAULT.gatherTicks() + 1);
        assertEquals(Phase.PODIUM, m.phase(), "C had the ten seconds long ago");
    }

    @Test void theWaitEndsAsSoonAsEverybodyIsReady() {
        ready(A, 1, Fighter.ZOMBIE);
        m.join(B);
        m.arena(A, 0);
        run(60);
        m.colour(B, 2);
        m.fighter(B, Fighter.BLAZE);
        run(Rules.DEFAULT.gatherTicks() + 1);
        assertEquals(Phase.PODIUM, m.phase());
        assertEquals(Fighter.BLAZE, m.seat(B).fighter());
        assertFalse(told(B, "random"));
    }

    // ------------------------------------------------------------------ the course of a round

    @Test void timesOfTheOriginal() {
        ready(A, 1, Fighter.ZOMBIE);
        ready(B, 2, Fighter.ZOMBIE);
        m.arena(A, 2);
        run(Rules.DEFAULT.gatherTicks());
        assertEquals(Phase.PODIUM, m.phase());
        all.clear();
        run(150);
        assertEquals(1, said("start-in"), "7.5 s on the podium, then 3");
        run(40);
        assertEquals(3, said("start-in"));
        assertEquals(0, said("fight"));
        run(20);
        assertEquals(1, said("fight"));
        assertEquals(Phase.FIGHT, m.phase());
        assertTrue(all.contains(new Effect.Move(A, Place.SPAWN, 0)) && all.contains(new Effect.Move(B, Place.SPAWN, 1)),
                "the first spot is your colour's");
        assertTrue(all.contains(new Effect.Lamps(1, 5)) || all.contains(new Effect.Live(2, true)));
    }

    @Test void aLifeThenBackProtectedOnAnySpot() {
        fight(A, B);
        Set<Integer> spots = new HashSet<>();
        for (int i = 0; i < 4; i++) {
            all.clear();
            m.died(A);
            m.died(A);        // the floor is checked every tick: one fall is one life
            take();
            assertEquals(State.DOWN, state(A));
            assertEquals(4 - i, m.seat(A).lives());
            assertTrue(all.contains(new Effect.Lamps(1, 4 - i)));
            run(79);
            assertEquals(State.DOWN, state(A));
            run(1);
            assertEquals(State.FIGHT, state(A));
            assertTrue(all.contains(new Effect.Protect(A, 120)));
            assertTrue(all.contains(new Effect.Dress(A, Fighter.SKELETON, true)));
            for (Effect e : all) if (e instanceof Effect.Move v && v.place() == Place.SPAWN) spots.add(v.spot());
        }
        assertTrue(spots.size() > 1, "not always the same spot: " + spots);
        m.died(A);
        run(1);
        assertTrue(said("out", A));
        assertEquals(State.OUT, state(A));
        assertEquals(Place.ABOVE, at.get(A));
        assertEquals(0, said("winner"));
        run(48);
        assertTrue(said("winner", B), "2.4 s later");
        run(10);
        assertEquals(Place.LOBBY, at.get(A));
        assertEquals(Place.LOBBY, at.get(B));
        assertEquals(Phase.LOBBY, m.phase());
    }

    @Test void theWinnerCannotLoseAnymore() {
        fight(A, B);
        lose(A, 5);
        lose1AfterTheEnd(B);
        run(200);
        assertTrue(said("winner", B));
        assertEquals(0, said("draw"));
        assertFalse(said("out", B));
    }

    private void lose1AfterTheEnd(UUID id) {
        run(5);
        m.died(id);
        take();
        assertEquals(5, m.seat(id).lives());
    }

    @Test void everyArenaByRandomAndRepeatsAllowed() {
        Set<Integer> seen = new HashSet<>();
        boolean twice = false;
        int last = -1;
        for (int i = 0; i < 60; i++) {
            Match x = new Match(Rules.DEFAULT, new Random(i));
            x.join(A);
            x.colour(A, 1);
            x.fighter(A, Fighter.BLAZE);
            x.arena(A, -1);
            seen.add(x.arena());
            twice |= x.arena() == last;
            last = x.arena();
        }
        assertEquals(Set.of(0, 1, 2, 3, 4, 5), seen);
        assertTrue(twice);
    }

    @Test void theButtonWaitsForWhoeverIsStillChoosing() {
        ready(A, 1, Fighter.ZOMBIE);
        m.join(B);
        m.arena(A, 3);
        run(100);
        assertEquals(Phase.GATHER, m.phase());
        m.colour(B, 4);
        m.fighter(B, Fighter.WITHER);
        run(Rules.DEFAULT.gatherTicks() + 1);
        assertEquals(Phase.PODIUM, m.phase(), "everybody is ready: no more waiting");
        assertEquals(State.PODIUM, state(B));
    }

    @Test void theOneWhoPressedLeavesDuringTheWait() {
        ready(A, 1, Fighter.ZOMBIE);
        m.join(B);
        m.arena(A, 3);
        m.quit(A, false);
        run(5);
        assertEquals(Phase.LOBBY, m.phase());
        ready(C, 1, Fighter.ZOMBIE);
        m.arena(C, 1);
        assertEquals(Phase.GATHER, m.phase());
    }

    // ------------------------------------------------------------------ coming and going

    @Test void backWithinAMinuteWithTheSameLives() {
        fight(A, B, C);
        lose(A, 2);
        run(100);
        m.quit(A, false);
        assertEquals(State.AWAY, state(A));
        run(600);
        m.join(A);
        take();
        assertEquals(3, m.seat(A).lives());
        assertEquals(State.DOWN, state(A), "put on a spot like after a fall");
        run(81);
        assertEquals(State.FIGHT, state(A));
        assertEquals(1, m.seat(A).colour());
    }

    @Test void theLineSaysHowLongThePlaceIsReallyKept() {
        fight(A, B, C);
        m.quit(A, false);
        m.quit(B, false);
        take();
        assertTrue(all.contains(new Effect.Say("away", A, 60)));
        assertTrue(all.contains(new Effect.Say("away", B, 20)), "only C is left waiting");
    }

    @Test void leavingInTheAirCostsTheLife() {
        fight(A, B, C);
        m.quit(A, true);
        assertEquals(4, m.seat(A).lives(), "pulling the plug doesn't save you from falling");
    }

    @Test void awayTooLongIsOut() {
        fight(A, B, C);
        m.quit(A, false);
        run(Rules.DEFAULT.awayTicks() + 2);
        assertTrue(said("out", A));
        assertEquals(Phase.FIGHT, m.phase());
        m.join(A);
        assertEquals(State.WATCH, state(A));
    }

    @Test void givingUpIsPossible() {
        fight(A, B);
        m.giveUp(A);
        run(100);
        assertTrue(said("winner", B));
    }

    // ------------------------------------------------------------------ our additions

    @Test void againKeepsColourAndFighter() {
        fight(A, B);
        lose(A, 5);
        run(100);
        assertEquals(State.LOBBY, state(A));
        m.join(C);
        m.colour(C, 1);
        assertEquals(State.LOBBY, state(C), "kept for a moment");
        m.again(A);
        take();
        assertEquals(State.READY, state(A));
        assertEquals(Fighter.SKELETON, m.seat(A).fighter());
        assertEquals(1, m.seat(A).colour());
        run(Rules.DEFAULT.keepTicks() + 1);
        m.colour(C, 2);
        assertEquals(State.COLOUR, state(C), "B didn't want it");
        m.again(B);
        take();
        assertEquals(State.LOBBY, state(B));
        assertTrue(told(B, "again-late"));
    }

    @Test void watchersTakeTurnsButOnlyWhoAsked() {
        fight(A, B, C, D);
        m.join(E);
        m.wantIn(E, true);
        UUID lazy = new UUID(0, 9);
        m.join(lazy);
        lose(B, 5);
        lose(A, 5);
        lose(C, 5);
        run(200);
        assertEquals(State.COLOUR, state(E), "asked, so gets the place of the first one out");
        assertEquals(2, m.seat(E).colour());
        assertEquals(State.LOBBY, state(lazy), "nobody is pushed in");
        m.again(B);
        assertEquals(State.LOBBY, state(B));
        m.again(A);
        assertEquals(State.READY, state(A));
    }

    @Test void aloneIsPracticeWithoutAnEnd() {
        ready(A, 1, Fighter.BLAZE);
        m.arena(A, 5);
        run(300);
        assertTrue(m.practice());
        assertEquals(State.FIGHT, state(A));
        for (int i = 0; i < 8; i++) {
            m.died(A);
            run(81);
            assertEquals(State.FIGHT, state(A));
        }
        assertEquals(0, said("winner"));
        // somebody comes: a real round
        ready(B, 2, Fighter.ZOMBIE);
        m.arena(B, 1);
        run(260);
        assertFalse(m.practice());
        assertEquals(State.FIGHT, state(A));
        assertEquals(State.FIGHT, state(B));
        assertEquals(5, m.seat(A).lives());
        assertEquals(1, m.arena());
    }

    // ------------------------------------------------------------------ every state × every event

    /** Whatever happens in whatever state: one state each, no colour twice, and the game always goes on. */
    @Test void everyEventInEveryState() {
        Map<String, BiConsumer<Match, UUID>> events = Map.of(
                "quit", (x, id) -> x.quit(id, false),
                "quit in the air", (x, id) -> x.quit(id, true),
                "dies", Match::died,
                "joins", Match::join,
                "colour", (x, id) -> x.colour(id, 1),
                "fighter", (x, id) -> x.fighter(id, Fighter.CACTUS),
                "arena", (x, id) -> x.arena(id, 2),
                "back", Match::back,
                "gives up", Match::giveUp,
                "again", Match::again);
        Set<State> reached = new HashSet<>();
        for (State s : State.values()) {
            for (var ev : events.entrySet()) {
                Match x = in(s);
                String what = s + " + " + ev.getKey();
                assertEquals(s, x.seat(A).state(), what);
                reached.add(s);
                ev.getValue().accept(x, A);
                sound(x, what);
                for (int i = 0; i < 20_000; i++) {     // both others fall every 300 ticks: a round has to end
                    if (i % 300 == 299) for (UUID id : List.of(B, C)) if (x.seat(id) != null) x.died(id);
                    x.tick();
                    sound(x, what + " tick " + i);
                }
                // and somebody new can always play
                for (UUID id : List.of(A, B, C)) if (x.seat(id) != null) x.quit(id, false);
                for (int i = 0; i < 1400; i++) x.tick();
                assertEquals(Phase.LOBBY, x.phase(), what);
                x.join(D);
                x.colour(D, 1);
                x.fighter(D, Fighter.ZOMBIE);
                assertEquals(State.READY, x.seat(D).state(), what);
            }
        }
        assertEquals(Set.of(State.values()), reached);
    }

    static void sound(Match x, String what) {
        Set<Integer> colours = new HashSet<>();
        for (Seat s : x.seats()) {
            assertNotNull(s.state(), what);
            if (s.colour() != 0) assertTrue(colours.add(s.colour()), what + ": colour twice");
            boolean playing = Set.of(State.PODIUM, State.FIGHT, State.DOWN, State.AWAY).contains(s.state());
            if (playing || s.state() == State.READY) {
                assertTrue(s.colour() > 0 && s.fighter() != null, what + ": plays without colour or fighter " + s);
            }
            if (playing) assertTrue(x.phase() != Phase.LOBBY && x.phase() != Phase.GATHER, what + ": " + s + " in " + x.phase());
        }
    }

    /** A in this state, with B and C around. */
    static Match in(State s) {
        Match x = new Match(Rules.DEFAULT, new Random(3));
        if (s == State.LOBBY || s == State.COLOUR || s == State.READY) {
            for (UUID id : List.of(A, B, C)) x.join(id);
            if (s != State.LOBBY) x.colour(A, 1);
            if (s == State.READY) x.fighter(A, Fighter.ZOMBIE);
            x.colour(B, 2);
            x.fighter(B, Fighter.BLAZE);
            return x;
        }
        for (UUID id : List.of(A, B, C)) {
            if (id == A && s == State.WATCH) continue;
            x.join(id);
            x.colour(id, (int) id.getLeastSignificantBits());
            x.fighter(id, Fighter.ZOMBIE);
        }
        x.arena(B, 0);
        for (int i = 0; i < 60; i++) x.tick();
        if (s == State.PODIUM) return x;
        for (int i = 0; i < 220; i++) x.tick();
        if (s == State.WATCH) x.join(A);
        if (s == State.DOWN) x.died(A);
        if (s == State.AWAY) x.quit(A, false);
        if (s == State.OUT) x.giveUp(A);
        return x;
    }

    // ------------------------------------------------------------------ the book and the commands

    long counted(UUID id, Effect.What what) {
        return all.stream().filter(e -> e.equals(new Effect.Count(id, what))).count();
    }

    @Test void theBookCountsFightsFallsKnocksAndTheWin() {
        fight(A, B);
        for (int i = 0; i < 5; i++) {
            for (int t = 0; t < 200 && state(A) == State.DOWN; t++) run(1);
            m.died(A, i < 3 ? B : null);
            run(1);
        }
        m.died(B, B);               // after the decision: nothing any more
        run(200);
        assertEquals(1, counted(A, Effect.What.FIGHT));
        assertEquals(1, counted(B, Effect.What.FIGHT));
        assertEquals(5, counted(A, Effect.What.FALL));
        assertEquals(3, counted(B, Effect.What.KNOCKED_OFF));
        assertEquals(0, counted(B, Effect.What.FALL));
        assertEquals(1, counted(B, Effect.What.WIN));
        assertEquals(0, counted(A, Effect.What.WIN));
    }

    @Test void aDrawAndPracticeWinNothing() {
        fight(A, B);
        lose(A, 4);
        lose(B, 4);
        run(100);
        m.died(A, B);
        m.died(B, A);
        run(200);
        assertEquals(0, counted(A, Effect.What.WIN) + counted(B, Effect.What.WIN));
        assertEquals(1, counted(A, Effect.What.KNOCKED_OFF));
        all.clear();
        m.quit(B, false);
        m.again(A);
        m.arena(A, 0);
        run(300);
        assertTrue(m.practice());
        m.died(A);
        run(200);
        assertTrue(all.stream().noneMatch(e -> e instanceof Effect.Count));
    }

    @Test void playAndLeaveHaveAnAnswerEverywhere() {
        m.join(A);
        m.play(A);
        m.leave(A);
        m.colour(A, 1);
        m.play(A);
        m.fighter(A, Fighter.ZOMBIE);
        m.play(A);
        take();
        for (String k : List.of("colour-first", "already-lobby", "fighter-first", "arena-first")) assertTrue(told(A, k), k);
        m.leave(A);
        assertEquals(State.LOBBY, state(A));
        fight(A, B, C);
        m.join(D);
        m.play(D);
        assertTrue(m.wantsIn(D));
        m.play(D);
        assertFalse(m.wantsIn(D), "again: out of the line");
        m.play(D);
        m.play(A);
        m.leave(A);
        take();
        assertTrue(told(A, "in-it") && said("gave-up", A));
        assertEquals(State.OUT, state(A));
        m.leave(D);
        lose(B, 5);
        run(200);
        assertEquals(State.COLOUR, state(D), "was in line: has a colour");
        assertTrue(m.canAgain(C));
        m.play(C);
        assertEquals(State.READY, state(C), "/play right after a fight is /again");
    }

    // ------------------------------------------------------------------ doors: shut exactly while somebody has the colour

    long opened(int colour) {
        return all.stream().filter(e -> e.equals(new Effect.Door(colour, true))).count();
    }

    @Test void pullingThePlugOnTheLastLifeOpensTheDoor() {
        fight(A, B, C);
        lose(A, 4);
        run(100);
        all.clear();
        m.quit(A, true);
        run(1);
        assertNull(m.holder(1));
        assertEquals(1, opened(1));
    }

    @Test void everybodyLosingTheirConnectionOpensTheDoors() {
        fight(A, B);
        all.clear();
        m.quit(A, false);
        m.quit(B, false);
        run(Rules.DEFAULT.awayTicks() + 100);
        assertEquals(Phase.LOBBY, m.phase());
        assertEquals(1, opened(1));
        assertEquals(1, opened(2));
    }

    /** Whatever people do in whatever order: a door is shut only for a colour somebody has, and the lobby comes back. */
    @Test void anyOrderOfAnythingLeavesNoDoorShutAndNoRoundStuck() {
        UUID[] who = {A, B, C, D, E};
        for (int seed = 0; seed < 400; seed++) {
            Random r = new Random(seed);
            Match x = new Match(Rules.DEFAULT, new Random(seed));
            Set<Integer> shut = new HashSet<>();
            StringBuilder log = new StringBuilder("seed " + seed + ":");
            for (int step = 0; step < 300; step++) {
                UUID id = who[r.nextInt(who.length)];
                int what = r.nextInt(12), n = r.nextInt(8);
                log.append(' ').append(what).append('/').append(id.getLeastSignificantBits()).append('/').append(n);
                switch (what) {
                    case 0, 1 -> x.join(id);
                    case 2 -> x.quit(id, r.nextBoolean());
                    case 3 -> x.colour(id, 1 + n % 4);
                    case 4 -> x.fighter(id, Fighter.values()[n]);
                    case 5 -> x.arena(id, n % 7 - 1);
                    case 6, 7 -> x.died(id, n < 4 ? who[n] : null);
                    case 8 -> x.again(id);
                    case 9 -> x.play(id);
                    case 10 -> { if (n < 2) x.leave(id); }
                    default -> { }
                }
                for (int t = r.nextInt(4) == 0 ? r.nextInt(400) : r.nextInt(12); t >= 0; t--) {
                    for (Effect e : x.drain()) if (e instanceof Effect.Door d) { if (d.open()) shut.remove(d.colour()); else shut.add(d.colour()); }
                    for (int c = 1; c <= 4; c++) assertEquals(x.holder(c) != null, shut.contains(c), "colour " + c + ", " + log);
                    x.tick();
                }
            }
            for (UUID id : who) x.quit(id, false);
            for (int t = 0; t < 3000; t++) x.tick();
            assertEquals(Phase.LOBBY, x.phase(), log.toString());
            assertTrue(x.seats().isEmpty(), log.toString());
        }
    }
}
