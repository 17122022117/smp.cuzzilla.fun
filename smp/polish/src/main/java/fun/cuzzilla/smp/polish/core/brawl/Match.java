package fun.cuzzilla.smp.polish.core.brawl;

import fun.cuzzilla.smp.polish.core.brawl.Effect.Place;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.random.RandomGenerator;

/**
 * The course of Brawl: who is where, who still has lives, when a round starts and ends. No Bukkit: what should happen in
 * the world comes out as {@link Effect}s ({@link #drain()}), time is counted in {@link #tick()}s.
 *
 * <p>The original (SethBling's map for 1.4.7) moves people through hidden rooms of command blocks, and somebody leaving,
 * dying or pressing at the wrong moment gets stuck there or stalls the round. Here everybody always has exactly one
 * {@link State}, every event has an answer in every state, and the end of a round is decided once, at the end of a tick.
 */
public final class Match {
    public static final int COLOURS = 4;

    public enum Phase {
        LOBBY,      // choosing (a practice may be running)
        GATHER,     // an arena is chosen, a moment for the others to get ready
        PODIUM,     // above the arena, then 3, 2, 1
        FIGHT,
        RESULT      // decided; the winner is announced, then back to the lobby
    }

    public enum State {
        LOBBY,      // no colour
        COLOUR,     // has a colour, choosing a fighter
        READY,      // has a fighter, in the arena room
        PODIUM,
        FIGHT,
        DOWN,       // lost a life, back in a moment
        OUT,        // no lives left (or gave up): watching
        WATCH,      // came during a round: watching
        AWAY        // left during a round, may still come back
    }

    /**
     * Times in ticks. lives, podium, 3-2-1, down, protect, result and lobby are the original's (measured); gather, away
     * and keep are ours.
     */
    public record Rules(int lives, int arenas, int gatherTicks, int gatherLobbyTicks, int gatherOthersTicks, int podiumTicks, int downTicks, int protectTicks,
                        int resultTicks, int lobbyTicks, int awayTicks, int awayAloneTicks, int keepTicks) {
        public static final Rules DEFAULT = new Rules(5, 6, 40, 200, 600, 150, 80, 120, 48, 10, 1200, 400, 400);
    }

    private static final int WARN = 200;        // so long before the end the undecided hear that they get a random fighter

    /** What the outside sees of a player. */
    public record Seat(UUID id, State state, int colour, Fighter fighter, int lives) {}

    private static final class P {
        final UUID id;
        State state = State.LOBBY;
        int colour;
        Fighter fighter;
        int lives;
        long until;             // DOWN: back at, AWAY: gives the place up at
        boolean idle;           // stood in the lobby through a whole wait: no more waiting for them until they pick a colour
        boolean wantsIn;        // watching, but would like the next free place
        long outAt = -1;        // when the last life went: the first one out makes room for somebody waiting
        int keptColour;         // after a round: "again" until keepUntil
        Fighter keptFighter;

        P(UUID id) {
            this.id = id;
        }
    }

    private final Rules rules;
    private final RandomGenerator rnd;
    private final Map<UUID, P> players = new LinkedHashMap<>();
    private List<Effect> out = new ArrayList<>();
    private Phase phase = Phase.LOBBY;
    private boolean warned, longWait;
    private long gatherAt, colourAt, waitedAt;        // the button; the last tick somebody had no fighter yet, was waited for at all
    private boolean practice;
    private int arena = -1;
    private long now, phaseEnd, keepUntil;
    private int counted;            // how much of 3, 2, 1 has been said
    private UUID winner;
    private boolean announced;

    public Match(Rules rules, RandomGenerator rnd) {
        this.rules = rules;
        this.rnd = rnd;
    }

    // ------------------------------------------------------------------ looking

    /** Everything decided since the last call, in order. */
    public List<Effect> drain() {
        List<Effect> r = out;
        out = new ArrayList<>();
        return r;
    }

    public Phase phase() {
        return phase;
    }

    /** One player alone in an arena, without lives and without an end. The lobby stays open meanwhile. */
    public boolean practice() {
        return practice;
    }

    /** The arena of this round (0..), -1 = none. */
    public int arena() {
        return arena;
    }

