package fun.cuzzilla.smp.polish.core.race;

import java.util.ArrayList;
import java.util.List;

/**
 * The proving ground's measurements for one car (docs/RACING-PLAN.md § Modes 6), from the server's own poses in the
 * track's coordinates, measured the way the reference numbers in proving.ref.json are (ProvingChecks), so a player's
 * run reads next to the bot's:
 * <ul>
 * <li><b>Drag</b>: a standing start behind the start line (the car stood still within {@link #ARM_BEHIND} blocks of it)
 * starts the clock on its first movement; the LINE gates "100" and "201" and the finish give the times, the trap speed
 * is the distance from line "trap" to the finish over the time between them.</li>
 * <li><b>Braking</b>: crossing the pad named "braking line" (a thin strip; crossed along +x or -x) gives the speed
 * then; the distance from the line to where the car stops (below {@link #STOPPED}) is the result. Speeding up again by
 * more than 1 b/s after the line cancels it (that was no braking run).</li>
 * <li><b>Slalom</b>: the time from 8 blocks before the first "slalom" marker to 8 after the last, along the strip.</li>
 * </ul>
 * Pure.
 */
public final class Proving {
    public enum Kind { DRAG, BRAKING, SLALOM }

    /**
     * A finished measurement. DRAG: t100, t201, quarter (s), trap (b/s); BRAKING: from (b/s), distance (blocks);
     * SLALOM: time (s).
     */
    public record Result(Kind kind, double[] values) {
    }

    static final double ARM_BEHIND = 15, MOVING = 0.1, STARTED = 0.02, STOPPED = 0.2, SLALOM_LEAD = 8;

    private final BuiltTrack t;
    private final BuiltTrack.Gate start, l100, l201, trap, finish;
    private final double brakeX, brakeZ0, brakeZ1;          // the braking line (NaN = none)
    private final double slalomFrom, slalomTo;              // along the strip from the start line (NaN = none)

    private boolean havePose;
    private double pt, px, py, pz, pspeed, palong;
    // drag
    private boolean armed;
    private double dragStart = Double.NaN, t100, t201, tTrap;
    // braking
    private double brakeFrom = Double.NaN, brakeAtX, brakeDir, brakeMin;
    // slalom
    private double slalomIn = Double.NaN;

    public Proving(BuiltTrack t) {
        this.t = t;
        this.start = t.gates(BuiltTrack.GateKind.START).stream().findFirst().orElse(null);
        this.finish = t.gates(BuiltTrack.GateKind.FINISH).stream().findFirst().orElse(null);
        this.l100 = line("100");
        this.l201 = line("201");
        this.trap = line("trap");
        double bx = Double.NaN, z0 = Double.NaN, z1 = Double.NaN;
        for (TrackSpec.Pad p : t.spec.pads)
            if ("braking line".equals(p.name()) && !p.hole()) {
                bx = (Math.min(p.x0(), p.x1()) + Math.max(p.x0(), p.x1()) + 1) / 2.0;
                z0 = Math.min(p.z0(), p.z1());
                z1 = Math.max(p.z0(), p.z1()) + 1;
            }
        brakeX = bx;
        brakeZ0 = z0;
        brakeZ1 = z1;
        double sf = Double.NaN, st = Double.NaN;
        for (TrackSpec.Markers m : t.spec.markers)
            if ("slalom".equals(m.name())) {
                double startRaw = Double.isNaN(t.spec.startAt) ? 0 : t.spec.startAt;
                sf = m.from() - startRaw - SLALOM_LEAD;
                st = m.to() - startRaw + SLALOM_LEAD;
            }
        slalomFrom = sf;
        slalomTo = st;
    }

    private BuiltTrack.Gate line(String name) {
        for (BuiltTrack.Gate g : t.gates(BuiltTrack.GateKind.LINE)) if (name.equals(g.name())) return g;
        return null;
    }

    /** The car was placed (a reset, a restart): every measurement in progress is dropped. */
    public void teleported() {
        havePose = false;
        armed = false;
        dragStart = Double.NaN;
        brakeFrom = Double.NaN;
        slalomIn = Double.NaN;
    }

    /** Is a drag run armed or running (the menu's "standing start" puts the car there)? */
    public boolean dragArmed() {
        return armed || !Double.isNaN(dragStart);
    }

