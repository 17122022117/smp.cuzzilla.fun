package fun.cuzzilla.smp.polish.core.race;

import static fun.cuzzilla.smp.polish.core.race.RaceMenuPlan.Button.*;
import static org.junit.jupiter.api.Assertions.*;

import fun.cuzzilla.smp.polish.core.race.RaceMenuPlan.Where;
import java.util.List;
import org.junit.jupiter.api.Test;

class RaceMenuPlanTest {
    @Test void theCarMenuPutsRestartAndResetFirstAndLeavingLast() {
        assertEquals(List.of(RESTART_FLYING, RESET, RESTART_STANDING, GEARBOX, CHANGE_CAR, OTHER_TRACK, LOBBY), RaceMenuPlan.carMenu(Where.TRIAL, true, false),
                "restart and reset are the first two");
        assertEquals(List.of(RESTART_STANDING, RESET, GEARBOX, CHANGE_CAR, OTHER_TRACK, LOBBY), RaceMenuPlan.carMenu(Where.TRIAL, false, false),
                "a sprint has no flying lap");
        assertEquals(List.of(RESET, GEARBOX, RETIRE), RaceMenuPlan.carMenu(Where.RACING, true, false));
        assertEquals(List.of(GEARBOX, RETIRE), RaceMenuPlan.carMenu(Where.GRID, true, false), "no reset on the grid");
        assertEquals(List.of(RESET, DRAG, BRAKING, GEARBOX, CHANGE_CAR, OTHER_TRACK, LOBBY), RaceMenuPlan.carMenu(Where.PROVING, false, false, false));
        assertEquals(List.of(RESET, DRAG, BRAKING, CHANGE_CAR, OTHER_TRACK, LOBBY), RaceMenuPlan.carMenu(Where.PROVING, false, false, true), "the drag strip is manual: nothing to choose");
        assertEquals(List.of(RESTART_STANDING, RESET, GEARBOX, CHANGE_CAR, OTHER_TRACK, LOBBY), RaceMenuPlan.carMenu(Where.DRIFT, false, false), "a drift map: no drag strip");
        assertEquals(List.of(LOBBY), RaceMenuPlan.carMenu(Where.DONE, true, false));
    }

    @Test void formingOffersReadyOrNotReadyThenLeaving() {
        assertEquals(List.of(READY, GEARBOX, LEAVE_RACE), RaceMenuPlan.carMenu(Where.FORMING, true, false));
        assertEquals(List.of(UNREADY, GEARBOX, LEAVE_RACE), RaceMenuPlan.carMenu(Where.FORMING, true, true));
    }

    @Test void afterTheResultsTheVote() {
        assertEquals(List.of(VOTE_SAME, VOTE_NEXT, LOBBY), RaceMenuPlan.carMenu(Where.RESULTS, true, false));
        assertEquals(RaceMenuPlan.vote(), RaceMenuPlan.carMenu(Where.RESULTS, false, true));
    }

    @Test void theLobbyPutsTheOneTapStartsFirst() {
        assertEquals(List.of(QUICK, TRIAL_LAST, PROVING, TRACK, TRACK, TRACK), RaceMenuPlan.lobby(true, true, true, 3));
        assertEquals(List.of(TRACK), RaceMenuPlan.lobby(false, false, false, 1));
    }

    @Test void aloneTheTimeTrialComesFirst() {
        assertTrue(RaceMenuPlan.trialFirst(1, false), "a race needs somebody else");
        assertFalse(RaceMenuPlan.trialFirst(2, false));
        assertFalse(RaceMenuPlan.trialFirst(1, true), "a race is waiting for a driver");
    }

    @Test void aTrackOffersTheTimeTrialThenItsRace() {
        assertEquals(List.of(TRIAL, RACE_ONE_MAKE, RACE_CLASS, RACE_CLASS), RaceMenuPlan.track(false, false, 2));
        assertEquals(List.of(TRIAL, JOIN), RaceMenuPlan.track(true, false, 2), "a race forming there: join it");
        assertEquals(List.of(TRIAL), RaceMenuPlan.track(false, true, 2), "a race running there: time trial only");
    }
}
