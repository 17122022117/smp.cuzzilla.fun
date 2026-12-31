package fun.cuzzilla.smp.polish.core.race;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** The one tip after a drift run: what cost the most points in it, by a rough estimate (docs/DRIFT-PLAN.md § The game explains it). Pure. */
public enum DriftTip {
    HIT, SPIN, OFF, LINKS, ANGLE, PACE, ZONES, NONE;

    private record Cost(DriftTip tip, double points) {
    }

    /** Its line (race-drift-tip-...): a road without corners to score in has its own words where the usual ones speak of bends. */
    public String line(DriftScore.Sum s) {
        return "race-drift-tip-" + name().toLowerCase(java.util.Locale.ROOT) + (s.zonesOf() == 0 && (this == HIT || this == OFF || this == LINKS) ? "-straight" : "");
    }

    /** {@code before}: the tip after their last run (never the same twice in a row); null: none yet. */
    public static DriftTip of(DriftScore.Sum s, DriftTip before) {
        List<Cost> c = new ArrayList<>();
        c.add(new Cost(HIT, s.lostHit()));
        c.add(new Cost(SPIN, s.lostSpin()));
        c.add(new Cost(OFF, s.lostOff()));
        double got = Math.max(s.total(), 200 * s.scale());
        c.add(new Cost(LINKS, 0.12 * got * Math.max(0, 5 - s.links())));
        if (s.slid() > 0) {
            c.add(new Cost(ANGLE, 0.5 * got * Math.max(0, Math.min(2, DriftScore.depth(33) / Math.max(0.1, DriftScore.depth(s.angle())) - 1))));
            c.add(new Cost(PACE, got * Math.max(0, 1 / Math.max(0.3, s.pace()) - 1)));
        }
        if (s.zonesOf() > 0) c.add(new Cost(ZONES, 0.08 * got * (s.zonesOf() - s.zones())));
        return c.stream().filter(x -> x.tip() != before && x.points() >= 0.05 * got).max(Comparator.comparingDouble(Cost::points)).map(Cost::tip).orElse(NONE);
    }
}
