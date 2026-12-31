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
 * (or the forming time runs out), go to the grid, get a 3-2-1 "get ready", watch five red lights come on one a second,
 * then a random hold, then all out (server-side random, so lights out can't be timed). There is no jump start (car-game
 * review): the cars are held on the grid with the engine running and the brakes on (RaceMods) and all released at GO,
 * so revving during the lights gains nothing. Laps come from each car's {@link Timing}; the first to finish them wins, everyone else
 * finishes when they next cross the line. That it is over and the time are said at once, the place once nobody can come in before it any more
 * ({@link #soonest}: news of an earlier crossing may arrive later), so no place is ever taken back for a better one's sake. Whoever hasn't after {@code finishTimeout}, or {@link #FINISH_LAPS} reference
 * laps of their own car where that is longer, is placed by the distance they drove; leaving = DNF. Track
 * limits in a race: {@code warnings} free warnings, then each further cut costs {@code cutPenalty} s.
 *
 * <p>With too few drivers for a race the forming clock stands still and whoever is there drives on the track (a warm-up,
 * owner's audit 12-27: opening a race alone was 30 s of waiting in a held car, then the lobby). With the next driver
 * everyone goes to their box and it forms from the start. A rematch forms for {@code hold} seconds although everyone in
 * it is ready, so a friend who is late still gets in.
 *
 * <p>The results stay up for the "race again" vote ({@link RaceVote}), {@code resultsSeconds} at most. The vote is part of
 * the session on purpose: one clock decides (12-27: the session closed itself a moment before the vote's own time was
 * looked at, so one friend not answering left everybody behind on the finished track).
 *
 * <p>Every method returns what the plugin should show or do, as {@link Out} items, in order.
 */
public final class RaceSession {
    public enum Phase { FORMING, GRID, LIGHTS, RACING, RESULTS, CLOSED }

    public enum Grid { QUALIFYING, REVERSE, RANDOM }

    /** The numbers of a race (config {@code race.races}). */
    public record Rules(int laps, int minPlayers, int maxPlayers, double forming, double gridSeconds, double lightInterval,
                        double holdMin, double holdMax, int warnings, double cutPenalty,
                        double finishTimeout, double resultsSeconds, Grid grid) {
        /** {@code gridSeconds}: on the grid before the "3" of the 3-2-1 (which takes 3 s more before light 1). */
        public static Rules defaults(int laps) {
            return new Rules(laps, 2, 8, 30, 2, 1, 0.2, 2.5, 3, 5, 60, 15, Grid.REVERSE);
        }

        public Rules withGrid(Grid g) {
            return new Rules(laps, minPlayers, maxPlayers, forming, gridSeconds, lightInterval, holdMin, holdMax, warnings,
                    cutPenalty, finishTimeout, resultsSeconds, g);
        }
    }

    public enum Kind {
        JOINED, LEFT, READY, FORMING_LEFT, WARM_UP, GATHER, CANCELLED, GRID, GET_READY, LIGHT, GO, WARNING, PENALTY, LAP, POSITIONS,
        FINISHED, PLACE, TIMED_OUT, DNF, RESULTS, AGAIN, CLOSED
    }

    /** After the winner, a car still on its way gets this many reference laps of its own (at least {@code finishTimeout}). */
    public static final double FINISH_LAPS = 1.3;
    /** A driver's clock can still be put right by this much (s) after we read it (CarServer.serverMs follows the quickest reports). */
    static final double CLOCK_MARGIN = 0.1;
    /** Nobody has finished and no car has reached a gate for this long (or {@link #FINISH_LAPS}): nobody is driving any more. */
    public static final double STALL = 120;

    /**
     * One thing to show or do: who (null = everyone), a number (seconds, lights, a lap, a place...), a list (grid order,
     * positions, results). AGAIN: the vote is over, the list races again, on the next track (1) or this one (0).
     */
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
        public boolean ready, finished, dnf;
        /** Their place has been said: nobody can come in before them any more. */
        boolean placed;
        /** Not over the line before this time, for certain. */
        double soonest = Double.NEGATIVE_INFINITY;
        /** Still driving when the time after the winner was up: placed by distance. */
        public boolean timedOut;
        /** Drove off the start (stays true for a car put back there: reset after reset, over the gates backwards). */
        public boolean drove;
        /** Left the race (the lobby, the server), before or after the finish. */
        public boolean gone;
        public int laps, passed, warnings, slot = -1;
        /** The grid box they wait in while it forms: the first free one. */
        public int box;
        public double progressAt, dist, penalty, finishTime = Double.NaN, best = Double.NaN;
        public double qualifying = Double.NaN, reference = Double.NaN;

        Driver(String id, String name, int joined) {
            this.id = id;
            this.name = name;
            this.joined = joined;
        }

        /** Nothing more to drive: finished, out, or out of time. */
        public boolean done() {
            return finished || dnf || timedOut;
        }

        /** The part of the race they drove, 0 to 1, on a course {@code length} blocks long. */
        public double share(int raceLaps, double length) {
            double lap = passed == 0 || !(length > 0) ? 0 : Math.max(0, Math.min(1, dist / length));   // (before the line: nothing)
            return Math.min(1, (laps + lap) / raceLaps);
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
    private final double hold0;
    private double opened, alive;
    private double phaseAt, start = Double.NaN, hold, winnerAt = Double.NaN, lastGate = Double.NaN;
    private RaceVote vote;
    private int lights, joins, countdown;
    private List<String> lastPositions = List.of();

    public RaceSession(Rules rules, double now, DoubleSupplier random) {
        this(rules, now, random, 0);
    }

    /** {@code hold} &gt; 0: a rematch. Everyone is ready as they join, and it waits this long for whoever is late. */
    public RaceSession(Rules rules, double now, DoubleSupplier random, double hold) {
        if (rules.laps() < 1 || rules.minPlayers() < 1 || rules.maxPlayers() < rules.minPlayers())
            throw new IllegalArgumentException("bad race rules: " + rules);
        this.rules = rules;
        this.random = random;
        this.opened = this.alive = now;
        this.hold0 = Math.min(hold, rules.forming());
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

    /** Seconds of forming left as things stand (0 when not forming, all of them in a warm-up). */
    public double formingLeft(double now) {
        if (phase != Phase.FORMING) return 0;
        if (warmUp()) return rules.forming();
        return Math.max(0, opened + (allReady() ? hold0 : rules.forming()) - now);
    }

    /** Forming with too few drivers for a race: whoever is there drives on the track until the next one joins. */
    public boolean warmUp() {
        return phase == Phase.FORMING && !drivers.isEmpty() && drivers.size() < rules.minPlayers();
    }

    /** Somebody drives in the warm-up (without this for {@link #STALL} s the race is off: they walked away). */
    public void alive(double now) {
        alive = now;
    }

    private boolean allReady() {
        return drivers.values().stream().allMatch(x -> x.ready);
    }

    private void startIfReady(double now, List<Out> out) {
        if (drivers.size() >= rules.minPlayers() && allReady() && now >= opened + hold0) toGrid(now, out);
    }

    // ------------------------------------------------------------------ forming

    /** {@link #join(String, String, double, double, double)} at the time it opened (tests). */
    public List<Out> join(String id, String name, double qualifying, double reference) {
        return join(id, name, qualifying, reference, opened);
    }

    /** Join while it forms; {@code qualifying} = their best lap on this track in this car (NaN = none). */
    public List<Out> join(String id, String name, double qualifying) {
        return join(id, name, qualifying, Double.NaN);
    }

    /** {@code reference}: the reference lap of the car they drive (NaN = none known). */
    public List<Out> join(String id, String name, double qualifying, double reference, double now) {
        List<Out> out = new ArrayList<>();
        if (phase != Phase.FORMING || drivers.containsKey(id) || drivers.size() >= rules.maxPlayers()) return out;
        Driver d = new Driver(id, name, joins++);
        d.qualifying = qualifying;
        d.reference = reference;
        while (drivers.values().stream().anyMatch(x -> x.box == d.box)) d.box++;
        d.ready = hold0 > 0;
        boolean alone = warmUp();
        drivers.put(id, d);
        out.add(new Out(Kind.JOINED, id, drivers.size(), List.of()));
        if (alone && !warmUp()) {                                    // enough for a race now: it forms from here
            opened = now;
            out.add(Out.all(Kind.GATHER, drivers.size()));
        } else if (!alone && warmUp()) {
            alive = now;
        }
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
        startIfReady(now, out);
        return out;
    }

    /** A driver left (the menu, the server, a disconnect): out of a forming race, DNF in a running one. */
    public List<Out> leave(String id, double now) {
        List<Out> out = new ArrayList<>();
        Driver d = drivers.get(id);
        if (d == null) return out;
        if (phase == Phase.FORMING) {
            boolean alone = warmUp();
            drivers.remove(id);
            out.add(new Out(Kind.LEFT, id, drivers.size(), List.of()));
            if (!alone && warmUp()) {
                alive = now;
                out.add(Out.all(Kind.WARM_UP, drivers.size()));
            }
            startIfReady(now, out);
            return out;
        }
        d.gone = true;
        if (vote != null) vote.leave(id);
        if (d.done() || phase == Phase.RESULTS || phase == Phase.CLOSED) return out;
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
        return drivers.values().stream().filter(d -> !d.done()).count();
    }

    private void toGrid(double now, List<Out> out) {
        phase = Phase.GRID;
        phaseAt = now;
        countdown = 0;
        List<Driver> order = new ArrayList<>(drivers.values());
        switch (rules.grid()) {
            case QUALIFYING -> order.sort(Comparator.comparingDouble((Driver d) -> Double.isNaN(d.qualifying) ? Double.MAX_VALUE : d.qualifying)
                    .thenComparingInt(d -> d.joined));
            case REVERSE -> {                                    // slowest first; without a time: in the middle, never on pole
                List<Driver> untimed = order.stream().filter(d -> Double.isNaN(d.qualifying)).toList();
                order.removeAll(untimed);
                order.sort(Comparator.comparingDouble((Driver d) -> -d.qualifying).thenComparingInt(d -> d.joined));
                order.addAll((order.size() + 1) / 2, untimed);
            }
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
                if (drivers.isEmpty() ? now >= opened + rules.forming() : warmUp() && now >= alive + STALL) {
                    out.add(Out.all(Kind.CANCELLED, drivers.size()));
                    close(now, out);
                } else if (!warmUp() && !drivers.isEmpty()) {
                    if (now >= opened + rules.forming()) toGrid(now, out);
                    else startIfReady(now, out);
                }
            }
            case GRID -> {
                while (countdown < 3 && now >= phaseAt + rules.gridSeconds() + countdown) {
                    countdown++;
                    out.add(Out.all(Kind.GET_READY, 4 - countdown));          // 3, 2, 1
                }
                if (now >= phaseAt + rules.gridSeconds() + 3) {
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
                    lastGate = outAt;
                    phaseAt = outAt;
                    out.add(Out.all(Kind.GO, outAt));         // RaceMods releases every held car on this step
                }
            }
            case RACING -> {
                if (!Double.isNaN(winnerAt)) {
                    for (Driver d : drivers.values()) if (!d.done() && now >= winnerAt + allowed(d, rules.finishTimeout())) {
                        d.timedOut = true;
                        out.add(new Out(Kind.TIMED_OUT, d.id, place(d), List.of()));
                    }
                } else if (now >= lastGate + drivers.values().stream().filter(d -> !d.done()).mapToDouble(d -> allowed(d, STALL)).max().orElse(STALL)) {
                    for (Driver d : drivers.values()) if (!d.done()) {
                        d.dnf = true;
                        out.add(new Out(Kind.DNF, d.id, 0, List.of("nobody driving")));
                    }
                }
                maybeEnd(now, out);
            }
            case RESULTS -> {
                if (!vote.closed(now)) return out;
                List<String> again = coming();
                if (!again.isEmpty()) out.add(new Out(Kind.AGAIN, null, vote.result() == RaceVote.Choice.NEXT ? 1 : 0, again));
                close(now, out);
            }
            case CLOSED -> { }
        }
        return out;
    }

    private static double allowed(Driver d, double least) {
        return Double.isNaN(d.reference) ? least : Math.max(least, FINISH_LAPS * d.reference);
    }

    /** A vote for the next race; false: no vote on, or not one of its drivers. */
    public boolean vote(String id, RaceVote.Choice c) {
        return phase == Phase.RESULTS && vote.vote(id, c);
    }

    public boolean voted(String id) {
        return vote != null && vote.voted(id);
    }

    /**
     * Who races again: everyone still there, answered or not (lazy friends), but for whoever neither answered nor drove
     * off the start (away from the keyboard: the lobby). Too few for a race: only those who asked for one.
     */
    private List<String> coming() {
        List<String> all = vote.group().stream().filter(id -> vote.voted(id) || drivers.get(id).drove).toList();
        return all.size() >= rules.minPlayers() ? all : all.stream().filter(vote::voted).toList();
    }

    /**
     * Lights out (server seconds), known from the first light on (the random hold is drawn then); NaN outside the
     * lights. The grid's release is stamped on this instant ahead of time (core.race.RaceStart).
     */
    public double goAt() {
        return phase == Phase.LIGHTS ? phaseAt + 4 * rules.lightInterval() + hold : Double.NaN;
    }

    /** The lights: how many are on (0..5), for the countdown title. */
    public int lights() {
        return phase == Phase.LIGHTS ? lights : 0;
    }

    /** Cars are held on the grid (engine running, brakes on) from the grid until GO: RaceMods asks this. */
    public boolean held() {
        return phase == Phase.GRID || phase == Phase.LIGHTS;
    }

    // ------------------------------------------------------------------ the race

    /**
     * Progress from the driver's timing after each move: laps completed, gates passed in the current lap, the time of the
     * last gate, and the distance along the centreline (orders cars between gates). Updates the running order.
     */
    public List<Out> progress(String id, int laps, int passed, double at, double dist) {
        List<Out> out = new ArrayList<>();
        Driver d = drivers.get(id);
        if (d == null || phase != Phase.RACING || d.done()) return out;
        if (laps != d.laps || passed != d.passed) {
            d.progressAt = at;
            lastGate = Math.max(lastGate, at);
        }
        d.laps = laps;
        d.passed = passed;
        d.drove |= laps > 0 || passed > 1;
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
        if (d == null || phase != Phase.RACING || d.done()) return out;
        d.laps = lapNumber;
        d.drove = true;
        d.passed = 1;
        d.progressAt = at;
        lastGate = Math.max(lastGate, at);
        if (valid && (Double.isNaN(d.best) || lapTime < d.best)) d.best = lapTime;
        out.add(new Out(Kind.LAP, id, lapNumber, List.of()));
        if (lapNumber >= rules.laps() || !Double.isNaN(winnerAt)) {
            d.finished = true;
            d.finishTime = at;
            if (Double.isNaN(winnerAt)) winnerAt = at;
            out.add(new Out(Kind.FINISHED, id, 0, List.of()));
            settle(out);
            maybeEnd(now, out);
        }
        return out;
    }

    /**
     * From every report of a car: its driver isn't over the line before {@code at} (their own time now and the way that is left). Says
     * the places that are certain with that. A car that goes silent near the line keeps them open, until it is heard of, out, or out
     * of time; the results have them in any case.
     */
    public List<Out> soonest(String id, double at) {
        List<Out> out = new ArrayList<>();
        Driver d = drivers.get(id);
        if (d == null || phase != Phase.RACING || d.done()) return out;
        d.soonest = Math.max(d.soonest, at);
        settle(out);
        return out;
    }

    private void settle(List<Out> out) {
        if (drivers.values().stream().noneMatch(d -> d.finished && !d.placed)) return;
        for (String id : positions()) {
            Driver d = drivers.get(id);
            if (!d.finished || d.placed || drivers.values().stream().anyMatch(x -> mayBeat(x, d))) continue;
            d.placed = true;
            out.add(new Out(Kind.PLACE, id, place(d), List.of()));
        }
    }

    /** {@code x} still drives, will have as many laps as {@code d} at the line, and may be there in less time, penalties and all. */
    private boolean mayBeat(Driver x, Driver d) {
        return !x.done() && x.laps + 1 == d.laps && Math.max(x.soonest, x.progressAt) + x.penalty < d.finishTime + d.penalty + CLOCK_MARGIN;
    }

    /** A cut (Limits) in the race: a warning, or once they're used up, a time penalty. */
    public List<Out> cut(String id) {
        List<Out> out = new ArrayList<>();
        Driver d = drivers.get(id);
        if (d == null || phase != Phase.RACING || d.done()) return out;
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
        // now: a lapped car that already finished stays behind one on the lead lap that hasn't crossed yet (nor will: timedOut)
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
        if (phase != Phase.RACING) return;
        settle(out);
        if (running() > 0) return;
        phase = Phase.RESULTS;
        phaseAt = now;
        List<String> order = positions();
        vote = new RaceVote(order.stream().filter(id -> !drivers.get(id).gone).toList(), now, rules.resultsSeconds());
        out.add(new Out(Kind.RESULTS, null, drivers.size(), order));
    }

    private void close(double now, List<Out> out) {
        phase = Phase.CLOSED;
        phaseAt = now;
        out.add(Out.all(Kind.CLOSED, now));
    }

    /** Final place of a driver (1-based; 0 = did not finish, or not certain yet). */
    public int finalPlace(String id) {
        Driver d = drivers.get(id);
        if (d == null || !d.finished && !d.timedOut || d.finished && !d.placed) return 0;
        return place(d);
    }
}
