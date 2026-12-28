package fun.cuzzilla.smp.polish.core;

import java.util.Arrays;
import java.util.Random;
import java.util.stream.IntStream;

/**
 * Whole raids played out second by second, with chance: who wins, with which wall, with an alarm, with turrets. The one model for all
 * of it (docs/BASE-PROTECTION.md § 2, "Who wins"). The clocks are the game's own ({@link Siege}, {@link BaseRaid}); what people do is guessed, so
 * nothing is played with one guess but with many, drawn from what seems sensible ({@link Guess#draw}), and a result is a range.
 * Compare rows and columns; none of them is a forecast.
 */
final class SiegeSim {
    /**
     * From where they shoot at turrets. MIXED and SAFE are the game before turrets shot back (2026-12-28): SAFE = always from where those can't
     * answer (inside the land, over 16 blocks away), MIXED = part of it ({@link Guess#safe}). Now whoever hits a turret is shot at: CLOSE, or
     * FAR = with rifles from 20-48 blocks, where their rounds do a little less.
     */
    enum Where { MIXED, SAFE, FAR, CLOSE }

    /** {@code guard}: how armour softens a turret's round (GunMath); {@code turretDps}: what all turrets together do to one bare player a second. */
    record Setup(int raiders, int defenders, int thick, double hardness, boolean alarm, int turrets, double turretHealth, double turretDps, double guard, Where where) {
        Setup with(boolean a, int t) { return new Setup(raiders, defenders, thick, hardness, a, t, turretHealth, turretDps, guard, where); }
        Setup from(Where w) { return new Setup(raiders, defenders, thick, hardness, alarm, turrets, turretHealth, turretDps, guard, w); }
        Setup outside() { return from(Where.SAFE); }
    }

    /**
     * What nobody knows.
     * @param hit   chance a second that somebody who fights hits (2.5 hearts through armour): two who only fight each other need {@link #duel} seconds
     * @param back  seconds from dying until they are back: 400-500 blocks, and new things
     * @param late  seconds until a defender is there: they are online, not always at home
     * @param hands part of their time a raider digs or hits while a defender is alive; the rest they fight. 0 = the clever way: first the
     *              defenders, then the wall while they are away
     * @param walls how much of the refilling the game allows a defender really does (they fight in between, the wait runs on)
     * @param round part of the put-back blocks that raiders dig around instead of through
     * @param bell  seconds they look for the alarm at most
     * @param sight how much more defenders hit who see raiders through walls
     * @param reach part of the turrets that see the way in at all
     * @param safe  part of the shooting at turrets that is done from where they can't shoot back
     * @param group how often the dead of one side wait for each other and come back together
     */
    record Guess(double hit, double back, double late, double hands, double walls, double round, double bell, double sight, double reach, double safe, double group) {
        static final Guess LOW = new Guess(0.15, 80, 0, 0, 0.4, 0, 0, 1, 0.5, 0, 0), HIGH = new Guess(0.25, 120, 120, 0.5, 1, 1, 170, 1.5, 1, 1, 1);
        static final Guess MIDDLE = mix(() -> 0.5);

        static Guess draw(Random r) { return mix(r::nextDouble); }

        private static Guess mix(java.util.function.DoubleSupplier x) {
            return new Guess(in(LOW.hit, HIGH.hit, x), in(LOW.back, HIGH.back, x), in(LOW.late, HIGH.late, x), in(LOW.hands, HIGH.hands, x), in(LOW.walls, HIGH.walls, x),
                    in(LOW.round, HIGH.round, x), in(LOW.bell, HIGH.bell, x), in(LOW.sight, HIGH.sight, x), in(LOW.reach, HIGH.reach, x), in(LOW.safe, HIGH.safe, x), in(LOW.group, HIGH.group, x));
        }

        private static double in(double a, double b, java.util.function.DoubleSupplier x) { return a + (b - a) * x.getAsDouble(); }
    }

