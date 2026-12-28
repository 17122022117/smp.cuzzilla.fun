package fun.cuzzilla.smp.polish.core;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

/** What the turrets of config.yml do to raids with equal sides ({@link SiegeSim}): they make them harder and never hopeless. */
class TurretBalanceTest {
    static final int GAMES = 1500;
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

    static SiegeSim.Setup even(int n, int thick, double guard) {
        return new SiegeSim.Setup(n, n, thick, 50, false, 0, t.getDouble("health"), t.getDouble("damage") / t.getDouble("shot-seconds"), guard, false);
    }

    @Test void anEvenRaidStaysOpenWithTurretsAlarmAndWalls() {
        double plain = 0, guns = 0;
        int four = t.getInt("count"), rows = 0;
        for (double guard : new double[]{guard(15, 0, 0), guard(20, 8, 8)})
            for (int n = 1; n <= 4; n++) for (int thick : new int[]{0, 3, 12}) {
                var s = even(n, thick, guard);
                double a = SiegeSim.wins(s, GAMES), b = SiegeSim.wins(s.with(false, four), GAMES), both = SiegeSim.wins(s.with(true, four), GAMES);
                String what = n + " against " + n + ", walls " + thick + ", armour lets " + guard + " through: " + a + ", turrets " + b + ", with an alarm too " + both;
                assertTrue(b >= 0.35, what);
                assertTrue(both >= 0.18, what);
                assertTrue(b < 0.98 && both < 0.9, "nor is it won before it starts: " + what);
                plain += a;
                guns += b;
                rows++;
            }
        assertTrue(plain / rows - guns / rows > 0.05, "they are worth having: " + plain / rows + " -> " + guns / rows);
    }

    /** Four of them on one door are no quicker than one, and somebody without armour has time to turn round. */
    @Test void nobodyDiesInSeconds() {
        double perSecond = t.getDouble("damage") / t.getDouble("shot-seconds");
        assertTrue(20 / perSecond >= 8, "without any armour: " + 20 / perSecond + " s");
        assertTrue(t.getDouble("stop-health") >= 6);
        assertEquals(4, t.getInt("count"));
        assertEquals(16, t.getInt("range"));
    }
}
