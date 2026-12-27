package fun.cuzzilla.smp.polish.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Chest shops: the words and numbers players see (docs/CHEST-SHOPS-PLAN.md § 3.2-3.7), pure so they are unit-tested.
 * The templates themselves live in config.yml (Messenger); this class only builds the values that go into them:
 * "1× Netherite Ingot", rough areas for the directory and Discord, compass directions, the batched sale line and the
 * offline summary.
 */
public final class ShopText {
    private ShopText() {}

    /** "12× Diamond" (a count of 1 still says 1×: a price must never look like a bare name). */
    public static String stack(long count, String name) {
        return Math.max(0, count) + "× " + clean(name);
    }

    public static String clean(String name) {
        String c = ItemCard.clean(name, ItemCard.MAX_NAME);
        return c.isEmpty() ? "item" : c;
    }

    // ------------------------------------------------------------------ where
    /** 8-way compass for an offset (Minecraft: north is -z). */
    public static String compass(double dx, double dz) {
        if (dx == 0 && dz == 0) return "here";
        double deg = Math.toDegrees(Math.atan2(dx, -dz));         // 0 = north, 90 = east
        int i = (int) Math.floorMod(Math.round(deg / 45.0), 8L);
        return new String[] {"N", "NE", "E", "SE", "S", "SW", "W", "NW"}[i];
    }

    /** How far, rounded like a person would say it: "40 m", "350 m", "1.2 km". */
    public static String distance(double blocks) {
        double d = Math.max(0, blocks);
        if (d < 100) return Math.round(d / 5.0) * 5 + " m";
        if (d < 1000) return Math.round(d / 50.0) * 50 + " m";
        return String.format(java.util.Locale.ROOT, "%.1f km", d / 1000.0);
    }

    /**
     * The rough area Discord and the directory may show for a shop whose owner shows its location: never the exact
     * block. "near spawn" within 200 blocks, else "~600 NE of spawn" (to 100) / "~1.2k NE of spawn" (to 100).
     */
    public static String area(double dx, double dz) {
        double d = Math.hypot(dx, dz);
        if (d < 200) return "near spawn";
        long r = Math.round(d / 100.0) * 100;
        String n = r < 1000 ? Long.toString(r) : String.format(java.util.Locale.ROOT, "%.1fk", r / 1000.0);
        return "~" + n + " " + compass(dx, dz) + " of spawn";
    }

    // ------------------------------------------------------------------ the floating display
    /** What the shop's floating text says; colours are the caller's (grey when not {@code live}). */
    public record Display(String top, String bottom, boolean live) {}

    public enum Kind { SELL, BUY, SHOWCASE }

    /**
     * @param salesLeft  sell: whole sales in stock; buy: sales the budget and the stock room allow ("room for")
     * @param listings   showcase: listings in stock
     * @param arriving   items fed in by hoppers, not stock yet
     */
    public static Display display(Kind kind, String item, long amount, String pay, long price, long salesLeft, int listings,
                                  long arriving, boolean paused, boolean frozen) {
        String top = switch (kind) {
            case SELL -> stack(amount, item) + " · " + stack(price, pay);
            case BUY -> "buys " + stack(amount, item) + " · pays " + stack(price, pay);
            case SHOWCASE -> "showcase · " + listings + (listings == 1 ? " item" : " items");
        };
        String bottom;
        boolean live = false;
        if (frozen) bottom = "closed for a moment";
        else if (paused) bottom = "paused";
        else if (kind == Kind.SHOWCASE) {
            live = listings > 0;
            bottom = live ? "right-click to browse" : "sold out";
        } else if (salesLeft <= 0) bottom = kind == Kind.BUY ? "not buying right now" : "sold out";
        else {
            live = true;
            bottom = kind == Kind.BUY ? "room for " + salesLeft : salesLeft + " left";
        }
        if (arriving > 0) bottom += " · +" + arriving + " arriving";
        return new Display(top, bottom, live);
    }

    // ------------------------------------------------------------------ notifications (§ 3.6)
    /**
     * Sales of one shop inside one 5 s window, for one chat line to the owner: "3 sales: 3× Netherite Ingot, paid
     * 36× Diamond · 2 left". Buy shops read "bought 16× Wheat for 1× Emerald".
     */
    public static final class Batch {
        public final Kind kind;
        public final String item, pay;
        public int sales;
        public long items, paid;
        public final long since;

        public Batch(Kind kind, String item, String pay, long since) {
            this.kind = kind; this.item = item; this.pay = pay; this.since = since;
        }

        public void add(long items, long paid) {
            sales++;
            this.items += items;
            this.paid += paid;
        }

        /** The chat line's "what" part (the template adds the brand and the stock part). */
        public String what() {
            String n = sales == 1 ? "1 sale" : sales + " sales";
            if (kind == Kind.BUY) return n + ": bought " + stack(items, item) + " for " + stack(paid, pay);
            return n + ": " + stack(items, item) + ", paid " + stack(paid, pay);
        }
    }

    /** The offline summary: sales per shop while the owner was away, merged by shop id. */
    public static final class Away {
        private final Map<String, long[]> perShop = new LinkedHashMap<>();   // shop -> {sales, items}

        public void add(String shop, long sales, long items) {
            long[] v = perShop.computeIfAbsent(shop, k -> new long[2]);
            v[0] += Math.max(0, sales);
            v[1] += Math.max(0, items);
        }

        public boolean empty() {
            return perShop.values().stream().allMatch(v -> v[0] == 0);
        }

        public long sales() { return perShop.values().stream().mapToLong(v -> v[0]).sum(); }

        public int shops() { return (int) perShop.values().stream().filter(v -> v[0] > 0).count(); }

        public Map<String, long[]> raw() { return perShop; }

        /** "14 sales in 3 shops" / "1 sale in 1 shop". */
        public String what() {
            long s = sales();
            int n = shops();
            return (s == 1 ? "1 sale" : s + " sales") + " in " + (n == 1 ? "1 shop" : n + " shops");
        }
    }

    // ------------------------------------------------------------------ the directory (/shops)
    /** A shop as the directory lists it (no item stacks here: names and numbers only). */
    public record Entry(String id, boolean located, double dx, double dz, String item, boolean live) {}

    /**
     * Directory order: shops with a shown location nearest first, then the hidden ones by item name (never by
     * distance: their order must not leak how far away they are), stocked before sold out within each group.
     */
    public static List<Entry> order(List<Entry> in) {
        List<Entry> located = new ArrayList<>(), hidden = new ArrayList<>();
        for (Entry e : in) (e.located() ? located : hidden).add(e);
        located.sort((a, b) -> {
            if (a.live() != b.live()) return a.live() ? -1 : 1;
            return Double.compare(Math.hypot(a.dx(), a.dz()), Math.hypot(b.dx(), b.dz()));
        });
        hidden.sort((a, b) -> {
            if (a.live() != b.live()) return a.live() ? -1 : 1;
            int c = clean(a.item()).compareToIgnoreCase(clean(b.item()));
            return c != 0 ? c : a.id().compareTo(b.id());
        });
        located.addAll(hidden);
        return located;
    }
}
