package fun.cuzzilla.smp.polish.core.race;

import java.util.ArrayList;
import java.util.List;

/**
 * The points of one run on a drift map (docs/DRIFT-PLAN.md § Points), from the server's own poses in the track's coordinates.
 * New road pays, by how deep the slide is and how fast for this car; a combo multiplies it when it is banked. Straightening up
 * banks, a hit, a spin or leaving the road loses what isn't banked. Pure.
 */
public final class DriftScore {
    /** The rules' version: part of the boards' key, so new rules start new boards. */
    public static final int VERSION = 2;

    /** LINK, ZONE: the combo went up by value. GRASS: a trip off the road cost value points (maps with that rule). ENTRY: value points for the way in. BANKED: value points. The LOST ones: value points gone. DONE: the run's total. */
    public enum Kind { ENTRY, LINK, ZONE, GRASS, BANKED, LOST_HIT, LOST_SPIN, LOST_OFF, LOST_RESET, DONE }

    public record Event(Kind kind, double value, double combo) {
        public boolean lost() { return kind.name().startsWith("LOST"); }
    }

    /** What the number does right now, beside a combo's own events: well paid, paid more for the wall, why nothing or little comes in although the car slides, that the combo goes no higher, that it runs out beside the road ({@link Grass}), or that this side isn't deep enough yet to count as a swing ({@link Rules#swung}). */
    public enum State { NONE, DEEP, WALL, SLOW, OLD_ROAD, ONE_SIDE, FULL, GRASS, SHALLOW }

    /**
     * Practice only, where the same ground pays again and circling would never end: a slide held to one side pays in full for {@code full}
     * seconds, then less and less (to 37 % every {@code fade} seconds), until it is swung over. What is already there stays.
     */
    public record OneSide(double full, double fade) {
        public static final OneSide NEVER = new OneSide(Double.POSITIVE_INFINITY, 1);

        /** The share still paid after so many seconds on one side. */
        double pays(double seconds) { return seconds <= full ? 1 : Math.exp((full - seconds) / Math.max(1, fade)); }
    }

    /**
     * A map whose road is one long run: all wheels beside it don't end the slide. They cost {@code once} of what isn't banked and a combo
     * of {@code drop}, and the same again every second out there, where nothing is earned. It counts as a new trip only after
     * {@link #BACK} seconds back on the road, so flickering over the edge isn't paid for twice.
     */
    public record Grass(double once, double second, double drop) {
        static final double BACK = 0.5;
    }

    /** What a map may set for itself: the combo's ceiling, what a swing adds to it, from how many degrees a side counts for one, what leaving the road costs (null: the slide). */
    public record Rules(double most, double step, double swung, Grass grass) {
        public Rules(double most) { this(most, LINK, SWUNG, null); }

        /** Their part of a board's key: other rules are another board. Without a step or a grass rule of its own a map's key is what it was before there were any. */
        public String key() {
            return ":x" + most + (step == LINK ? "" : ":s" + step) + (swung == SWUNG ? "" : ":a" + swung) + (grass == null ? "" : ":g" + grass.once + "/" + grass.second + "/" + grass.drop);
        }
    }

    /** Under this share of the pay the game says to swing over. */
    static final double TELL = 0.7;

    /** What the driver could do better, for the one tip after the run. */
    public record Sum(double total, double bestSlide, double lostHit, double lostSpin, double lostOff, int links, int zones, int zonesOf,
                      double angle, double pace, double slid, double scale) {
    }

    /**
     * All points are times this where nobody says another number (config race.drift-points.scale), so the hype lines' scores
     * (race.drift-points.lines) feel as in the game they come from: docs/DRIFT-PLAN.md § Points has how far simulated runs get.
     */
    public static final double SCALE = 40;

    /** Degrees: a slide starts, goes on, is a zone counts, is a spin. */
    static final double START = 15, ON = 10, SIDE = 15, SPUN = 100;
    /** Degrees from where the HUD says deep; seconds: a dip that doesn't end the slide, a link's side, the way in. */
    static final double DEEP = 35, DIP = 0.8, HELD = 0.5, ENTRY = 0.7;
    /** Blocks/s under which nothing pays; blocks between two links or two entries; blocks/s of a hit that costs the combo. */
    static final double SLOW = 8, APART = 30, HIT = 3;
    /** The combo's ceiling where nobody says another (config race.drift-points.combo-most). */
    static final double MOST = 8;
    /** What a swing adds to the combo, and the degrees from which a side counts for one, where nobody says another number. */
    public static final double LINK = 0.5, SWUNG = 20;
    static final double ZONE = 0.5, WALL = 1.5, WALL_NEAR = 1.5, FASTEST = 1.25, ENTRY_PAY = 0.4;
    /** Degrees from which the way in pays: gas and a key alone slip out to about 20. */
    static final double ENTRY_FROM = 22;
    private static final double[] AT = {10, 20, 25, 30, 35, 43}, PAYS = {0, 0, 1.4, 3, 4, 5};

