package fun.cuzzilla.smp.polish.core.race;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.DoubleSupplier;

/**
 * A circuit race or a sprint (docs/RACING-PLAN.md § Modes 2 and 3), as a pure state machine the plugin drives with the
 * server's clock (seconds) and the cars' timing. Players never type: they join through the menu while it forms, ready up
 * (or the forming time runs out), go to the grid, watch five red lights come on one a second, then a random hold, then
 * all out (the hold is server-side random, so lights out can't be timed). A throttle press that starts between the
 * first light and lights out is a jump start (the server's own received inputs, never a client's word): +{@code
 * jumpPenalty} s; holding the throttle from before the lights is fine (the engine is held, it gains nothing). Laps come from each car's {@link Timing}; the first to finish them wins, everyone else
 * finishes when they next cross the line (or is unclassified after {@code finishTimeout}); leaving = DNF. Track
 * limits in a race: {@code warnings} free warnings, then each further cut costs {@code cutPenalty} s.
 *
 * <p>Every method returns what the plugin should show or do, as {@link Out} items, in order.
 */
public final class RaceSession {
    public enum Phase { FORMING, GRID, LIGHTS, RACING, RESULTS, CLOSED }

    public enum Grid { QUALIFYING, REVERSE, RANDOM }

    /** The numbers of a race (config {@code race.races}). */
    public record Rules(int laps, int minPlayers, int maxPlayers, double forming, double gridSeconds, double lightInterval,
                        double holdMin, double holdMax, double jumpPenalty, int warnings, double cutPenalty,
                        double finishTimeout, double resultsSeconds, Grid grid) {
        public static Rules defaults(int laps) {
            return new Rules(laps, 2, 8, 60, 3, 1, 0.2, 2.5, 3, 3, 5, 60, 15, Grid.QUALIFYING);
        }
    }

    public enum Kind {
        JOINED, LEFT, READY, FORMING_LEFT, CANCELLED, GRID, LIGHT, GO, JUMP_START, WARNING, PENALTY, LAP, POSITIONS,
        FINISHED, DNF, RESULTS, CLOSED
    }

    /** One thing to show or do: who (null = everyone), a number (seconds, lights, a lap, a place...), a list (grid order, positions, results). */
    public record Out(Kind kind, String who, double value, List<String> order) {
        static Out all(Kind k, double v) {
            return new Out(k, null, v, List.of());
        }
    }

    /** A driver: their place on the grid, their progress, penalties and how it ended. */
    public static final class Driver {
        public final String id;
        public final String name;
        public final int joined;
        public boolean ready, jumped, finished, dnf, throttle;
        public int laps, passed, warnings, slot = -1;
        public double progressAt, dist, penalty, finishTime = Double.NaN, best = Double.NaN;
        public double qualifying = Double.NaN;

        Driver(String id, String name, int joined) {
            this.id = id;
            this.name = name;
            this.joined = joined;
        }

        /** Race time with penalties (NaN until finished). */
        public double total(double start) {
            return finishTime - start + penalty;
        }
    }

    private final Rules rules;
    private final DoubleSupplier random;          // 0..1, the lights' hold
    private final Map<String, Driver> drivers = new LinkedHashMap<>();
    private Phase phase = Phase.FORMING;
    private final double opened;
    private double phaseAt, start = Double.NaN, hold, winnerAt = Double.NaN;
    private int lights, joins;
    private List<String> lastPositions = List.of();

    public RaceSession(Rules rules, double now, DoubleSupplier random) {
        if (rules.laps() < 1 || rules.minPlayers() < 1 || rules.maxPlayers() < rules.minPlayers())
            throw new IllegalArgumentException("bad race rules: " + rules);
        this.rules = rules;
        this.random = random;
        this.opened = now;
        this.phaseAt = now;
    }

    public Phase phase() {
        return phase;
    }

    public Rules rules() {
        return rules;
    }

    public double start() {
        return start;
    }

    public Driver driver(String id) {
        return drivers.get(id);
    }

    public List<Driver> drivers() {
        return List.copyOf(drivers.values());
    }

    /** Seconds of forming left (0 when not forming). */
    public double formingLeft(double now) {
        return phase == Phase.FORMING ? Math.max(0, opened + rules.forming() - now) : 0;
    }

    // ------------------------------------------------------------------ forming

    /** Join while it forms; {@code qualifying} = their best lap on this track in this car (NaN = none). */
    public List<Out> join(String id, String name, double qualifying) {
        List<Out> out = new ArrayList<>();
        if (phase != Phase.FORMING || drivers.containsKey(id) || drivers.size() >= rules.maxPlayers()) return out;
        Driver d = new Driver(id, name, joins++);
        d.qualifying = qualifying;
        drivers.put(id, d);
        out.add(new Out(Kind.JOINED, id, drivers.size(), List.of()));
        return out;
    }

    public boolean canJoin(String id) {
        return phase == Phase.FORMING && !drivers.containsKey(id) && drivers.size() < rules.maxPlayers();
    }

