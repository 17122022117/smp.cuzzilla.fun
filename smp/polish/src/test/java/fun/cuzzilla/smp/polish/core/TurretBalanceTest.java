package fun.cuzzilla.smp.polish.core;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

/** What the turrets of config.yml do to raids ({@link SiegeSim}): they make them a little harder and never hopeless. */
class TurretBalanceTest {
    static final int GAMES = 6000;
    static ConfigurationSection t, armour;

    @BeforeAll static void config() throws Exception {
        YamlConfiguration c = new YamlConfiguration();
        try (var in = new InputStreamReader(TurretBalanceTest.class.getResourceAsStream("/config.yml"), StandardCharsets.UTF_8)) { c.load(in); }
        t = c.getConfigurationSection("bases.turret");
        armour = c.getConfigurationSection("guns.armour");
    }

    /** What a set of armour lets through. */
    static double guard(double points, double toughness, int protection) {
        var a = new GunMath.Armour(armour.getDouble("per-point"), armour.getDouble("per-toughness"), armour.getDouble("cap"), armour.getDouble("per-epf"), armour.getDouble("epf-cap"), armour.getInt("projectile-epf-weight"));
        return GunMath.armourFactor(a, new GunMath.Target(points, toughness, protection, 0, false), t.getDouble("pen"));
    }

    static SiegeSim.Setup raid(int raiders, int defenders, int thick) {
        return new SiegeSim.Setup(raiders, defenders, thick, 50, false, 0, t.getDouble("health"), t.getDouble("damage") / t.getDouble("shot-seconds"), guard(15, 0, 0), SiegeSim.Where.CLOSE);
    }

    /** The people decide a raid; turrets and an alarm move it by a few points. */
    @Test void turretsAndAnAlarmHelpAndNeverDecide() {
        int four = t.getInt("count");
        for (int[] n : new int[][]{{1, 1}, {2, 2}, {3, 3}, {4, 4}, {2, 1}}) for (int thick : new int[]{0, 3, 12}) {
            var s = raid(n[0], n[1], thick);
            double plain = SiegeSim.wins(s, GAMES), all = SiegeSim.wins(s.with(true, four), GAMES);
            String what = n[0] + " against " + n[1] + ", walls " + thick + ": " + plain + ", with an alarm and turrets " + all;
            assertTrue(plain - all <= 0.12, what);
            assertTrue(all >= plain * 0.35, "not hopeless either: " + what);
            assertTrue(all <= plain + 0.02, "and never worse for whoever built them: " + what);
        }
        double plain = SiegeSim.wins(raid(1, 1, 0), GAMES), all = SiegeSim.wins(raid(1, 1, 0).with(true, four), GAMES);
        assertTrue(plain - all > 0.04, "worth having where there is little else: " + plain + " -> " + all);
    }

    /** The owner's limit for shooting back at raiders who break them from 20-48 blocks away (2026-12-28): five points at most. */
    @Test void shootingBackCostsRaidersLittle() {
        for (int[] n : new int[][]{{1, 1}, {2, 2}, {4, 4}, {2, 1}}) for (int thick : new int[]{0, 3}) {
            var s = raid(n[0], n[1], thick).with(true, t.getInt("count"));
            double before = SiegeSim.wins(s.outside(), GAMES);
            for (var from : new SiegeSim.Where[]{SiegeSim.Where.FAR, SiegeSim.Where.CLOSE}) {
                double now = SiegeSim.wins(s.from(from), GAMES);
                assertTrue(before - now <= 0.05, n[0] + " against " + n[1] + ", walls " + thick + ", " + from + ": " + before + " -> " + now);
            }
        }
    }

    /** Four of them on one door are no quicker than one, and somebody without armour has time to turn round. */
    @Test void nobodyDiesInSeconds() {
        double perSecond = t.getDouble("damage") / t.getDouble("shot-seconds");
        assertTrue(20 / perSecond >= 8, "without any armour: " + 20 / perSecond + " s");
        assertTrue(t.getDouble("stop-health") >= 6);
        assertEquals(4, t.getInt("count"));
        assertEquals(16, t.getInt("range"));
        assertEquals(48, t.getInt("back-range"));
    }
}
