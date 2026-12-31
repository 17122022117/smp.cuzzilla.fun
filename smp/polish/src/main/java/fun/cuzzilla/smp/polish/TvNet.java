package fun.cuzzilla.smp.polish;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import fun.cuzzilla.smp.polish.Tvs.Found;
import fun.cuzzilla.smp.polish.Tvs.Tier;
import fun.cuzzilla.smp.polish.core.TvBook.Who;
import fun.cuzzilla.smp.polish.core.TvClock;
import fun.cuzzilla.smp.polish.core.TvLink;
import fun.cuzzilla.smp.polish.core.TvPlay;
import fun.cuzzilla.smp.polish.core.TvPlay.Entry;
import fun.cuzzilla.smp.polish.core.TvSpot;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

/**
 * What TVs play, over smp:qol (docs/TV-PLAN.md § Keeping everyone in step). The client half is SmpTvNet; change both.
 * <pre>
 * client → server: 16 TV_CLOCK(long its own ms)            answered at once with the server's: how its clock differs
 *                  17 TV_ACT(int tv, byte op, int arg)     0 PAGE (its page is open; repeated) 1 PLAY 2 PAUSE 3 SEEK(ms) 4 SKIP(entry)
 *                                                          5 VOTE(entry) 6 REMOVE(entry) 7 LOCK(0/1) 8 WHO(0 friends 1 only me 2 anyone)
 *                                                          9 CLEAR 10 UPGRADE(from tier) 11 TAKE_DOWN 12 HOW (the card)
 *                                                          13 VOTING(0/1): may viewers vote to skip
 *                                                          (4, 5: the film it is meant for; 0 = whatever is on)
 *                  18 TV_ADD(int tv, UTF what was pasted)
 *                  19 TV_REPORT(int tv, int entry, byte 0 = plays, 1 = can't be played here, int length in ms, 0 = unknown)
 * server → client: 16 TVS(short n, n × (int tv, int x, int y, int z, byte face N S E W, byte w, byte h, byte tier, short range))
 *                       every TV around the player, when that changes
 *                  17 TV(int tv, byte flags: 1 power 2 playing 4 locked 8 waits for somebody 16 you choose 32 yours 64 no votes to skip, byte input,
 *                       int entry (0 = nothing on), UTF video, long at, long length ms, UTF title, UTF channel, UTF by,
 *                       byte votes, byte needed, byte waiting)
 *                       at: playing = the server's ms when the video was at 0; else ms into the video
 *                  18 TV_PAGE(int tv, byte who, UTF builder, UTF next size ("" = none), UTF its price, byte n, n × (int entry, UTF title, UTF by, byte yours))
 *                  19 TV_SAY(byte 0, long echo, long server ms) · (byte 1, int tv, UTF: what your last action did, for its page)
 *                       (byte 2, int tv: open its page) · (byte 3, int tv, UTF: who did what, shown at the TV)
 * </pre>
 * A client gets video ids, never addresses, and only what is checked here is sent on. Everything it sends is a wish.
 */
final class TvNet implements Listener {
    static final int CLOCK = 16, ACT = 17, ADD = 18, REPORT = 19, FEATURE = 65536;
    static final int TVS = 16, TV = 17, PAGE = 18, SAY = 19;
    private static final long WATCHING_MS = 9000, PAGE_MS = 5000, IDLE_MS = 20_000;
    private static final int SEE = 32;                                  // blocks past its range a TV is still known to a client

    private final SmpPolish plugin;
    private final Tvs tvs;
    private final File file;
    private final Map<String, TvPlay> plays = new LinkedHashMap<>();
    private final Map<String, Integer> numbers = new HashMap<>();
    private final Map<Integer, String> ids = new HashMap<>();
    private int lastNumber;
    /** Per player: the last list and the last state of each TV they were sent (sent again only when it differs). */
    private final Map<UUID, List<byte[]>> sentList = new HashMap<>();
    private final Map<UUID, Map<Integer, Sent>> sentTv = new HashMap<>();
    private final Map<UUID, Map<Integer, byte[]>> sentPage = new HashMap<>();
    /** Whose own player says it plays which TV, until when. */
    private record Watch(String tv, long until) { }
    private final Map<UUID, Watch> watching = new HashMap<>();
    private final Map<UUID, Watch> page = new HashMap<>();
    private final Map<UUID, Long> asked = new HashMap<>();
    private final Map<String, Long> alone = new HashMap<>();
    private boolean dirty, broken, stopped;