    /** One pose of the car in the track's coordinates at time {@code t}, its speed in b/s. */
    public List<Result> pose(double time, double x, double y, double z, double speed) {
        List<Result> out = new ArrayList<>();
        double along = t.distanceAlong(x, z);
        if (havePose && time > pt) {
            drag(time, x, y, z, speed, along, out);
            braking(time, x, z, speed, out);
            slalom(time, along, out);
        }
        havePose = true;
        pt = time;
        px = x;
        py = y;
        pz = z;
        pspeed = speed;
        palong = along;
        return out;
    }

    private double at(BuiltTrack.Gate g, double time, double x, double y, double z) {
        if (g == null) return Double.NaN;
        double u = g.cross(px, py, pz, x, y, z);
        return u < 0 ? Double.NaN : pt + u * (time - pt);
    }

    private void drag(double time, double x, double y, double z, double speed, double along, List<Result> out) {
        if (start == null || finish == null) return;
        if (Double.isNaN(dragStart)) {
            boolean started = speed >= STARTED;
            if (!started && along <= 0 && along >= -ARM_BEHIND && t.onTrack(x, z)) armed = true;
            else if (armed && started) {                         // it moved: the clock runs from the last standing pose
                if (along > 0 || pspeed >= STARTED) armed = false; // (rolled over the line first: no standing start)
                else {
                    armed = false;
                    dragStart = pt;
                    t100 = t201 = tTrap = Double.NaN;
                }
            }
            if (Double.isNaN(dragStart)) return;
        }
        double c;
        if (!Double.isNaN(c = at(l100, time, x, y, z))) t100 = c - dragStart;
        if (!Double.isNaN(c = at(l201, time, x, y, z))) t201 = c - dragStart;
        if (!Double.isNaN(c = at(trap, time, x, y, z))) tTrap = c - dragStart;
        if (!Double.isNaN(c = at(finish, time, x, y, z))) {
            double q = c - dragStart;
            double trapSpeed = trap == null || Double.isNaN(tTrap) ? Double.NaN : (finish.s() - trap.s()) / (q - tTrap);
            out.add(new Result(Kind.DRAG, new double[] {Timing.ms(t100), Timing.ms(t201), Timing.ms(q), trapSpeed}));
            dragStart = Double.NaN;
        } else if (speed < MOVING && time - dragStart > 1) {
            dragStart = Double.NaN;                              // stopped on the strip: that run is over
        }
    }

    private void braking(double time, double x, double z, double speed, List<Result> out) {
        if (Double.isNaN(brakeX)) return;
        if (Double.isNaN(brakeFrom)) {
            double d0 = px - brakeX, d1 = x - brakeX;
            if (d0 == d1 || Math.signum(d0) == Math.signum(d1) && d1 != 0) return;
            double u = d0 / (d0 - d1), cz = pz + (z - pz) * u;
            if (cz < brakeZ0 || cz > brakeZ1) return;
            brakeFrom = pspeed + (speed - pspeed) * u;
            brakeAtX = brakeX;
            brakeDir = Math.signum(d1 - d0);
            brakeMin = speed;
            return;
        }
        brakeMin = Math.min(brakeMin, speed);
        if (speed > brakeMin + 1) {                              // speeding up again: no braking run
            brakeFrom = Double.NaN;
            return;
        }
        if (speed < STOPPED) {
            double dist = (x - brakeAtX) * brakeDir;
            if (dist > 0) out.add(new Result(Kind.BRAKING, new double[] {brakeFrom, dist}));
            brakeFrom = Double.NaN;
        }
    }

    private void slalom(double time, double along, List<Result> out) {
        if (Double.isNaN(slalomFrom)) return;
        if (palong < slalomFrom && along >= slalomFrom) {
            slalomIn = pt + (slalomFrom - palong) / (along - palong) * (time - pt);
            return;
        }
        if (!Double.isNaN(slalomIn) && palong < slalomTo && along >= slalomTo) {
            double c = pt + (slalomTo - palong) / (along - palong) * (time - pt);
            out.add(new Result(Kind.SLALOM, new double[] {Timing.ms(c - slalomIn)}));
            slalomIn = Double.NaN;
        } else if (!Double.isNaN(slalomIn) && along < slalomFrom - 2) {
            slalomIn = Double.NaN;                               // backed out of it
        }
    }
}
