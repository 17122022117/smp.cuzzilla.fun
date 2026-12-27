package fun.cuzzilla.smp.polish;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.tree.LiteralCommandNode;
import fun.cuzzilla.smp.polish.core.GraveRules;
import fun.cuzzilla.smp.polish.core.Throttle;
import fun.cuzzilla.smp.polish.core.WarpCodes;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.EnderPearl;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

import static com.mojang.brigadier.Command.SINGLE_SUCCESS;

/**
 * Secret warps (owner design, DECISIONS.md § Season QoL). {@code /warp set [label]} gives the spot you stand on an
 * unguessable code that only you see; anyone who knows the code can {@code /warp <code>}. Codes are shared by word of
 * mouth: they never appear in tab completion (except your own, for delete), /help, the Discord bridge or anyone
 * else's chat. Rules: a cooldown between warps (persisted, so relogging or a restart doesn't reset it), max codes per
 * player, a wrong-code limit against guessing, unsafe landing spots refused (without using the cooldown).
 */
final class Warps implements Listener {
    record Warp(String code, UUID owner, String ownerName, String label, String world, double x, double y, double z,
                float yaw, float pitch, long created) {}

    static final Set<Material> HAZARDS = Set.of(Material.LAVA, Material.FIRE, Material.SOUL_FIRE,
            Material.POWDER_SNOW, Material.CACTUS, Material.SWEET_BERRY_BUSH, Material.MAGMA_BLOCK, Material.CAMPFIRE,
            Material.SOUL_CAMPFIRE, Material.WITHER_ROSE, Material.POINTED_DRIPSTONE);

    private final SmpPolish plugin;
    private final File file;
    private final Map<String, Warp> warps = new ConcurrentHashMap<>();
    private final Throttle<UUID> throttle = new Throttle<>();

