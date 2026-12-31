package fun.cuzzilla.smp.polish.core.brawl;

import fun.cuzzilla.smp.polish.core.brawl.Hits147.Body;
import fun.cuzzilla.smp.polish.core.brawl.Hits147.Gear;
import fun.cuzzilla.smp.polish.core.brawl.Hits147.Motion;
import fun.cuzzilla.smp.polish.core.brawl.Hits147.Source;
import fun.cuzzilla.smp.polish.core.brawl.Hits147.Weapon;
import org.junit.jupiter.api.Test;

import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.IntSupplier;

import static org.junit.jupiter.api.Assertions.*;

/** Every "measured" number comes from bots on an original 1.4.7 server (December 2026), not from a formula. */
class Hits147Test {
    static final Weapon SHOVEL = new Weapon(3, 2, 2, 0);
    static final Gear NOTHING = Gear.NONE;
    /** What every fighter wears: leather tunic, trousers, boots with Protection IV + Feather Falling X; the mask counts nothing. */
    static final Gear LEATHER = new Gear(6, Hits147.protectionValue(4), Hits147.featherFallingValue(10), 0);
    final Random rnd = new Random(5);

    static Set<Integer> seen(IntSupplier s) {
        Set<Integer> r = new TreeSet<>();
        for (int i = 0; i < 4000; i++) r.add(s.getAsInt());
        return r;
    }

    static void is(double x, double y, double[] v) {
        assertEquals(x, v[0], 0.0015, "sideways");
        assertEquals(y, v[1], 0.0015, "up");
        assertEquals(0, v[2], 1e-9);
    }

    /** Attacker one block west of the victim, looking east (+x). */
    static Motion blow(int extra) {
        Motion m = new Motion();
        m.hurt(-1, 0);
        m.extra(-90, extra);
        m.z = Math.abs(m.z) < 1e-9 ? 0 : m.z;
        return m;
    }

    @Test void measuredPushes() {
        // hit by somebody who joined later: in full
        is(0.4, 0.361, blow(0).sent(false, true));
        is(0.9, 0.461, blow(1).sent(false, true));
        // by somebody who joined earlier: one tick later
        is(0.218, 0.275, blow(0).sent(true, true));
        is(0.491, 0.373, blow(1).sent(true, true));
        is(0.764, 0.373, blow(2).sent(true, true));       // Knockback II
        is(1.037, 0.373, blow(3).sent(true, true));       // Knockback II, sprinting
        // Punch I
        Motion a = new Motion();
        a.hurt(-1, 0);
        a.punch(3, 0, 1);
        is(1.0, 0.461, a.sent(false, true));
    }

    @Test void measuredPushesInTheAir() {
        // victim jumped, attacker joined earlier: the air slows less than the ground (0.364, sprinting 0.819)
        assertEquals(0.364, blow(0).sent(true, false)[0], 0.0015);
        assertEquals(0.819, blow(1).sent(true, false)[0], 0.0015);
    }

    @Test void measuredCombo() {
        // a fist every eleven ticks: a little of the last push is still there (0.218, 0.221-0.223, 0.224-0.228)
        Motion m = new Motion();
        double before = 0;
        for (int i = 0; i < 3; i++) {
            m.hurt(-1, 0);
            double now = m.sent(true, true)[0];
            assertTrue(now >= before - 1e-9 && now >= 0.217 && now <= 0.229, "blow " + i + ": " + now);
            before = now;
            for (int t = 0; t < 11; t++) m.tick(t == 0 || t > 6);
        }
    }

    @Test void theHammerThrowsYouOffTheMap() {
        assertEquals(4.4, blow(8).x, 1e-6);
    }

    /** Measured with a hammer that fell in the original: 3.9 arrives, not the 4.4 it works out. The old protocol sent no more, each way by itself. */
    @Test void noPushArrivesStrongerThanThreePointNine() {
        is(3.9, 0.461, blow(8).sent(false, true));
        is(3.9, 0.461, blow(9).sent(false, true));        // sprinting: 4.9
        Hits147.Motion m = new Hits147.Motion();
        m.x = -5;
        m.y = 4;
        m.z = 1;
        assertArrayEquals(new double[]{-3.9, 3.9, 1}, m.sent(false, true), 1e-9);
        is(2.402, 0.373, blow(8).sent(true, true));       // the weaker setting stays below it
    }

