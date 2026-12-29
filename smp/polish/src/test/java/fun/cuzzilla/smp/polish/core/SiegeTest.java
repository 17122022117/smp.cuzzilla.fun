package fun.cuzzilla.smp.polish.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class SiegeTest {
    static final long S = 1000, MIN = 60 * S;
    static final Siege.Config C = new Siege.Config(2, 4 * S, 2.5, 3 * S, 5 * MIN, 30 * MIN, 90 * S, S);
    static final double STONE = 1.5, OBSIDIAN = 50;

    @Test void twiceAsLongButNeverOverFourSeconds() {
        assertEquals(0.5, Siege.speed(C, 300, false), 1e-9);
        assertEquals(1, Siege.speed(C, 0, false), 1e-9);
        assertEquals(9400 / 4000.0, Siege.speed(C, 9400, false), 1e-9, "obsidian with diamond goes faster than normal");
        assertEquals(4 * S, Siege.digMs(C, OBSIDIAN, false), 1e-9);
        assertEquals(562.5, Siege.digMs(C, STONE, false), 1e-9);
        assertEquals(10 * S, Siege.wallMs(C, OBSIDIAN, false));
        assertEquals(7500, Siege.wallMs(C, 2.5, true));
        assertEquals(0, Siege.wallMs(C, 0, false));
    }

    @Test void afterNinetySecondsOfDiggingWallsGiveWay() {
        Siege s = new Siege(C, 0);
        assertFalse(s.dug(89_999));
        assertFalse(s.fast());
        assertTrue(s.dug(1), "the moment it switches is said once");
        assertFalse(s.dug(4000));
        assertTrue(s.fast());
        assertEquals(S, Siege.digMs(C, OBSIDIAN, true), 1e-9);
        assertEquals(562.5, Siege.digMs(C, STONE, true), 1e-9, "never slower than before");
        assertEquals(9.4, Siege.speed(C, 9400, true), 1e-9);
        assertEquals(3 * S, Siege.pastMs(C, false));
        assertEquals(S, Siege.pastMs(C, true));
        assertEquals(10 * S, Siege.wallMs(C, OBSIDIAN, false), "what is put back takes its full time, so the wait after it stays");
        // what the owner was told: 5 blocks of obsidian 40 s, 10 about a minute and a half, 96 about four and a half (was 13)
        assertEquals(40, SiegeSim.through(C, 5, OBSIDIAN), 1e-9);
        assertEquals(80, SiegeSim.through(C, 10, OBSIDIAN), 1e-9);
        assertEquals(261, SiegeSim.through(C, 96, OBSIDIAN), 1);
        assertEquals(768, SiegeSim.through(SiegeSim.SLOW, 96, OBSIDIAN), 1);
    }

    /** {@link SiegeSim}: ranges over what nobody knows, so only what holds for all sensible guesses is asked here. */
    @Test void whoWins() {
        assertEquals(C, SiegeSim.RULES, "the simulation plays by config.yml's rules");
        for (int thick : new int[]{3, 10, 48}) {
            var even = SiegeSim.range(C, new SiegeSim.Setup(2, 2, thick, OBSIDIAN, false, 0, 80, 2, 0.64, SiegeSim.Where.MIXED), 60, 20);
            assertTrue(even.mean() > 0.03 && even.high() > 0.1, thick + " thick, even sides: never hopeless: " + even);
            assertTrue(even.mean() < 0.7 && even.low() < 0.3, thick + " thick, even sides: defending is worth it: " + even);
            assertTrue(SiegeSim.range(C, new SiegeSim.Setup(2, 1, thick, OBSIDIAN, false, 0, 80, 2, 0.64, SiegeSim.Where.MIXED), 60, 20).mean() > 0.8);
            assertTrue(SiegeSim.range(C, new SiegeSim.Setup(1, 2, thick, OBSIDIAN, false, 0, 80, 2, 0.64, SiegeSim.Where.MIXED), 60, 20).mean() < 0.1);
        }
        assertTrue(Math.abs(SiegeSim.duel(0.19) - 25) < 4, "a duel is about 25 s: " + SiegeSim.duel(0.19));
    }

    @Test void itEndsWhenNobodyDoesAnythingOrTheTimeIsUp() {
        Siege s = new Siege(C, 0);
        assertEquals(Siege.End.NONE, s.over(5 * MIN - 1));
        s.act(4 * MIN);
        assertEquals(Siege.End.NONE, s.over(9 * MIN - 1));
        assertEquals(Siege.End.IDLE, s.over(9 * MIN));
        for (long t = 0; t < 30 * MIN; t += MIN) s.act(t);
        assertEquals(Siege.End.NONE, s.over(30 * MIN - 1));
        assertEquals(Siege.End.TIME, s.over(30 * MIN));
        assertEquals(10 * MIN, s.left(20 * MIN));
    }

    /**
     * n raiders against n defenders, a wall {@code thick} blocks deep (two high) around the base block. The defenders do nothing but
     * wall, at the one place that matters; the raiders dig for this part of the time (the rest they fight, or are dead).
     * Then the block needs eight minutes with the way to it open. Returns the minutes it took, 99 = they ran out of time.
     */
    static double play(int n, int thick, double hardness, double busy) { return play(n, n, thick, hardness, busy, 0); }

    /** Not equal sides, and {@code late}: minutes the raiders do something else first (looking for the alarm). The defenders always wall at the
     *  right place, so everything here already holds for raiders who are seen through the walls. */
    static double play(int raiders, int defenders, int thick, double hardness, double busy, double late) {
        double left = thick * 2, hit = 0;                      // blocks still in the way
        double dig = raiders * busy / Siege.digMs(C, hardness, false), wall = defenders / (double) Siege.wallMs(C, hardness, false);
        double owed = 0;
        for (long t = (long) (late * MIN); t < 30 * MIN; t += 50) {
            owed += 50 * wall;
            // (they can only fill what is open, and not where a raider stands: the last cell stays open)
            if (owed >= 1) { owed -= 1; if (left < thick * 2) left += 1; }
            if (left > 0.999) left = Math.max(0, left - 50 * dig);
            else { left = Math.max(0, left - 50 * dig); if (left < 0.001) hit += 50 * Math.min(1, busy * 1.0); }
            if (hit >= 8 * MIN) return t / (double) MIN;
        }
        return 99;
    }

    @ParameterizedTest(name = "{0} against {0}, {1} thick, hardness {2}")
    @CsvSource({"1,3,1.5", "1,3,50", "1,12,50", "1,48,50", "2,12,50", "3,48,50", "4,12,3", "1,48,1.5"})
    void equalSidesARaiderWhoKeepsAtItGetsThrough(int n, int thick, double hardness) {
        double m = play(n, thick, hardness, 1);
        assertTrue(m < 30, m + " minutes");
        assertTrue(m > 8, "and never faster than the block itself: " + m);
    }

    @ParameterizedTest(name = "{0} against {0}, {1} thick, hardness {2}")
    @CsvSource({"1,3,1.5", "1,3,50", "2,12,50", "3,3,3"})
    void equalSidesARaiderKeptFromItMostOfTheTimeDoesnt(int n, int thick, double hardness) {
        assertEquals(99, play(n, thick, hardness, 0.3), "held for two thirds of the time: the defenders win");
    }

    /** What a base alarm changes: raiders are seen through walls, or lose minutes to find it. Neither decides a raid by itself. */
    @Test void anAlarmDecidesNoRaid() {
        for (double hardness : new double[]{STONE, OBSIDIAN}) {
            assertTrue(play(1, 1, 12, hardness, 1, 3) < 30, "one on one, three minutes lost looking for it");
            assertTrue(play(4, 4, 12, hardness, 1, 5) < 30, "four on four, five minutes");
            assertTrue(play(4, 1, 12, hardness, 0.5, 3) < 30, "four raiders seen by one defender, half of the time in a fight");
            assertEquals(99, play(1, 4, 12, hardness, 1, 0), "one raider against four who are there: lost with or without an alarm");
        }
        // and with walls that give way after 90 s of digging, over all the guesses
        for (int thick : new int[]{3, 10, 48}) {
            var even = SiegeSim.range(C, new SiegeSim.Setup(2, 2, thick, OBSIDIAN, true, 0, 80, 2, 0.64, SiegeSim.Where.MIXED), 60, 20);
            assertTrue(even.mean() > 0.03 && even.high() > 0.1, thick + " thick, even sides and an alarm: never hopeless: " + even);
            assertTrue(SiegeSim.range(C, new SiegeSim.Setup(2, 1, thick, OBSIDIAN, true, 0, 80, 2, 0.64, SiegeSim.Where.MIXED), 60, 20).mean() > 0.5, thick + " thick, two against one");
        }
    }

    @Test void theLogGivesBackEveryBlockAsItWas() {
        UUID u = UUID.randomUUID();
        var h = new SiegeLog.Head(u, "my world", 10, -60, -5, 77);
        var a = new SiegeLog.At(1, 2, -3);
        var b = new SiegeLog.At(4, 5, 6);
        String t = SiegeLog.head(h) + SiegeLog.was(a, "minecraft:oak_stairs[facing=east,half=top]") + SiegeLog.was(a, "minecraft:air")
                + SiegeLog.was(b, "minecraft:stone") + SiegeLog.forget(b);
        var r = SiegeLog.read(t);
        assertEquals(h, r.head());
        assertEquals(Map.of(a, "minecraft:oak_stairs[facing=east,half=top]"), r.blocks(), "the first state counts, the second was a raider's");
        assertEquals(0, r.broken());
        // killed in the middle of any byte: never a wrong block
        for (int cut = 0; cut < t.length(); cut++) {
            var x = SiegeLog.read(t.substring(0, cut));
            x.blocks().forEach((k, v) -> assertEquals(k.equals(a) ? "minecraft:oak_stairs[facing=east,half=top]" : "minecraft:stone", v));
            assertEquals(0, x.broken());
        }
        // forgotten, then touched again: the new state counts
        assertEquals("minecraft:dirt", SiegeLog.read(t + SiegeLog.was(b, "minecraft:dirt")).blocks().get(b));
        assertEquals(1, SiegeLog.read(t + "junk\n").broken());
    }

    @Test void theShield() {
        UUID me = UUID.randomUUID(), you = UUID.randomUUID();
        long day = 1440 * MIN;
        BaseShield s = BaseShield.NONE;
        assertEquals(BaseShield.Raid.OK, s.raid(me, 5));
        s = s.jammed(0, 3 * day, day);
        assertEquals(BaseShield.Raid.JAMMED, s.raid(me, 3 * day - 1));
        assertEquals(BaseShield.Jam.RUNNING, s.jam(3 * day - 1));
        assertEquals(BaseShield.Raid.OK, s.raid(me, 3 * day));
        assertEquals(BaseShield.Jam.BREAK, s.jam(4 * day - 1));
        assertEquals(BaseShield.Jam.OK, s.jam(4 * day));
        BaseShield ended = s.unjammed(day, day);
        assertEquals(BaseShield.Raid.OK, ended.raid(me, day), "raiding somebody ends your own");
        assertEquals(BaseShield.Jam.BREAK, ended.jam(day));
        BaseShield held = BaseShield.NONE.held(List.of(me), day, 30 * MIN, 0);
        assertEquals(BaseShield.Raid.AGAIN, held.raid(me, day - 1));
        assertEquals(BaseShield.Raid.RESTING, held.raid(you, 30 * MIN - 1));
        assertEquals(BaseShield.Raid.OK, held.raid(you, 30 * MIN));
        BaseShield fell = s.fell(BaseBookTest.HERE);
        assertEquals(BaseShield.Raid.OK, fell.raid(me, 1));
        BaseShield again = new BaseShield(0, 99 * day, true, 0, Map.of(), BaseBookTest.HERE).placed(10, day, day);
        assertEquals(10 + day, again.jamUntil(), "free, whatever the break says");
        assertFalse(again.free());
        assertNull(again.ruin());
        assertEquals(0, BaseShield.NONE.placed(10, day, day).jamUntil(), "no free one without a fall");
    }

    @Test void land() {
        BaseLand<String> l = new BaseLand<>(List.of(new BaseLand.Plot<>(-10, -10, 10, 10, "a"), new BaseLand.Plot<>(11, -10, 31, 10, "b")));
        assertEquals("a", l.at(10, -10));
        assertEquals("b", l.at(11, 10));
        assertNull(l.at(32, 0));
        assertNull(l.at(0, 11));
        assertTrue(new BaseLand<String>(List.of()).empty());
    }

    /** Twenty bases, a block outside all of them: what a flow of water in the wild pays. */
    @Test void landCostsNextToNothing() {
        List<BaseLand.Plot<String>> p = new java.util.ArrayList<>();
        for (int i = 0; i < 20; i++) p.add(new BaseLand.Plot<>(i * 300, 0, i * 300 + 193, 193, "b" + i));
        BaseLand<String> l = new BaseLand<>(p);
        long hits = 0, best = Long.MAX_VALUE;
        for (int round = 0; round < 20; round++) {
            long t = System.nanoTime();
            for (int i = 0; i < 1_000_000; i++) if (l.at(i % 6000, 200 + (i & 7)) != null) hits++;
            best = Math.min(best, System.nanoTime() - t);
        }
        assertEquals(0, hits);
        System.out.println("BaseLand.at, 20 bases, a miss: " + best / 1_000_000.0 + " ns");
        assertTrue(best < 1_000_000L * 500, best / 1e6 + " ns");
    }
}
