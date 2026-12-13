package fun.cuzzilla.smp.polish.core;

import fun.cuzzilla.smp.polish.core.CombatMath.Armour;
import fun.cuzzilla.smp.polish.core.CombatMath.BowBoost;
import fun.cuzzilla.smp.polish.core.CombatMath.Chain;
import fun.cuzzilla.smp.polish.core.CombatMath.Knockback;
import fun.cuzzilla.smp.polish.core.CombatMath.Regen;
import fun.cuzzilla.smp.polish.core.CombatMath.Vec;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CombatMathTest {
    static final double E = 1e-9;
    static final Knockback KB = new Knockback(2.0, 0.4, 0.4, 0.4, 0.5, 0.1);
    static final Armour AR = new Armour(0.04, 0.005, 0.86, 0.15);

    @Test void sharpnessIsSwappedForThe18Bonus() {
        assertEquals(0, CombatMath.modernSharpness(0), E);
        assertEquals(1.0, CombatMath.modernSharpness(1), E);
        assertEquals(3.0, CombatMath.modernSharpness(5), E);
        // diamond sword 8 + vanilla Sharp V (3) = 11 → 8 + 6.25
        assertEquals(14.25, CombatMath.rebaseSharpness(11, 5, 1.25), E);
        // Sharp I: 7 + 1 → 7 + 1.25
        assertEquals(8.25, CombatMath.rebaseSharpness(8, 1, 1.25), E);
        assertEquals(5, CombatMath.rebaseSharpness(5, 0, 1.25), E);
        assertEquals(0, CombatMath.rebaseSharpness(0.5, 5, 0), E, "never negative");
    }

    @Test void sprintCritOnlyWhenEveryOtherCritRuleHolds() {
        assertTrue(CombatMath.sprintCrit(true, 0.5, false, false, false, false, false));
        assertFalse(CombatMath.sprintCrit(false, 0.5, false, false, false, false, false), "not sprinting: vanilla already handled it");
        assertFalse(CombatMath.sprintCrit(true, 0, false, false, false, false, false));
        assertFalse(CombatMath.sprintCrit(true, 0.5, true, false, false, false, false));
        assertFalse(CombatMath.sprintCrit(true, 0.5, false, true, false, false, false));
        assertFalse(CombatMath.sprintCrit(true, 0.5, false, false, true, false, false));
        assertFalse(CombatMath.sprintCrit(true, 0.5, false, false, false, true, false));
        assertFalse(CombatMath.sprintCrit(true, 0.5, false, false, false, false, true));
        // iron sword 7 attribute + Sharp I 1.25: crit only multiplies the 7
        assertEquals(7 * 1.5 + 1.25, CombatMath.addCrit(8.25, 7, 1.5), E);
    }

    @Test void itemModifiers() {
        assertEquals(6, CombatMath.damageModifier(7), E);
        assertEquals(0.6, 40 + CombatMath.keepSpeedModifier(-3.4, 40), E, "mace keeps 0.6");
        assertEquals(1.1, 40 + CombatMath.keepSpeedModifier(-2.9, 40), E, "trident keeps 1.1");
        assertEquals(8, CombatMath.tableDamage(Map.of("diamond_sword", 8.0), "diamond_sword"), E);
        assertTrue(Double.isNaN(CombatMath.tableDamage(Map.of(), "stick")));
    }

    @Test void armourIsFlatPerPointWithAToughnessEdgeAndACap() {
        assertEquals(0, CombatMath.armourFactor(0, 0, 0, AR), E);
        assertEquals(0.28, CombatMath.armourFactor(7, 0, 0, AR), E, "leather");
        assertEquals(0.60, CombatMath.armourFactor(15, 0, 0, AR), E, "iron");
        assertEquals(0.84, CombatMath.armourFactor(20, 8, 0, AR), E, "diamond: 80% + 4%");
        assertEquals(0.86, CombatMath.armourFactor(20, 12, 0, AR), E, "netherite: 80% + 6%");
        assertEquals(0.86, CombatMath.armourFactor(30, 20, 0, AR), E, "capped");
        assertEquals(0.84 * (1 - 0.6), CombatMath.armourFactor(20, 8, 4, AR), E, "Breach IV");
        assertEquals(0, CombatMath.armourFactor(-3, -1, 0, AR), E);
        assertEquals(0, CombatMath.armourFactor(20, 0, 10, AR), E, "Breach can't go negative");
    }

    @Test void rechainKeepsResistanceAndProtectionShares() {
        // 10 damage, vanilla: armour −5, resistance −1 (20% of 5), magic −1.6 (40% of 4), no absorption
        Chain v = new Chain(-5, -1, -1.6, 0);
        Chain c = CombatMath.rechain(10, v, 0.8, 0);
        assertEquals(-8, c.armour(), E);
        assertEquals(-0.4, c.resistance(), E);   // 20% of 2
        assertEquals(-0.64, c.magic(), E);       // 40% of 1.6
        assertEquals(0, c.absorption(), E);
        Chain a = CombatMath.rechain(10, new Chain(0, 0, 0, -4), 0.5, 3);
        assertEquals(-5, a.armour(), E);
        assertEquals(-3, a.absorption(), E, "absorption soaks at most what it has");
        Chain small = CombatMath.rechain(10, new Chain(0, 0, 0, 0), 0.5, 100);
        assertEquals(-5, small.absorption(), E, "and at most what's left");
        Chain zero = CombatMath.rechain(0, new Chain(0, 0, 0, 0), 0.5, 0);
        assertEquals(0, zero.armour() + zero.resistance() + zero.magic() + zero.absorption(), E);
        Chain weird = CombatMath.rechain(10, new Chain(-10, 5, 0, 0), 0.5, 0);
        assertEquals(0, weird.resistance(), E, "shares are clamped to 0..1");
    }

    /** Sword block (1.8): taken = (d + 1) / 2, i.e. blocked = 0.5d − 0.5. */
    @Test void blockedAmounts() {
        assertEquals(3.5, CombatMath.blocked(8, -0.5, 0.5), E);
        assertEquals(4.5, 8 - CombatMath.blocked(8, -0.5, 0.5), E);
        assertEquals(0, CombatMath.blocked(0.5, -0.5, 0.5), E, "never negative");
        assertEquals(5, CombatMath.blocked(5, 0, 1), E, "full block");
        assertEquals(5, CombatMath.blocked(5, 10, 1), E, "never more than the hit");
    }

    @Test void hurtKnockbackIs18() {
        // standing still, attacker to the west (dx = −1): pushed east 0.4, up 0.4
        Vec v = CombatMath.hurt(new Vec(0, 0, 0), -1, 0, 0, KB);
        assertEquals(0.4, v.x(), E);
        assertEquals(0.4, v.y(), E);
        assertEquals(0, v.z(), E);
        // falling fast: old velocity halved, then +0.4 (vertical applies in the air too, unlike modern)
        Vec air = CombatMath.hurt(new Vec(0.2, -0.6, 0), 0, 2, 0, KB);
        assertEquals(0.1, air.x(), E);
        assertEquals(0.1, air.y(), E);
        assertEquals(-0.4, air.z(), E);
        // going up already: capped at 0.4
        assertEquals(0.4, CombatMath.hurt(new Vec(0, 0.6, 0), 1, 0, 0, KB).y(), E);
        // full resistance: only the friction part
        Vec res = CombatMath.hurt(new Vec(0.2, 0, 0), 1, 0, 1, KB);
        assertEquals(0.1, res.x(), E);
        assertEquals(0, res.y(), E);
        // same spot: a tiny fixed direction, no NaN
        Vec same = CombatMath.hurt(new Vec(0, 0, 0), 0, 0, 0, KB);
        assertFalse(Double.isNaN(same.x()));
        assertEquals(0.4, Math.abs(same.x()), E);
    }

    @Test void extraKnockbackFollowsTheAttackersFacing() {
        Vec base = new Vec(0.4, 0.4, 0);
        // yaw 0 = facing +z
        Vec v = CombatMath.extra(base, 0f, 1, 0, KB);
        assertEquals(0.4, v.x(), 1e-6);
        assertEquals(0.5, v.y(), E);
        assertEquals(0.5, v.z(), 1e-6);
        // yaw 90 = facing −x, Knockback II + sprint = 3
        Vec k = CombatMath.extra(new Vec(0, 0, 0), 90f, 3, 0, KB);
        assertEquals(-1.5, k.x(), 1e-6);
        assertEquals(0.1, k.y(), E);
        assertSame(base, CombatMath.extra(base, 0f, 0, 0, KB), "no levels: untouched");
        assertEquals(0.4, CombatMath.extra(base, 0f, 1, 1, KB).y(), E, "full resistance");
        assertEquals(1, CombatMath.extraLevels(0.5), E);
        assertEquals(3, CombatMath.extraLevels(1.5), E);
    }

    @Test void hurtPushToldApartFromTheExtraPush() {
        // Paper's strength is a float 0.4 widened to double, times (1 − resistance)
        assertTrue(CombatMath.isHurtPush((double) 0.4f, 0));
        assertTrue(CombatMath.isHurtPush((double) 0.4f * 0.6, 0.4), "netherite set");
        assertFalse(CombatMath.isHurtPush(0.5, 0), "sprint extra");
        assertFalse(CombatMath.isHurtPush(1.0, 0), "Knockback I + sprint");
        assertFalse(CombatMath.isHurtPush(0.5 * 0.6, 0.4), "sprint extra with resistance");
    }

    @Test void regenEveryFourSecondsWhenFed() {
        Regen r = new Regen(4000, 1, 3f, 18);
        assertTrue(CombatMath.regenDue(0, 4000, 18, 10, 20, r));
        assertFalse(CombatMath.regenDue(0, 3999, 20, 10, 20, r));
        assertFalse(CombatMath.regenDue(0, 9000, 17, 10, 20, r), "hungry");
        assertFalse(CombatMath.regenDue(0, 9000, 20, 20, 20, r), "full");
        assertFalse(CombatMath.regenDue(0, 9000, 20, 0, 20, r), "dead");
    }

    @Test void launchIs18() {
        Vec flat = CombatMath.launch(0f, 0f, 1.5, 0.0075, 0, 0, 0);
        assertEquals(0, flat.x(), 1e-9);
        assertEquals(1.5, flat.z(), 1e-9);
        Vec up = CombatMath.launch(0f, -90f, 3.0, 0.0075, 0, 0, 0);
        assertEquals(3.0, up.y(), 1e-9);
        Vec wobble = CombatMath.launch(0f, 0f, 1.0, 0.0075, 1, -1, 2);
        assertEquals(0.0075, wobble.x(), 1e-9);
        assertEquals(-0.0075, wobble.y(), 1e-9);
        assertEquals(1.015, wobble.z(), 1e-9);
        Vec look = CombatMath.look(90f, 0f);
        assertEquals(-1, look.x(), 1e-9);
        Vec off = CombatMath.shootOffset(0f, 0.16, 0.1);
        assertEquals(-0.16, off.x(), 1e-9);
        assertEquals(-0.1, off.y(), 1e-9);
        assertEquals(0, off.z(), 1e-9);
    }

    @Test void bowBoost() {
        BowBoost b = new BowBoost(0.4, 55, 0.6, 0.4, 0.42);
        assertTrue(CombatMath.isBowBoost(0.3, 70, b));
        assertFalse(CombatMath.isBowBoost(0.5, 70, b), "full draw: a normal shot");
        assertFalse(CombatMath.isBowBoost(0.3, 30, b), "not at your feet");
        Vec v = CombatMath.bowBoostVelocity(new Vec(0.1, -0.08, 0), 0f, 2, b);
        assertEquals(0.1, v.x(), 1e-9);
        assertEquals(0.42, v.y(), 1e-9, "a falling player still hops");
        assertEquals(1.4, v.z(), 1e-9, "0.6 + 2 × 0.4 forward");
        Vec v0 = CombatMath.bowBoostVelocity(new Vec(0, 0.2, 0), 0f, -1, b);
        assertEquals(0.62, v0.y(), 1e-9);
        assertEquals(0.6, v0.z(), 1e-9);
    }

    @Test void vec() {
        Vec a = new Vec(1, 2, 2);
        assertEquals(3, a.length(), E);
        assertEquals(new Vec(0, 0, 0), a.minus(a));
        assertEquals(new Vec(2, 4, 4), a.times(2));
    }
}
