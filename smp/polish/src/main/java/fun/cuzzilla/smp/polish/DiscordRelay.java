package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.race.Records;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

/**
 * Discord bridge, server side. Game chat and the day recap go to the smp.cuzzilla.fun bot ({@code $SMP_BOT_URL/event},
 * shared secret {@code $SMP_BOT_SECRET}); Discord messages come back through the console-only
 * {@code /smppolish discord "<name>" <message>} (the bot sends it over RCON) and are shown with the {@code discord.chat-line}.
 * Never blocks chat: posts are async, at most {@link #MAX_IN_FLIGHT} at once, and dropped while the bot is unreachable.
 */
final class DiscordRelay implements Listener {
    static final int MAX_IN_FLIGHT = 16;
    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

    private final SmpPolish plugin;
    private final Logger log;
    private final URI endpoint;
    private final String secret;
    private final String chatLine;
    private final String serverLine;
    /** The servers whose game chat the bot mirrors into this one (owner 2026-12-14: smp <-> arena, both ways). */
    /** The other game server's tag in a relayed line (bot: SmpBot.servers): lowercase word, "_" shows as a space, so a
     *  new side server needs no plugin change (owner 2026-12-21: cross chat everywhere). */
    static final java.util.regex.Pattern SERVER_TAG = java.util.regex.Pattern.compile("[a-z0-9_]{1,16}");
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private final Semaphore inFlight = new Semaphore(MAX_IN_FLIGHT);
    private final AtomicLong lastWarn = new AtomicLong();

    DiscordRelay(SmpPolish plugin) {
        this.plugin = plugin;
        this.log = plugin.getLogger();
        String url = System.getenv().getOrDefault("SMP_BOT_URL", "").trim();
        String sec = System.getenv().getOrDefault("SMP_BOT_SECRET", "").trim();
        this.endpoint = url.isEmpty() || sec.isEmpty() ? null : URI.create(url.replaceAll("/+$", "") + "/event");
        this.secret = sec;
        this.chatLine = plugin.publicConfig().getString("discord.chat-line", "<name> » <msg>");
        this.serverLine = plugin.publicConfig().getString("discord.server-line", "[<where>] <name> » <msg>");
        log.info(endpoint == null ? "discord relay: off (SMP_BOT_URL / SMP_BOT_SECRET not set)" : "discord relay: on -> " + endpoint);
    }

    boolean enabled() { return endpoint != null; }

    // ---- game -> Discord ---------------------------------------------------------------------------------------

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onChat(AsyncChatEvent e) {
        if (!enabled()) return;
        String msg = PLAIN.serialize(e.message()).strip();
        // [item] (QoL batch 4 #15): the card's code rides along, so the other servers can show the same hover
        var card = plugin.itemChat() == null ? null : plugin.itemChat().take(e.getPlayer().getUniqueId());
        if (!msg.isEmpty()) post(chatPayload(e.getPlayer().getName(), plugin.store().flairs.get(e.getPlayer().getUniqueId()),
                plugin.inputs().mode(e.getPlayer()), msg, card == null ? null : fun.cuzzilla.smp.polish.core.ItemCard.encode(card)));
    }

    /** End-of-day recap (season only; called from the daily title tick). */
    void daily(int day, int length, List<Component> lines) {
        daily(day, length, lines, false);
    }

    /** final: the season-end post (the bot gives it its own header instead of one more "DAY n / n"). */
    void daily(int day, int length, List<Component> lines, boolean last) {
        if (enabled()) post(dailyPayload(day, length, lines.stream().map(PLAIN::serialize).toList(), last));
    }

    /** A public line in the bot channel ("▚ smp.cuzzilla.fun · text"), never a ping (the finale's last-day post). */
    void announce(String text) {
        if (enabled()) post(announcePayload(text));
    }

    static String announcePayload(String text) {
        JsonObject o = new JsonObject();
        o.addProperty("type", "announce");
        o.addProperty("text", text);
        return o.toString();
    }

    /** A lucky block jackpot or odd result (owner 2026-12-21): who, and which outcome id; the bot words it. */
    void lucky(String player, String outcome) {
        if (enabled()) post(luckyPayload(player, outcome));
    }

    static String luckyPayload(String player, String outcome) {
        JsonObject o = new JsonObject();
        o.addProperty("type", "lucky");
        o.addProperty("player", player);
        o.addProperty("outcome", outcome);
        return o.toString();
    }

