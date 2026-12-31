package fun.cuzzilla.smp.polish;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import fun.cuzzilla.smp.polish.core.race.RaceBoards;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.Statistic;
import org.bukkit.entity.EntityType;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Stats page (owner, 2026-12-05): a snapshot of everyone's vanilla statistics for the gateway's /stats page (the SMP
 * every minute; the Season 0 museum at start and hourly, its numbers never change). Internal docker network only
 * (SMP_STATS_URL, shared secret SMP_BOT_SECRET). OfflinePlayer statistics are read from the world's stats files, so
 * people who aren't online are included; load-test bots are left out.
 */
final class StatsExport {
    private static final Gson GSON = new Gson();
    private static final List<Statistic> TRAVEL = List.of(Statistic.WALK_ONE_CM, Statistic.SPRINT_ONE_CM,
            Statistic.SWIM_ONE_CM, Statistic.FLY_ONE_CM, Statistic.BOAT_ONE_CM, Statistic.HORSE_ONE_CM,
            Statistic.MINECART_ONE_CM, Statistic.AVIATE_ONE_CM, Statistic.WALK_UNDER_WATER_ONE_CM,
            Statistic.WALK_ON_WATER_ONE_CM, Statistic.CROUCH_ONE_CM, Statistic.CLIMB_ONE_CM, Statistic.STRIDER_ONE_CM,
            Statistic.PIG_ONE_CM);

    private final SmpPolish plugin;
    private final URI endpoint;
    private final String secret;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private final AtomicBoolean busy = new AtomicBoolean();
    volatile String last = "";        // test hook

    StatsExport(SmpPolish plugin) {
        this.plugin = plugin;
        String url = System.getenv().getOrDefault("SMP_STATS_URL", "").trim();
        String sec = System.getenv().getOrDefault("SMP_BOT_SECRET", "").trim();
        this.endpoint = url.isEmpty() || sec.isEmpty() ? null : URI.create(url);
        this.secret = sec;
        plugin.testHooks().state("stats-export", a -> {
            if ("now".equals(a)) last = snapshot();
            return Map.of("json", last);
        });
        if (endpoint == null) {
            plugin.getLogger().info("stats export: off (SMP_STATS_URL / SMP_BOT_SECRET not set)");
            return;
        }
        long minutes = Math.max(1, plugin.settings().merged().getLong(plugin.season0().active() ? "stats.museum-minutes" : plugin.kitpvp().active() || plugin.deathmatch().active() || plugin.racing().active() || plugin.brawl().active() ? "stats.kitpvp-minutes" : "stats.minutes"));
        Bukkit.getScheduler().runTaskTimer(plugin, this::send, 20 * 30, 20 * 60 * minutes);
        plugin.getLogger().info("stats export: on -> " + endpoint + " (every " + minutes + " min)");
    }

    private record Cached(long seen, JsonObject row) {}
    private final java.util.Map<java.util.UUID, Cached> offline = new java.util.HashMap<>();

    private static long sum(OfflinePlayer p, List<Statistic> stats) {
        long s = 0;
        for (Statistic st : stats) s += p.getStatistic(st);
        return s;
    }

    private static long mined(OfflinePlayer p, Material... ms) {
        long s = 0;
        for (Material m : ms) s += p.getStatistic(Statistic.MINE_BLOCK, m);
        return s;
    }