    /** Points a block at this many degrees, before the scale. */
    static double depth(double degrees) {
        double a = Math.abs(degrees);
        if (a <= AT[0]) return 0;
        for (int i = 1; i < AT.length; i++)
            if (a < AT[i]) return PAYS[i - 1] + (PAYS[i] - PAYS[i - 1]) * (a - AT[i - 1]) / (AT[i] - AT[i - 1]);
        return PAYS[PAYS.length - 1];
    }

    /** For the way in: how fast they threw it in and how far it came round; before the scale. */
    static double entryPay(double speed, double most) { return ENTRY_PAY * speed * Math.max(0, Math.min(60, most) - ENTRY_FROM); }

    private final BuiltTrack t;
    private final double own, from, to;                           // (along the road from its first point, like the file)
    private final List<TrackSpec.Zone> zones;
    private final double[] zoneBest;

    private boolean begun, done;
    private double last = Double.NaN, paid;                     // the last pose's time; the road paid up to here
    private boolean sliding;
    private double running, combo = 1, dip, began, beganSpeed, beganMost;
    private boolean entered;
    private int side;                                           // of the slide now (+1, -1), and the last side held long enough
    private int heldSide;
    private double sideFor, lastLink, lastEntry = Double.NEGATIVE_INFINITY;
    private boolean wall;
    private double angle, gone, px, pz, old;
    private State state = State.NONE;
    /** Practice: no start, no end, anywhere it can be driven, and the same ground pays again. */
    private final boolean free;
    private final OneSide rule;
    private final double most, scale, step, swung;
    /** null: all wheels off the road lose the slide. */
    private final Grass grass;
    private boolean trip;
    private double backFor;
    /** Seconds on a side that isn't the last one held, sideways but not as far as this map asks for a swing. */
    private double shallow;
    private double same;                                        // seconds since the slide began or was last swung over
    // the run
    private double total, best, lostHit, lostSpin, lostOff, slid, angles, paces;
    private int links;

    /** {@code own}: this car's own drift speed (CarSpec.Drift.pace), so the board of all cars is fair. */
    public DriftScore(BuiltTrack t, double own) { this(t, own, false, OneSide.NEVER, MOST, SCALE); }

    /** {@code free}: practice (The Lot): every block driven sideways pays, on the road or beside it, and the run never ends. {@code scale}: all points are times this. */
    public DriftScore(BuiltTrack t, double own, boolean free, OneSide rule, double most, double scale) { this(t, own, free, rule, new Rules(most), scale); }

    public DriftScore(BuiltTrack t, double own, boolean free, OneSide rule, Rules rules, double scale) {
        this.t = t;
        this.own = own;
        this.free = free;
        this.rule = rule;
        this.most = Math.max(1, rules.most);
        this.scale = scale > 0 ? scale : SCALE;
        this.step = rules.step > 0 ? rules.step : LINK;
        this.swung = rules.swung > 0 ? rules.swung : SWUNG;
        this.grass = rules.grass;
        this.from = t.gates(BuiltTrack.GateKind.START).get(0).s();
        this.to = t.gates(BuiltTrack.GateKind.FINISH).get(0).s();
        this.zones = t.spec.zones;
        this.zoneBest = new double[zones.size()];
        this.paid = from;
        this.lastLink = Double.NEGATIVE_INFINITY;
    }

    /** Not banked yet, without the combo. */
    public double running() { return running; }
    /** What banking now would bring: the number on the screen. */
    public double stake() { return Math.rint(running * combo); }
    public double combo() { return combo; }
    public double scale() { return scale; }
    public Rules rules() { return new Rules(most, step, swung, grass); }
    public double total() { return total; }
    public boolean sliding() { return sliding; }
    public boolean begun() { return begun; }
    public boolean done() { return done; }
    /** Degrees, + = the nose to the right of the way it goes. */
    public double angle() { return angle; }
    public State state() { return state; }
    /** In the well-paid part of the angle. */
    public boolean deep() { return sliding && state != State.GRASS && Math.abs(angle) >= DEEP; }