    TvNet(SmpPolish plugin, Tvs tvs) {
        this.plugin = plugin;
        this.tvs = tvs;
        this.file = new File(plugin.getDataFolder(), "tvs-playing.yml");
        load();
        QolNet q = plugin.qolNet();
        q.on(CLOCK, 8, measured(this::clock));
        q.on(ACT, 9, measured(this::act));
        q.on(ADD, -1, 1 + 4 + 2 + TvLink.MAX_LENGTH * 3, measured(this::add));
        q.on(REPORT, 13, measured(this::report));
        q.addFeatures(p -> tvs.on(p.getWorld()) ? FEATURE : 0);
        Bukkit.getScheduler().runTaskTimer(plugin, () -> measured(this::tick), 5, 5);
        Bukkit.getScheduler().runTaskTimer(plugin, () -> measured(this::save), 100, 100);
        plugin.testHooks().state("tv-title", a -> {                     // `<video id> <status> [title]`: the next lookup's answer, no network
            String[] v = a.trim().split("\\s+", 3);
            canned.put(v[0], new Info(Integer.parseInt(v[1]), v.length > 2 ? v[2] : "", "a channel"));
            return Map.of("ok", true);
        });
        plugin.testHooks().state("tv-cost", a -> cost());
    }

    // ------------------------------------------------------------------ for Tvs
    private TvPlay play(String id) { return plays.computeIfAbsent(id, k -> new TvPlay()); }

    private int number(String id) {
        return numbers.computeIfAbsent(id, k -> {
            ids.put(++lastNumber, k);
            return lastNumber;
        });
    }

    boolean stopped() { return stopped; }

    /** Every TV dark (true) or not: an op's switch, kept over restarts. */
    void stop(boolean on) {
        stopped = on;
        dirty = true;
        save();
    }

    void changed() { tick(); }

    void gone(String id) {
        plays.remove(id);
        alone.remove(id);
        Integer n = numbers.remove(id);
        if (n != null) ids.remove(n);
        dirty = true;
        tick();
    }

    /** No power holds the video; when it is back it runs on from there. */
    void powerChanged(Found f, boolean on) {
        TvPlay p = play(f.tv().id());
        if (on) p.somebody(now()); else p.nobody(now());
        dirty = true;
        if (on) for (Player x : near(f)) plugin.hints().offer(x, "tv-paste");
        tick();
    }

    private final Set<String> around = new HashSet<>();                 // the TVs somebody was near in the last round

    boolean anyoneNear(Found f) { return around.contains(f.tv().id()); }

    private long now() { return plugin.clock().millis(); }

    private boolean inRange(Player p, Found f, int more) {
        TvSpot s = f.tv().spot();
        if (!p.getWorld().getName().equals(s.world())) return false;
        double r = tvs.tier(f.tv().tier()).range() + more;
        var l = p.getLocation();
        return Math.pow(l.getX() - s.midX(), 2) + Math.pow(l.getY() - s.midY(), 2) + Math.pow(l.getZ() - s.midZ(), 2) <= r * r;
    }

    private List<Player> near(Found f) {
        List<Player> l = new ArrayList<>();
        for (Player p : Bukkit.getOnlinePlayers())
            if (p.getGameMode() != GameMode.SPECTATOR && inRange(p, f, 0)) l.add(p);
        return l;
    }

    /** In range, and their own player says it plays this. */
    private Predicate<UUID> watches(Found f) {
        long t = now();
        return u -> {
            Watch w = watching.get(u);
            Player p;
            return w != null && w.until() > t && w.tv().equals(f.tv().id()) && (p = Bukkit.getPlayer(u)) != null && inRange(p, f, 0);
        };
    }

    private int count(Found f) { return watching.isEmpty() ? 0 : (int) watching.keySet().stream().filter(watches(f)).count(); }

    // ------------------------------------------------------------------ the page
    void open(Player p, Found f) {
        if (!plugin.qolNet().helloed(p)) return;
        page.put(p.getUniqueId(), new Watch(f.tv().id(), now() + PAGE_MS));
        sentPage.remove(p.getUniqueId());
        plugin.qolNet().send(p, o -> {
            o.writeByte(SAY);
            o.writeByte(2);
            o.writeInt(number(f.tv().id()));
        });
        tick();
    }

    private String plain(String key, TagResolver... v) {
        var c = plugin.messenger().render(key, Messenger.Channel.ACTIONBAR, v);
        return c == null ? key : PlainTextComponentSerializer.plainText().serialize(c);
    }

    private void say(Player p, int what, int tv, String text) {
        plugin.qolNet().send(p, o -> {
            o.writeByte(SAY);
            o.writeByte(what);
            o.writeInt(tv);
            o.writeUTF(cut(text, 120));
        });
    }

    private void reply(Player p, Found f, String key, TagResolver... v) { say(p, 1, number(f.tv().id()), plain(key, v)); }

    /** Who did what, at the TV, for everybody in range. */
    private void tell(Found f, String key, TagResolver... v) {
        String text = plain(key, v);
        for (Player p : near(f)) say(p, 3, number(f.tv().id()), text);
        tvs.log("did", null, Map.of("what", key, "text", text));
    }

