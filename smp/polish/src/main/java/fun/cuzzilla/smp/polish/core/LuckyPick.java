package fun.cuzzilla.smp.polish.core;

import java.util.ArrayList;
import java.util.List;
import java.util.random.RandomGenerator;

/**
 * One result of a lucky block, down to what a player gets to see of it: "diamonds:13", "tool:diamond_axe",
 * "guns:grenades:frag,frag,smoke". All of it is rolled together with the outcome, at the break, and kept in the debt; the
 * tile, the card, the line in chat and the payout only read it, so they can't disagree (review 2026-12-27: the card showed a
 * pickaxe, the block paid a shovel). A result without its details (forced in a test, or owed since before this) gets them
 * from {@link #complete}.
 */
public record LuckyPick(String id, String shape, List<String> with) {
    /** Outcomes that come in shapes: a word of their own between the id and the details. */
    private static final List<String> SHAPED = List.of("guns", "cars", "gadget");

    /** What this server has to choose from. Lists may be empty (switched off). */
    public interface Stock {
        /** [min, max] of every item of a plain outcome (config {@code lucky-blocks.loot}), in config order; empty = not a plain one. */
        List<int[]> loot(String id);

        /** Ids to pick from: "tool", "disc", "trim", "guns", "cars", "gadget" (shapes), "ammo", "grenade", "car-part". */
        List<String> any(String kind);

        /** How many are picked: "disc", "grenade". */
        int count(String kind);

        /** t1, t2 or t3 for "guns" or "cars", by its weights. */
        String tier(String of, RandomGenerator rnd);
    }

    public static LuckyPick of(String pick) {
        String[] v = pick.split(":", 3);
        boolean shaped = SHAPED.contains(v[0]);
        String shape = shaped && v.length > 1 ? v[1] : "", with = shaped ? v.length > 2 ? v[2] : "" : v.length > 1 ? v[1] : "";
        return new LuckyPick(v[0], shape, with.isEmpty() ? List.of() : List.of(with.split(",")));
    }

    @Override public String toString() {
        return id + (shape.isEmpty() ? "" : ":" + shape) + (with.isEmpty() ? "" : ":" + String.join(",", with));
    }

    /** The message key part: "diamonds", "guns-ammo". */
    public String key() {
        return shape.isEmpty() ? id : id + "-" + shape;
    }

    /** The {@code i}-th detail as a number. */
    public int number(int i) {
        return Integer.parseInt(with.get(i));
    }

    /** The same result with every detail filled in; one that has them all stays as it is. */
    public static LuckyPick complete(String pick, RandomGenerator rnd, Stock stock) {
        LuckyPick p = of(pick);
        List<int[]> loot = stock.loot(p.id);
        if (!loot.isEmpty()) {
            boolean whole = p.with.size() == loot.size() && p.with.stream().allMatch(n -> n.matches("\\d{1,4}"));
            return whole ? p : p.details(loot.stream().map(r -> Integer.toString(LuckyTable.amount(rnd, r[0], r[1]))).toList());
        }
        if (SHAPED.contains(p.id) && !stock.any(p.id).contains(p.shape)) {
            if (stock.any(p.id).isEmpty()) return p;
            p = new LuckyPick(p.id, one(stock.any(p.id), rnd), List.of());
        }
        return switch (p.key()) {
            case "tool" -> p.fromList(List.of(stock.any("tool")), rnd);
            case "discs" -> {
                List<List<String>> l = new ArrayList<>();
                for (int i = 0; i < stock.count("disc"); i++) l.add(stock.any("disc"));
                for (int i = 0; i < stock.count("disc"); i++) l.add(stock.any("trim"));
                yield p.fromList(l, rnd);
            }
            case "guns-ammo" -> p.fromList(List.of(stock.any("ammo")), rnd);
            case "guns-grenades" -> p.fromList(java.util.Collections.nCopies(stock.count("grenade"), stock.any("grenade")), rnd);
            case "guns-parts" -> p.with.size() == 1 && p.with.get(0).matches("t[123]") ? p : p.details(List.of(stock.tier("guns", rnd)));
            case "cars-part" -> p.with.size() == 1 && p.with.get(0).matches("[a-z]+_t[123]") ? p
                    : p.details(List.of(one(stock.any("car-part"), rnd) + "_" + stock.tier("cars", rnd)));
            default -> p;
        };
    }

    private LuckyPick details(List<String> d) {
        return new LuckyPick(id, shape, List.copyOf(d));
    }

    /** One detail from each list, unless the ones it has already fit. */
    private LuckyPick fromList(List<List<String>> lists, RandomGenerator rnd) {
        if (lists.stream().anyMatch(List::isEmpty)) return this;
        boolean whole = with.size() == lists.size();
        for (int i = 0; whole && i < with.size(); i++) whole = lists.get(i).contains(with.get(i));
        return whole ? this : details(lists.stream().map(l -> one(l, rnd)).toList());
    }

    private static String one(List<String> l, RandomGenerator rnd) {
        return l.get(rnd.nextInt(l.size()));
    }
}
