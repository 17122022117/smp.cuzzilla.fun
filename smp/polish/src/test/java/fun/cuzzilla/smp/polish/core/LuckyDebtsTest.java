package fun.cuzzilla.smp.polish.core;

import fun.cuzzilla.smp.polish.core.LuckyDebts.Debt;
import fun.cuzzilla.smp.polish.core.LuckyDebts.Pay;
import fun.cuzzilla.smp.polish.core.LuckyDebts.Where;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** An opened lucky block is paid exactly once, whatever happens between the break and the reveal. */
class LuckyDebtsTest {
    static final UUID P = new UUID(1, 1), Q = new UUID(2, 2);
    static final Where THERE = new Where(true, true, true, true, true), AWAY = new Where(true, true, true, false, true),
            IN_THE_AIR = new Where(true, true, true, true, false), DEAD = new Where(true, false, true, true, false),
            ELSEWHERE = new Where(true, true, false, false, true);

    static Debt debt(String id, String pick) { return new Debt(id, P, "p", "world:1:2:3", pick); }

    @Test void nothingIsPaidBeforeTheShowIsOver() {
        LuckyDebts d = new LuckyDebts();
        d.opened(debt("a", "diamonds"));
        assertEquals(Pay.WAIT, d.ask("a", THERE));
        d.due("a");
        assertEquals(Pay.AT_BLOCK, d.ask("a", THERE));
        assertTrue(d.paid("a"));
        assertFalse(d.paid("a"), "never twice");
        assertEquals(Pay.WAIT, d.ask("a", THERE));
        assertFalse(d.owes(P));
    }

    @Test void lootFollowsAnOpenerWhoIsFarAway() {
        LuckyDebts d = new LuckyDebts();
        d.opened(debt("a", "diamonds"));
        d.due("a");
        assertEquals(Pay.AT_PLAYER, d.ask("a", AWAY));
        assertEquals(Pay.AT_BLOCK, d.ask("a", IN_THE_AIR), "a jump beside the block changes nothing");
        assertEquals(Pay.WAIT, d.ask("a", DEAD));
        assertEquals(Pay.WAIT, d.ask("a", ELSEWHERE), "not in a world without lucky blocks");
        assertEquals(Pay.WAIT, d.ask("a", Where.GONE));
        assertTrue(d.owes(P));
    }

    @Test void aTrapWaitsForDryGroundAndIsNeverLetOff() {
        for (String trap : LuckyTable.OUTCOMES.keySet()) {
            if (LuckyTable.kind(trap) != LuckyTable.Kind.BAD) continue;
            LuckyDebts d = new LuckyDebts();
            d.opened(debt("a", trap));
            d.due("a");
            for (Where w : List.of(IN_THE_AIR, DEAD, ELSEWHERE, Where.GONE)) assertEquals(Pay.WAIT, d.ask("a", w), trap);
            assertEquals(1, d.left(P).size());
            assertEquals(Pay.WAIT, d.ask("a", Where.GONE), trap);
            assertEquals(Pay.AT_PLAYER, d.ask("a", THERE), trap + " is still there when they are back");
        }
    }

    @Test void whoeverLeftGetsItWhereTheyAre() {
        LuckyDebts d = new LuckyDebts();
        d.opened(debt("a", "guns:ammo"));
        d.opened(new Debt("b", Q, "q", "world:9:9:9", "metals"));
        assertEquals(List.of(debt("a", "guns:ammo")), d.left(P));
        assertEquals(LuckyDebts.Phase.SPINNING, d.phase("b"), "somebody else's goes on");
        assertEquals(Pay.AT_PLAYER, d.ask("a", THERE));
    }

    @Test void afterACrashTheWorldDecides() {
        LuckyDebts d = new LuckyDebts();
        d.load(debt("a", "diamonds"));
        assertEquals(Pay.WAIT, d.ask("a", THERE), "its place wasn't looked at yet");
        d.checked("a");
        assertEquals(Pay.AT_PLAYER, d.ask("a", THERE));

        LuckyDebts e = new LuckyDebts();
        e.load(debt("a", "diamonds"));
        assertEquals(1, e.blockIsBack("world:1:2:3").size());
        assertFalse(e.owes(P), "the block is there to be opened again: owed as well would be two");
        e.opened(debt("b", "diamonds"));
        assertEquals(0, e.blockIsBack("world:1:2:3").size(), "only what the crash brought back");
    }

    /**
     * The whole thing with a server that dies at random moments. A world (the block, what lies on the ground), its last
     * save, and a file that is written at once, as in LuckyBlocks. Whatever the order, one block is one result. What
     * was paid is an ordinary item: from then on it is as safe as anything else on the ground (saved before the crash here).
     */
    @Test void oneBlockIsOneResultWhateverHappens() {
        int[] ended = new int[2];
        for (int seed = 0; seed < 60_000; seed++) {
            Random r = new Random(seed);
            String pick = r.nextBoolean() ? "diamonds" : "tnt";
            boolean block = true, savedBlock = true, online = true, alive = true;
            int paid = 0, id = 0, sinceOpen = 0;
            LuckyDebts d = new LuckyDebts();
            List<Debt> file = new ArrayList<>();
            StringBuilder log = new StringBuilder();
            for (int step = 0; step < 25; step++) {
                switch (r.nextInt(9)) {
                    case 0, 1 -> {
                        if (block && online && alive && !d.owes(P)) {
                            block = false;
                            d.opened(debt("d" + id++, pick));
                            file = d.all();
                            sinceOpen = 0;
                            log.append(" open");
                        }
                    }
                    case 2 -> { savedBlock = block; log.append(" autosave"); }
                    case 3 -> { if (online) { online = false; d.left(P); log.append(" quit"); } }
                    case 4 -> { online = true; log.append(" join"); }
                    case 5 -> { alive = !alive; log.append(alive ? " respawn" : " die"); }
                    case 6 -> {
                        if (paid > 0) break;
                        d = new LuckyDebts();
                        for (Debt x : file) d.load(x);
                        block = savedBlock;
                        online = false;
                        log.append(" crash");
                        for (Debt x : d.all()) {
                            if (block) d.blockIsBack(x.block()); else d.checked(x.id());
                        }
                        file = d.all();
                    }
                    default -> { for (Debt x : d.all()) if (sinceOpen++ > 0) d.due(x.id()); }
                }
                for (Debt x : d.all()) {
                    if (d.ask(x.id(), new Where(online, alive, true, true, r.nextBoolean())) == Pay.WAIT || !d.paid(x.id())) continue;
                    paid++;
                    file = d.all();
                    savedBlock = block;
                    log.append(" PAID");
                }
                assertEquals(1, (block ? 1 : 0) + paid + d.all().size(), seed + ":" + log);
            }
            ended[paid]++;
        }
        assertTrue(ended[1] > 10_000 && ended[0] > 1_000, "both ends happen: " + ended[0] + " / " + ended[1]);
    }
}
