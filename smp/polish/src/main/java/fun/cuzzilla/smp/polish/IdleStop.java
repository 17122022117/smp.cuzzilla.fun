package fun.cuzzilla.smp.polish;

import org.bukkit.Bukkit;

/**
 * Stops a server that sleeps while nobody is on it (plots/run.sh starts it again when somebody wants in): the plots and
 * Brawl. A server that was woken and never entered stops the same way.
 */
final class IdleStop {
    private static final int DEFAULT_MINUTES = 10;

    private final SmpPolish plugin;
    private final String name;
    private final long idleMs;
    private long emptySince = -1;

    /** {@code env}: the variable with the minutes; 0 = never. */
    IdleStop(SmpPolish plugin, String name, String env) {
        this.plugin = plugin;
        this.name = name;
        this.idleMs = minutes(System.getenv(env)) * 60_000L;
        Bukkit.getScheduler().runTaskTimer(plugin, this::look, 100, 100);
    }

    static int minutes(String env) {
        try {
            return env == null || env.isBlank() ? DEFAULT_MINUTES : Math.max(0, Integer.parseInt(env.strip()));
        } catch (NumberFormatException e) {
            return DEFAULT_MINUTES;
        }
    }

    private void look() {
        long now = plugin.clock().millis();
        if (idleMs == 0 || !Bukkit.getOnlinePlayers().isEmpty()) { emptySince = -1; return; }
        if (emptySince < 0) emptySince = now;
        else if (now - emptySince >= idleMs) {
            plugin.getLogger().info(name + ": nobody here for " + idleMs / 60_000 + " minutes, stopping");
            Bukkit.shutdown();
        }
    }
}
