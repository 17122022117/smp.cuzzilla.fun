package fun.cuzzilla.smp.polish;

import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.server.ServerLoadEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;

/** smp.cuzzilla.fun server polish: branded chat + flair, /stats, milestone broadcasts, TAB placeholders. */
public final class SmpPolish extends JavaPlugin implements Listener {
    private volatile Settings settings;
    private Store store;
    private final Stats stats = new Stats();
    private ChatFormat chat;
    private Milestones milestones;
    private DiscordRelay relay;
    private final fun.cuzzilla.smp.polish.core.Clock clock = fun.cuzzilla.smp.polish.core.Clock.system();
    private final Messenger messenger = new Messenger(this);
    private final Hints hints = new Hints(this);
    private TestHooks testHooks = new TestHooks(this, false);
    private Afk afk;
    private Graves graves;
    private Warps warps;

    @Override
    public void onEnable() {
        testHooks = new TestHooks(this, TestHooks.fromEnv());
        if (testHooks.active()) getServer().getPluginManager().registerEvents(testHooks, this);
        reload();
        getDataFolder().mkdirs(); // holds data.yml only (config is read from the jar)
        store = new Store(new File(getDataFolder(), "data.yml"), getLogger());
        chat = new ChatFormat(this);
        milestones = new Milestones(this);
        relay = new DiscordRelay(this);
        getServer().getPluginManager().registerEvents(relay, this);
        getServer().getPluginManager().registerEvents(chat, this);
        getServer().getPluginManager().registerEvents(milestones, this);
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getPluginManager().registerEvents(new Crops(this), this);
        getServer().getPluginManager().registerEvents(new Veinminer(this), this);
        getServer().getPluginManager().registerEvents(new Sorting(this), this);
        graves = new Graves(this);
        getServer().getPluginManager().registerEvents(graves, this);
        warps = new Warps(this);
        getServer().getPluginManager().registerEvents(warps, this);
        afk = new Afk(this);
        getServer().getPluginManager().registerEvents(afk, this);
        PolishCommands commands = new PolishCommands(this);
        getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, e -> commands.register(e.registrar()));
        addServerLinks();
        TestGuard.start(this);
        Bukkit.getOnlinePlayers().forEach(stats::refresh);
        Bukkit.getScheduler().runTaskTimer(this, () -> {
            for (Player p : Bukkit.getOnlinePlayers()) milestones.update(p);
        }, 100, 100);
        Bukkit.getScheduler().runTaskTimer(this, milestones::dailyTick, 200, 1200);
        if (Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            new PolishExpansion(this).register();
            getLogger().info("PlaceholderAPI placeholders registered (%smppolish_*%)");
        }
    }

    @Override
    public void onDisable() {
        if (graves != null) graves.shutdown();
        if (store != null) store.save();
    }

    /** Season welcome: the first time a player is in a QoL world, one chat line naming what exists (owner rule). */
    @EventHandler
    void onJoinWelcome(org.bukkit.event.player.PlayerJoinEvent e) {
        Player p = e.getPlayer();
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (p.isOnline() && settings().qol(p.getWorld())) hints.offerChat(p, "welcome", "welcome");
        }, 40);
    }

    /** Pause menu → "Server Links…" (vanilla dialog). https only; anything else in the config is refused loudly. */
    private void addServerLinks() {
        for (var entry : publicConfig().getMapList("server-links")) {
            String label = String.valueOf(entry.get("label"));
            java.net.URI url = java.net.URI.create(String.valueOf(entry.get("url")));
            if (!"https".equals(url.getScheme()) || url.getHost() == null) {
                getLogger().warning("server link refused (https only): " + url);
                continue;
            }
            getServer().getServerLinks().addLink(net.kyori.adventure.text.Component.text(label, Brand.GLOW), url);
            getLogger().info("server link: " + label + " -> " + url);
        }
    }

    /**
     * TAB, PlaceholderAPI and LuckPerms declare /tab, /papi and /lp without a command permission, so every player would
     * see them (config: hide-commands). Giving the command objects our admin permission removes them from players'
     * command trees and blocks execution. Console/RCON keep every permission, so ops.sh still works.
     */
    @EventHandler
    void onServerLoad(ServerLoadEvent e) {
        for (String name : publicConfig().getStringList("hide-commands")) {
            Command c = Bukkit.getCommandMap().getCommand(name);
            if (c == null) continue;
            c.setPermission("smppolish.admin");
            getLogger().info("hid /" + name + " from players");
        }
    }

    /**
     * The bundled config.yml, read straight from the jar (never copied to the plugin folder, so updated defaults always
     * arrive with a new jar). Overrides go in the private file only.
     */
    org.bukkit.configuration.file.YamlConfiguration publicConfig() {
        try (var in = new java.io.InputStreamReader(getResource("config.yml"), java.nio.charset.StandardCharsets.UTF_8)) {
            return org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(in);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    void reload() {
        settings = Settings.load(publicConfig(), getLogger());
    }

    Settings settings() { return settings; }
    Store store() { return store; }
    Stats stats() { return stats; }
    ChatFormat chat() { return chat; }
    DiscordRelay relay() { return relay; }
    fun.cuzzilla.smp.polish.core.Clock clock() { return clock; }
    Messenger messenger() { return messenger; }
    Hints hints() { return hints; }
    TestHooks testHooks() { return testHooks; }
    Afk afk() { return afk; }
    Warps warps() { return warps; }
}