    // ------------------------------------------------------------------ from clients
    private void clock(Player p, DataInputStream in) throws IOException {
        long echo = in.readLong();
        plugin.qolNet().send(p, o -> {
            o.writeByte(SAY);
            o.writeByte(0);
            o.writeLong(echo);
            o.writeLong(now());
        });
    }

    /** The TV this number means, if this player is near enough to have anything to do with it. */
    private Found found(Player p, int number) {
        String id = ids.get(number);
        Found f = id == null ? null : tvs.byId(id);
        return f != null && tvs.on(p.getWorld()) && p.getGameMode() != GameMode.SPECTATOR && !p.isDead() && inRange(p, f, 0) ? f : null;
    }

    private void act(Player p, DataInputStream in) throws IOException {
        int tv = in.readInt(), op = in.readUnsignedByte(), arg = in.readInt();
        if (op > 13) throw new IOException("op");
        Found f = found(p, tv);
        if (f == null) return;
        TvPlay t = play(f.tv().id());
        UUID me = p.getUniqueId();
        boolean chooses = tvs.controls(p, f) && (!t.locked() || tvs.owns(p, f)), owns = tvs.owns(p, f);
        var name = Bases.ph("name", p.getName());
        switch (op) {
            case 0 -> page.put(me, new Watch(f.tv().id(), now() + PAGE_MS));
            case 1, 2, 3 -> {
                if (!chooses) { refuse(p, f, t); return; }
                boolean ok = op == 1 ? t.play(now()) : op == 2 ? t.pause(now()) : t.seek(arg, now());
                if (ok) tell(f, op == 1 ? "tv-did-play" : op == 2 ? "tv-did-pause" : "tv-did-seek", name, Bases.ph("time", time(t.clock().position(now()))));
            }
            case 4 -> {
                if (t.current() == null || arg != 0 && arg != t.current().n()) return;      // (meant for the film before this one)
                if (!owns && !t.current().by().equals(me)) { if (f.tv().voting()) refuse(p, f, t); else noVotes(p, f); return; }
                String was = t.current().title();
                t.next(now());
                tell(f, "tv-did-skip", name, Bases.ph("title", was));
            }
            case 5 -> {
                if (!f.tv().voting()) { noVotes(p, f); return; }
                if (t.current() == null || arg != 0 && arg != t.current().n() || !watches(f).test(me)) return;
                int need = TvPlay.needed(count(f), share());
                String was = t.current().title();
                if (t.vote(me, watches(f), count(f), share(), now())) tell(f, "tv-voted", Bases.ph("title", was));
                else tell(f, "tv-did-vote", name, Bases.ph("votes", t.votes()), Bases.ph("needed", need));
            }
            case 6 -> {
                Entry e = t.waiting(arg);
                if (e == null || !owns && !e.by().equals(me)) return;
                t.remove(arg);
                tell(f, "tv-did-remove", name, Bases.ph("title", e.title()));
            }
            case 7 -> {
                if (!owns) { refuse(p, f, t); return; }
                t.lock(arg == 1);
                tell(f, arg == 1 ? "tv-did-lock" : "tv-did-unlock", name);
            }
            case 8 -> {
                if (!owns || arg < 0 || arg >= Who.values().length) return;
                if (tvs.who(f, Who.values()[arg])) reply(p, f, "tv-who-" + Who.values()[arg].name().toLowerCase(java.util.Locale.ROOT));
            }
            case 9 -> {
                if (!owns) return;
                t.clear(now());
                tell(f, "tv-did-clear", name);
            }
            case 10 -> tvs.upgrade(p, f.tv().id(), arg);
            case 11 -> tvs.takeDown(p, f.tv().id());
            case 12 -> plugin.howTo().open(p, "tv", null);
            case 13 -> {
                if (!owns || arg != 0 && arg != 1 || f.tv().voting() == (arg == 1) || !tvs.voting(f, arg == 1)) return;
                t.dropVotes();                                           // (what was voted so far is over, both ways)
                tell(f, arg == 1 ? "tv-did-votes-on" : "tv-did-votes-off", name);
                reply(p, f, arg == 1 ? "tv-votes-on" : "tv-votes-off");
            }
            default -> { }
        }
        dirty = true;
        tick();
    }

    private void refuse(Player p, Found f, TvPlay t) {
        reply(p, f, t.locked() && tvs.controls(p, f) ? "tv-locked" : "tv-not-yours", Bases.ph("name", tvs.ownerName(f.owner())));
    }

    private void noVotes(Player p, Found f) { reply(p, f, "tv-no-votes", Bases.ph("name", tvs.ownerName(f.owner()))); }

    private double share() { return plugin.settings().merged().getDouble("tvs.vote-share", 0.66); }

