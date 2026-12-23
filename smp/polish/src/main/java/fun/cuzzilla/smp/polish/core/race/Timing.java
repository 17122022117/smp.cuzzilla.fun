package fun.cuzzilla.smp.polish.core.race;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * One car's lap timing from the server's own poses (docs/RACING-PLAN.md § Timing and penalties). Pure: the caller
 * feeds every server step's position with its time ({@link #move}); a gate is crossed when the segment between two
 * consecutive poses crosses its plane, and the crossing time is interpolated along that segment, so the clock is as
 * fine as the physics step and never a client's word.
 *
 * <p>A lap counts only with every gate crossed in order since the start line. Gates are counted as {@code passed}:
 * crossing gate 0 starts the lap (passed 1), then gates 1..n-1 (passed n), then gate 0 again ends it. Crossing a gate
 * backwards says "wrong way"; backing over the last gate passed takes it back (crossing it forward again counts it
 * again, later, so spinning costs time and never gains any). A gate ahead of the expected one says "missed checkpoint":
 * in a race the lap waits for the missed gate (drive back or reset); in time trial ({@code closeMissed}) crossing the
 * line with gates missing closes the lap as invalid and starts the next one, so a trial never gets stuck.
 *
 * <p>A sprint is the same with gate 0 the start and the last gate the finish, run once.
 */
public final class Timing {
    public enum Kind { LAP_START, CHECKPOINT, SECTOR, LAP, MISSED, WRONG_WAY }

    /**
     * Something that happened on this move. {@code time}: when (interpolated); {@code value}: the lap time / sector time
     * / split; {@code delta}: against the best valid lap (NaN without one); {@code gate}, {@code sector}, {@code lap}:
     * which; {@code valid}: a LAP's validity; {@code best}: a new personal best (LAP) or best sector (SECTOR).
     */
    public record Event(Kind kind, double time, int gate, int sector, int lap, double value, double delta, boolean valid, boolean best,
                        String invalid) {
    }

    private final Course course;
    private final Course.Gate[] gates;
    private final boolean closeMissed;
    /** Gate index → sector that ends there (-1 = none). The finish ends the last sector. */
    private final int[] sectorAt;
    private final int sectors;

    private boolean havePose;
    private double px, py, pz, pt;
    private int passed;                 // gates passed this lap, in order (see the class comment)
    private double lapStart = Double.NaN;
    private int laps;                   // laps completed (a sprint: 0 or 1)
    private String invalid;             // why this lap won't count as a record (null = clean)
    private final double[] split;       // this lap: time since the lap's start at each gate passed (index = gate)
    private double[] bestSplit;         // the best valid lap's splits (null = none yet); [finish gate] = the lap
    private final double[] boundary;    // this lap: time since its start at the end of each sector
    private double[] bestBoundary;      // the best valid lap's
    private double bestLap = Double.NaN;
    private final double[] bestSector;  // best sector times this session (valid laps only)
    private double sectorStart;         // time the current sector began
    private int sector;                 // the sector being driven
    private boolean wrongWay;           // said once until the next forward crossing
    private int missedSaid = -1;        // the gate a "missed" was said for (once per gate)
    private double lastDelta = Double.NaN;
    private double[] lastLap;           // the last finished lap's splits ([finish gate] = the lap), null before one

    public Timing(Course course, boolean closeMissed) {
        this.course = course;
        this.gates = course.gates().toArray(new Course.Gate[0]);
        if (gates.length < 2) throw new IllegalArgumentException("a course needs at least 2 gates");
        for (int i = 0; i < gates.length; i++)
            if (gates[i].index() != i) throw new IllegalArgumentException("gate " + i + " has index " + gates[i].index());
        this.closeMissed = closeMissed;
        this.sectorAt = new int[gates.length];
        Arrays.fill(sectorAt, -1);
        int s = 0;
        int finish = finishGate();
        for (int i = 1; i < gates.length; i++) if (gates[i].sector() && i != finish) sectorAt[i] = s++;
        sectorAt[finish] = s++;
        this.sectors = s;
        this.split = new double[gates.length];
        this.bestSector = new double[s];
        this.boundary = new double[s];
        Arrays.fill(boundary, Double.NaN);
        Arrays.fill(bestSector, Double.NaN);
        Arrays.fill(split, Double.NaN);
    }