    Warps(SmpPolish plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "warps.yml");
        load();
        plugin.testHooks().state("warps", arg -> {
            List<Map<String, Object>> l = new ArrayList<>();
            for (Warp w : warps.values()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("code", w.code());
                m.put("owner", w.ownerName());
                m.put("label", w.label());
                m.put("world", w.world());
                m.put("x", w.x()); m.put("y", w.y()); m.put("z", w.z());
                l.add(m);
            }
            return l;
        });
        plugin.testHooks().reset("warps", () -> {
            warps.clear();
            save();
        });
    }

    private boolean on() { return plugin.settings().on("warps.enabled"); }
    private int max() { return Math.max(1, plugin.settings().merged().getInt("warps.max-per-player")); }
    private long cooldownMs() { return plugin.settings().merged().getLong("warps.cooldown-seconds") * 1000L; }
    private long warmupTicks() { return Math.max(0, plugin.settings().merged().getLong("warps.warmup-seconds")) * 20L; }

    /** A /warp in its warm-up: stand still, take no damage (owner, 2026-12-06: no escaping fights, lava or the void). */
    private record Pending(Location from, int task) {}
    private final Map<UUID, Pending> warming = new ConcurrentHashMap<>();
    private int maxWrong() { return Math.max(1, plugin.settings().merged().getInt("warps.wrong-codes.max")); }
    private long wrongWindowMs() { return plugin.settings().merged().getLong("warps.wrong-codes.window-minutes") * 60_000L; }

    private void say(Player p, String key, TagResolver... values) {
        plugin.messenger().send(p, key, Messenger.Channel.CHAT, values);
    }

    private static TagResolver v(String name, Object value) {
        return Placeholder.unparsed(name, String.valueOf(value));
    }

    private List<Warp> owned(UUID u) {
        return warps.values().stream().filter(w -> w.owner().equals(u)).sorted(Comparator.comparingLong(Warp::created)).toList();
    }

    // ------------------------------------------------------------------ /warp
    LiteralCommandNode<CommandSourceStack> node() {
        return Commands.literal("warp")
                .requires(s -> s.getSender().hasPermission("smppolish.warp") && s.getExecutor() instanceof Player)
                .executes(c -> { say(player(c), "warp-usage"); return SINGLE_SUCCESS; })
                .then(Commands.literal("set")
                        .executes(c -> set(player(c), ""))
                        .then(Commands.argument("label", StringArgumentType.greedyString())
                                .executes(c -> set(player(c), StringArgumentType.getString(c, "label")))))
                .then(Commands.literal("list").executes(c -> list(player(c))))
                .then(Commands.literal("delete")
                        .then(Commands.argument("code", StringArgumentType.word())
                                // only your OWN codes are ever suggested
                                .suggests((c, b) -> {
                                    if (c.getSource().getExecutor() instanceof Player p)
                                        for (Warp w : owned(p.getUniqueId())) b.suggest(WarpCodes.pretty(w.code()));
                                    return b.buildFuture();
                                })
                                .executes(c -> delete(player(c), StringArgumentType.getString(c, "code")))))
                // no suggestions here, ever: codes are secret
                .then(Commands.argument("code", StringArgumentType.word())
                        .executes(c -> go(player(c), StringArgumentType.getString(c, "code"))))
                .build();
    }

    private static Player player(CommandContext<CommandSourceStack> c) {
        return (Player) c.getSource().getExecutor();
    }

    private int set(Player p, String rawLabel) {
        if (!on() || !plugin.settings().play(p.getWorld())) { say(p, "warp-off"); return 0; }
        List<Warp> mine = owned(p.getUniqueId());
        if (mine.size() >= max()) { say(p, "warp-full", v("max", max())); return 0; }
        Location l = p.getLocation();
        if (!safe(l)) { say(p, "warp-set-unsafe"); return 0; }
        if (plugin.bases() != null && !plugin.bases().allowed(p.getUniqueId(), l)) { say(p, "warp-set-base"); return 0; }
        Optional<String> clean = WarpCodes.label(rawLabel);
        if (clean.isEmpty()) { say(p, "warp-label-bad"); return 0; }
        String label = clean.get();
        String code = WarpCodes.generate(warps::containsKey);
        Warp w = new Warp(code, p.getUniqueId(), p.getName(), label, l.getWorld().getName(), l.getX(), l.getY(), l.getZ(),
                l.getYaw(), l.getPitch(), plugin.clock().millis());
        warps.put(code, w);
        save();
        say(p, "warp-set", v("code", WarpCodes.pretty(code)), v("label", label.isEmpty() ? "" : "(" + label + ") "));
        plugin.testHooks().log("SMPWARP", Map.of("event", "set", "owner", p.getName(), "code", code));
        return SINGLE_SUCCESS;
    }

    private int list(Player p) {
        List<Warp> mine = owned(p.getUniqueId());
        if (mine.isEmpty()) { say(p, "warp-list-empty"); return SINGLE_SUCCESS; }
        say(p, "warp-list-head", v("n", mine.size()), v("max", max()));
        for (Warp w : mine)
            say(p, "warp-list-line", v("code", WarpCodes.pretty(w.code())), v("label", w.label().isEmpty() ? "" : w.label() + " "),
                    v("x", (int) Math.floor(w.x())), v("y", (int) Math.floor(w.y())), v("z", (int) Math.floor(w.z())), v("world", dim(w.world())));
        return SINGLE_SUCCESS;
    }

    private int delete(Player p, String typed) {
        var code = WarpCodes.normalise(typed);
        Warp w = code.map(warps::get).orElse(null);
        if (w == null || !w.owner().equals(p.getUniqueId())) { say(p, "warp-not-yours"); return 0; }
        warps.remove(w.code());
        save();
        say(p, "warp-deleted", v("code", WarpCodes.pretty(w.code())));
        plugin.testHooks().log("SMPWARP", Map.of("event", "deleted", "owner", p.getName(), "code", w.code()));
        return SINGLE_SUCCESS;
    }

    private int go(Player p, String typed) {
        if (!on() || !plugin.settings().play(p.getWorld())) { say(p, "warp-off"); return 0; }
        long now = plugin.clock().millis();
        long blocked = throttle.blockedFor(p.getUniqueId(), now, maxWrong(), wrongWindowMs());
        if (blocked > 0) { say(p, "warp-too-many", v("time", GraveRules.mmss(blocked))); return 0; }
        Warp w = WarpCodes.normalise(typed).map(warps::get).orElse(null);
        if (w == null) {
            throttle.fail(p.getUniqueId(), now, maxWrong(), wrongWindowMs());
            plugin.testHooks().log("SMPWARP", Map.of("event", "wrong", "player", p.getName()));
            say(p, "warp-unknown");
            return 0;
        }
        long left = throttle.cooldownLeft(p.getUniqueId(), now, cooldownMs());
        if (left > 0) { say(p, "warp-cooldown", v("time", GraveRules.mmss(left))); return 0; }
        World world = Bukkit.getWorld(w.world());
        Location to = world == null ? null : new Location(world, w.x(), w.y(), w.z(), w.yaw(), w.pitch());
        if (to == null || !plugin.settings().play(world) || !safe(to)) { say(p, "warp-blocked"); return 0; }
        if (plugin.bases() != null && plugin.bases().raids().noWarp(to)) { say(p, "warp-raid"); return 0; }
        long tag = plugin.vault().tagLeft(p);
        if (tag > 0) { say(p, "warp-combat", v("time", GraveRules.mmss(tag))); return 0; }
        if (world.getEnvironment() == World.Environment.THE_END && !dragonDead(world)) { say(p, "warp-end-locked"); return 0; }
        // a pearl still in flight would pull the player back across the world (and cancel the warm-up): discarded
        for (EnderPearl pearl : p.getWorld().getEntitiesByClass(EnderPearl.class))
            if (p.equals(pearl.getShooter())) pearl.remove();
        long ticks = warmupTicks();
        cancelWarmup(p.getUniqueId());
        if (ticks <= 0) return arrive(p, w, typed);
        Location from = p.getLocation().clone();
        int task = Bukkit.getScheduler().runTaskLater(plugin, () -> {
            Pending pd = warming.remove(p.getUniqueId());
            if (pd != null && p.isOnline()) arrive(p, w, typed);
        }, ticks).getTaskId();
        warming.put(p.getUniqueId(), new Pending(from, task));
        say(p, "warp-warmup", v("seconds", ticks / 20));
        plugin.testHooks().log("SMPWARP", Map.of("event", "warming", "player", p.getName(), "code", w.code()));
        return SINGLE_SUCCESS;
    }

    /** The End stays closed to warps until its dragon has died once (owner): no skipping the stronghold. */
    private static boolean dragonDead(World end) {
        var battle = end.getEnderDragonBattle();
        return battle == null || battle.hasBeenPreviouslyKilled();
    }

    private void cancelWarmup(UUID u) {
        Pending pd = warming.remove(u);
        if (pd != null) Bukkit.getScheduler().cancelTask(pd.task());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onWarmupMove(PlayerMoveEvent e) {
        Pending pd = warming.get(e.getPlayer().getUniqueId());
        if (pd == null || e.getTo().getWorld() != pd.from().getWorld()) {
            if (pd != null) interrupt(e.getPlayer());
            return;
        }
        if (e.getTo().distanceSquared(pd.from()) > 0.25) interrupt(e.getPlayer());   // looking around is fine
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onWarmupDamage(EntityDamageEvent e) {
        if (e.getEntity() instanceof Player p && warming.containsKey(p.getUniqueId())) interrupt(p);
    }

    @EventHandler
    void onWarmupQuit(PlayerQuitEvent e) {
        cancelWarmup(e.getPlayer().getUniqueId());
    }

    private void interrupt(Player p) {
        if (!warming.containsKey(p.getUniqueId())) return;
        cancelWarmup(p.getUniqueId());
        say(p, "warp-warmup-cancelled");
        plugin.testHooks().log("SMPWARP", Map.of("event", "interrupted", "player", p.getName()));
    }

    /** After the warm-up: everything is checked again (the spot, the cooldown, a fight that started meanwhile). */
    private int arrive(Player p, Warp w, String typed) {
        long now = plugin.clock().millis();
        long left = throttle.cooldownLeft(p.getUniqueId(), now, cooldownMs());
        if (left > 0) { say(p, "warp-cooldown", v("time", GraveRules.mmss(left))); return 0; }
        World world = Bukkit.getWorld(w.world());
        Location to = world == null ? null : new Location(world, w.x(), w.y(), w.z(), w.yaw(), w.pitch());
        if (to == null || !plugin.settings().play(world) || !safe(to)) { say(p, "warp-blocked"); return 0; }
        if (plugin.bases() != null && plugin.bases().raids().noWarp(to)) { say(p, "warp-raid"); return 0; }
        long tag = plugin.vault().tagLeft(p);
        if (tag > 0) { say(p, "warp-combat", v("time", GraveRules.mmss(tag))); return 0; }
        if (p.isInsideVehicle()) p.leaveVehicle();
        for (EnderPearl pearl : p.getWorld().getEntitiesByClass(EnderPearl.class))
            if (p.equals(pearl.getShooter())) pearl.remove();
        throttle.success(p.getUniqueId(), now);
        save();
        p.teleportAsync(to, PlayerTeleportEvent.TeleportCause.PLUGIN).thenAccept(ok -> {
            if (!ok) {
                plugin.getLogger().warning("warp teleport failed for " + p.getName());
                return;
            }
            p.playSound(to, Sound.ENTITY_ENDERMAN_TELEPORT, 0.6f, 1.3f);
            say(p, "warp-done", v("code", WarpCodes.pretty(w.code())));
            plugin.testHooks().log("SMPWARP", Map.of("event", "used", "player", p.getName(), "code", w.code()));
        });
        return SINGLE_SUCCESS;
    }

    /** Feet and head free of solids/hazards, something to stand on (or water), inside the border. */
    static boolean safe(Location l) {
        World w = l.getWorld();
        if (w == null || !w.getWorldBorder().isInside(l)) return false;
        if (l.getY() < w.getMinHeight() + 1 || l.getY() >= w.getMaxHeight() - 1) return false;
        Block feet = l.getBlock(), head = feet.getRelative(0, 1, 0), below = feet.getRelative(0, -1, 0);
        if (feet.isSolid() || head.isSolid()) return false;
        if (HAZARDS.contains(feet.getType()) || HAZARDS.contains(head.getType()) || HAZARDS.contains(below.getType())) return false;
        return below.isSolid() || below.getType() == Material.WATER || feet.getType() == Material.WATER;
    }

    private static String dim(String world) {
        World w = Bukkit.getWorld(world);
        if (w == null) return world;
        return switch (w.getEnvironment()) { case NETHER -> "nether"; case THE_END -> "the end"; default -> "overworld"; };
    }

    // ------------------------------------------------------------------ discovery: first time far from spawn
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onMove(PlayerMoveEvent e) {
        if (e.getFrom().getBlockX() == e.getTo().getBlockX() && e.getFrom().getBlockZ() == e.getTo().getBlockZ()) return;
        Player p = e.getPlayer();
        if (!on() || !plugin.settings().play(p.getWorld()) || plugin.hints().seen(p, "warps")) return;
        Location spawn = p.getWorld().getSpawnLocation();
        double dx = e.getTo().getX() - spawn.getX(), dz = e.getTo().getZ() - spawn.getZ();
        int far = plugin.settings().merged().getInt("warps.hint-distance");
        if (dx * dx + dz * dz >= (double) far * far) plugin.hints().offer(p, "warps");
    }

    // ------------------------------------------------------------------ storage (cooldowns too: relog/restart proof)
    private boolean broken;                                                  // file unreadable: never saved over
    private final Map<String, Map<String, Object>> unreadable = new java.util.LinkedHashMap<>(); // kept as-is
    private final Map<String, Long> offlineCooldowns = new java.util.HashMap<>();

    private void load() {
        SafeYaml.Loaded loaded = SafeYaml.load(file, plugin.getLogger());
        if (loaded.broken()) {
            broken = true;
            plugin.relay().admin("warps: " + loaded.note());
            return;
        }
        YamlConfiguration y = loaded.yaml();
        ConfigurationSection s = y.getConfigurationSection("warps");
        if (s != null) for (String code : s.getKeys(false)) {
            try {
                ConfigurationSection c = s.getConfigurationSection(code);
                warps.put(code, new Warp(code, UUID.fromString(c.getString("owner")), c.getString("owner-name"), c.getString("label", ""),
                        c.getString("world"), c.getDouble("x"), c.getDouble("y"), c.getDouble("z"),
                        (float) c.getDouble("yaw"), (float) c.getDouble("pitch"), c.getLong("created")));
            } catch (RuntimeException ex) {
                ConfigurationSection raw = s.getConfigurationSection(code);
                if (raw != null) unreadable.put(code, raw.getValues(true));
                plugin.getLogger().log(Level.SEVERE, "unreadable warp " + code + " (kept in the file)", ex);
            }
        }
        ConfigurationSection cd = y.getConfigurationSection("last-warp");
        if (cd != null) for (String k : cd.getKeys(false)) {
            try { throttle.success(UUID.fromString(k), cd.getLong(k)); offlineCooldowns.put(k, cd.getLong(k)); }
            catch (IllegalArgumentException ignored) { }
        }
    }

    private void save() {
        if (broken) return;
        YamlConfiguration y = new YamlConfiguration();
        unreadable.forEach((k, v) -> v.forEach((path, val) -> {
            if (!(val instanceof ConfigurationSection)) y.set("warps." + k + "." + path, val);
        }));
        for (Warp w : warps.values()) {
            String p = "warps." + w.code();
            y.set(p + ".owner", w.owner().toString());
            y.set(p + ".owner-name", w.ownerName());
            y.set(p + ".label", w.label());
            y.set(p + ".world", w.world());
            y.set(p + ".x", w.x()); y.set(p + ".y", w.y()); y.set(p + ".z", w.z());
            y.set(p + ".yaw", w.yaw()); y.set(p + ".pitch", w.pitch());
            y.set(p + ".created", w.created());
        }
        for (Player pl : Bukkit.getOnlinePlayers()) {
            Long last = throttle.lastSuccess(pl.getUniqueId());
            if (last != null) offlineCooldowns.put(pl.getUniqueId().toString(), last);
        }
        // everyone's cooldowns (offline players' too), kept in memory: no re-reading the file on every save
        offlineCooldowns.forEach((k, v) -> y.set("last-warp." + k, v));
        try {
            SafeYaml.save(y, file);
        } catch (IOException ex) {
            plugin.getLogger().log(Level.SEVERE, "could not save " + file, ex);
        }
    }
}
