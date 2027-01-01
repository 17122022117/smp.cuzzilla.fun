package fun.cuzzilla.smp.ret;

import com.google.inject.Inject;
import com.velocitypowered.api.event.EventTask;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.event.connection.PostLoginEvent;
import com.velocitypowered.api.event.connection.PreLoginEvent;
import com.velocitypowered.api.event.permission.PermissionsSetupEvent;
import com.velocitypowered.api.event.player.KickedFromServerEvent;
import com.velocitypowered.api.event.player.ServerConnectedEvent;
import com.velocitypowered.api.event.player.ServerPostConnectEvent;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.permission.PermissionFunction;
import com.velocitypowered.api.permission.Tristate;
import com.velocitypowered.api.plugin.Plugin;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TranslatableComponent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.title.Title;
import org.slf4j.Logger;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * smp.cuzzilla.fun: when the smp goes down, Velocity fails players over to the limbo (NanoLimbo). This brings them
 * back by themselves as soon as the smp answers again, with "signal lost / restored" titles in the brand voice.
 * A crash (the socket just closes) counts as going down, and a frozen smp is noticed by its unanswered pings: both end
 * in the waiting room, never on a disconnect screen.
 * Registers no commands (players must only see vanilla commands), and denies players Velocity's own commands: without a
 * permissions plugin Velocity lets everyone run /server (lists the servers, jumps to the limbo) and /velocity (version).
 * Newest tab wins: a second connection with the same name (Season 0 opened from the smp's Server Links, a refresh)
 * replaces the old session; Velocity's kick-existing-players only works in online mode, and we are offline.
 * Network counts (owner 2026-12-23): every backend with someone on it gets the player count per server over plugin
 * messaging (channel smp:network, NetworkCounts) for the tab list's network line; clients can neither send nor see it.
 */
@Plugin(id = "smp-return", name = "smp-return", version = "1.0.0",
        description = "smp.cuzzilla.fun: return players from the waiting room when the server is back",
        url = "https://github.com/17122022117/smp.cuzzilla.fun", authors = {"smp.cuzzilla.fun"})
public final class SmpReturn {
    static final TextColor GLOW = TextColor.color(0x8fd19e), IRON = TextColor.color(0x9aa3a8),
            TEXT = TextColor.color(0xe9ecef), EMBER = TextColor.color(0xc8a24a);
    static final long TICK_MS = 3000, RETRY_MS = 15_000, STAGGER_MS = 300;
    static final Duration PING_TIMEOUT = Duration.ofSeconds(2);
    /** The tab list's network line: pushed right after anyone joins, hops or leaves, and every 5 s regardless (a
     *  restarted backend, a message lost in a server switch: the next push puts it right). */
    static final long COUNTS_EVERY_MS = 5000, COUNTS_SETTLE_MS = 300;
    static final MinecraftChannelIdentifier NETWORK = MinecraftChannelIdentifier.create(NetworkCounts.NAMESPACE, NetworkCounts.NAME);
    private final AtomicBoolean countsPending = new AtomicBoolean();

    private final ProxyServer proxy;
    private final Logger log;
    private final String smpName = System.getenv().getOrDefault("SMP_RETURN_TARGET", "smp");
    private final String limboName = System.getenv().getOrDefault("SMP_RETURN_LIMBO", "limbo");
    private final String museumHost = System.getenv().getOrDefault("SMP_RETURN_MUSEUM_HOST", "season0.museum");
    private final String kitpvpHost = System.getenv().getOrDefault("SMP_RETURN_KITPVP_HOST", "kitpvp.arena");
    private final String fpsHost = System.getenv().getOrDefault("SMP_RETURN_FPS_HOST", "fps.arena");
    private final String raceHost = ReturnState.liveHost(System.getenv("RACE_LIVE"),
            System.getenv().getOrDefault("SMP_RETURN_RACE_HOST", "race.track"));
    private final String plotsHost = ReturnState.liveHost(System.getenv("PLOTS_LIVE"),
            System.getenv().getOrDefault("SMP_RETURN_PLOTS_HOST", "plots.build"));
    private final String brawlHost = ReturnState.liveHost(System.getenv("BRAWL_LIVE"),
            System.getenv().getOrDefault("SMP_RETURN_BRAWL_HOST", "brawl.arena"));
    static final long REPLACE_WAIT_MS = 3000, REPLACE_POLL_MS = 50;
    private final ReturnState state = new ReturnState(2);
    /** A side server has no waiting room to save anyone into, so it gets nearly Velocity's whole read timeout (30 s) to come back. */
    static final int SIDE_HANG_PINGS = 8;
    private final Map<String, ReturnState.Outage> sideOutages = new ConcurrentHashMap<>();
    static final int HANG_PINGS = 3;                                  // x TICK_MS: about ten seconds of silence
    private final ReturnState.Outage outage = new ReturnState.Outage(HANG_PINGS);
    private final ReturnState.SeenConnections seenLogins = new ReturnState.SeenConnections();
    private final Map<UUID, Long> lastFail = new ConcurrentHashMap<>();
    private final AtomicLong tick = new AtomicLong();

    @Inject
    public SmpReturn(ProxyServer proxy, Logger log) {
        this.proxy = proxy;
        this.log = log;
    }

    @Subscribe
    public void onInit(ProxyInitializeEvent e) {
        proxy.getChannelRegistrar().register(NETWORK);
        proxy.getScheduler().buildTask(this, this::publishCounts).repeat(COUNTS_EVERY_MS, TimeUnit.MILLISECONDS).schedule();
        if (proxy.getServer(smpName).isEmpty() || proxy.getServer(limboName).isEmpty()) {
            log.warn("smp-return: servers '{}' and/or '{}' not in velocity.toml, doing nothing", smpName, limboName);
            return;
        }
        proxy.getScheduler().buildTask(this, this::tick).repeat(TICK_MS, TimeUnit.MILLISECONDS).schedule();
        log.info("smp-return: watching '{}', returning players from '{}'", smpName, limboName);
    }

    @Subscribe
    public void onPermissionsSetup(PermissionsSetupEvent e) {
        if (!(e.getSubject() instanceof Player)) return; // the console keeps everything
        PermissionFunction base = e.getProvider().createFunction(e.getSubject());
        e.setProvider(subject -> perm -> ReturnState.deniedToPlayers(perm) ? Tristate.FALSE : base.getPermissionValue(perm));
    }

    /**
     * Newest tab wins. Velocity refuses a name that's already online ("already connected to this proxy"), so the old
     * session is disconnected first (with a line saying where the new tab went) and the login waits until Velocity
     * has let go of the name. Names are locked to one Discord account by the gateway, so same name = same person.
     */
    private final java.util.Map<String, Long> joinedAt = new java.util.concurrent.ConcurrentHashMap<>();

    @Subscribe
    public void onPostLogin(PostLoginEvent e) {
        joinedAt.put(e.getPlayer().getUsername().toLowerCase(java.util.Locale.ROOT), System.currentTimeMillis());
        if (joinedAt.size() > 1000) joinedAt.values().removeIf(t -> System.currentTimeMillis() - t > 60_000);
    }

    @Subscribe
    public EventTask onPreLogin(PreLoginEvent e) {
        String name = e.getUsername();
        boolean first = seenLogins.first(e.getConnection());
        Optional<Player> old = proxy.getPlayer(name);
        if (old.isEmpty()) return null;
        if (!ReturnState.mayReplace(e.getConnection().isActive(), first)) {
            log.warn("smp-return: ignored a {} login for {} (not replacing the online session)",
                    first ? "closed" : "repeated", name);
            return null;
        }
        String to = ReturnState.destination(
                e.getConnection().getVirtualHost().map(a -> a.getHostString()).orElse(null), museumHost, kitpvpHost, fpsHost, raceHost, plotsHost, brawlHost);
        if (ReturnState.tooSoon(joinedAt.get(name.toLowerCase(java.util.Locale.ROOT)), System.currentTimeMillis())) {
            e.setResult(PreLoginEvent.PreLoginComponentResult.denied(Component.text(
                    "▚ already joining in another tab: close one, or wait a few seconds", TEXT)));
            log.info("smp-return: {} joined seconds ago, newer tab refused", name);
            return null;
        }
        // a side server that's down: refuse the new tab and keep the current session (it used to drop you from the smp)
        String side = ReturnState.serverFor(to);
        if (side != null) {
            var target = proxy.getServer(side);
            boolean up = false;
            if (target.isPresent()) {
                try {
                    target.get().ping().get(2, TimeUnit.SECONDS);
                    up = true;
                } catch (Exception ignored) {
                    // down or too slow: same thing for this purpose
                }
            }
            if (!up) {
                e.setResult(PreLoginEvent.PreLoginComponentResult.denied(Component.text(
                        "▚ " + to + " isn't up right now: try again in a minute (your other tab stays connected)", TEXT)));
                log.info("smp-return: {} -> {} refused, it's down (old session kept)", name, to);
                return null;
            }
        }
        boolean fromSmp = old.get().getCurrentServer().map(s -> s.getServerInfo().getName().equals(smpName)).orElse(false);
        String[] lines = ReturnState.replacedLines(to, fromSmp);
        old.get().disconnect(Component.text("▚ ", GLOW).append(Component.text(lines[0], TEXT))
                .append(Component.newline()).append(Component.text(lines[1], IRON)));
        log.info("smp-return: {} replaced by a new tab (-> {})", name, to == null ? smpName : to);
        CompletableFuture<Void> gone = new CompletableFuture<>();
        long deadline = System.currentTimeMillis() + REPLACE_WAIT_MS;
        Runnable[] check = new Runnable[1];
        check[0] = () -> {
            if (proxy.getPlayer(name).isEmpty() || System.currentTimeMillis() >= deadline) gone.complete(null);
            else proxy.getScheduler().buildTask(this, check[0]).delay(REPLACE_POLL_MS, TimeUnit.MILLISECONDS).schedule();
        };
        check[0].run();
        return EventTask.resumeWhenComplete(gone);
    }

    /**
     * Velocity sends anyone the smp kicks to the waiting room (try list), and smp-return then pulls them straight back:
     * right for a restart, wrong for /kick and /ban (a banned player would be retried every 15 s forever). Only a
     * shutdown/restart (or a reasonless drop) keeps the redirect; any other smp kick disconnects with its reason.
     */
    @Subscribe
    public void onKicked(KickedFromServerEvent e) {
        String server = e.getServer().getServerInfo().getName();
        Optional<Component> reason = e.getServerKickReason();
        String text = reason.map(c -> c instanceof TranslatableComponent t ? t.key()
                : PlainTextComponentSerializer.plainText().serialize(c)).orElse(null);
        if (!server.equals(smpName)) {
            String[] lost = ReturnState.lostLines(server, text);
            if (lost != null && e.getResult() instanceof KickedFromServerEvent.DisconnectPlayer) {
                log.info("smp-return: {} lost {} (not answering)", e.getPlayer().getUsername(), server);
                e.setResult(KickedFromServerEvent.DisconnectPlayer.create(lostText(lost)));
            }
            return;
        }
        if (ReturnState.keepsLimboRedirect(text)) {
            e.setResult(quietRedirect(e.getResult()));
            return;
        }
        lastFail.remove(e.getPlayer().getUniqueId());
        log.info("smp-return: {} was kicked from the smp ({}), disconnecting instead of the waiting room",
                e.getPlayer().getUsername(), text);
        e.setResult(KickedFromServerEvent.DisconnectPlayer.create(reason.orElse(Component.text("kicked"))));
    }

    /**
     * The move to the waiting room, without Velocity's chat line. By default a redirect prints a red "You were kicked
     * from smp: Server closed" / "...: An internal server connection error occurred." into the chat; a friend reads
     * that as "I got kicked". The waiting room already says what is going on (title, boss bar, its own chat line), so
     * the redirect says nothing: Velocity skips the message only for exactly {@code Component.empty()} (4.3
     * ConnectedPlayer.handleKickEvent compares by identity; a null message means "use the default line").
     */
    static KickedFromServerEvent.ServerKickResult quietRedirect(KickedFromServerEvent.ServerKickResult result) {
        if (result instanceof KickedFromServerEvent.RedirectPlayer r) {
            return KickedFromServerEvent.RedirectPlayer.create(r.getServer(), Component.empty());
        }
        return result;
    }

    @Subscribe
    public void onConnected(ServerConnectedEvent e) {
        Player p = e.getPlayer();
        String to = e.getServer().getServerInfo().getName();
        if (to.equals(limboName)) {
            p.showTitle(Title.title(Component.text("▚ SIGNAL LOST ▚", EMBER),
                    Component.text("you'll be pulled back in automatically", IRON),
                    Title.Times.times(Duration.ofMillis(300), Duration.ofSeconds(4), Duration.ofMillis(600))));
        } else if (to.equals(smpName) && e.getPreviousServer().map(s -> s.getServerInfo().getName().equals(limboName)).orElse(false)) {
            lastFail.remove(p.getUniqueId());
            p.showTitle(Title.title(Component.text("▚ SIGNAL RESTORED ▚", GLOW), Component.text("smp.cuzzilla.fun", IRON),
                    Title.Times.times(Duration.ofMillis(200), Duration.ofSeconds(2), Duration.ofMillis(600))));
        }
    }

    // ------------------------------------------------------------------ network counts (tab list)

    @Subscribe
    public void onPostConnect(ServerPostConnectEvent e) {
        countsSoon();
    }

    @Subscribe
    public void onDisconnect(DisconnectEvent e) {
        countsSoon();
    }

    /**
     * The counts channel is ours alone: a client's message on it (a modified client forging the counts) is never passed
     * to a backend, and nothing a backend might send on it reaches a client.
     */
    @Subscribe
    public void onPluginMessage(PluginMessageEvent e) {
        if (NETWORK.equals(e.getIdentifier())) e.setResult(PluginMessageEvent.ForwardResult.handled());
    }

    /** One push a moment after a burst of joins/hops (Velocity has moved the player by then), however many came. */
    private void countsSoon() {
        if (!countsPending.compareAndSet(false, true)) return;
        proxy.getScheduler().buildTask(this, () -> {
            countsPending.set(false);
            publishCounts();
        }).delay(COUNTS_SETTLE_MS, TimeUnit.MILLISECONDS).schedule();
    }

    /** Counts per server, sent to every server someone is on (a message needs a player's connection to travel). The
     *  waiting room is counted (shown as "reconnecting") but never sent anything: NanoLimbo has no use for it. */
    private void publishCounts() {
        Map<String, Integer> counts = new java.util.LinkedHashMap<>();
        for (RegisteredServer s : proxy.getAllServers()) counts.put(s.getServerInfo().getName(), s.getPlayersConnected().size());
        byte[] data = NetworkCounts.encode(counts);
        for (RegisteredServer s : proxy.getAllServers()) {
            if (!s.getPlayersConnected().isEmpty() && !s.getServerInfo().getName().equals(limboName)) s.sendPluginMessage(NETWORK, data);
        }
        // who is on which side server, to the smp alone (friends' join pings; the waiting room is nowhere)
        proxy.getServer(smpName).filter(s -> !s.getPlayersConnected().isEmpty()).ifPresent(smp -> {
            Map<UUID, String> where = new java.util.LinkedHashMap<>();
            for (RegisteredServer s : proxy.getAllServers()) {
                String name = s.getServerInfo().getName();
                if (name.equals(smpName) || name.equals(limboName)) continue;
                for (Player p : s.getPlayersConnected()) where.put(p.getUniqueId(), name);
            }
            smp.sendPluginMessage(NETWORK, NetworkCounts.encodeWhere(where));
        });
    }

    private static Component lostText(String[] lines) {
        return Component.text("▚ ", GLOW).append(Component.text(lines[0], TEXT))
                .append(Component.newline()).append(Component.text(lines[1], IRON));
    }

    /**
     * A side server that went silent (its computer lost power, the network between two computers is cut): no socket closes, so Velocity
     * would drop its players at the read timeout without an event. A moment before that they get our own line.
     */
    private void tickSides() {
        for (RegisteredServer s : proxy.getAllServers()) {
            String name = s.getServerInfo().getName();
            if (ReturnState.calledBy(name) == null) continue;
            ReturnState.Outage out = sideOutages.computeIfAbsent(name, n -> new ReturnState.Outage(SIDE_HANG_PINGS));
            if (s.getPlayersConnected().isEmpty()) {
                out.reset();
                continue;
            }
            s.ping().orTimeout(PING_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS).whenComplete((ping, err) -> {
                if (!out.ping(err == null && ping != null)) return;
                for (Player p : List.copyOf(s.getPlayersConnected())) {
                    log.info("smp-return: {} isn't answering, {} disconnected", name, p.getUsername());
                    p.disconnect(lostText(ReturnState.lostLines(name, null)));
                }
            });
        }
    }

    private void tick() {
        tickSides();
        RegisteredServer limbo = proxy.getServer(limboName).orElseThrow();
        RegisteredServer smp = proxy.getServer(smpName).orElseThrow();
        List<Player> waiting = List.copyOf(limbo.getPlayersConnected());
        List<Player> playing = List.copyOf(smp.getPlayersConnected());
        if (waiting.isEmpty()) state.ping(false); // nobody waiting: next outage starts from a fresh streak
        if (playing.isEmpty()) outage.reset();
        if (waiting.isEmpty() && playing.isEmpty()) return;
        if (!waiting.isEmpty()) {
            long t = tick.incrementAndGet();
            Component bar = Component.text("▚ ", GLOW).append(Component.text("reconnecting" + ReturnState.dots(t), TEXT));
            waiting.forEach(p -> p.sendActionBar(bar));
        }
        smp.ping().orTimeout(PING_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS).whenComplete((ping, err) -> {
            boolean up = err == null && ping != null;
            // a frozen smp: Velocity would drop everyone at its read timeout (no event to catch): the waiting room first
            if (!playing.isEmpty() && outage.ping(up)) playing.forEach(p -> rescue(p, limbo));
            if (waiting.isEmpty() || !state.ping(up)) return;
            long now = System.currentTimeMillis(), delay = 0;
            for (Player p : waiting) {
                if (!ReturnState.mayRetry(lastFail.getOrDefault(p.getUniqueId(), 0L), now, RETRY_MS)) continue;
                proxy.getScheduler().buildTask(this, () -> send(p, smp)).delay(delay, TimeUnit.MILLISECONDS).schedule();
                delay += STAGGER_MS;
            }
        });
    }

    /** The smp stopped answering: off it and into the waiting room, before Velocity's read timeout disconnects them. */
    private void rescue(Player p, RegisteredServer limbo) {
        Optional<String> on = p.getCurrentServer().map(s -> s.getServerInfo().getName());
        if (!p.isActive() || !on.equals(Optional.of(smpName))) return;
        p.createConnectionRequest(limbo).connect().whenComplete((r, err) -> {
            if (err == null && r.isSuccessful()) {
                log.info("smp-return: {} isn't answering, {} moved to the waiting room", smpName, p.getUsername());
            } else {
                log.info("smp-return: {} isn't answering, {} could not be moved to the waiting room ({})", smpName,
                        p.getUsername(), err != null ? err.getClass().getSimpleName() : r.getStatus());
            }
        });
    }

    private void send(Player p, RegisteredServer smp) {
        Optional<String> on = p.getCurrentServer().map(s -> s.getServerInfo().getName());
        if (!p.isActive() || !on.equals(Optional.of(limboName))) return;
        p.createConnectionRequest(smp).connect().whenComplete((r, err) -> {
            if (err == null && r.isSuccessful()) {
                log.info("smp-return: {} is back on {}", p.getUsername(), smpName);
            } else {
                lastFail.put(p.getUniqueId(), System.currentTimeMillis());
                log.info("smp-return: {} not returned yet ({})", p.getUsername(),
                        err != null ? err.getClass().getSimpleName() : r.getStatus());
            }
        });
    }
}
