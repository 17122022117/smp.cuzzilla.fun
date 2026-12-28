import com.destroystokyo.paper.event.server.ServerTickEndEvent;
import com.destroystokyo.paper.event.server.ServerTickStartEvent;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.plugin.java.JavaPlugin;

import java.lang.management.ManagementFactory;
import java.util.Arrays;

/** Bench only, never deployed (client/test/herd_bench.py): how long every single tick took between start and stop. */
public final class TickBench extends JavaPlugin implements Listener {
    private final double[] ms = new double[100_000];
    private int n = -1;
    private long gcs, gcMs;

    @Override public void onEnable() { getServer().getPluginManager().registerEvents(this, this); }

    private volatile long began;                            // of the tick that runs now, 0 between two
    private volatile int tick;

    @EventHandler void onStart(ServerTickStartEvent e) { tick = e.getTickNumber(); began = System.nanoTime(); }

    @EventHandler void onTick(ServerTickEndEvent e) {
        began = 0;
        if (n >= 0 && n < ms.length) ms[n++] = e.getTickDuration();
    }

    /** "why <ms> <seconds>": where the server thread is, every ms of a tick that already took that long. Costs time itself. */
    private void why(double over, int seconds) {
        Thread server = Thread.currentThread();
        Thread.ofPlatform().daemon().start(() -> {
            var seen = new java.util.HashMap<String, Integer>();
            var ticks = new java.util.TreeSet<Integer>();
            for (long end = System.nanoTime() + seconds * 1_000_000_000L; System.nanoTime() < end; ) {
                long b = began;
                if (b != 0 && System.nanoTime() - b > over * 1e6) {
                    ticks.add(tick);
                    var at = new StringBuilder();
                    int depth = 0;
                    for (var f : server.getStackTrace()) if (depth++ < 28) at.append(f.getClassName()).append('.').append(f.getMethodName()).append(" < ");
                    seen.merge(at.toString(), 1, Integer::sum);
                }
                try { Thread.sleep(1); } catch (InterruptedException e) { return; }
            }
            getLogger().info("SLOW " + ticks);
            seen.entrySet().stream().sorted((x, y) -> y.getValue() - x.getValue()).limit(12)
                .forEach(x -> getLogger().info("WHY " + x.getValue() + " " + x.getKey()));
            getLogger().info("WHYEND");
        });
    }

    @Override public boolean onCommand(CommandSender s, Command c, String label, String[] a) {
        if (a[0].equals("why")) { why(Double.parseDouble(a[1]), Integer.parseInt(a[2])); return true; }
        long count = 0, time = 0;
        for (var b : ManagementFactory.getGarbageCollectorMXBeans())
            if (!b.getName().contains("Concurrent")) { count += b.getCollectionCount(); time += b.getCollectionTime(); }
        if (a[0].equals("start")) { n = 0; gcs = count; gcMs = time; return true; }
        double[] all = Arrays.copyOf(ms, n), late = Arrays.copyOfRange(ms, n / 2, n), t = all.clone();
        n = -1;
        Arrays.sort(t);
        getLogger().info(String.format(java.util.Locale.ROOT,
            "TICKS {\"n\":%d,\"avg\":%.3f,\"p50\":%.3f,\"p95\":%.3f,\"p99\":%.3f,\"max\":%.2f,\"max2\":%.2f,\"max3\":%.2f,\"late\":%.3f,\"over50\":%d,\"gcs\":%d,\"gcMs\":%d}",
            t.length, Arrays.stream(t).average().orElse(0), t[t.length / 2], t[(int) (t.length * .95)], t[(int) (t.length * .99)],
            t[t.length - 1], t[t.length - 2], t[t.length - 3], Arrays.stream(late).average().orElse(0),
            Arrays.stream(t).filter(x -> x > 50).count(), count - gcs, time - gcMs));
        return true;
    }
}