    public Seat seat(UUID id) {
        P p = players.get(id);
        return p == null ? null : new Seat(p.id, p.state, p.colour, p.fighter, p.lives);
    }

    public List<Seat> seats() {
        return players.values().stream().map(p -> seat(p.id)).toList();
    }

    /** Who has this colour now (not who it is only kept for), or null. */
    public UUID holder(int colour) {
        for (P p : players.values()) if (p.colour == colour) return p.id;
        return null;
    }

    /** Who a free colour is kept for after a round, or null. */
    public UUID keptFor(int colour) {
        if (now >= keepUntil) return null;
        for (P p : players.values()) if (p.keptColour == colour) return p.id;
        return null;
    }

    public boolean wantsIn(UUID id) {
        P p = players.get(id);
        return p != null && p.wantsIn;
    }

    /** Ticks until the podium while people get ready (it can jump: up when somebody steps on a colour, down when all are ready); else -1. */
    public long startsIn() {
        return phase == Phase.GATHER ? Math.max(0, phaseEnd - now) : -1;
    }

    /** Who the start is waiting for right now: colours without a fighter, or else the lobby. */
    public List<UUID> waitingFor() {
        if (phase != Phase.GATHER) return List.of();
        boolean colours = undecided();
        if (!colours && !lobbyMayCome()) return List.of();
        return players.values().stream().filter(p -> colours ? p.state == State.COLOUR : p.state == State.LOBBY && !p.idle).map(p -> p.id).toList();
    }

    /** Ticks until somebody who is DOWN is back or an AWAY one gives the place up. */
    public long left(UUID id) {
        P p = players.get(id);
        return p == null || p.state != State.DOWN && p.state != State.AWAY ? 0 : Math.max(0, p.until - now);
    }

    /** A round that the lobby has to wait for. */
    private boolean busy() {
        return phase == Phase.PODIUM || phase == Phase.FIGHT || phase == Phase.RESULT;
    }

    private static boolean playing(P p) {
        return switch (p.state) {
            case PODIUM, FIGHT, DOWN, AWAY -> true;
            default -> false;
        };
    }

    // ------------------------------------------------------------------ coming and going

    public void join(UUID id) {
        P p = players.get(id);
        if (p != null) {
            if (p.state == State.AWAY) comeBack(p);
            return;                         // already here
        }
        p = new P(id);
        players.put(id, p);
        out.add(new Effect.Undress(id));
        if (busy() && !practice) {
            p.state = State.WATCH;
            move(p, Place.ABOVE, 0);
            tell(p, "late", null, 0);
        } else {
            move(p, Place.LOBBY, 0);
        }
    }

    private void comeBack(P p) {
        say("back", p.id, p.lives);
        if (phase == Phase.PODIUM) {
            p.state = State.PODIUM;
            out.add(new Effect.Dress(p.id, p.fighter, false));
            move(p, Place.PODIUM, p.colour - 1);
        } else {
            down(p);
        }
    }

    /** @param inTrouble in the air or just hit: then leaving is a fall (nobody pulls the plug to save a life) */
    public void quit(UUID id, boolean inTrouble) {
        P p = players.get(id);
        if (p == null || p.state == State.AWAY) return;
        if (!playing(p) || practice || phase == Phase.RESULT) {
            remove(p);
            if (practice && players.values().stream().noneMatch(Match::playing)) endPractice();
            return;
        }
        if (p.state == State.FIGHT && inTrouble && !loseLife(p)) {
            drop(p);
            return;
        }
        p.state = State.AWAY;
        long here = players.values().stream().filter(o -> playing(o) && o.state != State.AWAY).count();
        int keep = here > 1 ? rules.awayTicks() : rules.awayAloneTicks();       // the last one here doesn't wait a minute
        p.until = now + keep;
        say("away", id, seconds(keep));
    }

    /** The only way out of the list: a colour never stays behind. */
    private void drop(P p) {
        players.remove(p.id);
        if (p.colour != 0) free(p);
    }

    private void remove(P p) {
        drop(p);
        if (phase == Phase.GATHER && none(State.READY)) {
            phase = Phase.LOBBY;
            arena = -1;
        }
    }

    private boolean none(State s) {
        return players.values().stream().noneMatch(p -> p.state == s);
    }

    private void free(P p) {
        out.add(new Effect.Door(p.colour, true));
        p.colour = 0;
        p.fighter = null;
        p.lives = 0;
    }

