package fun.cuzzilla.smp.polish;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * TEST ONLY (SMP_POLISH_TEST=1, never in production): what each player's client is sent for the tab list, read off the
 * wire. TAB writes its header/footer, list names, scores and teams as packets (not through the Bukkit API), so the e2e
 * can only see the real result here: a Netty outbound handler at the tail of the player's pipeline records the tab-list
 * packets (header/footer, player info, objectives, scores, teams) as plain text. Reflection on the Mojang-mapped
 * server classes; nothing is compiled against them, so a renamed class only means an empty answer in tests.
 * <p>
 * {@code smppolish test tab <id> <player>}: header, footer, the listed names, the below-name and list scores, team
 * prefixes/suffixes and collision rules, as that player's client has them.
 */
final class TabTap implements Listener {
    static final String HANDLER = "smp_tabtap";
    private static final String GAME = "net.minecraft.network.protocol.game.";

    /** One client's tab list as sent. */
    static final class View {
        volatile String header = "", footer = "";
        final Map<UUID, String> profile = new ConcurrentHashMap<>(), display = new ConcurrentHashMap<>();
        final Set<UUID> listed = ConcurrentHashMap.newKeySet();
        final Map<String, String> slots = new ConcurrentHashMap<>(), titles = new ConcurrentHashMap<>();
        final Map<String, Map<String, String>> scores = new ConcurrentHashMap<>();
        final Map<String, String> teamOf = new ConcurrentHashMap<>(), prefix = new ConcurrentHashMap<>(), suffix = new ConcurrentHashMap<>(),
                pushes = new ConcurrentHashMap<>();
        volatile String error;
    }

    private final SmpPolish plugin;
    private final Map<UUID, View> views = new ConcurrentHashMap<>();

    TabTap(SmpPolish plugin) {
        this.plugin = plugin;
    }

