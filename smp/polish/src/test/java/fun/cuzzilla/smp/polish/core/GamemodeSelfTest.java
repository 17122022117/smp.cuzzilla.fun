package fun.cuzzilla.smp.polish.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GamemodeSelfTest {
    @Test
    void ownModeIsFine() {
        assertFalse(GamemodeSelf.aimsAtOthers("/gamemode survival", "bob"));
        assertFalse(GamemodeSelf.aimsAtOthers("/gamemode creative", "bob"));
        assertFalse(GamemodeSelf.aimsAtOthers("/GAMEMODE creative Bob", "bob"));
        assertFalse(GamemodeSelf.aimsAtOthers("/minecraft:gamemode spectator @s", "bob"));
        assertFalse(GamemodeSelf.aimsAtOthers("/gamemode", "bob"));                  // vanilla says what's missing
        assertFalse(GamemodeSelf.aimsAtOthers("/give bob diamond", "bob"));          // not ours to judge
    }

    @Test
    void anyoneElseIsRefused() {
        assertTrue(GamemodeSelf.aimsAtOthers("/gamemode creative alice", "bob"));
        assertTrue(GamemodeSelf.aimsAtOthers("/minecraft:gamemode creative alice", "bob"));
        assertTrue(GamemodeSelf.aimsAtOthers("/gamemode creative @a", "bob"));
        assertTrue(GamemodeSelf.aimsAtOthers("/gamemode creative @p", "bob"));
        assertTrue(GamemodeSelf.aimsAtOthers("/gamemode creative bob alice", "bob"));
        assertTrue(GamemodeSelf.aimsAtOthers("  /gamemode   creative   alice ", "bob"));
    }
}
