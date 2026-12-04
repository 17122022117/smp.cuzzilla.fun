package fun.cuzzilla.smp.polish.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Right-click harvest: which crops qualify and which drop is the seed that gets planted again. Material keys are
 * vanilla ids without namespace ("wheat"). Pure logic, so the dupe-relevant part (exactly one seed consumed) is unit
 * tested without a server.
 */
public final class CropRules {
    /** crop block → the item that replants it */
    private static final Map<String, String> SEED = Map.of(
            "wheat", "wheat_seeds",
            "carrots", "carrot",
            "potatoes", "potato",
            "beetroots", "beetroot_seeds",
            "nether_wart", "nether_wart",
            "cocoa", "cocoa_beans");

    public record Drop(String type, int amount) {
        public Drop {
            if (amount < 0) throw new IllegalArgumentException("negative amount");
        }
    }

    public record Harvest(List<Drop> give, String seed) {}

    private CropRules() {}

    public static boolean harvestable(String crop) {
        return SEED.containsKey(crop);
    }

    public static Optional<String> seedFor(String crop) {
        return Optional.ofNullable(SEED.get(crop));
    }

    /**
     * The drops minus exactly one seed, or empty when the drops hold no seed (then nothing is replanted and the
     * caller must not harvest: a free replant would create an item out of nothing). Empty stacks are dropped.
     */
    public static Optional<Harvest> takeSeed(String crop, List<Drop> drops) {
        String seed = SEED.get(crop);
        if (seed == null) return Optional.empty();
        List<Drop> out = new ArrayList<>();
        boolean taken = false;
        for (Drop d : drops) {
            if (!taken && d.type().equals(seed) && d.amount() > 0) {
                taken = true;
                if (d.amount() > 1) out.add(new Drop(d.type(), d.amount() - 1));
            } else if (d.amount() > 0) {
                out.add(d);
            }
        }
        return taken ? Optional.of(new Harvest(List.copyOf(out), seed)) : Optional.empty();
    }
}