    private void report(Player p, DataInputStream in) throws IOException {
        int tv = in.readInt(), n = in.readInt(), what = in.readUnsignedByte(), len = in.readInt();
        if (what > 1) throw new IOException("report");
        Found f = found(p, tv);
        if (f == null) return;
        TvPlay t = play(f.tv().id());
        UUID me = p.getUniqueId();
        if (t.current() == null || t.current().n() != n) return;
        watching.put(me, new Watch(f.tv().id(), now() + WATCHING_MS));
        if (what == 0) {
            long was = t.lengthMs();
            t.length(me, n, len);
            if (was != t.lengthMs()) dirty = true;
            return;
        }
        String title = t.current().title();
        if (t.broken(me, n, watches(f), count(f), now())) {
            dirty = true;
            tell(f, "tv-cant-play", Bases.ph("title", title));
            tick();
        }
    }

    private void add(Player p, DataInputStream in) throws IOException {
        int tv = in.readInt();
        String text = in.readUTF();
        if (in.read() != -1) throw new IOException("bytes left over");
        Found f = found(p, tv);
        if (f == null) return;
        TvPlay t = play(f.tv().id());
        if (!tvs.controls(p, f) || t.locked() && !tvs.owns(p, f)) { refuse(p, f, t); return; }
        if (!tvs.powered(f.tv())) { reply(p, f, "tv-no-power"); return; }
        TvLink.Parsed r = TvLink.parse(text);
        if (r.problem() != null) { reply(p, f, "tv-link-" + r.problem().name().toLowerCase(java.util.Locale.ROOT).replace('_', '-')); return; }
        UUID me = p.getUniqueId();
        Long last = asked.get(me);
        if (last != null && now() - last < 1500) { reply(p, f, "tv-slow"); return; }
        asked.put(me, now());
        reply(p, f, "tv-looking");
        String name = p.getName(), id = f.tv().id();
        look(r.source().id()).thenAccept(i -> Bukkit.getScheduler().runTask(plugin, () -> {
            Player x = Bukkit.getPlayer(me);
            Found g = tvs.byId(id);
            if (x == null || g == null || found(x, number(id)) == null || !tvs.controls(x, g)) return;
            if (i.status() == 401 || i.status() == 403) { reply(x, g, "tv-no-embed"); return; }
            if (i.status() == 400 || i.status() == 404) { reply(x, g, "tv-no-such"); return; }
            String title = i.title().isEmpty() ? "YouTube video" : i.title();
            TvPlay q = play(id);
            var a = q.add(r.source(), title, i.channel(), me, name, tvs.cfg("queue", 20), tvs.cfg("queue-each", 5), now());
            var v = Bases.ph("title", title);
            switch (a) {
                case NOW -> { reply(x, g, "tv-now", v); tell(g, "tv-did-start", Bases.ph("name", name), v); }
                case QUEUED -> { reply(x, g, "tv-queued", v); tell(g, "tv-did-queue", Bases.ph("name", name), v); }
                case TWICE -> reply(x, g, "tv-twice");
                case FULL -> reply(x, g, "tv-full");
                case YOURS_FULL -> reply(x, g, "tv-yours-full", Bases.ph("max", tvs.cfg("queue-each", 5)));
            }
            dirty = true;
            tick();
        }));
    }

