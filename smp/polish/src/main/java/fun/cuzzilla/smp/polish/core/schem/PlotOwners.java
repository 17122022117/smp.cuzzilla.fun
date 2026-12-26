package fun.cuzzilla.smp.polish.core.schem;

import java.util.UUID;

/**
 * Who owns this box? The plot server's plots answer it (docs/PLOTWORLD-PLAN.md); no other server has an answer, and
 * without one saving a build doesn't exist there. Asked on the main thread, several times during one save.
 */
@FunctionalInterface
public interface PlotOwners {
    /** True only when every block of the box lies in one plot that this player owns (being added to it isn't enough). */
    boolean owns(UUID player, String world, BlockBox box);
}