    public Sum sum() {
        int hit = 0;
        for (double z : zoneBest) if (z > 0) hit++;
        return new Sum(total, best, lostHit, lostSpin, lostOff, links, hit, zoneBest.length, slid > 0 ? angles / slid : 0, slid > 0 ? paces / slid : 0, slid, scale);
    }

    /**
     * One pose: server time, the car's middle and speed, its yaw (Minecraft degrees), its wheels' and its two rear corners' ground points
     * (x, z), and the closing speed of a hit since the last pose (0 = none).
     */
    public List<Event> pose(double time, double x, double z, double vx, double vz, double yaw, double[][] wheels, double[][] tail, double hit) {
        List<Event> out = new ArrayList<>(2);
        double dt = Double.isNaN(last) ? 0 : Math.max(0, time - last);
        last = time;
        if (done) return out;
        double speed = Math.hypot(vx, vz), rad = Math.toRadians(yaw), fx = -Math.sin(rad), fz = Math.cos(rad);
        angle = speed < 1 ? 0 : Math.toDegrees(Math.atan2(vx * fz - vz * fx, vx * fx + vz * fz));
        BuiltTrack.Sample at = t.nearestSample(x, z);
        double step = dt > 0 ? Math.min(Math.hypot(x - px, z - pz), 1 + 1.5 * speed * dt) : 0;
        px = x;
        pz = z;
        gone += step;
        double along = free ? gone : at.s();
        if (free) begun = true;
        if (!begun) {
            if (along < from || along > from + 40) return out;
            begun = true;
        }
        // new road, once and forwards; a jump of the nearest point (another stretch close by) is no road driven
        double road = Math.max(0, Math.min(along - paid, 1 + 1.5 * speed * dt));
        boolean jumped = along - paid > 25 + 1.5 * speed * dt;
        if (jumped) road = 0;
        else paid = Math.max(paid, along);
        if (free) road = step;

        double a = Math.abs(angle);
        wall = false;
        boolean beside = false;
        old = !free && a >= START && speed >= SLOW && road == 0 ? old + dt : 0;
        if (sliding && hit > HIT) lose(out, Kind.LOST_HIT);
        else if (sliding && a > SPUN && speed > 3) lose(out, Kind.LOST_SPIN);
        else if (sliding && grass == null && off(wheels)) lose(out, Kind.LOST_OFF);
        else if (!sliding) {
            if (a >= START && a <= SPUN && speed >= SLOW && !off(wheels) && hit <= HIT) {
                sliding = true;
                running = 0;
                combo = 1;
                dip = 0;
                began = time;
                beganSpeed = speed;
                beganMost = a;
                entered = along - lastEntry < APART;
                side = 0;
                heldSide = 0;
                sideFor = 0;
                same = 0;
                trip = false;
                shallow = 0;
            }
        } else {
            same += dt;
            beside = grass != null && off(wheels);
            if (beside) beside(out, dt);
            else if (trip && (backFor += dt) >= Grass.BACK) trip = false;
            if (a < ON || speed < SLOW) {
                dip += dt;
                if (dip > DIP) bank(out);
            } else if (beside) {
                dip = 0;
            } else {
                dip = 0;
                double pace = Math.min(FASTEST, speed / own);
                wall = nearWall(tail);
                running += scale * rule.pays(same) * road * depth(a) * pace * (wall ? WALL : 1);
                slid += road;
                angles += road * a;
                paces += road * pace;
            }
            boolean almost = swung > SWUNG && !beside && a >= START && a < swung && heldSide != (int) Math.signum(angle);
            shallow = almost ? shallow + dt : 0;
            if (sliding && !beside) {
                if (!entered) {
                    beganMost = Math.max(beganMost, a);
                    if (time - began >= ENTRY) {
                        entered = true;
                        lastEntry = along;
                        double pay = scale * entryPay(beganSpeed, beganMost);
                        running += pay;
                        out.add(new Event(Kind.ENTRY, pay, combo));
                    }
                }
                link(out, a, along, dt);
                zone(out, wheels);
            }
        }
        state = sliding && beside ? State.GRASS : a >= START && a <= SPUN && speed > 3 && speed < SLOW ? State.SLOW : !sliding || a < ON ? State.NONE
                : old > 0.7 ? State.OLD_ROAD : rule.pays(same) < TELL ? State.ONE_SIDE : shallow > HELD ? State.SHALLOW : wall ? State.WALL : combo >= most ? State.FULL : a >= DEEP ? State.DEEP : State.NONE;
        if (!free && along >= to) {
            if (sliding) bank(out);
            done = true;
            out.add(new Event(Kind.DONE, total, 1));
        }
        return out;
    }

