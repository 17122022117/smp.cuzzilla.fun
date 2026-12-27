package fun.cuzzilla.smp.polish.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.IntSupplier;

/** Animal stacking, the decisions (DECISIONS.md § Animals that stand together). Pure; Herds does what they say. */
public final class HerdRules {
    private HerdRules() {}

    /** One animal (size 1) or stack in a pen. ready: nobody has bothered it for a while. */
    public record One(int id, int size, boolean ready, double x, double y, double z) {}

    /** {@code from} goes into {@code into}. */
    public record Join(int into, int from) {}

    /**
     * Who joins whom, among animals of the same kind in one pen and one chunk. Fewer than {@code min} animals stay as they
     * are (two you just led in are yours to look at), unless there is a stack already. The biggest takes in the others
     * within {@code reach} blocks until it holds {@code max}; what is too much for it starts the next one.
     */
    public static List<Join> joins(List<One> all, int min, int max, double reach) {
        List<Join> out = new ArrayList<>();
        int total = 0;
        boolean stack = false;
        for (One o : all) {
            total += o.ready || o.size > 1 ? o.size : 0;
            stack |= o.size > 1;
        }
        if (total < min && !stack) return out;
        List<One> left = new ArrayList<>(all);
        left.removeIf(o -> !o.ready);
        left.sort((a, b) -> a.size != b.size ? Integer.compare(b.size, a.size) : Integer.compare(a.id, b.id));
        while (!left.isEmpty()) {
            One into = left.removeFirst();
            int size = into.size;
            for (var it = left.iterator(); it.hasNext(); ) {
                One o = it.next();
                if (size + o.size > max || far(into, o, reach)) continue;
                size += o.size;
                out.add(new Join(into.id, o.id));
                it.remove();
            }
        }
        return out;
    }

    private static boolean far(One a, One b, double reach) {
        double dx = a.x - b.x, dy = a.y - b.y, dz = a.z - b.z;
        return dx * dx + dy * dy + dz * dz > reach * reach;
    }

    /** Damage that would have met every animal standing on that spot, not one of them (EntityDamageEvent.DamageCause names). */
    private static final Set<String> EVERYONE = Set.of("CONTACT", "ENTITY_SWEEP_ATTACK", "SUFFOCATION", "FALL", "FIRE", "LAVA",
            "DROWNING", "BLOCK_EXPLOSION", "ENTITY_EXPLOSION", "VOID", "LIGHTNING", "FALLING_BLOCK", "DRAGON_BREATH", "HOT_FLOOR",
            "CAMPFIRE", "FREEZE", "WORLD_BORDER", "KILL");

    public static boolean hitsEveryone(String cause) {
        return EVERYONE.contains(cause);
    }

    /**
     * The other chickens' egg timers, {@code ticks} later. Returns how many of them laid; those start over with {@code next}
     * (vanilla: 6000 to 11999 ticks), the time past zero counted, so the rate stays vanilla's.
     */
    public static int lay(int[] left, int ticks, IntSupplier next) {
        int laid = 0;
        for (int i = 0; i < left.length; i++) {
            left[i] -= ticks;
            while (left[i] <= 0) {
                laid++;
                left[i] += Math.max(1, next.getAsInt());
            }
        }
        return laid;
    }

    /**
     * How long the front chicken really ticked since the last look: its own timer says so (a chicken far from every player
     * ticks less). When it laid in between, the timer started over: then the time that passed for the entity.
     */
    public static int ticked(int timerBefore, int timerNow, int lived) {
        return timerNow <= timerBefore ? timerBefore - timerNow : Math.max(0, lived);
    }

    /** The chance one sheep starts to eat in {@code ticks} ticks: vanilla rolls 1 in 1000 a tick. */
    public static double eats(int ticks) {
        return ticks <= 0 ? 0 : 1 - Math.pow(0.999, ticks);
    }
}