    @Test void measuredDamage() {
        assertEquals(Set.of(1), seen(() -> Hits147.melee(Weapon.FIST, 0, 0, false, rnd)));
        assertEquals(new TreeSet<>(Set.of(4, 5, 6, 7, 8)), seen(() -> Hits147.melee(SHOVEL, 0, 0, false, rnd)), "14 blows, all five seen");
    }

    @Test void theFightersWeapons() {
        assertEquals(new TreeSet<>(Set.of(2, 3, 4, 5, 6)), seen(() -> Hits147.melee(new Weapon(1, 2, 1, 0), 0, 0, false, rnd)), "spider");
        assertEquals(new TreeSet<>(Set.of(2, 3, 4, 5, 6, 7, 8, 9)), seen(() -> Hits147.melee(new Weapon(1, 3, 1, 0), 0, 0, false, rnd)), "enderman");
        assertEquals(new TreeSet<>(Set.of(5, 6)), seen(() -> Hits147.melee(new Weapon(4, 1, 1, 0), 0, 0, false, rnd)), "cactus");
        assertEquals(Set.of(7), seen(() -> Hits147.melee(new Weapon(7, 0, 8, 0), 0, 0, false, rnd)), "hammer");
        assertEquals(Set.of(7), seen(() -> Hits147.melee(Weapon.FIST, 2, 0, false, rnd)), "Strength II is +6");
        assertEquals(new TreeSet<>(Set.of(4, 5, 6, 7)), seen(() -> Hits147.melee(new Weapon(4, 0, 0, 0), 0, 0, true, rnd)), "falling");
    }

    /** Full draw, 5 and 12 blocks away, in leather hotbar gear only (nothing worn): 10 14 10 / 14 10 left of 20. */
    @Test void measuredArrows() {
        assertEquals(new TreeSet<>(Set.of(6, 7, 8, 9, 10)), seen(() -> Hits147.arrow(2.99, true, rnd)));
        assertEquals(3, Hits147.arrow(1.25, false, rnd), "half a second of drawing");
    }

    @Test void measuredSplash() {
        assertEquals(6, Hits147.instant(1, 1));
        assertEquals(12, Hits147.instant(2, 1), "Healing II");
        assertTrue(Hits147.instant(7, 0.1) > 20, "the bomb kills at the edge too");
        assertEquals(0, Hits147.closeness(4.1, false));
    }

    @Test void measuredClicking() {
        // 20 → 15 → 13 → 12 within a quarter of a second: a harder roll counts for the difference
        Body b = new Body();
        assertEquals(new Hits147.Result(true, true, 5), b.hit(5, Source.MELEE, NOTHING, 0, false, rnd));
        b.tick();
        assertEquals(new Hits147.Result(true, false, 2), b.hit(7, Source.MELEE, NOTHING, 0, false, rnd));
        b.tick();
        assertFalse(b.hit(7, Source.MELEE, NOTHING, 0, false, rnd).counts());
        assertEquals(new Hits147.Result(true, false, 1), b.hit(8, Source.MELEE, NOTHING, 0, false, rnd));
        for (int i = 0; i < 7; i++) b.tick();
        assertFalse(b.hit(8, Source.MELEE, NOTHING, 0, false, rnd).counts(), "nine ticks after the first");
        b.tick();
        assertTrue(b.hit(1, Source.MELEE, NOTHING, 0, false, rnd).fresh(), "ten: a hit of its own again");
    }

    /** 1.4.7's own code: healing set the timer back to its half, whatever it stood at. */
    @Test void healingEndsTheProtection() {
        Body b = new Body();
        assertTrue(b.hit(5, Source.MELEE, NOTHING, 0, false, rnd).fresh());
        assertFalse(b.hit(5, Source.MELEE, NOTHING, 0, false, rnd).counts(), "protected");
        b.healed();
        assertEquals(new Hits147.Result(true, true, 5), b.hit(5, Source.MELEE, NOTHING, 0, false, rnd), "in full, with a push");
        assertFalse(b.hit(5, Source.MELEE, NOTHING, 0, false, rnd).counts(), "and protected again");
    }

