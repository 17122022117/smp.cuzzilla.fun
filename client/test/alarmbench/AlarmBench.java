import com.destroystokyo.paper.event.server.ServerTickEndEvent;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Locale;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Bench only, never deployed (client/test/alarm_bench.py): how long every tick took, and what the base alarm's own parts cost. The glow goes
 * out in ServerTickEndEvent, which the server's own tick time doesn't contain any more, so that event is timed by itself; the look
 * at who is where (twice a second) is called many times in a row, since one of them is lost in the noise of a tick.
 */
public final class AlarmBench extends JavaPlugin implements Listener {
    private final double[] ms = new double[100_000], end = new double[100_000];
    private int n = -1;
    private long t0;

    @Override public void onEnable() { getServer().getPluginManager().registerEvents(this, this); }

    @EventHandler(priority = EventPriority.LOWEST) void first(ServerTickEndEvent e) { t0 = System.nanoTime(); }

    @EventHandler(priority = EventPriority.MONITOR) void last(ServerTickEndEvent e) {
        if (n < 0 || n >= ms.length) return;
        end[n] = (System.nanoTime() - t0) / 1e6;
        ms[n++] = e.getTickDuration();
    }

    private static double[] numbers(double[] all, int n) {
        double[] t = Arrays.copyOf(all, n);
        double avg = Arrays.stream(t).average().orElse(0);
        Arrays.sort(t);
        return new double[]{avg, t[n / 2], t[(int) (n * .99)], t[n - 1]};
    }

    @Override public boolean onCommand(CommandSender s, Command c, String label, String[] a) {
        if (a[0].equals("start")) { n = 0; return true; }
        if (a[0].equals("stop")) {
            int k = n;
            n = -1;
            double[] m = numbers(ms, k), e = numbers(end, k);
            getLogger().info(String.format(Locale.ROOT, "TICKS {\"n\":%d,\"avg\":%.3f,\"p50\":%.3f,\"p99\":%.3f,\"max\":%.2f,"
                + "\"end_avg\":%.4f,\"end_p50\":%.4f,\"end_p99\":%.4f,\"end_max\":%.3f}", k, m[0], m[1], m[2], m[3], e[0], e[1], e[2], e[3]));
            return true;
        }
        try {                                                                  // look: ms for one of the alarm's rounds
            Object bases = call(getServer().getPluginManager().getPlugin("SmpPolish"), "bases"), alarm = call(bases, "alarm");
            Method tick = alarm.getClass().getDeclaredMethod("tick");
            tick.setAccessible(true);
            double[] t = new double[2000];
            for (int i = 0; i < t.length; i++) {
                long at = System.nanoTime();
                tick.invoke(alarm);
                t[i] = (System.nanoTime() - at) / 1e6;
            }
            double[] cold = numbers(Arrays.copyOf(t, 20), 20), m = numbers(t, t.length);
            getLogger().info(String.format(Locale.ROOT, "LOOK {\"look_first20\":%.4f,\"look_p50\":%.4f,\"look_p99\":%.4f}", cold[0], m[1], m[2]));
        } catch (ReflectiveOperationException e) {
            getLogger().warning("LOOK failed: " + e);
        }
        return true;
    }

    private static Object call(Object on, String name) throws ReflectiveOperationException {
        Method m = on.getClass().getDeclaredMethod(name);
        m.setAccessible(true);
        return m.invoke(on);
    }
}