    /** Part of the raids the raiders win: the mean, and between what 80 of 100 guesses lie. */
    record Range(double mean, double low, double high) {
        @Override public String toString() { return String.format("%3.0f (%2.0f-%3.0f)", 100 * mean, 100 * low, 100 * high); }
    }

    static final double HIT_FOR = 5, HEAL = 1, SEEN = 0.35, GUN_DPS = 25;
    static final int IN_TUNNEL = 2, AROUND = 3;               // who can dig at one wall at once; blocks to dig instead of a put-back one
    static final Siege.Config RULES = new Siege.Config(2, 4000, 2.5, 3000, 5 * 60_000, 30 * 60_000, 90_000, 1000);
    /** Before 2026-12-28: every block its full time, always. */
    static final Siege.Config SLOW = new Siege.Config(2, 4000, 2.5, 3000, 5 * 60_000, 30 * 60_000, Long.MAX_VALUE, 1000);
    static final BaseRaid.Config BLOCK = new BaseRaid.Config(8 * 60_000, 30_000, Long.MAX_VALUE / 4, 0.5);

    private static final class Man { double hp = 20; double until; boolean cover; int hurt = -99; double wait; }

    private SiegeSim() {}

    static double wins(Setup s, int games) { return range(RULES, s, Math.max(10, games / 30), 30).mean; }

    static Range range(Siege.Config c, Setup s, int guesses, int each) { return range(c, BLOCK, s, guesses, each); }

    static Range range(Siege.Config c, BaseRaid.Config block, Setup s, int guesses, int each) {
        double[] w = IntStream.range(0, guesses).parallel().mapToDouble(i -> wins(c, block, s, Guess.draw(new Random(i * 104729L + 11)), each, i)).toArray();
        double mean = Arrays.stream(w).average().orElse(0);
        Arrays.sort(w);
        return new Range(mean, w[guesses / 10], w[guesses - 1 - guesses / 10]);
    }

    static double wins(Siege.Config c, BaseRaid.Config block, Setup s, Guess g, int games, long seed) {
        int n = 0;
        for (int i = 0; i < games; i++) if (play(c, block, s, g, new Random(seed * 1_000_003 + i * 7919L + 17))) n++;
        return n / (double) games;
    }

    /** Do the raiders win? */
    static boolean play(Siege.Config c, BaseRaid.Config rules, Setup s, Guess g, Random r) {
        Siege siege = new Siege(c, 0);
        BaseRaid block = new BaseRaid(rules);
        Man[] in = men(s.raiders), out = men(s.defenders);
        for (Man m : out) m.until = r.nextDouble() * 2 * g.late;
        double[] health = new double[(int) Math.round(s.turrets * g.reach)];
        Arrays.fill(health, s.turretHealth);
        int cells = s.thick * 2, wall = cells, back = 0;       // (a way two high: what is left of the wall, what was put back)
        boolean around = false;
        double part = 0, bell = s.alarm ? 10 + r.nextDouble() * g.bell : 0;    // (looking for it, and ten seconds at it)
        double wait = Siege.wallMs(c, s.hardness, false) / 1000.0 / g.walls;
        for (int t = 0; siege.over(t * 1000L) == Siege.End.NONE; t++) {
            int up = 0, home = 0, standing = 0;
            heal(in, t, g, r);
            heal(out, t, g, r);
            for (Man m : in) if (alive(m, t)) up++;
            for (Man m : out) if (alive(m, t)) home++;
            for (double h : health) if (h > 0) standing++;
            for (Man m : out) if (alive(m, t)) {
                if (m.wait <= t && wall + back < cells) { m.wait = t + wait; if (back++ == 0) around = r.nextDouble() < g.round; }   // (one or the other)
                else if (up > 0 && r.nextDouble() < g.hit * (bell > 0 ? g.sight : 1)) hurt(pick(in, t, r), HIT_FOR, t);
            }
            int digs = 0;
            boolean hits = false;
            for (Man m : in) {
                if (!alive(m, t)) continue;
                if (m.cover) { if (m.hp >= 16) m.cover = false; else continue; }
                double seen = SEEN;
                if (home > 0 && r.nextDouble() >= g.hands) { if (r.nextDouble() < g.hit) hurt(pick(out, t, r), HIT_FOR, t); }
                else if (standing > 0) {
                    seen = s.where == Where.SAFE || s.where == Where.MIXED && r.nextDouble() < g.safe ? 0 : 1;        // (to hit it they have to see it)
                    for (int k = 0; k < health.length; k++) if (health[k] > 0) { health[k] -= GUN_DPS * (s.where == Where.FAR ? 0.9 : 1) * 2 * r.nextDouble(); break; }
                } else if (bell > 0) bell -= 1;
                else if (wall + back > 0) {
                    siege.act(t * 1000L);
                    if (++digs <= IN_TUNNEL) part += 1000;
                    else siege.dug(1000);                      // (no room: they dig anywhere until it goes faster)
                } else { seen = 1; hits = true; siege.act(t * 1000L); }
                if (standing > 0 && r.nextDouble() < seen) {
                    hurt(m, s.turretDps * s.guard, t);
                    if (m.hp > 0 && m.hp < 8 && r.nextDouble() < 0.85) m.cover = true;
                }
            }
            while (wall + back > 0) {
                double full = Siege.digMs(c, s.hardness, false), now = Siege.digMs(c, s.hardness, siege.fast());
                double cost = back == 0 ? now : around ? Math.min(full, AROUND * now) : full;
                if (part < cost) break;
                part -= cost;
                if (back == 0) { wall--; siege.dug(cost); } else if (--back > 0) around = r.nextDouble() < g.round;
            }
            if (wall + back == 0) part = 0;
            if (block.step(t * 1000L, hits, true) == BaseRaid.Step.FALLEN) return true;
        }
        return false;
    }