    // ------------------------------------------------------------------ the lobby

    public void colour(UUID id, int colour) {
        P p = players.get(id);
        if (p == null || colour < 1 || colour > COLOURS) return;
        if (p.state == State.WATCH || p.state == State.OUT) {
            tell(p, "running", null, 0);
            return;
        }
        if (p.state != State.LOBBY) return;
        UUID has = holder(colour), kept = keptFor(colour);
        if (has != null) {
            tell(p, "taken", has, colour);
            move(p, Place.LOBBY, 0);
            return;
        }
        if (kept != null && !kept.equals(id)) {
            tell(p, "kept", kept, seconds(keepUntil - now));
            move(p, Place.LOBBY, 0);
            return;
        }
        take(p, colour);
        say("colour", id, colour);
        move(p, Place.FIGHTERS, 0);
    }

    private void take(P p, int colour) {
        p.colour = colour;
        p.idle = false;
        p.keptColour = 0;
        p.keptFighter = null;
        p.wantsIn = false;
        p.state = State.COLOUR;
        out.add(new Effect.Door(colour, false));
    }

    /** By the plate under a portrait or by the menu, as often as you like until the round starts. */
    public void fighter(UUID id, Fighter f) {
        P p = players.get(id);
        if (p == null || f == null) return;
        if (p.state != State.COLOUR && p.state != State.READY) {
            tell(p, p.state == State.LOBBY ? "colour-first" : "running", null, 0);
            return;
        }
        boolean first = p.state == State.COLOUR;
        p.fighter = f;
        p.state = State.READY;
        out.add(new Effect.Dress(id, f, false));
        say("fighter", id, f.ordinal());
        if (first) move(p, Place.ARENAS, 0);
    }

    /** Gives the place up again: back to the lobby (out of a practice too). */
    public void back(UUID id) {
        P p = players.get(id);
        if (p == null) return;
        boolean practising = practice && playing(p);
        if (p.state != State.COLOUR && p.state != State.READY && !practising) return;
        toLobby(p);
        if (practising) endPractice();
        if (phase == Phase.GATHER && none(State.READY)) {
            phase = Phase.LOBBY;
            arena = -1;
        }
    }

    private void toLobby(P p) {
        if (p.colour != 0) free(p);
        p.state = State.LOBBY;
        p.outAt = -1;
        out.add(new Effect.Undress(p.id));
        move(p, Place.LOBBY, 0);
    }

    private void endPractice() {
        out.add(new Effect.Live(arena, false));
        practice = false;
        phase = Phase.LOBBY;
        arena = -1;
    }

    /** An arena button; -1 = random. Only for somebody with a fighter, and never while others are fighting. */
    public void arena(UUID id, int which) {
        P p = players.get(id);
        if (p == null || which >= rules.arenas()) return;
        if (p.state != State.READY) {
            tell(p, p.state == State.COLOUR ? "fighter-first" : p.state == State.LOBBY ? "colour-first" : "running", null, 0);
            return;
        }
        if (phase == Phase.GATHER) {
            tell(p, "chosen", null, arena);
            return;
        }
        if (practice) {                     // whoever practises comes along
            for (P o : players.values()) {
                if (!playing(o)) continue;
                o.state = State.READY;
                out.add(new Effect.Dress(o.id, o.fighter, false));
                move(o, Place.ARENAS, 0);
            }
            endPractice();
        }
        if (phase != Phase.LOBBY) {
            tell(p, "running", null, 0);
            return;
        }
        arena = which < 0 ? rnd.nextInt(rules.arenas()) : which;
        phase = Phase.GATHER;
        gatherAt = colourAt = waitedAt = now;
        longWait = undecided();
        phaseEnd = gatherEnd();
        boolean waiting = phaseEnd - now > rules.gatherTicks();
        warned = false;
        out.add(new Effect.Prepare(arena));
        say("arena", id, arena);
        if (waiting) say("get-ready", null, seconds((int) (phaseEnd - now)));
    }

    private boolean undecided() {
        return !none(State.COLOUR);
    }

