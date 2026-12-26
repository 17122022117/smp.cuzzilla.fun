package fun.cuzzilla.smp.cars.net;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/**
 * What a pile of four costs the server on this machine, without the test suite around it (tools/pile-cost.sh packs it
 * into one jar for another machine). First exactly what {@link NetSimGroupTest#costOfAGroupOfFour} does in a fresh JVM
 * (three passes, the third is its row), then more passes of the same until the JIT has settled, then the steady figure.
 * The scenes are the test's own, so the numbers compare with its 5000 µs bar.
 */
final class PileCost {
    private PileCost() {
    }

    public static void main(String[] args) throws Exception {
        int passes = args.length > 0 ? Integer.parseInt(args[0]) : 40;
        System.out.println("java " + System.getProperty("java.version") + ", " + Runtime.getRuntime().availableProcessors() + " cpus, heap max "
                + (Runtime.getRuntime().maxMemory() >> 20) + " MB, args " + ManagementFactory.getRuntimeMXBean().getInputArguments());
        System.out.println("load before: " + load());
        double[] apart = new double[passes], pile = new double[passes];
        for (int p = 0; p < passes; p++) {
            long gc = gcMillis(), jit = ManagementFactory.getCompilationMXBean().getTotalCompilationTime(), wall = System.nanoTime(), cpu = Rig.cpuNanos();
            apart[p] = NetSimGroupTest.groupCost(0)[0];
            double[] c = NetSimGroupTest.groupCost(1);
            pile[p] = c[0];
            wall = System.nanoTime() - wall;
            cpu = Rig.cpuNanos() - cpu;
            if (p < 5 || p % 5 == 4) {
                System.out.printf("pass %2d: apart %6.0f  pile %6.0f us per tick (%.0f steps)%s | gc %d ms, jit %d ms, on cpu %.0f %% of the wall time%n",
                        p + 1, apart[p], pile[p], c[1], p == 2 ? "  <- the test's row" : "", gcMillis() - gc,
                        ManagementFactory.getCompilationMXBean().getTotalCompilationTime() - jit, 100.0 * cpu / wall);
            }
        }
        double[] a = Arrays.copyOfRange(apart, passes / 2, passes), b = Arrays.copyOfRange(pile, passes / 2, passes);
        Arrays.sort(a);
        Arrays.sort(b);
        System.out.printf("steady (last %d passes): apart median %.0f, pile median %.0f, best %.0f, worst %.0f us per tick (bar 5000)%n",
                b.length, a[a.length / 2], b[b.length / 2], b[0], b[b.length - 1]);
        System.out.println("load after: " + load());
    }

    private static long gcMillis() {
        long ms = 0;
        for (GarbageCollectorMXBean g : ManagementFactory.getGarbageCollectorMXBeans()) {
            ms += g.getCollectionTime();
        }
        return ms;
    }

    private static String load() {
        try {
            return Files.readString(Path.of("/proc/loadavg")).trim();
        } catch (java.io.IOException e) {
            return "?";
        }
    }
}
