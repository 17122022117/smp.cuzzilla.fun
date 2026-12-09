package fun.cuzzilla.smp.polish.core;

import java.util.Collection;
import java.util.UUID;

/**
 * Chunk loaders (owner, 2026-12-09): who may place one where. Pure: the plugin feeds the loaders that exist.
 * One loader per chunk, {@code perPlayer} per owner, {@code maxTotal} on the whole server (the homelab CPU is weak).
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
        int cx = x >> 4, cz = z >> 4, mine = 0;
        for (Loader l : existing) {
            if (l.sameChunk(world, cx, cz)) return Verdict.SAME_CHUNK;
            if (l.owner().equals(owner)) mine++;
        }
        if (mine >= perPlayer) return Verdict.OWN_LIMIT;
        if (existing.size() >= maxTotal) return Verdict.SERVER_CAP;
        return Verdict.OK;
    }

    public static long owned(Collection<Loader> existing, UUID owner) {
        return existing.stream().filter(l -> l.owner().equals(owner)).count();
    }
}
