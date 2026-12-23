package fun.cuzzilla.smp.polish.core;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RecentlyHeldTest {
    @Test
    void anItemTheyHeldPassesAndAMadeUpOneDoesNot() {
        RecentlyHeld<String> r = new RecentlyHeld<>(10_000);
        r.remember(0, List.of("armored-elytra"));
        r.remember(100, List.of());                          // moved out of the slot: the next snapshot no longer has it
        assertTrue(r.held(200, "armored-elytra", String::equals));
        assertFalse(r.held(200, "hacked-sword", String::equals));
    }

    @Test
    void itIsForgottenAfterTheWindow() {
        RecentlyHeld<String> r = new RecentlyHeld<>(10_000);
        r.remember(0, List.of("gun"));
        assertTrue(r.held(10_000, "gun", String::equals));
        assertFalse(r.held(10_001, "gun", String::equals));
    }
}