    private int finishGate() {
        return course.circuit() ? 0 : gates.length - 1;
    }

    /** The gate this car must cross next. */
    public int expected() {
        if (!course.circuit() && passed >= gates.length) return -1;
        return passed % gates.length;
    }

    /**
     * A standing start (races): the clock runs from {@code t} (the lights going out) with the car before the line.
     * Crossing the line then counts as passing it, not as a lap (lap 1 includes the run from the grid to the line).
     */
    public void startClock(double t) {
        lapStart = t;
        sectorStart = t;
        sector = 0;
        passed = 0;
        invalid = null;
        Arrays.fill(split, Double.NaN);
        Arrays.fill(boundary, Double.NaN);
    }

    /** Forget the last pose (the car was placed somewhere: a reset). The move from the old pose never counts. */
    public void teleported() {
        havePose = false;
    }

    /** This lap won't count as a record (track limits, a reset in time trial). The first reason stays. */
    public void invalidate(String reason) {
        if (invalid == null && !Double.isNaN(lapStart)) invalid = reason;
    }

    public String invalid() {
        return invalid;
    }

    public int laps() {
        return laps;
    }

    public int passed() {
        return passed;
    }

    public int sectors() {
        return sectors;
    }

    /** The sector being driven (0-based). */
    public int sector() {
        return sector;
    }

    public double lapStart() {
        return lapStart;
    }

    public double bestLap() {
        return bestLap;
    }

    /** The current lap's time at {@code t} (NaN before the first start). */
    public double lapTime(double t) {
        return Double.isNaN(lapStart) ? Double.NaN : t - lapStart;
    }

    /** The gap to the best valid lap at the last gate passed (NaN without one): the action bar's live delta. */
    public double lastDelta() {
        return lastDelta;
    }

    /** Seed the best lap (a personal best from the records) so deltas mean something from the first lap. */
    public void seedBest(double lap, double[] splits) {
        if (splits == null || splits.length != gates.length || !(lap > 0)) return;
        bestLap = lap;
        bestSplit = splits.clone();
        bestSplit[finishGate()] = lap;
        bestBoundary = new double[sectors];
        for (int g = 0; g < gates.length; g++) if (sectorAt[g] >= 0) bestBoundary[sectorAt[g]] = bestSplit[g];
    }

    public double[] bestSplits() {
        return bestSplit == null ? null : bestSplit.clone();
    }

    /** {@link #move(double, double, double, double)} at height 0 (a flat course). */
    public List<Event> move(double t, double x, double z) {
        return move(t, x, 0, z);
    }

    /** The car is at (x, y, z) at time t (one server step). Returns what happened on the way from the last pose. */
    public List<Event> move(double t, double x, double y, double z) {
        List<Event> out = new ArrayList<>(2);
        if (!havePose || t <= pt) {
            havePose = true;
            px = x;
            py = y;
            pz = z;
            pt = t;
            return out;
        }
        // every gate crossed on this move, in the order along the move (a long move at speed can cross two)
        List<double[]> hits = new ArrayList<>(2);
        for (Course.Gate g : gates) {
            double u = g.crossing(px, py, pz, x, y, z);
            if (!Double.isNaN(u)) hits.add(new double[] {Math.abs(u), g.index(), Math.signum(u)});
        }
        hits.sort((a, b) -> Double.compare(a[0], b[0]));
        for (double[] h : hits) cross((int) h[1], h[2] > 0, pt + h[0] * (t - pt), out);
        px = x;
        py = y;
        pz = z;
        pt = t;
        return out;
    }

