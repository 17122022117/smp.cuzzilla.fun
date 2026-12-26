package fun.cuzzilla.smp.polish.core.plot;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class EditBudgetTest {
    private static final UUID A = new UUID(1, 1), B = new UUID(2, 2);

    @Test
    void oneAtATimeAndAHundredThousandEach() {
        EditBudget b = new EditBudget();
        assertEquals(EditBudget.PER_EDIT, b.start(A, 0));
        assertTrue(b.busy(A));
        assertEquals(-1, b.start(A, 0));
        assertEquals(EditBudget.PER_EDIT, b.start(B, 0), "one player's edit never holds up another's");
        b.done(A, 10, 0);
        assertFalse(b.busy(A));
        assertEquals(EditBudget.PER_EDIT, b.start(A, 0));
    }

    @Test
    void halfAMillionInAnyMinute() {
        EditBudget b = new EditBudget();
        for (int i = 0; i < 4; i++) {
            assertEquals(100_000, b.start(A, i * 1000));
            b.done(A, 100_000, i * 1000);
        }
        b.start(A, 4000);
        b.done(A, 60_000, 4000);
        assertEquals(40_000, b.start(A, 5000), "only what is left of the minute");
        b.done(A, 40_000, 5000);
        assertEquals(0, b.start(A, 6000));
        assertFalse(b.busy(A), "a refusal is not a running edit");
        assertEquals(54, b.waitSeconds(A, 6000));
        assertEquals(0, b.start(A, 59_999));
        assertEquals(1, b.waitSeconds(A, 59_999));
        assertEquals(100_000, b.start(A, 60_000));
    }

    @Test
    void nothingChangedCostsNothing() {
        EditBudget b = new EditBudget();
        b.start(A, 0);
        b.done(A, 0, 0);
        b.done(A, 400_000, 0);
        assertEquals(1, b.waitSeconds(A, 0));
        assertEquals(100_000, b.start(A, 0), "a done without a start counts nothing");
    }
}