    public List<Out> ready(String id, boolean ready, double now) {
        List<Out> out = new ArrayList<>();
        Driver d = drivers.get(id);
        if (d == null || phase != Phase.FORMING) return out;
        d.ready = ready;
        out.add(new Out(Kind.READY, id, ready ? 1 : 0, List.of()));
        if (drivers.size() >= rules.minPlayers() && drivers.values().stream().allMatch(x -> x.ready)) toGrid(now, out);
        return out;
    }

    /** A driver left (the menu, the server, a disconnect): out of a forming race, DNF in a running one. */
    public List<Out> leave(String id, double now) {
        List<Out> out = new ArrayList<>();
        Driver d = drivers.get(id);
        if (d == null) return out;
        if (phase == Phase.FORMING) {
            drivers.remove(id);
            out.add(new Out(Kind.LEFT, id, drivers.size(), List.of()));
            if (drivers.size() >= rules.minPlayers() && drivers.values().stream().allMatch(x -> x.ready)) toGrid(now, out);
            return out;
        }
        if (d.finished || d.dnf || phase == Phase.RESULTS || phase == Phase.CLOSED) return out;
        d.dnf = true;
        out.add(new Out(Kind.DNF, id, 0, List.of()));
        if (phase == Phase.GRID || phase == Phase.LIGHTS) {
            if (running() == 0) close(now, out);
        } else {
            maybeEnd(now, out);
        }
        return out;
    }

    private long running() {
        return drivers.values().stream().filter(d -> !d.dnf && !d.finished).count();
    }

    private void toGrid(double now, List<Out> out) {
        phase = Phase.GRID;
        phaseAt = now;
        List<Driver> order = new ArrayList<>(drivers.values());
        switch (rules.grid()) {
            case QUALIFYING -> order.sort(Comparator.comparingDouble((Driver d) -> Double.isNaN(d.qualifying) ? Double.MAX_VALUE : d.qualifying)
                    .thenComparingInt(d -> d.joined));
            case REVERSE -> order.sort(Comparator.comparingDouble((Driver d) -> Double.isNaN(d.qualifying) ? -Double.MAX_VALUE : -d.qualifying)
                    .thenComparingInt(d -> d.joined));
            case RANDOM -> {
                for (int i = order.size() - 1; i > 0; i--) {      // Fisher-Yates on the session's random source
                    int j = (int) Math.min(i, Math.floor(random.getAsDouble() * (i + 1)));
                    Driver t = order.get(i);
                    order.set(i, order.get(j));
                    order.set(j, t);
                }
            }
        }
        for (int i = 0; i < order.size(); i++) order.get(i).slot = i;
        out.add(new Out(Kind.GRID, null, order.size(), order.stream().map(d -> d.id).toList()));
    }

    // ------------------------------------------------------------------ the clock

    /** Call every tick. Moves the phases on by time: forming → grid, the lights, the finish timeout, results → closed. */
    public List<Out> tick(double now) {
        List<Out> out = new ArrayList<>();
        switch (phase) {
            case FORMING -> {
                if (now >= opened + rules.forming()) {
                    if (drivers.size() >= rules.minPlayers()) toGrid(now, out);
                    else {
                        out.add(Out.all(Kind.CANCELLED, drivers.size()));
                        close(now, out);
                    }
                }
            }
            case GRID -> {
                if (now >= phaseAt + rules.gridSeconds()) {
                    phase = Phase.LIGHTS;
                    phaseAt = now;
                    lights = 1;
                    hold = rules.holdMin() + random.getAsDouble() * (rules.holdMax() - rules.holdMin());
                    out.add(Out.all(Kind.LIGHT, 1));
                }
            }
            case LIGHTS -> {
                while (lights < 5 && now >= phaseAt + lights * rules.lightInterval()) {
                    lights++;
                    out.add(Out.all(Kind.LIGHT, lights));
                }
                double outAt = phaseAt + 4 * rules.lightInterval() + hold;
                if (lights == 5 && now >= outAt) {
                    phase = Phase.RACING;
                    start = outAt;
                    phaseAt = outAt;
                    out.add(Out.all(Kind.GO, outAt));
                    for (Driver d : drivers.values())
                        if (d.jumped && !d.dnf) {
                            d.penalty += rules.jumpPenalty();
                            out.add(new Out(Kind.PENALTY, d.id, rules.jumpPenalty(), List.of("jump start")));
                        }
                }
            }
            case RACING -> {
                if (!Double.isNaN(winnerAt) && now >= winnerAt + rules.finishTimeout()) {
                    for (Driver d : drivers.values()) if (!d.finished && !d.dnf) {
                        d.dnf = true;
                        out.add(new Out(Kind.DNF, d.id, 0, List.of("not finished in time")));
                    }
                    maybeEnd(now, out);
                }
            }
            case RESULTS -> {
                if (now >= phaseAt + rules.resultsSeconds()) close(now, out);
            }
            case CLOSED -> { }
        }
        return out;
    }

