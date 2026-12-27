package fun.cuzzilla.smp.polish.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/** What asking "whose land is this" costs on this machine, 0 to 100 bases (tools/base-cost.sh builds it into one jar). */
public final class LandCost {
    public static void main(String[] args) {
        Object world = new Object();
        for (int n : new int[]{0, 1, 20, 100}) {
            List<BaseLand.Plot<String>> p = new ArrayList<>();
            for (int i = 0; i < n; i++) p.add(new BaseLand.Plot<>(i * 300, 0, i * 300 + 193, 193, "b" + i));
            Map<Object, BaseLand<String>> land = new WeakHashMap<>(Map.of(world, new BaseLand<>(p)));      // (like the plugin: by world, then the squares)
            for (boolean inside : new boolean[]{false, true}) {
                if (inside && n == 0) continue;
                int z = inside ? 100 : 500, wide = Math.max(1, n) * 300, hits = 0;
                long best = Long.MAX_VALUE;
                for (int round = 0; round < 30; round++) {
                    long t = System.nanoTime();
                    for (int i = 0; i < 1_000_000; i++) if (land.get(world).at(i * 7 % wide, z + (i & 7)) != null) hits++;
                    best = Math.min(best, System.nanoTime() - t);
                }
                double ns = best / 1e6;
                System.out.printf("%3d bases, %s: %.1f ns a question; 1000 of them in one tick: %.4f %% of its 50 ms (%d)%n",
                        n, inside ? "inside " : "outside", ns, ns * 1000 / 50e6 * 100, hits);
            }
        }
    }
}
