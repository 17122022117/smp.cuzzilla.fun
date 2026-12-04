package fun.cuzzilla.smp.ret;

import com.google.inject.Inject;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.permission.PermissionsSetupEvent;
import com.velocitypowered.api.event.player.ServerConnectedEvent;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.permission.PermissionFunction;
import com.velocitypowered.api.permission.Tristate;
import com.velocitypowered.api.plugin.Plugin;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.title.Title;
import org.slf4j.Logger;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * smp.cuzzilla.fun: when the smp goes down, Velocity fails players over to the limbo (NanoLimbo). This brings them
 * back by themselves as soon as the smp answers again, with "signal lost / restored" titles in the brand voice.
 * Registers no commands (players must only see vanilla commands), and denies players Velocity's own commands: without a
 * permissions plugin Velocity lets everyone run /server (lists the servers, jumps to the limbo) and /velocity (version).
 */
@Plugin(id = "smp-return", name = "smp-return", version = "1.0.0",
        description = "smp.cuzzilla.fun: return players from the waiting room when the server is back",
        url = "https://github.com/17122022117/smp.cuzzilla.fun", authors = {"smp.cuzzilla.fun"})
public final class SmpReturn {
    static final TextColor GLOW = TextColor.color(0x8fd19e), IRON = TextColor.color(0x9aa3a8),
            TEXT = TextColor.color(0xe9ecef), EMBER = TextColor.color(0xc8a24a);
    static final long TICK_MS = 3000, RETRY_MS = 15_000, STAGGER_MS = 300;
    static final Duration PING_TIMEOUT = Duration.ofSeconds(2);

    private final ProxyServer proxy;
    private final Logger log;
    private final String smpName = System.getenv().getOrDefault("SMP_RETURN_TARGET", "smp");
    private final String limboName = System.getenv().getOrDefault("SMP_RETURN_LIMBO", "limbo");
    private final ReturnState state = new ReturnState(2);
    private final Map<UUID, Long> lastFail = new ConcurrentHashMap<>();
    private final AtomicLong tick = new AtomicLong();

    @Inject
    public SmpReturn(ProxyServer proxy, Logger log) {
        this.proxy = proxy;
        this.log = log;
    }

    @Subscribe
    public void onInit(ProxyInitializeEvent e) {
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

    private void tick() {
        RegisteredServer limbo = proxy.getServer(limboName).orElseThrow();
        List<Player> waiting = List.copyOf(limbo.getPlayersConnected());
        if (waiting.isEmpty()) {
            state.ping(false); // nobody waiting: next outage starts from a fresh streak
            return;
        }
        long t = tick.incrementAndGet();
        Component bar = Component.text("▚ ", GLOW).append(Component.text("reconnecting" + ReturnState.dots(t), TEXT));
        waiting.forEach(p -> p.sendActionBar(bar));
        RegisteredServer smp = proxy.getServer(smpName).orElseThrow();
        smp.ping().orTimeout(PING_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS).whenComplete((ping, err) -> {
            if (!state.ping(err == null && ping != null)) return;
            long now = System.currentTimeMillis(), delay = 0;
            for (Player p : waiting) {
                if (!ReturnState.mayRetry(lastFail.getOrDefault(p.getUniqueId(), 0L), now, RETRY_MS)) continue;
                proxy.getScheduler().buildTask(this, () -> send(p, smp)).delay(delay, TimeUnit.MILLISECONDS).schedule();
                delay += STAGGER_MS;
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