    /** Two who do nothing but fight each other: seconds until one is dead, on average. */
    static double duel(double hit) {
        Random r = new Random(3);
        long sum = 0;
        for (int i = 0; i < 20_000; i++) {
            Man a = new Man(), b = new Man();
            int t = 0;
            for (; a.hp > 0 && b.hp > 0; t++) {
                heal(a, t);
                heal(b, t);
                if (r.nextDouble() < hit) hurt(a, HIT_FOR, t);
                if (r.nextDouble() < hit) hurt(b, HIT_FOR, t);
            }
            sum += t;
        }
        return sum / 20_000.0;
    }

    private static Man[] men(int n) {
        Man[] m = new Man[n];
        for (int i = 0; i < n; i++) m[i] = new Man();
        return m;
    }

    private static boolean alive(Man m, int t) { return m.hp > 0 && t >= m.until; }

    private static void heal(Man[] side, int t, Guess g, Random r) {
        for (Man m : side) if (m.hp <= 0) {
            m.hp = 20;
            m.until = t + g.back;
            m.cover = false;
            if (r.nextDouble() < g.group) for (Man o : side) if (o.until > t) o.until = Math.max(o.until, m.until);
        } else heal(m, t);
    }

    private static void heal(Man m, int t) { if (t - m.hurt > 3) m.hp = Math.min(20, m.hp + HEAL); }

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

    /** Nobody defends: how long until the base block can be hit, in seconds. */
    static double through(Siege.Config c, int thick, double hardness) {
        Siege s = new Siege(c, 0);
        double t = 0;
        for (int i = 0; i < thick * 2; i++) { double ms = Siege.digMs(c, hardness, s.fast()); t += ms; s.dug(ms); }
        return t / 1000;
    }

    /** With and without alarm and turrets, by where the raiders shoot at the turrets from. */
    static void turrets(int[][] sides, double health, double dps, double guard, int guesses, int each) {
        System.out.println("\nobsidian, new digging: plain | alarm | 4 turrets | alarm + 4 turrets || alarm + 4 turrets shot at from 20-48 blocks || before they shot back: some of it from out of their reach | all of it");
        for (int[] n : sides) for (int thick : new int[]{0, 3, 10, 48}) {
            Setup s = new Setup(n[0], n[1], thick, 50, false, 0, health, dps, guard, Where.CLOSE), all = s.with(true, 4);
            System.out.printf("%d:%d %2d thick  %s | %s | %s | %s || %s || %s | %s%n", n[0], n[1], thick, range(RULES, s, guesses, each), range(RULES, s.with(true, 0), guesses, each),
                    range(RULES, s.with(false, 4), guesses, each), range(RULES, all, guesses, each), range(RULES, all.from(Where.FAR), guesses, each),
                    range(RULES, all.from(Where.MIXED), guesses, each), range(RULES, all.from(Where.SAFE), guesses, each));
        }
    }