    /** Is there somebody in the lobby who could still step on a free colour, and hasn't stood through a whole wait before? */
    private boolean lobbyMayCome() {
        int taken = 0;
        boolean lobby = false;
        for (P p : players.values()) {
            if (p.colour != 0) taken++;
            lobby |= p.state == State.LOBBY && !p.idle;
        }
        return lobby && taken < COLOURS;
    }

    /** Until when to wait: long for a colour without a fighter, short for the lobby, a moment once nobody is missing. */
    private long gatherEnd() {
        if (undecided()) {
            colourAt = waitedAt = now;
            return gatherAt + rules.gatherOthersTicks();
        }
        if (lobbyMayCome()) {
            waitedAt = now;
            return Math.max(gatherAt + rules.gatherLobbyTicks(), colourAt + rules.gatherTicks());
        }
        return waitedAt + rules.gatherTicks();
    }

    // ------------------------------------------------------------------ the round

    /** Time is up: whoever has a colour wants to play and gets a fighter, one nobody has while there are such. */
    private void dressTheUndecided() {
        for (P p : players.values()) {
            if (p.state != State.COLOUR) continue;
            List<Fighter> free = new ArrayList<>(List.of(Fighter.values()));
            for (P o : players.values()) if (o.state == State.READY) free.remove(o.fighter);
            p.fighter = free.get(rnd.nextInt(free.size()));          // (eight fighters, four places)
            p.state = State.READY;
            out.add(new Effect.Dress(p.id, p.fighter, false));
            say("fighter", p.id, p.fighter.ordinal());
            tell(p, "random", null, p.fighter.ordinal());
        }
    }

    private void podium() {
        dressTheUndecided();
        List<P> in = players.values().stream().filter(p -> p.state == State.READY).toList();
        practice = in.size() == 1;
        phase = Phase.PODIUM;
        phaseEnd = now + rules.podiumTicks();
        counted = 0;
        winner = null;
        announced = false;
        keepUntil = 0;
        for (P p : players.values()) {
            p.keptColour = 0;
            p.keptFighter = null;
            p.outAt = -1;
        }
        for (int c = 1; c <= COLOURS; c++) out.add(new Effect.Lamps(c, 0));
        for (P p : in) {
            p.state = State.PODIUM;
            p.lives = practice ? 0 : rules.lives();
            if (!practice) out.add(new Effect.Lamps(p.colour, p.lives));
            move(p, Place.PODIUM, p.colour - 1);
        }
        if (practice) return;
        for (P p : players.values()) {      // everybody else watches; nobody fights without a fighter
            if (p.state != State.LOBBY) continue;
            p.idle = true;
            p.state = State.WATCH;
            out.add(new Effect.Undress(p.id));
            move(p, Place.ABOVE, 0);
            tell(p, "watch", null, 0);
        }
    }

    /** Fell off, was killed: anything that costs a life. Harmless anywhere but in a fight. */
    public void died(UUID id) {
        died(id, null);
    }

    /** @param by who knocked them off or down, or null */
    public void died(UUID id, UUID by) {
        P p = players.get(id);
        if (p == null) return;
        if (p.state == State.FIGHT && phase == Phase.FIGHT && !practice && by != null && !by.equals(id)) count(by, Effect.What.KNOCKED_OFF);
        switch (p.state) {
            case FIGHT -> {
                if (phase == Phase.RESULT) {        // decided already: the winner can't lose anymore
                    move(p, Place.SPAWN, p.colour - 1);
                } else if (loseLife(p)) {
                    down(p);
                }
            }
            case LOBBY -> move(p, Place.LOBBY, 0);
            case COLOUR -> move(p, Place.FIGHTERS, 0);
            case READY -> {
                out.add(new Effect.Dress(id, p.fighter, false));
                move(p, Place.ARENAS, 0);
            }
            case PODIUM -> {
                out.add(new Effect.Dress(id, p.fighter, false));
                move(p, Place.PODIUM, p.colour - 1);
            }
            case OUT, WATCH -> move(p, Place.ABOVE, 0);
            case DOWN, AWAY -> { }
        }
    }

    /** @return true if there is a life left */
    private boolean loseLife(P p) {
        if (practice) return true;
        p.lives--;
        count(p.id, Effect.What.FALL);
        out.add(new Effect.Lamps(p.colour, p.lives));
        if (p.lives > 0) return true;
        out(p, "out");
        return false;
    }