    @Test void leatherTakesAboutAQuarterPlusTheBoots() {
        Body b = new Body();
        int lost = 0;
        for (int i = 0; i < 10_000; i++) {
            b.tick();
            for (int t = 0; t < 20; t++) b.tick();
            lost += b.hit(6, Source.MELEE, LEATHER, 0, false, rnd).lost();
        }
        // 6 of 25 off, then 3 to 5 of 25 off
        assertEquals(6 * 0.76 * (1 - 4 / 25.0), lost / 10_000.0, 0.03);
        assertEquals(5, Hits147.protectionValue(4));
        assertEquals(3, Hits147.protectionValue(3));
    }

    @Test void resistanceFiveBlocksEverythingEvenTheVoid() {
        Body b = new Body();
        for (Source s : Source.values()) {
            b.reset();
            assertEquals(0, b.hit(400, s, NOTHING, 5, false, rnd).lost(), s.name());
        }
    }

    @Test void fallingWithTheBoots() {
        assertEquals(0, Hits147.fall(3));
        assertEquals(1, Hits147.fall(3.1));
        assertEquals(4, Hits147.fall(6.13), "a blaze's own jump: no discount for the jump effect");
        Body b = new Body();
        int lost = 0;
        for (int i = 0; i < 4000; i++) {
            for (int t = 0; t < 20; t++) b.tick();
            int l = b.hit(10, Source.FALL, LEATHER, 0, false, rnd).lost();
            assertTrue(l >= 1 && l <= 5, "13 to 20 of 25 off: " + l);
            lost += l;
        }
        assertEquals(10 * (1 - 18.0 / 25), lost / 4000.0, 0.5);
    }

    @Test void aSwordHeldUpHalves() {
        assertEquals(4, new Body().hit(7, Source.MELEE, NOTHING, 0, true, rnd).lost());
        assertEquals(7, new Body().hit(7, Source.MAGIC, NOTHING, 0, true, rnd).lost(), "not magic");
    }

    @Test void thornsBiteBackNowAndThen() {
        int n = 0;
        for (int i = 0; i < 20_000; i++) {
            int t = Hits147.thorns(2, rnd);
            assertTrue(t >= 0 && t <= 4);
            if (t > 0) n++;
        }
        assertEquals(0.30, n / 20_000.0, 0.02);
        assertEquals(0, Hits147.thorns(0, rnd));
    }

    /** Hit in the air: the up part has one possible value per tick since the jump. All ten measured on the original are on it. */
    @Test void hitsInTheAirAreTheOriginalsToTheTick() {
        double[] plain = {.237, .164, .094, .06, -.006}, sprinting = {.336, .262, .158, .158, .06};
        int[] plainTick = {2, 4, 6, 7, 9}, sprintTick = {2, 4, 7, 7, 10};
        for (int i = 0; i < 5; i++) {
            assertEquals(plain[i], up(plainTick[i], 0), 0.001);
            assertEquals(sprinting[i], up(sprintTick[i], 1), 0.001);
        }
    }

    private static double up(int ticks, int extra) {
        Hits147.Motion m = new Hits147.Motion();
        m.tick(true);
        for (int i = 1; i < ticks; i++) m.tick(false);
        m.hurt(-1, 0);
        m.extra(0, extra);
        return m.sent(true, false)[1];
    }

    @Test void weakFistsDoNothing() {
        // read from the original: 2 off per level, and with nothing left and no Sharpness there is no blow, not even a push
        assertFalse(Hits147.lands(Weapon.FIST, 0, 1));
        assertEquals(0, Hits147.melee(Weapon.FIST, 0, 1, true, rnd));
        assertTrue(Hits147.lands(Weapon.FIST, 1, 1));
        assertEquals(Set.of(2), seen(() -> Hits147.melee(Weapon.FIST, 1, 1, false, rnd)));
        assertTrue(Hits147.lands(SHOVEL, 0, 1));
        assertEquals(Set.of(2, 3, 4, 5, 6), seen(() -> Hits147.melee(SHOVEL, 0, 1, false, rnd)));
    }

    @Test void creepersHitHarderThen() {
        // right beside it, radius 3: (1 + 1) / 2 x 8 x 6 + 1 = 49, today 7 instead of 8 = 43
        assertEquals(49, Hits147.blast(43));
        assertEquals(1, Hits147.blast(1));
        assertEquals(0, Hits147.blast(0));
    }
}
