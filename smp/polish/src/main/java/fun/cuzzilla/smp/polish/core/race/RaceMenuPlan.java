package fun.cuzzilla.smp.polish.core.race;

import java.util.ArrayList;
import java.util.List;

/**
 * What the racing dialogs offer, in order (docs/RACING-PLAN.md § Menus; car-nerd review G4 item 1): text buttons, the
 * one a lazy friend wants first on top. The car menu puts restart and reset first and retiring last; the lobby puts
 * the one-tap starts (quick race, time trial on the last track) first. RaceMenus renders these as vanilla dialogs.
 */
public final class RaceMenuPlan {
    private RaceMenuPlan() {
    }

    public enum Button {
        QUICK, TRIAL_LAST, PROVING, TRACK,
        TRIAL, JOIN, RACE_ONE_MAKE, RACE_CLASS,
        RESTART_FLYING, RESTART_STANDING, RESET, DRAG, BRAKING, CHANGE_CAR, OTHER_TRACK, LOBBY,
        READY, UNREADY, LEAVE_RACE, RETIRE,
        VOTE_SAME, VOTE_NEXT
    }

    /** Where a driver is when they open the car menu. */
    public enum Where { TRIAL, PROVING, FORMING, GRID, RACING, DONE, RESULTS }

    /** The car menu: restart and reset first, retiring (or the lobby) last. */
    public static List<Button> carMenu(Where w, boolean circuit, boolean ready) {
        List<Button> b = new ArrayList<>();
        switch (w) {
            case TRIAL -> {
                b.add(circuit ? Button.RESTART_FLYING : Button.RESTART_STANDING);
                b.add(Button.RESET);                         // restart and reset: the first two, always
                if (circuit) b.add(Button.RESTART_STANDING);
                b.add(Button.CHANGE_CAR);
                b.add(Button.OTHER_TRACK);
                b.add(Button.LOBBY);
            }
            case PROVING -> {
                b.add(Button.RESET);
                b.add(Button.DRAG);
                b.add(Button.BRAKING);
                b.add(Button.CHANGE_CAR);
                b.add(Button.LOBBY);
            }
            case FORMING -> {
                b.add(ready ? Button.UNREADY : Button.READY);
                b.add(Button.LEAVE_RACE);
            }
            case GRID -> b.add(Button.RETIRE);
            case RACING -> {
                b.add(Button.RESET);
                b.add(Button.RETIRE);
            }
            case DONE -> b.add(Button.LOBBY);
            case RESULTS -> b.addAll(vote());
        }
        return b;
    }

    /** After the results: race again here, the next track, or the lobby. */
    public static List<Button> vote() {
        return List.of(Button.VOTE_SAME, Button.VOTE_NEXT, Button.LOBBY);
    }

    /**
     * The lobby: quick race and the time trial on the last track first (each one tap to the wheel), then the proving
     * ground, then every track ({@code tracks} of them, each opening its modes).
     */
    public static List<Button> lobby(boolean quick, boolean trial, boolean proving, int tracks) {
        List<Button> b = new ArrayList<>();
        if (quick) b.add(Button.QUICK);
        if (trial) b.add(Button.TRIAL_LAST);
        if (proving) b.add(Button.PROVING);
        for (int i = 0; i < tracks; i++) b.add(Button.TRACK);
        return b;
    }

    /**
     * Quick race or the time trial on top? A race needs somebody else: alone on the server, with no race waiting for a
     * driver, the time trial is what works.
     */
    public static boolean trialFirst(int online, boolean forming) {
        return online <= 1 && !forming;
    }

    /** A track: time trial first, then the race there (join the one forming, or open one: one-make, then classes). */
    public static List<Button> track(boolean forming, boolean busy, int classes) {
        List<Button> b = new ArrayList<>();
        b.add(Button.TRIAL);
        if (forming) b.add(Button.JOIN);
        else if (!busy) {
            b.add(Button.RACE_ONE_MAKE);
            for (int i = 0; i < classes; i++) b.add(Button.RACE_CLASS);
        }
        return b;
    }
}
