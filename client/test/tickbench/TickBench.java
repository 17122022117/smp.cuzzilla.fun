import com.destroystokyo.paper.event.server.ServerTickEndEvent;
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

    @EventHandler void onTick(ServerTickEndEvent e) { if (n >= 0 && n < ms.length) ms[n++] = e.getTickDuration(); }

    @Override public boolean onCommand(CommandSender s, Command c, String label, String[] a) {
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
