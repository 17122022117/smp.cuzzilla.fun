package fun.cuzzilla.smp.polish.core;

import fun.cuzzilla.smp.polish.core.GunMath.Armour;
import fun.cuzzilla.smp.polish.core.GunMath.Bucket;
import fun.cuzzilla.smp.polish.core.GunMath.Spec;
import fun.cuzzilla.smp.polish.core.GunMath.Target;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The balance targets of docs/GUNS-PLAN.md, checked against the SHIPPED config.yml numbers: retuning a gun so it breaks
 * one of these makes the build fail, which is the point (the owner's old servers had a pistol that killed a wither).
 */
class GunMathTest {
    static final double E = 1e-9;
    static final double HP = 20;
    static final Target BARE = Target.BARE;
    static final Target IRON = new Target(15, 0, 0, 0, false);
    static final Target DIAMOND_P4 = new Target(20, 8, 16, 0, false);        // full diamond, Protection IV on all 4
    static final Target NETHERITE_P4 = new Target(20, 12, 16, 0, false);
    static final Target DIAMOND_PP4 = new Target(20, 8, 0, 16, false);       // Projectile Protection IV on all 4
    static final Target WITHER = new Target(4, 0, 0, 0, true);               // the wither has 4 armour

    static YamlConfiguration cfg;
    static Armour armour;
    static double boss;
    static Map<String, Spec> guns = new HashMap<>();

    static {
        try (var in = new InputStreamReader(GunMathTest.class.getResourceAsStream("/config.yml"), StandardCharsets.UTF_8)) {
            cfg = YamlConfiguration.loadConfiguration(in);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        ConfigurationSection a = cfg.getConfigurationSection("guns.armour");
        armour = new Armour(a.getDouble("per-point"), a.getDouble("per-toughness"), a.getDouble("cap"), a.getDouble("per-epf"),
                a.getDouble("epf-cap"), a.getInt("projectile-epf-weight"));
        boss = cfg.getDouble("guns.boss-multiplier");
        ConfigurationSection list = cfg.getConfigurationSection("guns.list");
        for (String id : list.getKeys(false)) {
            Map<String, Object> v = new HashMap<>(list.getConfigurationSection(id).getValues(false));
            v.replaceAll((k, x) -> x instanceof ConfigurationSection cs ? cs.getValues(false) : x);
            guns.put(id, GunMath.spec(id, v));
        }
    }

    static Spec g(String id) {
        Spec s = guns.get(id);
        assertNotNull(s, id);
        return s;
    }

    static int stk(String id, Target t, boolean head) {
        return GunMath.shotsToKill(g(id), armour, t, 5, head, HP, boss);
    }

    static double ttk(String id, Target t) {
        return GunMath.ttk(g(id), armour, t, 5, false, HP, boss);
    }

    // ------------------------------------------------------------------ the balance table

    @Test void unarmouredTargets() {
        assertEquals(4, stk("glock_17", BARE, false), "pistol: 4 body");
        assertEquals(2, stk("glock_17", BARE, true), "pistol: 2 head");
        assertTrue(ttk("m4a1", BARE) >= 0.3 && ttk("m4a1", BARE) <= 0.5, "m4 bare ttk " + ttk("m4a1", BARE));
        assertEquals(1, stk("ai_awp", BARE, false), "sniper: 1 body");
        assertEquals(1, stk("m870", BARE, false), "pump shotgun up close: 1 shot, every pellet on");
    }

    @Test void diamondProtectionFourTargets() {
        double m4 = ttk("m4a1", DIAMOND_P4);
        assertTrue(m4 >= 1.0 && m4 <= 1.45, "m4 vs diamond P4 ttk " + m4);
        int pistol = stk("glock_17", DIAMOND_P4, false);
        assertTrue(pistol >= 9 && pistol <= 11, "pistol vs diamond P4: " + pistol);
        assertEquals(2, stk("ai_awp", DIAMOND_P4, false), "sniper: 2 body on diamond");
        assertEquals(1, stk("ai_awp", DIAMOND_P4, true), "sniper: 1 head on diamond");
    }

    @Test void netheriteIsAboutFifteenPercentTougherThanDiamond() {
        for (String id : new String[] {"m4a1", "ak47", "hk_mp5a5", "m249", "glock_17"}) {
            double ratio = ttk(id, NETHERITE_P4) / ttk(id, DIAMOND_P4);
            assertTrue(ratio >= 1.05 && ratio <= 1.3, id + " netherite/diamond " + ratio);
        }
        assertEquals(2, stk("ai_awp", NETHERITE_P4, false), "a sniper still 2-shots netherite");
        assertEquals(1, stk("ai_awp", NETHERITE_P4, true));
    }

    @Test void projectileProtectionIsTheAntiGunEnchant() {
        for (String id : new String[] {"m4a1", "glock_17", "mk14"}) {
            assertTrue(ttk(id, DIAMOND_PP4) >= ttk(id, DIAMOND_P4) * 1.2, id + ": projectile protection must matter");
        }
    }

    @Test void armourAlwaysMatters() {
        for (String id : guns.keySet()) {
            if (g(id).tier().equals("dm")) continue;
            assertTrue(stk(id, IRON, false) >= stk(id, BARE, false), id + " iron");
            assertTrue(stk(id, DIAMOND_P4, false) > stk(id, BARE, false), id + " diamond must take more hits than bare");
        }
    }

    @Test void aPistolNeverKillsAWitherCheaply() {
        // the wither: 300 HP and the armour phase blocks bullets entirely below half health; even ignoring that, the
        // first half alone must cost a pistol at least 2 stacks of ammo
        int half = GunMath.shotsToKill(g("glock_17"), armour, WITHER, 5, false, 150, boss);
        assertTrue(half >= 128, "pistol shots for half a wither: " + half);
        for (String id : guns.keySet()) {
            if (g(id).tier().equals("dm")) continue;
            Spec s = g(id);
            double perMag = GunMath.damage(s, armour, WITHER, 5, false, boss) * Math.max(1, s.pellets()) * s.mag();
            assertTrue(perMag <= 75, id + ": one magazine takes " + perMag + " of the wither's 300 HP (max a quarter)");
        }
    }

    @Test void bossesTakeAFraction() {
        Spec m4 = g("m4a1");
        double normal = GunMath.damage(m4, armour, new Target(4, 0, 0, 0, false), 5, false, boss);
        double vsBoss = GunMath.damage(m4, armour, WITHER, 5, false, boss);
        assertEquals(normal * boss, vsBoss, E);
    }

    @Test void everyGunHasSaneNumbers() {
        assertEquals(38, guns.size(), "roster = client/guns.json");
        for (Spec s : guns.values()) {
            assertTrue(s.damage() > 0 && s.rpm() > 0 && s.mag() > 0 && s.range() > 0, s.id());
            assertTrue(s.spreadAds() <= s.spreadHip(), s.id() + ": aiming must tighten the spread");
            assertTrue(s.falloffMin() > 0 && s.falloffMin() <= 1, s.id());
            assertTrue(s.pen() >= 0 && s.pen() <= 1, s.id());
        }
    }

    @Test void everyClassStaysInItsBand() {
        // vs full diamond Protection IV (the armour friends will actually wear), every hit on the body at 5 blocks
        for (Spec s : guns.values()) {
            String cls = String.valueOf(rawClass(s.id()));
            double t = ttk(s.id(), DIAMOND_P4);
            int n = stk(s.id(), DIAMOND_P4, false);
            switch (cls) {
                case "ar", "battle", "smg", "lmg" -> assertTrue(t >= 0.8 && t <= 1.9, s.id() + " (" + cls + ") ttk " + t);
                case "pistol" -> assertTrue(n >= 7 && n <= 13, s.id() + " shots " + n);
                case "hand", "dmr" -> assertTrue(n >= 3 && n <= 7, s.id() + " shots " + n);
                case "bolt", "sniper" -> assertTrue(n >= 2 && n <= 3, s.id() + " body shots " + n);
                case "pump", "semishot", "autoshot" -> assertTrue(n >= 2 && n <= 6, s.id() + " point-blank shots " + n);
                default -> assertEquals("dm", s.tier(), s.id() + ": only deathmatch guns are classless");
            }
            if (!s.tier().equals("dm") && !cls.equals("bolt") && !cls.equals("sniper")) {
                assertTrue(n >= 2, s.id() + ": nothing but a sniper kills diamond in one shot");
            }
        }
    }

    @Test void shotgunsFallOffHard() {
        for (String id : new String[] {"m870", "spas_12", "m1014", "aa12", "db_short"}) {
            int close = GunMath.shotsToKill(g(id), armour, BARE, 4, false, HP, boss);
            int far = GunMath.shotsToKill(g(id), armour, BARE, 25, false, HP, boss);
            assertTrue(far >= close * 2, id + ": 25 blocks must take at least twice the shots of 4 blocks");
        }
    }

    static Object rawClass(String id) {
        return cfg.getConfigurationSection("guns.list").getConfigurationSection(id).get("class");
    }

    // ------------------------------------------------------------------ formulas

    @Test void falloffIsFlatThenLinearThenFloored() {
        Spec p = g("glock_17");   // 20 → 40, min 0.6
        assertEquals(1, GunMath.falloff(p, 10), E);
        assertEquals(1, GunMath.falloff(p, 20), E);
        assertEquals(0.8, GunMath.falloff(p, 30), E);
        assertEquals(0.6, GunMath.falloff(p, 40), E);
        assertEquals(0.6, GunMath.falloff(p, 400), E);
        Spec flat = GunMath.spec("x", Map.of("falloff-start", 10, "falloff-end", 10));
        assertEquals(1, GunMath.falloff(flat, 100), E, "no falloff band = none");
    }

    @Test void armourFactorPieces() {
        Armour a = new Armour(0.02, 0.01, 0.6, 0.03, 0.5, 2);
        assertEquals(1, GunMath.armourFactor(a, BARE, 0), E);
        assertEquals(1 - 0.4, GunMath.armourFactor(a, new Target(20, 0, 0, 0, false), 0), E);
        assertEquals(1 - 0.4 * 0.5, GunMath.armourFactor(a, new Target(20, 0, 0, 0, false), 0.5), E, "pen halves the armour part");
        assertEquals(1 - 0.6, GunMath.armourFactor(a, new Target(40, 10, 0, 0, false), 0), E, "armour capped");
        assertEquals(1 - 0.3, GunMath.armourFactor(a, new Target(0, 0, 10, 0, false), 0), E);
        assertEquals(1 - 0.3, GunMath.armourFactor(a, new Target(0, 0, 0, 5, false), 0), E, "projectile protection counts double");
        assertEquals(0.5, GunMath.armourFactor(a, new Target(0, 0, 40, 0, false), 0), E, "enchants capped");
        assertEquals(1, GunMath.armourFactor(a, new Target(20, 0, 0, 0, false), 1.5), E, "pen clamps to 1");
    }

    @Test void ttkCountsIntervalsAfterTheFirstShot() {
        Spec s = GunMath.spec("t", Map.of("damage", 5, "rpm", 600));
        assertEquals(4, GunMath.shotsToKill(s, armour, BARE, 1, false, 20, boss));
        assertEquals(0.3, GunMath.ttk(s, armour, BARE, 1, false, 20, boss), 1e-6);
        Spec none = GunMath.spec("n", Map.of("damage", 0));
        assertEquals(Integer.MAX_VALUE, GunMath.shotsToKill(none, armour, BARE, 1, false, 20, boss));
        assertEquals(Double.POSITIVE_INFINITY, GunMath.ttk(none, armour, BARE, 1, false, 20, boss));
        Spec stopped = GunMath.spec("z", Map.of("rpm", 0));
        assertTrue(stopped.intervalMs() > 1_000_000_000L);
    }

    static final double BURST = cfg.getDouble("guns.burst"), BURST_MS = cfg.getDouble("guns.burst-ms");

    @Test void bucketAllowsTheRateAndASmallBurstOnly() {
        Spec s = GunMath.spec("t", Map.of("rpm", 600));       // 100 ms
        Bucket b = Bucket.fresh(0);
        b = b.shoot(s, 0, 2, 300);
        assertTrue(b.ok());
        b = b.shoot(s, 10, 2, 300);
        assertFalse(b.ok(), "10 ms later: too fast");
        b = b.shoot(s, 100, 2, 300);
        assertTrue(b.ok());
        // a 1 s pause banks at most `burst` shots
        b = b.shoot(s, 1100, 2, 300);
        assertTrue(b.ok());
        b = b.shoot(s, 1101, 2, 300);
        assertTrue(b.ok(), "the second banked shot");
        b = b.shoot(s, 1102, 2, 300);
        assertFalse(b.ok(), "no third");
        Spec stopped = GunMath.spec("z", Map.of("rpm", 0));
        assertFalse(new Bucket(0, 0, true).shoot(stopped, 100000, 2, 300).ok());
    }

    /**
     * The slack is time, not shots (hard-test phase 2026-12-22). Counted in whole shots, a paused bolt-action banked a
     * second round, and one bucket serves all of a player's guns: a modified client landed two sniper shots in the same
     * millisecond, from one rifle or from two in neighbouring slots (the AWP kills a bare player with one).
     */
    @Test void aPausedBoltActionNeverFiresTwiceAtOnce() {
        assertTrue(BURST >= 2 && BURST_MS > 0 && BURST_MS <= 500, "shipped: guns.burst " + BURST + ", guns.burst-ms " + BURST_MS);
        for (String id : new String[] {"ai_awp", "kar98", "m700", "m107", "m870", "spas_12", "rpg7"}) {
            Spec bolt = g(id);
            long i = bolt.intervalMs();
            Bucket b = Bucket.fresh(0).shoot(bolt, 0, BURST, BURST_MS);
            b = b.shoot(bolt, 60_000, BURST, BURST_MS);
            assertTrue(b.ok(), id + ": the shot after a long pause");
            assertFalse(b.shoot(bolt, 60_001, BURST, BURST_MS).ok(), id + ": the same gun again, 1 ms later");
            assertFalse(b.shoot(g("ai_awp"), 60_001, BURST, BURST_MS).ok(), id + ": or a sniper rifle from the next slot");
            assertFalse(b.shoot(bolt, 60_000 + i - (long) BURST_MS - 20, BURST, BURST_MS).ok(), id + ": still too early");
            assertTrue(b.shoot(bolt, 60_000 + i - (long) BURST_MS + 5, BURST, BURST_MS).ok(), id + ": early by the slack: allowed");
            Bucket whole = Bucket.fresh(0).shoot(bolt, 0, BURST, 1e9).shoot(bolt, 60_000, BURST, 1e9);
            assertTrue(whole.shoot(bolt, 60_001, BURST, 1e9).ok(), id + ": (what whole banked shots allowed)");
        }
    }

    /**
     * What the time slack costs an honest player: nothing. Every shipped gun, fired as fast as its client lets it (one
     * shot per interval), each shot held up on the way by anything up to the slack (so some arrive that much early
     * after a late one): none is refused. For a fast gun the slack is what it always was, one whole interval.
     */
    @Test void honestFireAtFullRateIsNeverRefused_everyGun_withJitter() {
        java.util.Random rnd = new java.util.Random(20261222);
        for (Spec s : guns.values()) {
            long i = s.intervalMs();
            double jitter = Math.min(BURST_MS, (BURST - 1) * i) - 1;
            for (int round = 0; round < 50; round++) {
                Bucket b = Bucket.fresh(-i);
                long last = Long.MIN_VALUE;
                for (int k = 0; k < 60; k++) {
                    long sent = 1000 + k * i;
                    long arrives = Math.max(last, sent + (long) (rnd.nextDouble() * jitter));   // in order, like TCP
                    last = arrives;
                    b = b.shoot(s, arrives, BURST, BURST_MS);
                    assertTrue(b.ok(), s.id() + " shot " + k + " (round " + round + ") refused with " + jitter + " ms of jitter, " + b);
                }
            }
        }
    }

    /** A fast gun (most of them) is judged exactly as before, whatever arrives, honest or not: the same answers. */
    @Test void fastGunsAreJudgedExactlyAsBefore() {
        java.util.Random rnd = new java.util.Random(7);
        int fast = 0;
        for (Spec s : guns.values()) {
            if (s.intervalMs() > BURST_MS / (BURST - 1)) continue;
            fast++;
            Bucket now = Bucket.fresh(0), before = Bucket.fresh(0);
            long t = 0;
            for (int k = 0; k < 2000; k++) {
                t += rnd.nextInt(4) == 0 ? rnd.nextInt(3000) : rnd.nextInt((int) s.intervalMs() * 2);
                now = now.shoot(s, t, BURST, BURST_MS);
                before = before.shoot(s, t, BURST, 1e9);
                assertEquals(before, now, s.id() + " at " + t);
            }
        }
        assertTrue(fast >= 25, "every automatic and every pistol: " + fast + " of " + guns.size());
        assertTrue(g("m4a1").intervalMs() <= BURST_MS / (BURST - 1) && g("glock_17").intervalMs() <= BURST_MS / (BURST - 1));
    }

    @Test void anEyeThatIsNotANumberIsNotNearAnything() {
        assertTrue(GunMath.eyeNear(10, 64, 10, 10.5, 64.5, 10.5, 1.5));
        assertFalse(GunMath.eyeNear(10, 64, 10, 12, 64, 10, 1.5));
        for (double bad : new double[] {Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
            assertFalse(GunMath.eyeNear(bad, 64, 10, 10, 64, 10, 1.5), "x " + bad);
            assertFalse(GunMath.eyeNear(10, bad, 10, 10, 64, 10, 1.5), "y " + bad);
            assertFalse(GunMath.eyeNear(10, 64, bad, 10, 64, 10, 1.5), "z " + bad);
        }
        assertFalse(GunMath.aimPlausible(Float.NaN, 0, 0, 0, 25));
        assertFalse(GunMath.aimPlausible(0, Float.NaN, 0, 0, 25));
    }

    @Test void aimPlausibility() {
        assertTrue(GunMath.aimPlausible(10, 5, 12, 4, 25));
        assertTrue(GunMath.aimPlausible(179, 0, -179, 0, 25), "wraps around ±180");
        assertFalse(GunMath.aimPlausible(90, 0, 0, 0, 25));
        assertFalse(GunMath.aimPlausible(0, 80, 0, 10, 25));
        assertEquals(-170, GunMath.wrap(190), E);
        assertEquals(170, GunMath.wrap(-190), E);
    }

    @Test void rewindIsCapped() {
        assertEquals(0, GunMath.rewindTicks(0, 200));
        assertEquals(2, GunMath.rewindTicks(100, 200));
        assertEquals(4, GunMath.rewindTicks(1000, 200));
        assertEquals(0, GunMath.rewindTicks(-5, 200));
    }

    @Test void directionsAreDeterministicAndInsideTheSpread() {
        double[] a = GunMath.direction(30, -10, 2, 42, 3);
        double[] b = GunMath.direction(30, -10, 2, 42, 3);
        assertArrayEquals(a, b, E);
        double[] straight = GunMath.direction(30, -10, 0, 42, 0);
        for (int i = 0; i < 200; i++) {
            double[] d = GunMath.direction(30, -10, 2, i, i);
            double len = Math.sqrt(d[0] * d[0] + d[1] * d[1] + d[2] * d[2]);
            assertEquals(1, len, 1e-9);
            double dot = d[0] * straight[0] + d[1] * straight[1] + d[2] * straight[2];
            assertTrue(Math.toDegrees(Math.acos(Math.min(1, dot))) <= 2.01, "inside the cone");
        }
        double[] south = GunMath.direction(0, 0, 0, 1, 0);   // yaw 0 = +z in Minecraft
        assertEquals(1, south[2], 1e-9);
        double[] up = GunMath.direction(0, -90, 0, 1, 0);    // pitch -90 = straight up
        assertEquals(1, up[1], 1e-9);
    }

    @Test void rayBoxHitsAndMisses() {
        assertEquals(4, GunMath.rayBox(0, 0, 0, 1, 0, 0, 4, -1, -1, 5, 1, 1), E);
        assertEquals(-1, GunMath.rayBox(0, 0, 0, -1, 0, 0, 4, -1, -1, 5, 1, 1), E, "behind");
        assertEquals(-1, GunMath.rayBox(0, 5, 0, 1, 0, 0, 4, -1, -1, 5, 1, 1), E, "parallel, outside");
        assertEquals(0, GunMath.rayBox(4.5, 0, 0, 1, 0, 0, 4, -1, -1, 5, 1, 1), E, "starting inside");
        assertEquals(-1, GunMath.rayBox(0, 0, 0, 1, 1, 0, 4, -1, -1, 5, 1, 1), E, "passes above");
    }

    @Test void headBand() {
        assertTrue(GunMath.head(1.7, 0, 1.8, 0.28));
        assertFalse(GunMath.head(1.2, 0, 1.8, 0.28));
        assertTrue(GunMath.head(65.31, 64, 65.8, 0.28));
    }

    @Test void specDefaultsAndParsing() {
        Spec d = GunMath.spec("x", Map.of());
        assertEquals("t1", d.tier());
        assertEquals(1, d.pellets());
        assertFalse(d.auto());
        Spec s = GunMath.spec("y", Map.of("auto", true, "ammo", "rifle"));
        assertTrue(s.auto());
        assertEquals("rifle", s.ammo());
    }

    @Test void attachmentsMultiply() {
        Spec m4 = g("m4a1");
        Spec kit = GunMath.withMods(m4, GunMath.combine(java.util.List.of(Map.of("recoil-v", 0.85, "recoil-h", 0.75),
                Map.of("mag", 1.5), Map.of("recoil-v", 0.9))));
        assertEquals(45, kit.mag());
        assertEquals(m4.recoilV() * 0.85 * 0.9, kit.recoilV(), 1e-9);
        assertEquals(m4.recoilH() * 0.75, kit.recoilH(), 1e-9);
        assertEquals(m4.damage(), kit.damage(), 1e-9);
        assertSame(m4, GunMath.withMods(m4, Map.of()));
        assertEquals(1, GunMath.withMods(g("m1911"), Map.of("mag", 0.01)).mag(), "never an empty gun");
    }

    @Test void attachmentKinds() {
        assertEquals("scope", GunMath.kind("scope_acog_ta31", "scope"));
        assertEquals("sight", GunMath.kind("sight_exp3", "scope"));
        assertEquals("silencer", GunMath.kind("muzzle_silencer_ursus", "muzzle"));
        assertEquals("bayonet", GunMath.kind("bayonet_m9", "muzzle"));
        assertEquals("brake", GunMath.kind("muzzle_brake_pioneer", "muzzle"));
        assertEquals("mag2", GunMath.kind("extended_mag_2", "extended_mag/2"));
        assertEquals("mag1", GunMath.kind("light_extended_mag_1", "extended_mag"));
        assertEquals("grip", GunMath.kind("grip_cobra", "grip"));
    }

    @Test void silencedGunsStillWithinTheirClassBands() {
        // a silencer costs 5 % damage: an AR still kills bare in the same number of shots or one more
        Spec m4 = g("m4a1");
        Spec quiet = GunMath.withMods(m4, Map.of("damage", 0.95));
        assertTrue(stk(quiet, BARE) - stk(m4, BARE) <= 1);
    }

    static int stk(Spec s, Target t) {
        return GunMath.shotsToKill(s, armour, t, 5, false, HP, boss);
    }
}