    /** Someone started breaking a player's base block: a DM to that player (never the channel); the bot words it. */
    void baseRaid(String owner) {
        if (enabled()) post(baseRaidPayload(owner));
    }

    static String baseRaidPayload(String owner) {
        JsonObject o = new JsonObject();
        o.addProperty("type", "base-raid");
        o.addProperty("player", owner);
        return o.toString();
    }

    /** What became of a private message: it is there, their messages are closed (or no Discord account is known), or Discord or the
     *  bot didn't take it. */
    enum Dm { SENT, CLOSED, FAILED }

    /** The bot tries for up to 20 s before it says how it went. */
    private static final Duration DM_WAIT = Duration.ofSeconds(25);

    /**
     * A base alarm: a DM to one player (never the channel); the bot words it. {@code base}: whose base it is when that isn't
     * {@code to}'s own, or null. {@code test}: they pressed the test button. {@code then} runs on the main thread.
     */
    void baseAlarm(String to, String base, int people, boolean test, java.util.function.Consumer<Dm> then) {
        java.util.function.Consumer<Dm> back = r -> { if (plugin.isEnabled()) Bukkit.getScheduler().runTask(plugin, () -> then.accept(r)); };
        if (!enabled() || !inFlight.tryAcquire()) { back.accept(Dm.FAILED); return; }
        HttpRequest req = request(baseAlarmPayload(to, base, people, test), DM_WAIT);
        http.sendAsync(req, HttpResponse.BodyHandlers.discarding()).whenComplete((res, err) -> {
            inFlight.release();
            Dm r = err != null ? Dm.FAILED : dm(res.statusCode());
            if (r == Dm.FAILED) warn("discord relay: a base alarm didn't get through (" + (err != null ? err.getClass().getSimpleName() : "HTTP " + res.statusCode()) + ")");
            back.accept(r);
        });
    }

    static Dm dm(int status) { return status == 204 ? Dm.SENT : status == 409 ? Dm.CLOSED : Dm.FAILED; }

    static String baseAlarmPayload(String to, String base, int people, boolean test) {
        JsonObject o = new JsonObject();
        o.addProperty("type", "base-alarm");
        o.addProperty("player", to);
        if (base != null) o.addProperty("base", base);
        o.addProperty("people", people);
        if (test) o.addProperty("test", true);
        return o.toString();
    }

    /** Racing: a new track record by the server's clock (records only, owner 12-23); the bot words it. */
    void record(String player, String track, String car, String cls, double lap, Records.Board board) {
        if (enabled()) post(recordPayload(player, track, car, cls, lap, board));
    }

    static String recordPayload(String player, String track, String car, String cls, double lap, Records.Board board) {
        JsonObject o = new JsonObject();
        o.addProperty("type", "record");
        o.addProperty("player", player);
        o.addProperty("track", track);
        o.addProperty("car", car);
        o.addProperty("carName", fun.cuzzilla.smp.cars.physics.CarNames.full(car));
        if (cls != null) o.addProperty("class", cls);
        o.addProperty("lap", Math.round(lap * 1000) / 1000.0);
        o.addProperty("board", board.id);
        return o.toString();
    }

    /** Signal Drops (event: detected / claimed / gone). player: who claimed it, or null. */
    void drop(String event, int x, int z, int unlockMinutes, String player) {
        if (enabled()) post(dropPayload(event, x, z, unlockMinutes, player));
    }

    static String dropPayload(String event, int x, int z, int unlockMinutes, String player) {
        JsonObject o = new JsonObject();
        o.addProperty("type", "drop");
        o.addProperty("event", event);
        o.addProperty("x", x);
        o.addProperty("z", z);
        if (unlockMinutes > 0) o.addProperty("unlock", unlockMinutes);
        if (player != null && !player.isBlank()) o.addProperty("player", player);
        return o.toString();
    }

    /** A note for the owner (Discord DM via the bot; season guard, lag watch). Main thread or async. */
    void admin(String text) {
        if (enabled()) post(adminPayload(text));
    }

    static String adminPayload(String text) {
        JsonObject o = new JsonObject();
        o.addProperty("type", "admin");
        o.addProperty("text", text);
        return o.toString();
    }

    /** flair may be null (none set). */
    static String chatPayload(String name, String flair, String msg) {
        return chatPayload(name, flair, null, msg);
    }