    /** Main thread (Bukkit statistics). */
    String snapshot() {
        JsonArray players = new JsonArray();
        if (plugin.kitpvp().active()) {                       // the arena keeps its own numbers (the world is frozen)
            plugin.kitpvp().records().forEach((id, r) -> {
                if (r.name == null || r.name.isEmpty() || r.name.startsWith("loadbot")) return;
                JsonObject o = new JsonObject();
                o.addProperty("name", r.name);
                o.addProperty("kills", r.kills);
                o.addProperty("deaths", r.deaths);
                o.addProperty("bestStreak", r.best);
                o.addProperty("bounties", r.bounties);
                o.addProperty("duelWins", r.duelWins);
                o.addProperty("kit", r.favouriteKit());
                players.add(o);
            });
        } else if (plugin.deathmatch().active()) {            // deathmatch: the same shape as the arena (no bounties)
            plugin.deathmatch().records().forEach((id, r) -> {
                if (r.name == null || r.name.isEmpty() || r.name.startsWith("loadbot")) return;
                JsonObject o = new JsonObject();
                o.addProperty("name", r.name);
                o.addProperty("kills", r.kills);
                o.addProperty("deaths", r.deaths);
                o.addProperty("bestStreak", r.best);
                o.addProperty("bounties", 0);
                players.add(o);
            });
        } else if (plugin.brawl().active()) {                 // Brawl: wins, fights, who knocked off how many
            plugin.brawl().book().all().forEach((id, l) -> {
                if (l.name.isEmpty() || l.name.startsWith("loadbot")) return;
                JsonObject o = new JsonObject();
                o.addProperty("name", l.name);
                o.addProperty("wins", l.wins);
                o.addProperty("fights", l.fights);
                o.addProperty("knockedOff", l.knockedOff);
                o.addProperty("falls", l.falls);
                players.add(o);
            });
        } else if (plugin.racing().active()) {               // racing: its own records (best laps, wins, km)
            Racing r = plugin.racing();
            for (Map<String, Object> m : RaceBoards.players(r.records())) players.add(GSON.toJsonTree(m));
        } else for (OfflinePlayer p : Bukkit.getOfflinePlayers()) {
            String name = p.getName();
            if (name == null && plugin.season0().active()) name = plugin.season0().oldName(p.getUniqueId());
            if (name == null || name.startsWith("loadbot") || !p.hasPlayedBefore() && !p.isOnline()) continue;
            // offline stats can't change: their row is reused (each read used to load + parse that player's stats file
            // from disk, on the main thread, every minute, for everyone who ever joined)
            long seen = p.getLastSeen();
            Cached hit = offline.get(p.getUniqueId());
            if (!p.isOnline() && hit != null && hit.seen() == seen && hit.row().get("name").getAsString().equals(name)) {
                if (plugin.shopUx() != null) {                     // shop sales do change while they're away
                    hit.row().addProperty("shopSales", plugin.shopUx().notes.sales(p.getUniqueId()));
                    hit.row().addProperty("shopBuys", plugin.shopUx().notes.buys(p.getUniqueId()));
                }
                players.add(hit.row());
                continue;
            }
            try {
                JsonObject o = new JsonObject();
                o.addProperty("name", name);
                o.addProperty("playMinutes", p.getStatistic(Statistic.PLAY_ONE_MINUTE) / 20 / 60);
                o.addProperty("deaths", p.getStatistic(Statistic.DEATHS));
                o.addProperty("mobKills", p.getStatistic(Statistic.MOB_KILLS));
                o.addProperty("playerKills", p.getStatistic(Statistic.PLAYER_KILLS));
                o.addProperty("travelKm", Math.round(sum(p, TRAVEL) / 1000.0) / 100.0);
                o.addProperty("diamonds", mined(p, Material.DIAMOND_ORE, Material.DEEPSLATE_DIAMOND_ORE));
                o.addProperty("fish", p.getStatistic(Statistic.FISH_CAUGHT));
                o.addProperty("trades", p.getStatistic(Statistic.TRADED_WITH_VILLAGER));
                o.addProperty("dragon", p.getStatistic(Statistic.KILL_ENTITY, EntityType.ENDER_DRAGON));
                o.addProperty("drops", plugin.drops() == null ? 0 : plugin.drops().claims(p.getUniqueId()));   // Signal Drops claimed
                if (plugin.shopUx() != null) {                                 // chest shops (docs/CHEST-SHOPS-PLAN.md)
                    o.addProperty("shopSales", plugin.shopUx().notes.sales(p.getUniqueId()));
                    o.addProperty("shopBuys", plugin.shopUx().notes.buys(p.getUniqueId()));
                }
                players.add(o);
                if (p.isOnline()) offline.remove(p.getUniqueId());
                else offline.put(p.getUniqueId(), new Cached(seen, o));
            } catch (RuntimeException e) {
                // a damaged stats file for one player must not drop the whole page
            }
        }
        JsonObject root = new JsonObject();
        root.addProperty("server", plugin.settings().merged().getString("voice.server", "smp"));
        root.addProperty("at", Instant.now().toString());
        var season = plugin.settings().season();
        root.addProperty("day", season.day(Instant.now()));
        root.addProperty("length", season.lengthDays());
        JsonObject firsts = new JsonObject();
        plugin.store().firsts.forEach(firsts::addProperty);
        root.add("firsts", firsts);
        root.add("players", players);
        // chest shops for Discord /shops: item, price, stock state, a rough area only when the owner shows it; no names
        if (plugin.shopUx() != null) root.add("shops", plugin.shopUx().directory.export());
        if (plugin.racing().active()) {
            Racing r = plugin.racing();
            root.add("tracks", GSON.toJsonTree(RaceBoards.tracks(r.records(), r.statsTracks(), r.classes())));
        }
        ViewDistance view = ViewDistance.get();
        if (view != null && view.on()) root.addProperty("viewCap", view.cap());   // dynamic view distance (owner 12-23)
        return root.toString();
    }

    private void send() {
        if (!plugin.settings().on("stats.enabled") || !busy.compareAndSet(false, true)) return;
        String body = snapshot();
        last = body;
        HttpRequest req = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/json").header("X-SMP-Secret", secret)
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        http.sendAsync(req, HttpResponse.BodyHandlers.discarding()).whenComplete((res, err) -> {
            busy.set(false);
            if (err != null || res.statusCode() != 204)
                plugin.getLogger().fine("stats export: gateway " + (err != null ? "unreachable" : "HTTP " + res.statusCode()));
        });
    }
}
