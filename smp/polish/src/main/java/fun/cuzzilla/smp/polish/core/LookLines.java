package fun.cuzzilla.smp.polish.core;

import java.util.ArrayList;
import java.util.List;

/**
 * Look-at lines the client can't know (QoL batch 4 #13 + #17): breeding cooldown, love mode, baby growth time, a pet's
 * owner. Vanilla's age: negative = a baby (ticks until grown up), positive = an adult's breeding cooldown in ticks.
 */
public final class LookLines {
    /** breeds: the animal can be bred at all. owner: a tamed animal's owner name (null = not tamed / unknown). */
    public record Animal(boolean breeds, int ageTicks, boolean inLove, boolean ageLocked, String owner) {}

    private LookLines() {}

    /** together: how many stand together as this one (animal stacking). */
    public static List<String> lines(int together, Animal a) {
        List<String> out = lines(a);
        if (together > 1) out.addFirst(together + " standing together");
        return out;
    }

    public static List<String> lines(Animal a) {
        List<String> out = new ArrayList<>();
        if (a.owner() != null) out.add("owner: " + a.owner());
        if (a.breeds()) {
            if (a.ageTicks() < 0) out.add(a.ageLocked() ? "stays a baby" : "grows up in " + clock(-a.ageTicks()));
            else if (a.inLove()) out.add("in love");
            else if (a.ageTicks() > 0) out.add("breed again in " + clock(a.ageTicks()));
            else out.add("ready to breed");
        }
        return out;
    }

    /** Ticks as m:ss (rounded up: "0:01" until it is really done). */
    public static String clock(int ticks) {
        int s = (ticks + 19) / 20;
        return (s / 60) + ":" + String.format("%02d", s % 60);
    }
}