    private void cross(int g, boolean forward, double t, List<Event> out) {
        int n = gates.length;
        if (!forward) {
            if (passed >= 1 && (passed - 1) % n == g) {
                passed--;                                          // backed over the last gate passed: it's undone
                split[g] = Double.NaN;
            }
            if (!wrongWay) out.add(new Event(Kind.WRONG_WAY, t, g, -1, laps, Double.NaN, Double.NaN, false, false, null));
            wrongWay = true;
            return;
        }
        wrongWay = false;
        int want = expected();
        if (want < 0) return;                                      // a finished sprint
        if (g != want) {
            boolean ahead = Math.floorMod(g - want, n) < n / 2 + 1 && passed > 0;
            if (closeMissed && course.circuit() && g == 0 && passed > 0) {   // time trial: the line closes the lap anyway
                invalidate("missed checkpoint");
                finishLap(t, out);
                return;
            }
            if (ahead && missedSaid != want) {
                out.add(new Event(Kind.MISSED, t, want, -1, laps, Double.NaN, Double.NaN, false, false, null));
                missedSaid = want;
            }
            return;
        }
        missedSaid = -1;
        if (passed == 0) {                                         // the line, starting a lap (or passed after a standing start)
            if (Double.isNaN(lapStart)) {
                lapStart = t;
                sectorStart = t;
                sector = 0;
                out.add(new Event(Kind.LAP_START, t, 0, -1, laps + 1, 0, Double.NaN, true, false, null));
            }
            split[0] = t - lapStart;
            passed = 1;
            return;
        }
        if (course.circuit() && g == 0) {                          // passed == n: all gates in order, the lap is done
            finishLap(t, out);
            return;
        }
        double sp = ms(t - lapStart);
        split[g] = sp;
        passed++;
        if (!course.circuit() && g == finishGate()) {              // the sprint's finish
            finishLap(t, out);
            return;
        }
        double d = bestSplit == null || Double.isNaN(bestSplit[g]) ? Double.NaN : sp - bestSplit[g];
        if (!Double.isNaN(d)) lastDelta = d;
        out.add(new Event(Kind.CHECKPOINT, t, g, -1, laps + 1, sp, d, invalid == null, false, invalid));
        if (sectorAt[g] >= 0) sectorEnd(g, t, out);
    }

    private void sectorEnd(int g, double t, List<Event> out) {
        int s = sectorAt[g];
        double st = ms(t - sectorStart);
        boundary[s] = ms(t - lapStart);
        double ref = bestBoundary == null ? Double.NaN : bestBoundary[s] - (s == 0 ? 0 : bestBoundary[s - 1]);
        boolean clean = invalid == null;
        boolean best = clean && (Double.isNaN(bestSector[s]) || st < bestSector[s]);
        out.add(new Event(Kind.SECTOR, t, g, s, laps + 1, st, Double.isNaN(ref) ? Double.NaN : st - ref, clean, best, invalid));
        if (best) bestSector[s] = st;
        sectorStart = t;
        sector = s + 1;
    }

    /**
     * Official times are kept to the millisecond (what every screen and the records show), so two laps that read the
     * same are the same: a tie is never a new best by a rounding error.
     */
    static double ms(double seconds) {
        return Math.rint(seconds * 1000) / 1000;
    }

    private void finishLap(double t, List<Event> out) {
        int fin = finishGate();
        double lap = ms(t - lapStart);
        if (sectorAt[fin] >= 0) sectorEnd(fin, t, out);
        boolean valid = invalid == null && passed >= gates.length;
        boolean best = valid && (Double.isNaN(bestLap) || lap < bestLap);
        double d = Double.isNaN(bestLap) ? Double.NaN : lap - bestLap;
        laps++;
        lastLap = split.clone();
        lastLap[fin] = lap;
        out.add(new Event(Kind.LAP, t, fin, -1, laps, lap, d, valid, best, valid ? null : invalid == null ? "missed checkpoint" : invalid));
        if (best) {
            bestLap = lap;
            bestSplit = split.clone();
            bestSplit[fin] = lap;                                  // (a circuit's gate 0 holds the whole lap: its finish)
            bestBoundary = boundary.clone();
        }
        lastDelta = d;
        if (course.circuit()) {                                    // the line ends this lap and starts the next
            Arrays.fill(split, Double.NaN);
            Arrays.fill(boundary, Double.NaN);
            split[0] = 0;
            lapStart = t;
            sectorStart = t;
            sector = 0;
            invalid = null;
            passed = 1;
            out.add(new Event(Kind.LAP_START, t, 0, -1, laps + 1, 0, Double.NaN, true, false, null));
        } else {
            passed = gates.length;                                 // done
        }
    }

    /** The last finished lap's splits (index = gate; the finish slot holds the lap), null before one: the records keep them. */
    public double[] lastLapSplits() {
        return lastLap == null ? null : lastLap.clone();
    }

    /** This lap's splits so far (index = gate, NaN = not passed): a new best keeps them for the next laps' deltas. */
    public double[] splits() {
        return split.clone();
    }
}