    private void out(P p, String line) {
        say(line, p.id, p.colour);
        out.add(new Effect.Lamps(p.colour, 0));
        out.add(new Effect.Undress(p.id));
        p.lives = 0;
        p.state = State.OUT;
        p.outAt = now;
        move(p, Place.ABOVE, 0);
    }

    private void down(P p) {
        p.state = State.DOWN;
        p.until = now + rules.downTicks();
        out.add(new Effect.Undress(p.id));
        move(p, Place.ABOVE, 0);
    }

    /** Leaves the round for good, stays as a watcher. */
    public void giveUp(UUID id) {
        P p = players.get(id);
        if (p == null || !playing(p) || p.state == State.AWAY || phase == Phase.RESULT) return;
        if (practice) back(id);
        else out(p, "gave-up");
    }

    public void tick() {
        now++;
        switch (phase) {
            case LOBBY -> { }
            case GATHER -> {
                phaseEnd = gatherEnd();
                if (!longWait && undecided()) {
                    longWait = true;
                    say("get-ready", null, seconds((int) (phaseEnd - now)));
                }
                if (!warned && phaseEnd - now <= WARN && phaseEnd - now > rules.gatherTicks()) {
                    warned = true;
                    for (P p : players.values()) if (p.state == State.COLOUR) tell(p, "random-soon", null, seconds((int) (phaseEnd - now)));
                }
                if (now >= phaseEnd) podium();
            }
            case PODIUM -> {
                while (counted < 3 && now >= phaseEnd + 20L * counted) say("start-in", null, 3 - counted++);
                if (now >= phaseEnd + 60) fight();
            }
            case FIGHT -> {
                for (P p : List.copyOf(players.values())) {
                    if (p.state == State.DOWN && now >= p.until) land(p);
                    else if (p.state == State.AWAY && now >= p.until) gone(p);
                }
            }
            case RESULT -> {
                if (!announced && now >= phaseEnd) {
                    announced = true;
                    P w = players.get(winner);
                    if (winner == null) say("draw", null, 0);
                    else say("winner", winner, w == null ? 0 : w.colour);
                }
                if (now >= phaseEnd + rules.lobbyTicks()) finish();
            }
        }
        // after everything of this tick, so two who fall together are both out before anybody is called the winner
        if ((phase == Phase.FIGHT || phase == Phase.PODIUM) && !practice) judge();
    }

    private void fight() {
        phase = Phase.FIGHT;
        say("fight", null, 0);
        out.add(new Effect.Live(arena, true));
        for (P p : players.values()) {
            if (p.state != State.PODIUM) continue;
            p.state = State.FIGHT;
            move(p, Place.SPAWN, p.colour - 1);
            if (!practice) count(p.id, Effect.What.FIGHT);
        }
    }

    private void land(P p) {
        p.state = State.FIGHT;
        out.add(new Effect.Dress(p.id, p.fighter, true));
        move(p, Place.SPAWN, rnd.nextInt(COLOURS));
        out.add(new Effect.Protect(p.id, rules.protectTicks()));
    }

    private void gone(P p) {
        say("out", p.id, p.colour);
        out.add(new Effect.Lamps(p.colour, 0));
        drop(p);
    }

    private void judge() {
        int left = 0, here = 0;
        P last = null;
        for (P p : players.values()) {
            if (!playing(p)) continue;
            left++;
            last = p;
            if (p.state != State.AWAY) here++;
        }
        if (here == 0 && left > 0) {            // all gone home: nothing to decide
            for (P p : List.copyOf(players.values())) if (p.state == State.AWAY) drop(p);
            winner = left == 1 && anyOut() ? last.id : null;
            if (winner == null) {
                finish();
                return;
            }
        } else if (left > 1) {
            if (here == 1) for (P p : players.values()) {   // one is waiting for the others: not for too long
                if (p.state == State.AWAY) p.until = Math.min(p.until, now + rules.awayAloneTicks());
            }
            return;
        } else {
            winner = last == null ? null : last.id;
        }
        if (winner != null) count(winner, Effect.What.WIN);
        phase = Phase.RESULT;
        phaseEnd = now + rules.resultTicks();
        announced = false;
        out.add(new Effect.Live(arena, false));
    }

    private boolean anyOut() {
        return players.values().stream().anyMatch(p -> p.state == State.OUT);
    }

