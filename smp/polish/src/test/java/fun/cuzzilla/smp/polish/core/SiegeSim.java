package fun.cuzzilla.smp.polish.core;

import java.util.Random;

/**
 * A raid played out second by second with chance in it, to compare: the same people against the same walls, with and without an alarm
 * and turrets. What people do is guessed (how often they hit, how long they need to come back), so the difference between two rows says
 * something and one row alone doesn't. {@link SiegeTest} plays the walls exactly.
 */
final class SiegeSim {
    /** {@code guard}: how armour softens a bullet (GunMath); {@code turretDps}: what all turrets together do to one bare player a second. */
    record Setup(int raiders, int defenders, int thick, double hardness, boolean alarm, int turrets, double turretHealth, double turretDps, double guard, boolean safely) {
        Setup with(boolean a, int t) { return new Setup(raiders, defenders, thick, hardness, a, t, turretHealth, turretDps, guard, safely); }
        /** They break the turrets from where those can't shoot back. */
        Setup outside() { return new Setup(raiders, defenders, thick, hardness, alarm, turrets, turretHealth, turretDps, guard, true); }
    }

    static final double HIT = 0.22, HIT_FOR = 5, HEAL = 1, SEEN = 0.35, GUN_DPS = 25;
    static final int BACK = 120;                              // seconds from dying until they are back: 400-500 blocks on foot, and new things

    private static final class Man { double hp = 20; int until; boolean cover; int hurt = -99; }

    static double wins(Setup s, int games) {
        int n = 0;
        for (int i = 0; i < games; i++) if (play(s, new Random(i * 7919L + 17))) n++;
        return n / (double) games;
    }

    /** Do the raiders win? */
    static boolean play(Setup s, Random r) {
        Siege.Config c = SiegeTest.C;
        Man[] in = men(s.raiders), out = men(s.defenders);
        double[] health = new double[s.turrets];
        java.util.Arrays.fill(health, s.turretHealth);
        double left = s.thick * 2, owed = 0, hit = 0;
        double bell = s.alarm ? 10 + r.nextInt(170) : 0;       // looking for it, and ten seconds at it
        for (int t = 0; t < c.totalMs() / 1000; t++) {
            int up = 0, home = 0;
            for (Man m : in) { back(m, t); if (alive(m, t)) up++; }
            for (Man m : out) { back(m, t); if (alive(m, t)) home++; }
            int standing = 0;
            for (double h : health) if (h > 0) standing++;
            // the defenders: half of their time at the walls, the other half they fight; an alarm helps them to find raiders
            double fight = HIT * 0.5 * (bell > 0 && s.alarm ? 1.25 : 1);
            for (Man m : out) if (alive(m, t) && up > 0 && r.nextDouble() < fight * 2 * 0.5) hurt(pick(in, t, r), HIT_FOR, t);
            owed += home * 0.5 * 1000 / Siege.wallMs(c, s.hardness, false);
            if (owed >= 1) { owed -= 1; if (left < s.thick * 2) left += 1; }
            // the raiders: one half fights whoever is there; the others shoot turrets, look for the alarm, dig, hit the block
            int i = 0;
            boolean block = false;
            for (Man m : in) {
                if (!alive(m, t)) continue;
                boolean fights = home > 0 && (up > 1 ? i++ % 2 == 0 : r.nextBoolean());
                if (m.cover) { if (m.hp >= 16) m.cover = false; else continue; }
                double seen = SEEN;
                if (fights) { if (r.nextDouble() < HIT) hurt(pick(out, t, r), HIT_FOR, t); }
                else if (standing > 0) {
                    seen = s.safely ? 0 : 1;                   // (to hit it they have to see it)
                    for (int k = 0; k < health.length; k++) if (health[k] > 0) { health[k] -= GUN_DPS * 2 * r.nextDouble(); break; }
                } else if (bell > 0) bell -= 1;
                else if (left > 0.001) left = Math.max(0, left - 1000 / Siege.digMs(c, s.hardness));
                else { seen = 1; block = true; }
                if (standing > 0 && r.nextDouble() < seen) {
                    hurt(m, s.turretDps * s.guard, t);
                    if (m.hp > 0 && m.hp < 8 && r.nextDouble() < 0.85) m.cover = true;
                }
            }
            if (block && ++hit >= 8 * 60) return true;
        }
        return false;
    }

    private static Man[] men(int n) {
        Man[] m = new Man[n];
        for (int i = 0; i < n; i++) m[i] = new Man();
        return m;
    }

    private static boolean alive(Man m, int t) { return m.hp > 0 && t >= m.until; }

    private static void back(Man m, int t) {
        if (m.hp <= 0) { m.hp = 20; m.until = t + BACK; m.cover = false; }
        else if (t - m.hurt > 3) m.hp = Math.min(20, m.hp + HEAL);
    }

    private static Man pick(Man[] all, int t, Random r) {
        int n = 0;
        for (Man m : all) if (alive(m, t)) n++;
        if (n == 0) return null;
        int k = r.nextInt(n);
        for (Man m : all) if (alive(m, t) && k-- == 0) return m;
        return null;
    }

    private static void hurt(Man m, double d, int t) {
        if (m == null || d <= 0) return;
        m.hp -= d;
        m.hurt = t;
    }

    public static void main(String[] a) {
        double health = Double.parseDouble(a[0]), dps = Double.parseDouble(a[1]);
        System.out.println("health " + health + " dps " + dps + " | plain, alarm, 4 turrets, both, turrets broken from outside");
        for (double guard : new double[]{0.8, 0.47})
            for (int n = 1; n <= 4; n++)
                for (int thick : new int[]{0, 3, 12}) {
                    Setup s = new Setup(n, n, thick, 50, false, 0, health, dps, guard, false);
                    System.out.printf("%s %d v %d, walls %2d: %4.0f %4.0f %4.0f %4.0f %4.0f%n", guard > 0.6 ? "iron   " : "diamond", n, n, thick, 100 * wins(s, 2000), 100 * wins(s.with(true, 0), 2000),
                            100 * wins(s.with(false, 4), 2000), 100 * wins(s.with(true, 4), 2000), 100 * wins(s.with(false, 4).outside(), 2000));
                }
    }
}
