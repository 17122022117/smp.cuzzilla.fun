package fun.cuzzilla.smp.polish;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Proximity voice (docs/QOL3-PLAN.md V): every few ticks, tell the gateway's voice relay where everyone is (name, world,
 * x/y/z, gamemode) so it forwards voice only to players near each other. Internal docker network only
 * (SMP_VOICE_URL, shared secret SMP_BOT_SECRET). Never blocks the main thread: one request in flight, a slow gateway
 * just means skipped updates. Dead players aren't sent (no voice from the death screen), nor deathmatch players on the
 * respawn screen (Deathmatch.isWaiting): off the map = not heard and hearing nobody, until they deploy.
 */
final class VoicePositions {
    private final SmpPolish plugin;
    private final URI endpoint;
    private final String secret;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build();
    private final AtomicBoolean busy = new AtomicBoolean();
    private final AtomicLong lastWarn = new AtomicLong();
    volatile long sent;   // test hook
    private volatile java.util.List<String> names = java.util.List.of();   // test hook: who the last post carried

    VoicePositions(SmpPolish plugin) {
        this.plugin = plugin;
        String url = System.getenv().getOrDefault("SMP_VOICE_URL", "").trim();
        String sec = System.getenv().getOrDefault("SMP_BOT_SECRET", "").trim();
        this.endpoint = url.isEmpty() || sec.isEmpty() ? null : URI.create(url);
        this.secret = sec;
        plugin.getLogger().info(endpoint == null ? "voice positions: off (SMP_VOICE_URL / SMP_BOT_SECRET not set)"
                : "voice positions: on -> " + endpoint);
        if (endpoint == null) return;
        long every = Math.max(1, plugin.settings().merged().getLong("voice.position-ticks"));
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, every, every);
        plugin.testHooks().state("voice-positions", a -> java.util.Map.of("sent", sent, "names", names));
        plugin.testHooks().state("voice-tags", a -> {        // what the name tags show: marks, and the team suffix on servers without TAB
            java.util.Map<String, Object> m = new java.util.HashMap<>();
            for (org.bukkit.entity.Player p : Bukkit.getOnlinePlayers()) {
                String mark = plugin.voiceTags().mark(p);
                org.bukkit.scoreboard.Team t = Bukkit.getScoreboardManager().getMainScoreboard().getTeam(VoiceTags.TEAM_PREFIX + p.getName());
                m.put(p.getName(), java.util.Map.of("mark", mark == null ? "" : mark, "placeholder", VoiceTags.placeholder(mark),
                        "team", t == null ? "" : net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(t.suffix())));
            }
            return m;
        });
    }

    static String payload(Iterable<? extends Player> players, String server) {
        return payload(players, server, Map.<String, int[]>of());
    }

    /** ... with hand radios (Radios.channels): "rtx" = the channel they talk on (0 = none), "rrx" = channels they hear. */
    static String payload(Iterable<? extends Player> players, String server, Map<String, int[]> radio) {
        JsonArray arr = new JsonArray();
        for (Player p : players) {
            if (p.isDead()) continue;
            Location l = p.getLocation();
            JsonObject o = new JsonObject();
            o.addProperty("name", p.getName());
            o.addProperty("world", server + ":" + l.getWorld().getName());
            o.addProperty("x", Math.round(l.getX() * 10) / 10.0);
            o.addProperty("y", Math.round(l.getY() * 10) / 10.0);
            o.addProperty("z", Math.round(l.getZ() * 10) / 10.0);
            o.addProperty("mode", p.getGameMode().name());
            int[] r = radio.get(p.getName());
            if (r != null) {
                o.addProperty("rtx", r[0]);
                JsonArray rx = new JsonArray();
                for (int i = 1; i < r.length; i++) rx.add(r[i]);
                o.add("rrx", rx);
            }
            arr.add(o);
        }
        JsonObject root = new JsonObject();
        root.add("players", arr);
        return root.toString();
    }

    /** With the season finale's signal strength (1 = clear; the gateway pushes changes to every voice client). */
    static String payload(Iterable<? extends Player> players, String server, double signal) {
        return payload(players, server, signal, Map.of());
    }

    /** ... and previewing ops' own signal by name (review EVENTS-14: only their voice client gets it). */
    static String payload(Iterable<? extends Player> players, String server, double signal, Map<String, Double> previews) {
        return payload(players, server, signal, previews, Map.of());
    }

    static String payload(Iterable<? extends Player> players, String server, double signal, Map<String, Double> previews,
                          Map<String, int[]> radio) {
        JsonObject root = com.google.gson.JsonParser.parseString(payload(players, server, radio)).getAsJsonObject();
        root.addProperty("signal", Math.round(signal * 1000) / 1000.0);
        if (!previews.isEmpty()) {
            JsonObject pv = new JsonObject();
            previews.forEach(pv::addProperty);
            root.add("previews", pv);
        }
        return root.toString();
    }

    private void inputs(String body) {
        try {
            JsonObject o = com.google.gson.JsonParser.parseString(body).getAsJsonObject();
            boolean noTab = Bukkit.getPluginManager().getPlugin("TAB") == null;   // kitpvp, museum: vanilla tab list + teams
            if (o.has("handlight") && o.get("handlight").isJsonArray()) {         // their shader pack lights their own torch
                java.util.Set<String> h = new java.util.HashSet<>();
                for (com.google.gson.JsonElement el : o.getAsJsonArray("handlight")) if (el.isJsonPrimitive()) h.add(el.getAsString());
                plugin.handLight(h);
            }
            if (o.has("inputs") && o.get("inputs").isJsonObject()) {
                plugin.inputs().update(o.getAsJsonObject("inputs"));
                if (noTab) Bukkit.getScheduler().runTask(plugin, () -> plugin.inputs().applyListNames(Bukkit.getOnlinePlayers()));
            }
            // the mic in the name tag (VoiceTags); an older gateway without "voice" just means no marks
            plugin.voiceTags().update(o.has("voice") && o.get("voice").isJsonObject() ? o.getAsJsonObject("voice") : new JsonObject());
            if (noTab && plugin.settings().on("voice.name-tags"))
                Bukkit.getScheduler().runTask(plugin, () -> plugin.voiceTags().applyTeams(Bukkit.getOnlinePlayers()));
        } catch (RuntimeException ignored) {
            // an odd answer only means no badges until the next one
        }
    }

    private void tick() {
        if (!plugin.settings().on("voice.enabled") || !busy.compareAndSet(false, true)) return;
        String server = plugin.settings().merged().getString("voice.server", "smp");
        java.util.List<Player> who = Bukkit.getOnlinePlayers().stream()
                .filter(p -> plugin.deathmatch() == null || !plugin.deathmatch().isWaiting(p)).map(p -> (Player) p).toList();
        names = who.stream().filter(p -> !p.isDead()).map(Player::getName).toList();
        Map<String, int[]> radio = plugin.radios() != null ? plugin.radios().channels(who) : Map.of();
        String body = plugin.finale() != null ? payload(who, server, plugin.finale().signal(), plugin.finale().previewSignals(), radio)
                : payload(who, server, radio);
        HttpRequest req = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(2))
                .header("Content-Type", "application/json").header("X-SMP-Secret", secret)
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        http.sendAsync(req, HttpResponse.BodyHandlers.ofString()).whenComplete((res, err) -> {
            busy.set(false);
            if (err == null && (res.statusCode() == 204 || res.statusCode() == 200)) {
                sent++;
                if (res.statusCode() == 200) inputs(res.body());   // input badges ride along (gateway inputs.py)
                return;
            }
            long now = System.currentTimeMillis(), last = lastWarn.get();
            if (now - last > 60_000 && lastWarn.compareAndSet(last, now))
                plugin.getLogger().warning("voice positions: gateway " + (err != null ? "unreachable (" + err.getClass().getSimpleName() + ")"
                        : "answered HTTP " + res.statusCode()) + " (repeats muted for 1 min)");
        });
    }
}