    // ------------------------------------------------------------------ a video's title
    /** What YouTube's public oEmbed page says of a video. status 0 = no answer (the video is taken anyway, without its title). */
    private record Info(int status, String title, String channel) { }

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).followRedirects(HttpClient.Redirect.NEVER).build();
    private final Map<String, Info> canned = new java.util.concurrent.ConcurrentHashMap<>();
    /** Test hook: the real lookup on a test server (test_tv_real.py, tv_check.py). */
    boolean asksYouTube;
    private final Map<String, Info> known = java.util.Collections.synchronizedMap(new LinkedHashMap<>(64, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Info> e) { return size() > 200; }
    });

    /** One fixed address; the only thing a player adds to it is an id of 11 known characters. */
    private CompletableFuture<Info> look(String id) {
        if (!TvLink.valid(TvLink.Kind.YOUTUBE, id)) throw new IllegalArgumentException("id");
        Info i = canned.getOrDefault(id, known.get(id));
        if (i != null) return CompletableFuture.completedFuture(i);
        if (plugin.testHooks().active() && !asksYouTube) return CompletableFuture.completedFuture(new Info(0, "", ""));    // (tests reach no network)
        HttpRequest q = HttpRequest.newBuilder(URI.create("https://www.youtube.com/oembed?format=json&url=https%3A%2F%2Fwww.youtube.com%2Fwatch%3Fv%3D" + id))
                .timeout(Duration.ofSeconds(6)).GET().build();
        return http.sendAsync(q, HttpResponse.BodyHandlers.ofInputStream()).thenApplyAsync(r -> {
            try (InputStream in = r.body()) {
                String body = new String(in.readNBytes(32_768), StandardCharsets.UTF_8);
                if (r.statusCode() != 200) return new Info(r.statusCode(), "", "");
                JsonObject o = JsonParser.parseString(body).getAsJsonObject();
                Info n = new Info(200, clean(o, "title"), clean(o, "author_name"));
                known.put(id, n);
                return n;
            } catch (IOException | RuntimeException e) {
                return new Info(0, "", "");
            }
        }).exceptionally(e -> new Info(0, "", ""));
    }

    private static String clean(JsonObject o, String k) { return o.has(k) ? clean(o.get(k).getAsString()) : ""; }

    /** Somebody else's text on our screens: one line, no colour codes, no invisible or direction characters. */
    static String clean(String s) {
        StringBuilder b = new StringBuilder();
        s.codePoints().forEach(c -> {
            int t = Character.getType(c);
            if (Character.isWhitespace(c)) c = ' ';
            else if (c == '§' || t == Character.CONTROL || t == Character.FORMAT || t == Character.PRIVATE_USE || t == Character.UNASSIGNED || t == Character.SURROGATE) return;
            b.appendCodePoint(c);
        });
        return cut(b.toString().strip().replaceAll(" +", " "), 100);
    }

    static String cut(String s, int max) {
        return s.codePointCount(0, s.length()) <= max ? s : s.substring(0, s.offsetByCodePoints(0, max - 1)) + "…";
    }

    static String time(long ms) {
        long s = ms / 1000;
        return s >= 3600 ? String.format("%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60) : String.format("%d:%02d", s / 60, s % 60);
    }

    // ------------------------------------------------------------------ to clients
    private long spent, ticks, worst;
    private boolean ticking;

    private void tick() {
        if (ticking) return;
        ticking = true;
        long t0 = System.nanoTime();
        try {
            if (tvs.enabled()) run();
        } finally {
            ticking = false;
            long ns = System.nanoTime() - t0;
            spent += ns;
            worst = Math.max(worst, ns);
            ticks++;
        }
    }

    private void run() {
        long t = now();
        List<Found> all = tvs.standing();
        around.clear();
        if (all.isEmpty() && sentList.isEmpty()) return;
        List<Eye> eyes = new ArrayList<>();
        for (Player p : Bukkit.getOnlinePlayers()) eyes.add(new Eye(p));
        for (Found f : all) {
            String id = f.tv().id();
            TvPlay p = plays.get(id);
            if (p == null || p.current() == null) continue;
            String was = p.current().title();
            if (p.tick(t)) {
                dirty = true;
                if (p.current() != null) tell(f, "tv-next", Bases.ph("title", p.current().title()), Bases.ph("name", p.current().byName()));
                tvs.log("ended", null, Map.of("title", was));
            }
            // nobody there for a while holds the video; the first one back finds it where they left it
            if (tvs.powered(f.tv()) && eyes.stream().anyMatch(e -> e.sees && e.in(f, range(f)))) {
                alone.remove(id);
                if (p.somebody(t)) dirty = true;
            } else if (t - alone.computeIfAbsent(id, k -> t) > IDLE_MS && p.nobody(t)) dirty = true;
        }
        double share = share();
        if (shownOf != all || shownTiers != tvs.tiers()) {
            shown = all.stream().map(Shown::new).toList();
            everywhere = everywhere(shown);
            shownOf = all;
            shownTiers = tvs.tiers();
        }
        for (Shown s : shown) {
            s.asked = false;
            s.share = share;
        }
        for (Eye e : eyes) {
            List<Shown> near = near(e);
            for (Shown s : near) around.add(s.f.tv().id());
            if (plugin.qolNet().helloed(e.p)) send(e, near.isEmpty() || !tvs.on(e.p.getWorld()) ? List.of() : near, t);
        }
    }

    /** The TVs a player is told of. Somebody far from all of them is asked once, not for each. */
    private List<Shown> near(Eye e) {
        double[] b = everywhere.get(e.world);
        if (b == null || e.x < b[0] || e.x > b[1] || e.z < b[2] || e.z > b[3]) return List.of();
        List<Shown> l = new ArrayList<>();
        for (Shown s : shown) if (s.sees(e)) l.add(s);
        return l;
    }

    /** World -> min x, max x, min z, max z: outside of it nobody is near any TV. */
    private Map<String, double[]> everywhere = Map.of();

    private static Map<String, double[]> everywhere(List<Shown> all) {
        Map<String, double[]> m = new HashMap<>();
        for (Shown s : all) {
            double r = s.range + SEE;
            m.merge(s.f.tv().spot().world(), new double[]{s.x - r, s.x + r, s.z - r, s.z + r},
                    (a, b) -> new double[]{Math.min(a[0], b[0]), Math.max(a[1], b[1]), Math.min(a[2], b[2]), Math.max(a[3], b[3])});
        }
        return m;
    }

    private double range(Found f) { return tvs.tier(f.tv().tier()).range(); }

    /** Where somebody is, read once a round and not again for every TV. */
    private static final class Eye {
        final Player p;
        final String world;
        final double x, y, z;
        final boolean sees;

        Eye(Player p) {
            this.p = p;
            var l = p.getLocation();
            world = p.getWorld().getName();
            x = l.getX();
            y = l.getY();
            z = l.getZ();
            sees = p.getGameMode() != GameMode.SPECTATOR;
        }

        boolean in(Found f, double r) {
            TvSpot s = f.tv().spot();
            double dx = x - s.midX(), dy = y - s.midY(), dz = z - s.midZ();
            return dx * dx + dy * dy + dz * dz <= r * r && world.equals(s.world());
        }
    }

    private List<Shown> shown = List.of();
    private Object shownOf, shownTiers;                                 // the TVs and the sizes it was made from

    /** What is the same for everybody who is told of a TV, written once and only if there is somebody: its place while it stands there, its state when something in it changes. */
    private final class Shown {
        final Found f;
        final double range, x, y, z;
        private double share;
        private int n;
        private byte[] place, state;
        private boolean asked;                                          // the state, in this round
        private TvClock clock;                                          // and what it was written from
        private Entry entry;
        private long length;
        private int rest;

        Shown(Found f) {
            this.f = f;
            this.range = range(f);
            x = f.tv().spot().midX();
            y = f.tv().spot().midY();
            z = f.tv().spot().midZ();
        }

        boolean sees(Eye e) {
            double r = range + SEE, dx = e.x - x, dy = e.y - y, dz = e.z - z;
            return dx * dx + dy * dy + dz * dz <= r * r && e.world.equals(f.tv().spot().world());
        }

        int n() { return n != 0 ? n : (n = number(f.tv().id())); }
        byte[] place() { return place != null ? place : (place = TvNet.place(f, n(), (int) range)); }

        /** The same array as long as nothing in it has changed. */
        byte[] state() {
            if (asked) return state;
            asked = true;
            TvPlay t = play(f.tv().id());
            int needed = TvPlay.needed(count(f), share);
            int now = flags(f, t) | (t.votes() & 0xFF) << 8 | (needed & 0xFF) << 16 | (t.queued() & 0xFF) << 24;
            if (state != null && clock == t.clock() && entry == t.current() && length == t.lengthMs() && rest == now) return state;
            clock = t.clock();
            entry = t.current();
            length = t.lengthMs();
            rest = now;
            return state = TvNet.this.state(f, n(), t, needed);
        }
    }

    /** What a player was told of a TV, and the state it was made from. */
    private record Sent(byte[] from, byte[] theirs) {}

    private static byte[] bytes(QolNet.Writer w) {
        try {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            w.write(new DataOutputStream(b));
            return b.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static final int FLAGS = 5;                                 // where the flags are in a TV message: after its kind and the TV's number

    private void send(Eye e, List<Shown> mine, long t) {
        Player p = e.p;
        UUID u = p.getUniqueId();
        List<byte[]> had = sentList.get(u);
        if (had == null && mine.isEmpty()) return;
        boolean same = had != null && had.size() == mine.size();
        for (int i = 0; same && i < had.size(); i++) same = had.get(i) == mine.get(i).place() || Arrays.equals(had.get(i), mine.get(i).place());
        if (!same) {
            List<byte[]> list = mine.stream().map(Shown::place).toList();
            sentList.put(u, list);
            plugin.qolNet().send(p, o -> {
                o.writeByte(TVS);
                o.writeShort(list.size());
                for (byte[] b : list) o.write(b);
            });
        }
        Map<Integer, Sent> states = sentTv.computeIfAbsent(u, k -> new HashMap<>());
        boolean op = !mine.isEmpty() && p.hasPermission("smppolish.admin");
        for (Shown s : mine) {
            boolean owns = op || u.equals(s.f.owner());
            byte[] now = s.state();
            Sent before = states.get(s.n());
            byte[] last = before == null ? null : before.theirs();
            byte flags = (byte) (now[FLAGS] | (owns || (now[FLAGS] & 4) == 0 && tvs.invited(p, s.f) ? 16 : 0) | (owns ? 32 : 0));
            if (last != null && last[FLAGS] == flags && (before.from() == now || Arrays.equals(last, FLAGS + 1, last.length, now, FLAGS + 1, now.length))) continue;
            byte[] theirs = now.clone();
            theirs[FLAGS] = flags;
            states.put(s.n(), new Sent(now, theirs));
            plugin.qolNet().send(p, o -> o.write(theirs));
        }
        if (states.size() > mine.size()) {
            Set<Integer> now = new HashSet<>();
            for (Shown s : mine) now.add(s.n());
            states.keySet().retainAll(now);
        }
        Watch w = page.get(u);
        if (w == null) return;
        Found f = w.until() < t ? null : tvs.byId(w.tv());
        if (f == null) { page.remove(u); sentPage.remove(u); return; }
        int n = number(w.tv());
        byte[] s = page(p, f, n);
        if (!Arrays.equals(s, sentPage.computeIfAbsent(u, k -> new HashMap<>()).put(n, s))) plugin.qolNet().send(p, o -> o.write(s));
    }

    /** One TV in the list of those around a player. */
    private static byte[] place(Found f, int n, int range) {
        TvSpot s = f.tv().spot();
        return bytes(o -> {
            o.writeInt(n);
            o.writeInt(s.x());
            o.writeInt(s.y());
            o.writeInt(s.z());
            o.writeByte(s.face().ordinal());
            o.writeByte(s.w());
            o.writeByte(s.h());
            o.writeByte(f.tv().tier());
            o.writeShort(range);
        });
    }

    private int flags(Found f, TvPlay t) {
        return (tvs.powered(f.tv()) && !stopped ? 1 : 0) | (t.clock().playing() ? 2 : 0) | (t.locked() ? 4 : 0) | (t.idle() ? 8 : 0) | (f.tv().voting() ? 0 : 64);
    }

    /** Without what is different for each player: 16 you choose, 32 yours (send). */
    private byte[] state(Found f, int n, TvPlay t, int needed) {
        TvClock c = t.clock();
        Entry e = t.current();
        return bytes(o -> {
            o.writeByte(TV);
            o.writeInt(n);
            o.writeByte(flags(f, t));
            o.writeByte(c.input());
            o.writeInt(e == null ? 0 : e.n());
            o.writeUTF(e == null ? "" : e.video().id());
            o.writeLong(c.playing() ? c.sinceMs() - c.atMs() : c.atMs());
            o.writeLong(t.lengthMs());
            o.writeUTF(e == null ? "" : e.title());
            o.writeUTF(e == null ? "" : e.channel());
            o.writeUTF(e == null ? "" : e.byName());
            o.writeByte(t.votes());
            o.writeByte(needed);
            o.writeByte(t.queued());
        });
    }

    private byte[] page(Player p, Found f, int n) {
        TvPlay t = play(f.tv().id());
        Tier next = tvs.next(f.tv());
        boolean builder = p.getUniqueId().equals(f.owner());
        return bytes(o -> {
            o.writeByte(PAGE);
            o.writeInt(n);
            o.writeByte(f.tv().who().ordinal());
            o.writeUTF(tvs.ownerName(f.owner()));
            o.writeUTF(!builder || next == null ? "" : next.name() + " " + next.w() + " × " + next.h());
            o.writeUTF(!builder || next == null ? "" : tvs.priceText(next));
            List<Entry> q = t.queue();
            o.writeByte(q.size());
            for (Entry e : q) {
                o.writeInt(e.n());
                o.writeUTF(e.title());
                o.writeUTF(e.byName());
                o.writeByte(e.by().equals(p.getUniqueId()) ? 1 : 0);
            }
        });
    }

    /** A client that comes (again) knows nothing yet. */
    @EventHandler void onJoin(PlayerJoinEvent e) { forget(e.getPlayer().getUniqueId()); }
    @EventHandler void onQuit(PlayerQuitEvent e) { forget(e.getPlayer().getUniqueId()); }

    private void forget(UUID u) {
        for (Map<UUID, ?> m : List.of(sentList, sentTv, sentPage, watching, page, asked)) m.remove(u);
    }

    // ------------------------------------------------------------------ tvs-playing.yml: nothing of value, so a lost second is fine
    private void load() {
        SafeYaml.Loaded l = SafeYaml.load(file, plugin.getLogger());
        if (broken = l.broken()) return;
        stopped = l.yaml().getBoolean("stopped");
        try {
            plays.putAll(fromYaml(l.yaml()));
        } catch (RuntimeException e) {
            broken = true;
            plugin.getLogger().log(java.util.logging.Level.WARNING, "tvs-playing.yml", e);
        }
    }

    private void save() {
        if (!dirty || broken) return;
        dirty = false;
        try {
            YamlConfiguration y = toYaml(plays);
            y.set("stopped", stopped);
            SafeYaml.save(y, file);
        } catch (IOException e) {
            plugin.getLogger().warning("tvs-playing.yml: " + e);
        }
    }

    static YamlConfiguration toYaml(Map<String, TvPlay> plays) {
        YamlConfiguration y = new YamlConfiguration();
        plays.forEach((id, p) -> {
            ConfigurationSection s = y.createSection("tvs." + id);
            s.set("input", p.clock().input());
            s.set("playing", p.clock().playing());
            s.set("at", p.clock().atMs());
            s.set("since", p.clock().sinceMs());
            s.set("length", p.lengthMs());
            s.set("locked", p.locked());
            s.set("idle", p.idle());
            if (p.current() != null) s.set("current", List.of(entry(p.current())));
            s.set("queue", p.queue().stream().map(TvNet::entry).toList());
        });
        return y;
    }

    private static Map<String, Object> entry(Entry e) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("n", e.n());
        m.put("video", e.video().id());
        m.put("start", e.video().start());
        m.put("title", e.title());
        m.put("channel", e.channel());
        m.put("by", e.by().toString());
        m.put("name", e.byName());
        return m;
    }

    static Map<String, TvPlay> fromYaml(YamlConfiguration y) {
        Map<String, TvPlay> out = new LinkedHashMap<>();
        ConfigurationSection all = y.getConfigurationSection("tvs");
        if (all != null) for (String id : all.getKeys(false)) {
            ConfigurationSection s = all.getConfigurationSection(id);
            List<Entry> cur = entries(s.getMapList("current"));
            out.put(id, TvPlay.restore(cur.isEmpty() ? null : cur.get(0), new TvClock(s.getInt("input"), s.getBoolean("playing"), s.getLong("at"), s.getLong("since")),
                    entries(s.getMapList("queue")), s.getBoolean("locked"), s.getBoolean("idle"), s.getLong("length")));
        }
        return out;
    }

    private static List<Entry> entries(List<Map<?, ?>> l) {
        List<Entry> out = new ArrayList<>();
        for (Map<?, ?> m : l) out.add(new Entry(((Number) m.get("n")).intValue(), new TvLink.Source(TvLink.Kind.YOUTUBE, String.valueOf(m.get("video")), ((Number) m.get("start")).intValue()),
                String.valueOf(m.get("title")), String.valueOf(m.get("channel")), UUID.fromString(String.valueOf(m.get("by"))), String.valueOf(m.get("name"))));
        return out;
    }

    void shutdown() {
        dirty = true;
        save();
    }

    // ------------------------------------------------------------------ test hooks
    Map<String, Object> state(String id) {
        TvPlay p = plays.get(id);
        if (p == null) return Map.of();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("video", p.current() == null ? "" : p.current().video().id());
        m.put("title", p.current() == null ? "" : p.current().title());
        m.put("entry", p.current() == null ? 0 : p.current().n());
        m.put("playing", p.clock().playing());
        m.put("idle", p.idle());
        m.put("position", p.clock().position(now()));
        m.put("length", p.lengthMs());
        m.put("locked", p.locked());
        m.put("votes", p.votes());
        m.put("queue", p.queue().stream().map(Entry::title).toList());
        m.put("number", numbers.getOrDefault(id, 0));
        return m;
    }

    // Everything the TVs do by themselves or when a client writes, added up per server tick (client/test/tv_bench.py).
    // Nothing is measured before a test has asked for the cost once.
    private static final java.lang.management.ThreadMXBean CPU = java.lang.management.ManagementFactory.getThreadMXBean();
    private final Map<Integer, long[]> each = new HashMap<>();          // server tick -> ns by the clock, ns of this thread's processor time
    private int since = -1;

    interface Work<E extends Exception> { void run() throws E; }

    <E extends Exception> void measured(Work<E> work) throws E {
        if (since < 0) { work.run(); return; }
        long t = System.nanoTime(), cpu = CPU.getCurrentThreadCpuTime();
        try {
            work.run();
        } finally {
            long[] sum = each.computeIfAbsent(Bukkit.getCurrentTick(), k -> new long[2]);
            sum[0] += System.nanoTime() - t;
            sum[1] += CPU.getCurrentThreadCpuTime() - cpu;
        }
    }

    private QolNet.Handler measured(QolNet.Handler h) { return (p, in) -> this.<IOException>measured(() -> h.handle(p, in)); }

    /** Test hook: the network tick since the last question, and all of the work over every server tick since then: average, 99 of 100, worst. */
    private Map<String, Object> cost() {
        Map<String, Object> m = new LinkedHashMap<>(Map.of("ticks", ticks, "avgUs", ticks == 0 ? 0 : spent / ticks / 1000, "worstUs", worst / 1000));
        spent = ticks = worst = 0;
        int now = Bukkit.getCurrentTick(), n = since < 0 ? 0 : now - since;
        if (n > 0) {
            m.put("serverTicks", n);
            for (int i = 0; i < 2; i++) {
                int k = i;
                long[] all = Arrays.copyOf(each.values().stream().mapToLong(x -> x[k]).toArray(), Math.max(n, each.size()));
                Arrays.sort(all);
                m.put(i == 0 ? "clock" : "cpu", List.of(Arrays.stream(all).sum() / n / 1000.0, all[(int) (all.length * 0.99)] / 1000.0, all[all.length - 1] / 1000.0));
            }
            each.entrySet().stream().max(java.util.Comparator.comparingLong(x -> x.getValue()[0]))
                    .ifPresent(x -> m.put("worstTick", List.of(x.getValue()[0] / 1000.0, x.getValue()[1] / 1000.0)));
        }
        each.clear();
        since = now;
        return m;
    }

    void reset() {
        plays.clear();
        watching.clear();
        page.clear();
        asked.clear();
        alone.clear();
        canned.clear();
        asksYouTube = false;
        stopped = false;
        dirty = true;
    }
}
