package fun.cuzzilla.smp.polish.core;

import java.util.List;

/** Milestone thresholds: which steps did a counter cross going from {@code before} to {@code after}? */
public final class Steps {
    private Steps() {}

    public static List<Long> crossed(long before, long after, List<Long> steps) {
        return steps.stream().filter(s -> before < s && s <= after).sorted().toList();
    }
}
