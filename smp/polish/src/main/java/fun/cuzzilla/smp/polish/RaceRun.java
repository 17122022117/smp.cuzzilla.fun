package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.race.BuiltTrack;
import fun.cuzzilla.smp.polish.core.race.Limits;
import fun.cuzzilla.smp.polish.core.race.PoseTrace;
import fun.cuzzilla.smp.polish.core.race.Proving;
import fun.cuzzilla.smp.polish.core.race.ResetRules;
import fun.cuzzilla.smp.polish.core.race.TimeTrial;
import fun.cuzzilla.smp.polish.core.race.Timing;
import java.util.UUID;
import org.bukkit.entity.Player;

/**
 * One player's time on a track in a race car (docs/RACING-PLAN.md § Modes): a time trial, a race or the proving ground.
 * The car, the copy of the track it is on, its clock, its timing and track limits, its lap trace, its reset state.
 * Plain state; RaceGame drives it.
 */
final class RaceRun {
    enum Mode { TRIAL, RACE, PROVING }

    final UUID id;
    final String name;
    final RaceWorld.Track track;
    final int copy;
    final String car;
    final Mode mode;
    Player player;
    CarNet.Body body;
    /** On the shared copy of a drift map (RaceGame.together). */
    boolean together;
    /** What this driver was last told is over the others' cars (DriftRuns.overs), and when. */
    final java.util.Map<Integer, int[]> toldOver = new java.util.HashMap<>();
    double toldOverAt = Double.NEGATIVE_INFINITY;

    /** The car's steps in server time (core.race.RaceClock over CarNet.serverMs); set with the car. */
    fun.cuzzilla.smp.polish.core.race.RaceClock clock = seq -> Double.NaN;
    int lastSeq = -1, poses;

    TimeTrial trial;                  // TRIAL
    Timing timing;                    // RACE (TRIAL: trial.timing())
    Limits limits;                    // RACE (TRIAL: trial.limits())
    Proving proving;                  // PROVING
    final PoseTrace.Recorder trace = new PoseTrace.Recorder();
    final ResetRules.Watch watch = new ResetRules.Watch();
    /** Endless stuck resets onto one pose: step farther back (core.race.ResetLoop); resetBack = steps for this reset. */
    final fun.cuzzilla.smp.polish.core.race.ResetLoop resetLoop = new fun.cuzzilla.smp.polish.core.race.ResetLoop();
    int resetBack;
    /** What this car drove on the track, until it is written to the player's distance (RaceGame.keepDistance). */
    final fun.cuzzilla.smp.polish.core.race.Odometer driven = new fun.cuzzilla.smp.polish.core.race.Odometer();

    /** A standing start: the clock starts when the car first moves (TRIAL). */
    boolean standing;
    /** This lap had a reset or a cut (a race lap that won't be a record). */
    boolean dirtyLap;

    // the last pose (world coordinates; along = distance along the course; alongSpeed in b/s, negative = backwards)
    boolean havePose;
    double t, x, y, z, vx, vz, yaw, speed, along = Double.NaN, alongSpeed;
    int input;
    /** Some of this lap was driven changing gear by hand (its time carries an "M"). */
    boolean byHand;
    /** On the proving ground's drag strip (by hand only), and the seconds to the start still shown. */
    boolean strip;
    int count;

    // reset: asked at (server s; NaN = none), why, and the hold after placing
    double resetAsked = Double.NaN;
    String resetWhy;
    double holdUntil = Double.NaN;
    boolean gapShown;

    // a jump to a far place (RaceGame.jump): its number, waiting for the server's chunks, then for the client's
    int jump;
    boolean jumping;
    BuiltTrack.Pose ground;
    int groundBy;

    // HUD
    double flashUntil = Double.NaN;   // a lap time / warning stays on the action bar until then
    net.kyori.adventure.text.Component flash;
    net.kyori.adventure.bossbar.BossBar bar;
    /** The sidebar and our client's minimap are away while the car drives. */
    final fun.cuzzilla.smp.polish.core.race.DriveHud driveHud = new fun.cuzzilla.smp.polish.core.race.DriveHud();
    /** The tick from which the sidebar shows (a big result covers its place before). */
    long sidebarFrom;
    int stepHint;                     // 0 none, bit 1 = up shown, bit 2 = down shown (this session)
    boolean ending;                   // being taken down (no re-entry from the seat callback)

    RaceRun(Player p, RaceWorld.Track track, int copy, String car, Mode mode) {
        this.id = p.getUniqueId();
        this.name = p.getName();
        this.player = p;
        this.track = track;
        this.copy = copy;
        this.car = car;
        this.mode = mode;
    }

    Timing timing() {
        return trial != null ? trial.timing() : timing;
    }

    Limits limits() {
        return trial != null ? trial.limits() : limits;
    }

    /** The car's step as server seconds (NaN while the car's race clock is unknown: no driver, no report yet). */
    double time(int seq) {
        return clock.seconds(seq);
    }
}