    /** input: the input badge mode (kbm / pad / touch) or null; the bot shows it as an emoji (InputBadges). */
    static String chatPayload(String name, String flair, String input, String msg) {
        return chatPayload(name, flair, input, msg, null);
    }

    /** item: an [item] card's code (core/ItemCard.encode) or null. */
    static String chatPayload(String name, String flair, String input, String msg, String item) {
        JsonObject o = new JsonObject();
        o.addProperty("type", "chat");
        o.addProperty("name", name);
        if (flair != null && !flair.isBlank()) o.addProperty("flair", flair);
        if (InputBadges.glyph(input) != null) o.addProperty("input", input);
        o.addProperty("msg", msg);
        if (item != null) o.addProperty("item", item);
        return o.toString();
    }

    static String dailyPayload(int day, int length, List<String> lines) {
        return dailyPayload(day, length, lines, false);
    }

    static String dailyPayload(int day, int length, List<String> lines, boolean last) {
        JsonObject o = new JsonObject();
        o.addProperty("type", "daily");
        o.addProperty("day", day);
        o.addProperty("length", length);
        if (last) o.addProperty("final", true);
        JsonArray a = new JsonArray();
        lines.forEach(a::add);
        o.add("lines", a);
        return o.toString();
    }

    private HttpRequest request(String json, Duration wait) {
        return HttpRequest.newBuilder(endpoint).timeout(wait)
                .header("Content-Type", "application/json").header("X-SMP-Secret", secret)
                .POST(HttpRequest.BodyPublishers.ofString(json)).build();
    }

    private void post(String json) {
        if (!inFlight.tryAcquire()) { warn("discord relay: bot is slow, dropping a line"); return; }
        http.sendAsync(request(json, Duration.ofSeconds(5)), HttpResponse.BodyHandlers.discarding()).whenComplete((res, err) -> {
            inFlight.release();
            if (err != null) warn("discord relay: bot unreachable (" + err.getClass().getSimpleName() + ")");
            else if (res.statusCode() != 204) warn("discord relay: bot answered HTTP " + res.statusCode());
        });
    }

    private void warn(String msg) {
        long now = System.currentTimeMillis(), last = lastWarn.get();
        if (now - last > 60_000 && lastWarn.compareAndSet(last, now)) log.warning(msg + " (repeats muted for 1 min)");
    }

    // ---- Discord -> game ---------------------------------------------------------------------------------------

    /** The in-game line for a Discord message. Values go in unparsed: Discord text can't inject MiniMessage tags. */
    Component discordLine(String name, String msg) {
        return render(chatLine, name, msg);
    }

    static Component render(String line, String name, String msg) {
        TagResolver r = TagResolver.resolver(Messenger.BRAND, Placeholder.unparsed("name", name), Placeholder.unparsed("msg", msg));
        return Brand.tag().append(Component.space()).append(MiniMessage.miniMessage().deserialize(line, r).colorIfAbsent(Brand.TEXT));
    }

    void showFromDiscord(String name, String msg) {
        Bukkit.broadcast(discordLine(name, msg));
    }

    /** Game chat from the other server (bot relay). Values go in unparsed, like Discord lines. */
    static Component serverLine(String line, String where, String name, String msg) {
        TagResolver r = TagResolver.resolver(Messenger.BRAND, Placeholder.unparsed("where", where),
                Placeholder.unparsed("name", name), Placeholder.unparsed("msg", msg));
        return Brand.tag().append(Component.space()).append(MiniMessage.miniMessage().deserialize(line, r).colorIfAbsent(Brand.TEXT));
    }

    void showFromServer(String where, String name, String msg) {
        showFromServer(where, name, msg, null);
    }

    /** card: an [item] card that came with the line (re-sanitised by ItemCard.decode), or null. */
    void showFromServer(String where, String name, String msg, fun.cuzzilla.smp.polish.core.ItemCard.Card card) {
        Component line = serverLine(serverLine, where.replace('_', ' '), name, msg);
        if (card != null) line = ItemChat.withCard(line, card);
        Bukkit.broadcast(line);
        plugin.testHooks().log("SMPRELAY", card == null ? java.util.Map.of("from", where, "name", name, "msg", msg)
                : java.util.Map.of("from", where, "name", name, "msg", msg, "item", card.name(), "itemLines", card.lines()));
    }
}
