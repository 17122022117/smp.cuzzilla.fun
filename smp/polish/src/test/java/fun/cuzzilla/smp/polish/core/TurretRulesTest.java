package fun.cuzzilla.smp.polish.core;

import fun.cuzzilla.smp.polish.core.TurretRules.*;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class TurretRulesTest {
    static final Config C = new Config(16, 48, 10_000, 0.15, 5000, 60_000, 60_000, 6, 2, 5, 500);

    static Person person(String no) {
        return new Person(!no.contains("dead"), !no.contains("road"), no.contains("friend"), no.contains("raider"), no.contains("car"), no.contains("leaving"),
                no.contains("counter"), no.contains("shop"), no.contains("new") ? 1000 : 90_000);
    }

    @Test void whomItShoots() {
        assertEquals(Who.STRANGER, TurretRules.who(person(""), true, C));
        assertEquals(Who.NOBODY, TurretRules.who(person(""), false, C), "monsters only: a visitor is left alone");
        assertEquals(Who.RAIDER, TurretRules.who(person("raider"), false, C), "a raider never is");
        for (String no : List.of("dead", "road", "friend", "car", "leaving", "counter shop", "shop new")) {
            assertEquals(Who.NOBODY, TurretRules.who(person(no), true, C), no);
            if (!no.contains("shop")) assertEquals(Who.NOBODY, TurretRules.who(person(no + " raider"), true, C), no + ", in a raid");
        }
        assertEquals(Who.STRANGER, TurretRules.who(person("shop"), true, C), "a shop is no hiding place for ever");
        assertEquals(Who.STRANGER, TurretRules.who(person("new"), true, C), "no shop: the five seconds of the warning are enough");
        assertEquals(Who.RAIDER, TurretRules.who(person("raider counter shop"), true, C), "nor in a raid");
    }

    @Test void whichCreatures() {
        assertEquals(Who.MONSTER, TurretRules.who(new Creature(true, false, false, false, true, true)));
        for (boolean[] b : new boolean[][]{{false, false, false, false, true, true}, {true, true, false, false, true, true}, {true, false, true, false, true, true},
                {true, false, false, true, true, true}, {true, false, false, false, false, true}, {true, false, false, false, true, false}})
            assertEquals(Who.NOBODY, TurretRules.who(new Creature(b[0], b[1], b[2], b[3], b[4], b[5])), java.util.Arrays.toString(b));
    }

    @Test void theOrder() {
        var l = TurretRules.order(List.of(new Target<>("zombie", Who.MONSTER, 2), new Target<>("far raider", Who.RAIDER, 15), new Target<>("raider", Who.RAIDER, 9),
                new Target<>("visitor", Who.STRANGER, 3), new Target<>("cow", Who.NOBODY, 1), new Target<>("too far", Who.RAIDER, 16.1)), C);
        assertEquals(List.of("raider", "far raider", "visitor", "zombie"), l.stream().map(Target::it).toList());
    }

    /** Whoever hit it is in range as far as they can hurt it, to the same block; nobody else is. */
    @Test void itReachesAsFarAsItCanBeHurt() {
        for (double d : new double[]{16.1, 30, 48, 48.01, 60}) {
            boolean reach = TurretRules.inReach(d, C);
            assertEquals(d <= 48, reach, "" + d);
            assertEquals(reach ? 1 : 0, TurretRules.order(List.of(new Target<>("foe", Who.RAIDER, d, true)), C).size(), "" + d);
            assertEquals(0, TurretRules.order(List.of(new Target<>("raider", Who.RAIDER, d)), C).size(), "" + d);
        }
        assertEquals(0, TurretRules.order(List.of(new Target<>("a foe who left", Who.NOBODY, 20, true)), C).size());
        // the same circle at its target as at the end of its own range
        assertEquals(1.2, TurretRules.spread(1.2, 10, 0, C));
        assertEquals(16 * 1.2, 48 * TurretRules.spread(1.2, 48, 0, C), 1e-9);
    }

    /** Part of the shots that hit somebody this far away who runs sideways this fast. */
    private static double hits(double dist, double across) {
        int n = 0, all = 20_000;
        double s = TurretRules.spread(1.2, dist, across, C);
        for (int i = 0; i < all; i++) {
            double[] d = GunMath.direction(0, 0, s, i, 0);
            if (GunMath.rayBox(0, 0, 0, d[0], d[1], d[2], -0.3, -1.08, dist - 0.3, 0.3, 0.72, dist + 0.3) >= 0) n++;
        }
        return n / (double) all;
    }

    @Test void runningSidewaysHelpsFarAway() {
        double near = hits(16, 0), far = hits(48, 0), walk = hits(48, 4.3), sprint = hits(48, 5.6);
        assertEquals(near, far, 0.05, "standing still it hits as often at 48 blocks as at 16");
        assertTrue(walk < 0.65 * far && sprint < walk, "standing " + far + ", walking " + walk + ", sprinting " + sprint);
        assertTrue(sprint < 0.5 * far && sprint > 0.1, "standing " + far + ", sprinting " + sprint);
        assertEquals(near, hits(16, 5.6), 1e-9, "inside its own range it is as it was");
        assertTrue(hits(17, 5.6) > 0.85 * near, "and no jump at the edge of it: " + hits(17, 5.6));
        assertEquals(3, TurretRules.across(10, 0, 5, 3), 1e-9);
        assertEquals(0, TurretRules.across(3, 4, 6, 8), 1e-9, "straight at it or away from it isn't across");
    }

    @Test void whereItStandsFitsOnAButton() {
        assertEquals("base block", TurretRules.where(3, 4));
        assertEquals("12 N", TurretRules.where(0, -12));
        assertEquals("14 NE", TurretRules.where(10, -10));
        assertEquals("136 SW", TurretRules.where(-96, 96));
        assertEquals("20 E", TurretRules.where(20, 1));
    }

    @Test void strangersKeepThreeHeartsRaidersDont() {
        double h = 20;
        for (int i = 0; i < 100; i++) h -= TurretRules.allowed(Who.STRANGER, 2, h, C);
        assertEquals(6, h, 1e-9);
        assertEquals(0, TurretRules.allowed(Who.STRANGER, 2, 3, C), "somebody already lower isn't shot at all");
        assertEquals(2, TurretRules.allowed(Who.RAIDER, 2, 1, C));
        assertEquals(5, TurretRules.damage(Who.MONSTER, C));
        assertEquals(2, TurretRules.damage(Who.RAIDER, C));
    }

    @Test void aWarningFirstAndAgainForWhoeverComesBackLater() {
        Watch w = new Watch();
        UUID base = new UUID(1, 1), other = new UUID(1, 2), p = new UUID(2, 1);
        assertEquals(5000, w.warn(base, p, 0, C));
        assertEquals(2000, w.warn(base, p, 3000, C));
        assertEquals(0, w.warn(base, p, 5000, C));
        assertEquals(0, w.warn(base, p, 40_000, C), "out of sight for a moment: they know");
        assertEquals(5000, w.warn(other, p, 40_000, C), "another base warns for itself");
        w.forget(90_000, C);
        assertEquals(0, w.warn(base, p, 99_000, C));
        w.forget(160_000, C);
        assertEquals(5000, w.warn(base, p, 160_000, C));
    }

    /** Whatever the number of turrets: never more than one hit in half a second, so never more than two hearts a second. */
    @Test void manyTurretsHitNobodyFasterThanOne() {
        for (int turrets : new int[]{1, 4, 80}) {
            Watch w = new Watch();
            UUID p = new UUID(2, 2);
            int hits = 0;
            for (long tick = 0; tick < 200; tick++) for (int t = 0; t < turrets; t++) if (tick % 10 == t % 10 && w.hit(p, tick * 50, C)) hits++;
            assertTrue(hits <= 21, turrets + " turrets: " + hits + " hits in ten seconds");
            assertTrue(hits >= 18, turrets + " turrets: " + hits);
        }
    }

    @Test void aimingAndTurning() {
        assertArrayEquals(new float[]{0, 0}, TurretRules.aim(0, 0, 5), 1e-4f);
        assertArrayEquals(new float[]{-90, -45}, TurretRules.aim(5, 5, 0), 1e-4f);
        assertEquals(-190, TurretRules.turn(-170, 170, 45), 1e-4, "the short way round");
        assertEquals(20, TurretRules.turn(0, 90, 20), 1e-4);
        for (int i = 0; i < 500; i++) {                                  // whichever way it looks, the barrel's line starts outside its own block
            var r = new java.util.Random(i);
            double x = r.nextGaussian(), y = r.nextGaussian(), z = r.nextGaussian(), n = Math.sqrt(x * x + y * y + z * z), t = TurretRules.leaves(0.66, x / n, y / n, z / n);
            double out = Math.max(Math.max(Math.abs(x / n * t), Math.abs(z / n * t)) - 0.5, Math.max(0.66 + y / n * t - 1, -(0.66 + y / n * t)));
            assertEquals(0, out, 1e-9);
        }
    }

    @Test void theRecord() {
        Turrets t = Turrets.NONE.plus(new Turrets.One("w", 1, 2, 3, 10)).plus(new Turrets.One("w", 1, 3, 3, 0)).withStrangers(true);
        assertEquals(1, t.empty());
        assertEquals(4, t.rounds("w:1:2:3", n -> n - 6).at("w:1:2:3").rounds());
        assertEquals(0, t.rounds("w:1:2:3", n -> n - 60).at("w:1:2:3").rounds(), "never below nothing");
        assertEquals(1, t.minus("w:1:2:3").all().size());
        assertTrue(t.down().strangers(), "the switches outlive the blocks");
        assertNull(t.at("w:9:9:9"));
    }
}
