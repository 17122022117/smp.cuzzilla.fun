package fun.cuzzilla.smp.polish.core;

import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;

/**
 * The turrets of one base as they are kept with its owner (docs/BASE-TURRETS.md): where each stands and how many rounds are
 * in it, and what all of them together do. The two switches outlive the blocks.
 *
 * @param on        they shoot at all
 * @param strangers they also shoot people who aren't friends when no raid is on (monsters and raiders always)
 */
public record Turrets(boolean on, boolean strangers, List<One> all) {
    public record One(String world, int x, int y, int z, int rounds) {
        public String key() { return world + ":" + x + ":" + y + ":" + z; }
        public One withRounds(int n) { return new One(world, x, y, z, Math.max(0, n)); }
    }

    public static final Turrets NONE = new Turrets(true, false, List.of());

    public Turrets { all = List.copyOf(all); }

    public One at(String key) {
        for (One t : all) if (t.key().equals(key)) return t;
        return null;
    }

    public Turrets withOn(boolean o) { return new Turrets(o, strangers, all); }
    public Turrets withStrangers(boolean s) { return new Turrets(on, s, all); }

    public Turrets plus(One t) {
        List<One> l = new ArrayList<>(all);
        l.add(t);
        return new Turrets(on, strangers, l);
    }

    public Turrets minus(String key) { return new Turrets(on, strangers, all.stream().filter(t -> !t.key().equals(key)).toList()); }

    /** None stands any more: their base is gone. */
    public Turrets down() { return new Turrets(on, strangers, List.of()); }

    public Turrets rounds(String key, UnaryOperator<Integer> n) {
        return new Turrets(on, strangers, all.stream().map(t -> t.key().equals(key) ? t.withRounds(n.apply(t.rounds())) : t).toList());
    }

    public int empty() { return (int) all.stream().filter(t -> t.rounds() == 0).count(); }
}