    /** All wheels beside the road, on a map where that doesn't end the slide. */
    private void beside(List<Event> out, double dt) {
        double was = stake();
        if (!trip) {
            running *= 1 - grass.once;
            combo = Math.max(1, combo - grass.drop);
        }
        running *= Math.max(0, 1 - grass.second * dt);
        combo = Math.max(1, combo - grass.drop * dt);
        lostOff += was - stake();
        if (!trip) out.add(new Event(Kind.GRASS, was - stake(), combo));
        trip = true;
        backFor = 0;
        sideFor = 0;                                            // (no swing, corner or way in is earned out there)
        entered = true;
    }

    private void link(List<Event> out, double a, double along, double dt) {
        int now = a >= swung ? (int) Math.signum(angle) : 0;
        if (now == 0) return;                                   // (crossing over: the time on a side stays as it is)
        if (now != side) {
            side = now;
            sideFor = 0;
        }
        sideFor += dt;
        if (sideFor < HELD || heldSide == side) return;
        boolean swung = heldSide != 0;
        heldSide = side;
        if (swung) same = 0;
        if (!swung || along - lastLink < APART) return;
        lastLink = along;
        links++;
        up(out, Kind.LINK, step);
    }

    /** The wheel deepest in the painted strip counts: what a driver sees themselves clip. */
    private void zone(List<Event> out, double[][] wheels) {
        if (zones.isEmpty() || Math.abs(angle) < SIDE) return;
        for (int i = 0; i < zones.size(); i++) {
            TrackSpec.Zone q = zones.get(i);
            double in = 0;
            for (double[] w : wheels) {
                BuiltTrack.Sample at = t.nearestSample(w[0], w[1]);
                double left = (w[0] - at.x()) * at.hz() - (w[1] - at.z()) * at.hx();
                if (at.s() >= q.from() && at.s() <= q.to()) in = Math.max(in, Math.min(1, ((q.left() ? left : -left) - at.width() / 2 + q.depth()) / (q.depth() - 1)));
            }
            if (in <= zoneBest[i]) continue;
            // it grows as they go deeper, in steps worth showing
            double more = ZONE * (in - zoneBest[i]);
            if (more < 0.1 && in < 1) continue;
            zoneBest[i] = in;
            up(out, Kind.ZONE, more);
        }
    }

    private void up(List<Event> out, Kind why, double by) {
        double was = combo;
        combo = Math.min(most, combo + by);
        if (combo > was) out.add(new Event(why, combo - was, combo));
    }

    private void bank(List<Event> out) {
        double p = stake();
        total += p;
        best = Math.max(best, p);
        out.add(new Event(Kind.BANKED, p, combo));
        clear();
    }

    private void lose(List<Event> out, Kind why) {
        double p = stake();
        switch (why) {
            case LOST_HIT -> lostHit += p;
            case LOST_SPIN -> lostSpin += p;
            default -> lostOff += p;
        }
        out.add(new Event(why, p, combo));
        clear();
    }

    private void clear() {
        sliding = false;
        running = 0;
        combo = 1;
    }

    /** The car was put back on the road: what isn't banked is gone, the run goes on. */
    public List<Event> reset() {
        List<Event> out = new ArrayList<>(1);
        if (sliding) lose(out, Kind.LOST_RESET);
        last = Double.NaN;
        return out;
    }

    private boolean off(double[][] wheels) {
        for (double[] w : wheels) if (free ? t.allowed(w[0], w[1]) : t.onTrack(w[0], w[1])) return false;
        return true;
    }

    private boolean nearWall(double[][] tail) {
        for (double[] c : tail)
            for (double dx = -WALL_NEAR; dx <= WALL_NEAR; dx += WALL_NEAR / 2)
                for (double dz = -WALL_NEAR; dz <= WALL_NEAR; dz += WALL_NEAR / 2)
                    if (dx * dx + dz * dz <= WALL_NEAR * WALL_NEAR && t.kind(c[0] + dx, c[1] + dz) == BuiltTrack.Kind.BARRIER) return true;
        return false;
    }
}
