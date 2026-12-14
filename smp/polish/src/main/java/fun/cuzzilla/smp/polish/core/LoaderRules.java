package fun.cuzzilla.smp.polish.core;

import java.util.Collection;
import java.util.UUID;

/**
 * Chunk loaders (owner, 2026-12-09): who may place one where. Pure: the plugin feeds the loaders that exist.
 * One loader per chunk, {@code perPlayer} per owner, optionally {@code maxTotal} on the whole server (0 = no cap: owner
 * 2026-12-10, a full server cap blocked players behind loaders they couldn't reach). A loader is dormant (loads nothing)
 * while its owner has been away longer than the dormant window; it wakes when they're back.
 */
public final class LoaderRules {
    /** One placed loader: its owner and the chunk it keeps loaded. */
    public record Loader(UUID owner, String ownerName, String world, int x, int y, int z, long placed) {
        public int chunkX() { return x >> 4; }
        public int chunkZ() { return z >> 4; }
        public String key() { return world + ":" + x + ":" + y + ":" + z; }
        public boolean sameChunk(String w, int cx, int cz) { return world.equals(w) && chunkX() == cx && chunkZ() == cz; }
    }

    public enum Verdict { OK, SAME_CHUNK, OWN_LIMIT, SERVER_CAP }

    private LoaderRules() {
    }

    public static Verdict place(Collection<Loader> existing, UUID owner, String world, int x, int z, int perPlayer, int maxTotal) {
        return place(existing, w -> true, owner, world, x, z, perPlayer, maxTotal);
    }

    /**
     * Only loaders in a loaded world ({@code live}) count: a record left in a world that isn't loaded (a replaced or
     * unloaded world, never verified) must not hold one of the owner's slots for good (review REG-3).
     */
    public static Verdict place(Collection<Loader> existing, java.util.function.Predicate<String> live, UUID owner, String world,
                                int x, int z, int perPlayer, int maxTotal) {
        int cx = x >> 4, cz = z >> 4, mine = 0, total = 0;
        for (Loader l : existing) {
            if (!live.test(l.world())) continue;
            total++;
            if (l.sameChunk(world, cx, cz)) return Verdict.SAME_CHUNK;
            if (l.owner().equals(owner)) mine++;
        }
        if (mine >= perPlayer) return Verdict.OWN_LIMIT;
        if (maxTotal > 0 && total >= maxTotal) return Verdict.SERVER_CAP;
        return Verdict.OK;
    }

    /** Loads its chunk: owner online, or last seen within {@code dormantMillis} (0 = never dormant). */
    public static boolean active(boolean ownerOnline, Long lastSeen, long now, long dormantMillis) {
        if (ownerOnline || dormantMillis <= 0) return true;
        return lastSeen != null && now - lastSeen <= dormantMillis;
    }

    public static long owned(Collection<Loader> existing, UUID owner) {
        return existing.stream().filter(l -> l.owner().equals(owner)).count();
    }
}