    /** The tables in the docs. Arguments: what a turret bears, what all of them do to one player a second, what armour lets through. */
    public static void main(String[] a) throws Exception {
        double health = Double.parseDouble(a[0]), dps = Double.parseDouble(a[1]), guard = Double.parseDouble(a[2]);
        int guesses = 200, each = 25;
        System.out.printf("a duel: %.0f s at hit %.2f, %.0f s at %.2f, %.0f s at %.2f%n", duel(Guess.LOW.hit), Guess.LOW.hit, duel(Guess.MIDDLE.hit), Guess.MIDDLE.hit, duel(Guess.HIGH.hit), Guess.HIGH.hit);
        System.out.println("raids won by the raiders in %: mean (80 of 100 guesses lie between)\n\nold > new digging, no alarm, no turrets, obsidian");
        int[][] sides = {{1, 1}, {2, 2}, {3, 3}, {4, 4}, {2, 1}, {1, 2}};
        for (int[] n : sides) for (int thick : new int[]{0, 3, 5, 10, 24, 48, 96}) {
            Setup s = new Setup(n[0], n[1], thick, 50, false, 0, health, dps, guard, Where.CLOSE);
            System.out.printf("%d:%d %2d thick  %s > %s%n", n[0], n[1], thick, range(SLOW, s, guesses, each), range(RULES, s, guesses, each));
        }
        turrets(sides, health, dps, guard, guesses, each);
        System.out.println("\nhow the block's progress falls back: kept for 30 s, then 0.5 of the speed it was made at (the game now) | 30, 0.25 | 60, 0.5 | 60, 0.25 | 120, 0.5 | 120, 0.25; plain, obsidian");
        for (int[] n : sides) for (int thick : new int[]{3, 10, 48}) {
            StringBuilder b = new StringBuilder(String.format("%d:%d %2d thick ", n[0], n[1], thick));
            for (int keep : new int[]{30, 60, 120}) for (double fall : new double[]{0.5, 0.25})
                b.append(" | ").append(range(RULES, new BaseRaid.Config(BLOCK.needMs(), keep * 1000L, BLOCK.graceMs(), fall), new Setup(n[0], n[1], thick, 50, false, 0, health, dps, guard, Where.CLOSE), guesses, 4 * each));
            System.out.println(b);
        }
        System.out.println("\nwhat matters: 2:2, 3 thick, alarm + 4 turrets; one guess at its lowest / highest, the others in the middle");
        Setup s = new Setup(2, 2, 3, 50, true, 4, health, dps, guard, Where.CLOSE);
        System.out.printf("middle %.0f%n", 100 * wins(RULES, BLOCK, s, Guess.MIDDLE, 4000, 1));
        var parts = Guess.class.getRecordComponents();
        Class<?>[] types = new Class<?>[parts.length];
        Arrays.fill(types, double.class);
        for (int i = 0; i < parts.length; i++) {
            double[] w = new double[2];
            for (int k = 0; k < 2; k++) {
                Object[] v = new Object[parts.length];
                for (int j = 0; j < v.length; j++) v[j] = parts[j].getAccessor().invoke(j != i ? Guess.MIDDLE : k == 0 ? Guess.LOW : Guess.HIGH);
                w[k] = 100 * wins(RULES, BLOCK, s, Guess.class.getDeclaredConstructor(types).newInstance(v), 4000, 1);
            }
            System.out.printf("%-6s %3.0f / %3.0f%n", parts[i].getName(), w[0], w[1]);
        }
    }
}