    /** Everybody back to the lobby. Colour and fighter stay on offer ("again") for a moment. */
    private void finish() {
        phase = Phase.LOBBY;
        out.add(new Effect.Live(arena, false));
        arena = -1;
        keepUntil = now + rules.keepTicks();
        List<P> played = new ArrayList<>();
        for (P p : players.values()) {
            int colour = p.colour;
            Fighter f = p.fighter;
            long outAt = p.outAt;
            toLobby(p);
            if (colour != 0 && f != null) {
                p.keptColour = colour;
                p.keptFighter = f;
                p.outAt = outAt;
                played.add(p);
            }
        }
        // whoever asked to play gets a free colour, or the place of the first one out
        played.sort(java.util.Comparator.comparingLong(p -> p.outAt < 0 ? Long.MAX_VALUE : p.outAt));
        for (P w : players.values()) {
            if (!w.wantsIn || w.keptColour != 0) continue;
            int c = freeColour();
            if (c == 0 && !played.isEmpty()) {
                P first = played.removeFirst();
                c = first.keptColour;
                first.keptColour = 0;
                first.keptFighter = null;
                tell(first, "your-turn-to-watch", w.id, 0);
            }
            if (c == 0) break;
            take(w, c);
            say("colour", w.id, c);
            move(w, Place.FIGHTERS, 0);
        }
        for (P p : played) tell(p, "again-offer", null, seconds(rules.keepTicks()));
    }

    private int freeColour() {
        for (int c = 1; c <= COLOURS; c++) if (holder(c) == null && keptFor(c) == null) return c;
        return 0;
    }

    // ------------------------------------------------------------------ our additions

    /** Same colour, same fighter, straight to the arena buttons. */
    public void again(UUID id) {
        P p = players.get(id);
        if (p == null || p.state != State.LOBBY) return;
        if (p.keptColour == 0 || now >= keepUntil || holder(p.keptColour) != null) {
            tell(p, "again-late", null, 0);
            return;
        }
        Fighter f = p.keptFighter;
        take(p, p.keptColour);
        fighter(id, f);
    }

    /** May this player press "again" right now? */
    public boolean canAgain(UUID id) {
        P p = players.get(id);
        return p != null && p.state == State.LOBBY && p.keptColour != 0 && now < keepUntil && holder(p.keptColour) == null;
    }

    /** /play: whatever gets this player into a fight from where they are. */
    public void play(UUID id) {
        P p = players.get(id);
        if (p == null) return;
        switch (p.state) {
            case WATCH, OUT -> wantIn(id, !p.wantsIn);
            case LOBBY -> {
                if (canAgain(id)) again(id);
                else tell(p, "colour-first", null, 0);
            }
            case COLOUR -> tell(p, "fighter-first", null, 0);
            case READY -> tell(p, "arena-first", null, 0);
            case PODIUM, FIGHT, DOWN, AWAY -> tell(p, "in-it", null, 0);
        }
    }

    /** /leave: out of the fight (then watching), or back to the lobby. */
    public void leave(UUID id) {
        P p = players.get(id);
        if (p == null) return;
        if (playing(p)) giveUp(id);
        else if (p.state == State.COLOUR || p.state == State.READY) back(id);
        else tell(p, p.state == State.LOBBY ? "already-lobby" : "running", null, 0);
    }

    /** A watcher asks for a place in the next round (or takes it back). */
    public void wantIn(UUID id, boolean want) {
        P p = players.get(id);
        if (p == null || p.state != State.WATCH && p.state != State.OUT) return;
        p.wantsIn = want;
        tell(p, want ? "in-line" : "not-in-line", null, 0);
    }

    // ------------------------------------------------------------------

    private void move(P p, Place place, int spot) {
        out.add(new Effect.Move(p.id, place, spot));
    }

    private void count(UUID who, Effect.What what) {
        out.add(new Effect.Count(who, what));
    }

    private void say(String key, UUID who, int n) {
        out.add(new Effect.Say(key, who, n));
    }

    private void tell(P to, String key, UUID who, int n) {
        out.add(new Effect.Tell(to.id, key, who, n));
    }

    private static int seconds(long ticks) {
        return (int) ((ticks + 19) / 20);
    }
}