    /** The lights: how many are on (0..5), for the countdown title. */
    public int lights() {
        return phase == Phase.LIGHTS ? lights : 0;
    }

    /**
     * The server received this driver's input: throttle down or not. A press (up → down) from the first light to lights
     * out is a jump start; held since before the lights isn't.
     */
    public List<Out> throttle(String id, boolean down, double now) {
        List<Out> out = new ArrayList<>();
        Driver d = drivers.get(id);
        if (d == null) return out;
        boolean pressed = down && !d.throttle;
        d.throttle = down;
        if (!pressed || phase != Phase.LIGHTS || d.jumped || d.dnf) return out;
        d.jumped = true;
        out.add(new Out(Kind.JUMP_START, id, rules.jumpPenalty(), List.of()));
        return out;
    }

    // ------------------------------------------------------------------ the race

    /**
     * Progress from the driver's timing after each move: laps completed, gates passed in the current lap, the time of the
     * last gate, and the distance along the centreline (orders cars between gates). Updates the running order.
     */
    public List<Out> progress(String id, int laps, int passed, double at, double dist) {
        List<Out> out = new ArrayList<>();
        Driver d = drivers.get(id);
        if (d == null || phase != Phase.RACING || d.finished || d.dnf) return out;
        if (laps != d.laps || passed != d.passed) d.progressAt = at;
        d.laps = laps;
        d.passed = passed;
        d.dist = dist;
        List<String> pos = positions();
        if (!pos.equals(lastPositions)) {
            lastPositions = pos;
            out.add(new Out(Kind.POSITIONS, null, pos.size(), pos));
        }
        return out;
    }

    /** A lap from the driver's timing (a sprint's finish is its one lap). */
    public List<Out> lap(String id, int lapNumber, double lapTime, boolean valid, double at, double now) {
        List<Out> out = new ArrayList<>();
        Driver d = drivers.get(id);
        if (d == null || phase != Phase.RACING || d.finished || d.dnf) return out;
        d.laps = lapNumber;
        d.passed = 1;
        d.progressAt = at;
        if (valid && (Double.isNaN(d.best) || lapTime < d.best)) d.best = lapTime;
        out.add(new Out(Kind.LAP, id, lapNumber, List.of()));
        if (lapNumber >= rules.laps() || !Double.isNaN(winnerAt)) {
            d.finished = true;
            d.finishTime = at;
            if (Double.isNaN(winnerAt)) winnerAt = at;
            out.add(new Out(Kind.FINISHED, id, place(d), List.of()));
            maybeEnd(now, out);
        }
        return out;
    }

    /** A cut (Limits) in the race: a warning, or once they're used up, a time penalty. */
    public List<Out> cut(String id) {
        List<Out> out = new ArrayList<>();
        Driver d = drivers.get(id);
        if (d == null || phase != Phase.RACING || d.finished || d.dnf) return out;
        if (d.warnings < rules.warnings()) {
            d.warnings++;
            out.add(new Out(Kind.WARNING, id, d.warnings, List.of()));
        } else {
            d.penalty += rules.cutPenalty();
            out.add(new Out(Kind.PENALTY, id, rules.cutPenalty(), List.of("track limits")));
        }
        return out;
    }

    /** The running order: finished first (by laps, then total time with penalties), then by laps, gates, distance, who got there first. */
    public List<String> positions() {
        List<Driver> all = new ArrayList<>(drivers.values());
        all.sort(order());
        return all.stream().map(d -> d.id).toList();
    }

    private Comparator<Driver> order() {
        // after the winner, every car still running finishes at its next crossing of the line, with one lap more than
        // now: a lapped car that already finished stays behind one on the lead lap that hasn't crossed yet
        boolean flag = !Double.isNaN(winnerAt);
        return Comparator.<Driver>comparingInt(d -> d.dnf ? 1 : 0)
                .thenComparingInt(d -> -(d.laps + (flag && !d.finished && !d.dnf ? 1 : 0)))
                .thenComparingInt(d -> d.finished ? 0 : 1)
                .thenComparingDouble(d -> d.finished ? d.total(start) : 0)
                .thenComparingInt(d -> -d.passed)
                .thenComparingDouble(d -> -d.dist)
                .thenComparingDouble(d -> d.progressAt)
                .thenComparingInt(d -> d.joined);
    }

    private int place(Driver d) {
        return positions().indexOf(d.id) + 1;
    }

    private void maybeEnd(double now, List<Out> out) {
        if (phase != Phase.RACING || running() > 0) return;
        phase = Phase.RESULTS;
        phaseAt = now;
        out.add(new Out(Kind.RESULTS, null, drivers.size(), positions()));
    }

    private void close(double now, List<Out> out) {
        phase = Phase.CLOSED;
        phaseAt = now;
        out.add(Out.all(Kind.CLOSED, now));
    }

    /** Final place of a driver (1-based; 0 = did not finish). */
    public int finalPlace(String id) {
        Driver d = drivers.get(id);
        if (d == null || !d.finished) return 0;
        return place(d);
    }
}
