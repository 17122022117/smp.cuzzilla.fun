package fun.cuzzilla.smp.polish.core.race;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DriveHudTest {
    private final DriveHud hud = new DriveHud();

    @Test
    void goneTheMomentTheCarMovesAndBackOnceItHasStood() {
        assertFalse(hud.update(true, 0, 0), "standing at the start");
        assertTrue(hud.update(true, 2, 0.1), "driving off");
        assertTrue(hud.update(true, 0, 10), "just stopped");
        assertTrue(hud.update(true, 0, 11.7), "1.7 s");
        assertFalse(hud.update(true, 0, 11.75), "1.75 s of standing");
        assertFalse(hud.update(true, 1, 12), "rolling a little is still standing");
        assertTrue(hud.update(true, 1.6, 12.1), "gone again at once");
    }

    @Test
    void aSpinOrASlowHairpinDoesntFlicker() {
        hud.update(true, 20, 0);
        for (double t = 1; t < 30; t += 1.7) {                    // stopped again and again, never for long enough
            assertTrue(hud.update(true, 0.2, t), "stopped at " + t);
            assertTrue(hud.update(true, 0.2, t + 1.5), "still at " + (t + 1.5));
            assertTrue(hud.update(true, 3, t + 1.6), "on again at " + (t + 1.6));
        }
    }

    @Test
    void theGridTheFinishAndLeavingShowEverythingAtOnce() {
        hud.update(true, 20, 0);
        assertFalse(hud.update(false, 20, 0.1), "finished at speed");
        assertFalse(hud.update(true, 0, 0.2), "and it starts from there");
    }
}