    void start() {
        Bukkit.getPluginManager().registerEvents(this, plugin);
        Bukkit.getOnlinePlayers().forEach(this::install);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    void onJoin(PlayerJoinEvent e) {
        install(e.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onQuit(PlayerQuitEvent e) {
        views.remove(e.getPlayer().getUniqueId());
    }

    /** The answer for {@code smppolish test tab}. */
    Map<String, Object> dump(Player p) {
        View v = views.get(p.getUniqueId());
        if (v == null) return Map.of("error", "no tap on " + p.getName());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("header", v.header);
        out.put("footer", v.footer);
        Map<String, String> list = new TreeMap<>();
        for (UUID id : v.listed) {
            String name = name(v, id);
            list.put(name, v.display.getOrDefault(id, name));
        }
        out.put("list", list);
        String below = v.slots.get("BELOW_NAME"), tabList = v.slots.get("LIST");
        out.put("belowTitle", below == null ? null : v.titles.get(below));
        out.put("below", below == null ? Map.of() : new TreeMap<>(v.scores.getOrDefault(below, Map.of())));
        out.put("listScores", tabList == null ? Map.of() : new TreeMap<>(v.scores.getOrDefault(tabList, Map.of())));
        Map<String, Object> tags = new TreeMap<>();
        v.teamOf.forEach((player, team) -> tags.put(player, Map.of("team", team, "prefix", v.prefix.getOrDefault(team, ""),
                "suffix", v.suffix.getOrDefault(team, ""), "pushes", v.pushes.getOrDefault(team, ""))));
        out.put("tags", tags);
        out.put("slots", new TreeMap<>(v.slots));
        if (v.error != null) out.put("error", v.error);
        return out;
    }

    private static String name(View v, UUID id) {
        String n = v.profile.get(id);
        if (n != null) return n;
        Player p = Bukkit.getPlayer(id);
        return p != null ? p.getName() : id.toString();
    }

    // ------------------------------------------------------------------ the handler

    private void install(Player p) {
        View v = new View();
        views.put(p.getUniqueId(), v);
        for (Player o : Bukkit.getOnlinePlayers()) {                  // sent before the join event: list entries so far
            v.listed.add(o.getUniqueId());
            v.profile.put(o.getUniqueId(), o.getName());
        }
        try {
            Object handle = p.getClass().getMethod("getHandle").invoke(p);
            Object listener = handle.getClass().getField("connection").get(handle);
            Object connection = listener.getClass().getField("connection").get(listener);
            Object channel = connection.getClass().getField("channel").get(connection);
            ClassLoader netty = channel.getClass().getClassLoader();
            Class<?> outbound = Class.forName("io.netty.channel.ChannelOutboundHandler", false, netty);
            Class<?> ctxType = Class.forName("io.netty.channel.ChannelHandlerContext", false, netty);
            Class<?> handlerType = Class.forName("io.netty.channel.ChannelHandler", false, netty);
            Object handler = Proxy.newProxyInstance(netty, new Class<?>[]{outbound}, (proxy, m, args) -> switch (m.getName()) {
                case "hashCode" -> System.identityHashCode(proxy);
                case "equals" -> proxy == args[0];
                case "toString" -> HANDLER;
                case "handlerAdded", "handlerRemoved" -> null;
                case "exceptionCaught" -> call(ctxType.getMethod("fireExceptionCaught", Throwable.class), args[0], args[1]);
                default -> {
                    if (m.getName().equals("write")) {
                        try {
                            record(v, args[1]);
                        } catch (Throwable t) {
                            v.error = t.toString();
                        }
                    }
                    Class<?>[] types = m.getParameterTypes();             // (ctx, rest...) -> ctx.same(rest...)
                    yield call(ctxType.getMethod(m.getName(), Arrays.copyOfRange(types, 1, types.length)), args[0],
                            Arrays.copyOfRange(args, 1, args.length));
                }
            });
            Object pipeline = channel.getClass().getMethod("pipeline").invoke(channel);
            Class<?> pipelineType = Class.forName("io.netty.channel.ChannelPipeline", false, netty);
            if (pipelineType.getMethod("get", String.class).invoke(pipeline, HANDLER) == null)
                pipelineType.getMethod("addLast", String.class, handlerType).invoke(pipeline, HANDLER, handler);
        } catch (ReflectiveOperationException | RuntimeException e) {
            v.error = "tap not installed: " + e;
            plugin.getLogger().warning("tab tap (test only) not installed for " + p.getName() + ": " + e);
        }
    }

    private static Object call(Method m, Object target, Object... args) throws Throwable {
        try {
            return m.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    // ------------------------------------------------------------------ packets → text

    private static Object get(Object o, String method) throws ReflectiveOperationException {
        Method m = o.getClass().getMethod(method);
        m.setAccessible(true);
        return m.invoke(o);
    }

    /** A Mojang chat component as plain text. */
    private static String text(Object component) throws ReflectiveOperationException {
        if (component == null) return "";
        Method m = component.getClass().getMethod("getString");
        m.setAccessible(true);
        return (String) m.invoke(component);
    }

    private static void record(View v, Object msg) throws ReflectiveOperationException {
        if (msg == null) return;
        String type = msg.getClass().getName();
        switch (type) {
            case GAME + "ClientboundBundlePacket" -> {
                for (Object sub : (Iterable<?>) get(msg, "subPackets")) record(v, sub);
            }
            case GAME + "ClientboundTabListPacket" -> {
                v.header = text(get(msg, "header"));
                v.footer = text(get(msg, "footer"));
            }
            case GAME + "ClientboundPlayerInfoUpdatePacket" -> {
                Set<String> actions = new java.util.HashSet<>();
                for (Object a : (Collection<?>) get(msg, "actions")) actions.add(((Enum<?>) a).name());
                for (Object e : (Collection<?>) get(msg, "entries")) {
                    UUID id = (UUID) get(e, "profileId");
                    if (actions.contains("ADD_PLAYER")) {
                        Object prof = get(e, "profile");
                        if (prof != null) v.profile.put(id, profileName(prof));
                        v.listed.add(id);
                    }
                    if (actions.contains("UPDATE_LISTED")) {
                        if ((Boolean) get(e, "listed")) v.listed.add(id);
                        else v.listed.remove(id);
                    }
                    if (actions.contains("UPDATE_DISPLAY_NAME")) {
                        Object d = get(e, "displayName");
                        if (d == null) v.display.remove(id);
                        else v.display.put(id, text(d));
                    }
                }
            }
            case GAME + "ClientboundPlayerInfoRemovePacket" -> {
                for (Object id : (Collection<?>) get(msg, "profileIds")) {
                    v.listed.remove(id);
                    v.display.remove(id);
                }
            }
            case GAME + "ClientboundSetDisplayObjectivePacket" -> {
                String slot = ((Enum<?>) get(msg, "getSlot")).name();
                Object obj = get(msg, "getObjectiveName");
                if (obj == null || obj.toString().isEmpty()) v.slots.remove(slot);
                else v.slots.put(slot, obj.toString());
            }
            case GAME + "ClientboundSetObjectivePacket" -> {
                String name = (String) get(msg, "getObjectiveName");
                int method = (Integer) get(msg, "getMethod");
                if (method == 1) {
                    v.titles.remove(name);
                    v.scores.remove(name);
                    v.slots.values().removeIf(name::equals);
                } else {
                    v.titles.put(name, text(get(msg, "getDisplayName")));
                }
            }
            case GAME + "ClientboundSetScorePacket" -> {
                String owner = (String) get(msg, "owner"), objective = (String) get(msg, "objectiveName");
                int score = (Integer) get(msg, "score");
                Optional<?> fmt = (Optional<?>) get(msg, "numberFormat");
                String shown = Integer.toString(score);
                if (fmt.isPresent()) {
                    Object f = fmt.get();
                    Method format = Class.forName("net.minecraft.network.chat.numbers.NumberFormat", false,
                            f.getClass().getClassLoader()).getMethod("format", int.class);
                    shown = text(format.invoke(f, score));
                }
                v.scores.computeIfAbsent(objective, k -> new ConcurrentHashMap<>()).put(owner, shown);
            }
            case GAME + "ClientboundResetScorePacket" -> {
                String owner = (String) get(msg, "owner");
                Object objective = get(msg, "objectiveName");
                if (objective == null) v.scores.values().forEach(m -> m.remove(owner));
                else v.scores.getOrDefault(objective.toString(), new ConcurrentHashMap<>()).remove(owner);
            }
            case GAME + "ClientboundSetPlayerTeamPacket" -> {
                String team = (String) get(msg, "getName");
                Optional<?> params = (Optional<?>) get(msg, "getParameters");
                if (params.isPresent()) {
                    v.prefix.put(team, text(get(params.get(), "playerPrefix")));
                    v.suffix.put(team, text(get(params.get(), "playerSuffix")));
                    v.pushes.put(team, ((Enum<?>) get(params.get(), "collisionRule")).name());
                }
                Object playerAction = get(msg, "getPlayerAction"), teamAction = get(msg, "getTeamAction");
                Collection<?> players = (Collection<?>) get(msg, "getPlayers");
                if (playerAction != null && ((Enum<?>) playerAction).name().equals("REMOVE")) {
                    for (Object pl : players) v.teamOf.remove(pl.toString(), team);
                } else {
                    for (Object pl : players) v.teamOf.put(pl.toString(), team);
                }
                if (teamAction != null && ((Enum<?>) teamAction).name().equals("REMOVE")) {   // the team removed
                    v.teamOf.values().removeIf(team::equals);
                    v.prefix.remove(team);
                    v.suffix.remove(team);
                    v.pushes.remove(team);
                }
            }
            default -> { }
        }
    }

    private static String profileName(Object profile) throws ReflectiveOperationException {
        for (String m : new String[]{"name", "getName"}) {
            try {
                return (String) get(profile, m);
            } catch (NoSuchMethodException ignored) {
                // the other spelling (authlib changed it)
            }
        }
        return "";
    }
}
