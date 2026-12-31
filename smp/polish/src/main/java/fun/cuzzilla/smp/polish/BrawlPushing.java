package fun.cuzzilla.smp.polish;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.UUID;

/**
 * Nobody is pushed by whoever stands close, as in 1.4.7 (there only the server pushed, and a player's place comes from
 * their own client). Today each client moves its own player away from others and from monsters, unless the player's team
 * says no. The teams are TAB's, sent to the clients only: so TAB is asked, through its API, to say no for everybody
 * here. The server knows nothing of it and players still push monsters, which is 1.4.7 too. With {@code brawl.hits:
 * "kitpvp"} TAB's own setting counts again.
 *
 * <p>Asked again and again instead of once at joining: TAB forgets it in a /tab reload and knows a player only a moment
 * after they joined. TAB isn't on the compile path, hence the reflection; its config is shared with all servers.
 */
final class BrawlPushing {
    static final int EVERY = 10;                 // ticks

    private final SmpPolish plugin;
    private final BrawlHits hits;
    private Method instance, player, tags, get, set;
    private boolean broken;

    BrawlPushing(SmpPolish plugin, BrawlHits hits) {
        this.plugin = plugin;
        this.hits = hits;
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, EVERY, EVERY);
    }

    private void tick() {
        if (broken || Bukkit.getOnlinePlayers().isEmpty()) return;
        Plugin tab = Bukkit.getPluginManager().getPlugin("TAB");
        if (tab == null || !tab.isEnabled()) return;
        try {
            if (instance == null) find(tab.getClass().getClassLoader());
            Object api = instance.invoke(null), names = tags.invoke(api);
            if (names == null) return;           // (its name tags are off, or it is loading)
            Boolean want = hits.original() ? Boolean.FALSE : null;
            for (Player p : Bukkit.getOnlinePlayers()) {
                Object t = player.invoke(api, p.getUniqueId());
                if (t == null) continue;
                try {
                    if (!java.util.Objects.equals(get.invoke(names, t), want)) set.invoke(names, t, want);
                } catch (InvocationTargetException e) {
                    if (!(e.getCause() instanceof IllegalStateException)) throw e;       // still loading this one: next time
                }
            }
        } catch (InvocationTargetException e) {
            if (!(e.getCause() instanceof IllegalStateException)) broken(e.getCause());     // (the API while TAB reloads: next time)
        } catch (ReflectiveOperationException | RuntimeException e) {
            broken(e);
        }
    }

    private void find(ClassLoader tab) throws ReflectiveOperationException {
        String api = "me.neznamy.tab.api.";
        Class<?> main = tab.loadClass(api + "TabAPI"), who = tab.loadClass(api + "TabPlayer"), names = tab.loadClass(api + "nametag.NameTagManager");
        player = main.getMethod("getPlayer", UUID.class);
        tags = main.getMethod("getNameTagManager");
        get = names.getMethod("getCollisionRule", who);
        set = names.getMethod("setCollisionRule", who, Boolean.class);
        instance = main.getMethod("getInstance");
    }

    private void broken(Throwable why) {
        broken = true;
        plugin.getLogger().log(java.util.logging.Level.WARNING, "brawl: TAB doesn't take the pushing rule, players push each other as everywhere else", why);
    }
}
