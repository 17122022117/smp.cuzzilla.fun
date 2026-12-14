package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.FinaleCurve;
import fun.cuzzilla.smp.polish.core.FinaleCurve.Phase;
import fun.cuzzilla.smp.polish.core.Season;
import java.io.File;
import java.io.IOException;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

/**
 * The season finale, "signal loss" (owner 2026-12-10). On the last day the signal fades: rare static bursts and dark
 * flickers, a signal-strength bar in the final two hours, voices crackle (the strength rides on the voice positions
 * post to the gateway, then to every voice client; client/smp-signal.js glitches the screen). From ten minutes before
 * the end everyone is called to spawn; in the last minute everyone online in the season worlds is pulled there,
 * invulnerable, and the screen goes dark: SIGNAL LOST. At the end the existing museum mode takes over (Museum.java) and
 * the signal comes back: SIGNAL RESTORED, the archive is open. Effects only: no block is ever touched.
 * <p>
 * The end = season.start + length-days (plugin.clock()). Ops can preview it on themselves: /smppolish finale preview.
 */
final class Finale implements org.bukkit.event.Listener {
    private final SmpPolish plugin;
    /** On a player while the blackout holds them (invulnerable + blind): cleared on rejoin if they logged off meanwhile. */
    private final org.bukkit.NamespacedKey heldKey;
    private final File file;
    private final Random rnd = new Random();
    private final BossBar bar = BossBar.bossBar(Component.empty(), 1f, BossBar.Color.GREEN, BossBar.Overlay.NOTCHED_20);
    private final Set<UUID> barShown = new HashSet<>();
    /** One-time steps done (fading, gather, blackout, restored), saved: a restart never repeats them. */
    private final Set<String> done = new HashSet<>();
    /** Ops previewing the finale on themselves: their own end time. */
    private final Map<UUID, Long> preview = new HashMap<>();
    /** A preview's own bar: the shared one would show the op's percent to everyone in a real final phase (EVENTS-14). */
    private final Map<UUID, BossBar> previewBars = new HashMap<>();
    private final Map<UUID, Long> invulnerableUntil = new HashMap<>();
    private Long testEnd;
    private double testRate = 1;                    // test hook: glitch rate multiplier (tests can't wait for luck)
    private volatile double signal = 1.0;
    private long lastLine;
    private final Map<String, Integer> counts = new LinkedHashMap<>();

    Finale(SmpPolish plugin) {
        this.plugin = plugin;
        this.heldKey = new org.bukkit.NamespacedKey(plugin, "finale-held");
        this.file = new File(plugin.getDataFolder(), "finale.yml");
        load();
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 40, 20);
        plugin.testHooks().state("finale", a -> state());
        // `state finale-end <seconds from now>`: a test season end (never in production: hooks need SMP_POLISH_TEST=1)
        plugin.testHooks().state("finale-end", a -> {
            testEnd = plugin.clock().millis() + (long) (Double.parseDouble(a.trim()) * 1000);
            done.clear();
            counts.clear();
            return state();
        });
        // `state finale-preview <player> <minutes>`: what /smppolish finale preview does for that op
        plugin.testHooks().state("finale-preview", a -> {
            String[] v = a.trim().split("\\s+");
            Player p = Bukkit.getPlayerExact(v[0]);
            if (p != null) preview(p, Double.parseDouble(v[1]));
            return state();
        });
        plugin.testHooks().state("finale-rate", a -> { testRate = Double.parseDouble(a.trim()); return state(); });
        plugin.testHooks().reset("finale", () -> {
            testEnd = null;
            testRate = 1;
            done.clear();
            counts.clear();
            preview.clear();
            for (UUID id : Set.copyOf(barShown)) hideBar(id);
            for (UUID id : Set.copyOf(previewBars.keySet())) hideBar(id);
            for (UUID id : invulnerableUntil.keySet()) { Player p = Bukkit.getPlayer(id); if (p != null) release(p); }
            invulnerableUntil.clear();
            signal = 1.0;
            save();
        });
    }

    private boolean on() {
        return plugin.settings().on("finale.enabled") && !plugin.settings().qolWorlds().isEmpty();
    }

    /** Season end (ms), or null when no season is set. */
    Long end() {
        if (testEnd != null) return testEnd;
        Season s = plugin.settings().season();
        return s == null || s.start() == null ? null : s.start().plusMillis(s.lengthDays() * FinaleCurve.DAY).toEpochMilli();
    }

    /** The signal strength for the voice positions post (1 = clear). */
    double signal() {
        return signal;
    }

    /**
     * Previewing ops' own signal, by name, for the voice positions post: the gateway sends it to their voice client only,
     * so the op sees and hears the screen veil and the crackle that the friends will get (review EVENTS-14).
     */
    Map<String, Double> previewSignals() {
        Map<String, Double> m = new LinkedHashMap<>();
        long now = plugin.clock().millis();
        for (Map.Entry<UUID, Long> e : Map.copyOf(preview).entrySet()) {
            Player p = Bukkit.getPlayer(e.getKey());
            if (p != null && e.getValue() > now) m.put(p.getName(), Math.round(FinaleCurve.signal(e.getValue() - now) * 1000) / 1000.0);
        }
        return m;
    }

    // ------------------------------------------------------------------ every second
    private void tick() {
        if (!on()) return;
        long now = plugin.clock().millis();
        Long end = end();
        double s = end == null ? 1.0 : FinaleCurve.signal(end - now);
        signal = s;
        Phase ph = end == null ? Phase.CALM : FinaleCurve.phase(end - now);
        if (end != null) steps(ph, end - now);
        for (Player p : Bukkit.getOnlinePlayers()) {
            Long own = preview.get(p.getUniqueId());
            // a preview ends like the real thing: SIGNAL RESTORED (only after its blackout), then 30 s later it's gone
            if (own != null && now >= own && done.contains("preview-blackout:" + p.getUniqueId())
                    && done.add("preview-restored:" + p.getUniqueId())) {
                restored(p);
                plugin.testHooks().log("SMPFINALE", Map.of("event", "preview-restored", "player", p.getName()));
            }
            if (own != null && now - own > 30_000) { preview.remove(p.getUniqueId()); hideBar(p.getUniqueId()); continue; }
            long toEnd = own != null ? own - now : end == null ? Long.MAX_VALUE : end - now;
            if (!plugin.settings().qol(p.getWorld()) && own == null) { hideBar(p.getUniqueId()); continue; }
            perPlayer(p, toEnd, own != null);
        }
        invulnerableUntil.entrySet().removeIf(e -> {
            if (now < e.getValue()) return false;
            Player p = Bukkit.getPlayer(e.getKey());
            if (p != null) release(p);          // offline: the marker clears it on their next join (onJoin)
            return true;
        });
    }

    /** Server-wide one-time moments. */
    private void steps(Phase ph, long toEnd) {
        if (ph.ordinal() >= Phase.FADING.ordinal() && ph != Phase.OVER && once("fading")) {
            plugin.relay().announce(text("finale-discord-fading"));
            for (Player p : season()) plugin.messenger().send(p, "finale-fading", Messenger.Channel.CHAT);
        }
        if ((ph == Phase.GATHER || ph == Phase.BLACKOUT) && once("gather")) {
            for (Player p : season()) { gather(p); done.add("gather:" + p.getUniqueId()); }
        }
        if (ph == Phase.BLACKOUT && once("blackout")) {
            for (Player p : season()) { blackout(p, toEnd); done.add("blackout:" + p.getUniqueId()); }
        }
        if (ph == Phase.OVER && done.contains("blackout") && once("restored")) {
            for (Player p : Bukkit.getOnlinePlayers()) restored(p);
        }
    }

    private List<Player> season() {
        return Bukkit.getOnlinePlayers().stream().filter(p -> plugin.settings().qol(p.getWorld())).map(p -> (Player) p).toList();
    }

    private boolean once(String step) {
        if (!done.add(step)) return false;
        count(step);
        save();
        plugin.testHooks().log("SMPFINALE", Map.of("event", step));
        return true;
    }

    /** Per player each second: the bar, glitches, transmission lines; previews run the same on one player. */
    private void perPlayer(Player p, long toEnd, boolean previewing) {
        Phase ph = FinaleCurve.phase(toEnd);
        double s = FinaleCurve.signal(toEnd);
        if (ph == Phase.FINAL || ph == Phase.GATHER || ph == Phase.BLACKOUT) {
            BossBar b = bar;
            if (previewing) {
                b = previewBars.get(p.getUniqueId());
                if (b == null) {
                    b = BossBar.bossBar(Component.empty(), 1f, BossBar.Color.GREEN, BossBar.Overlay.NOTCHED_20);
                    previewBars.put(p.getUniqueId(), b);
                    p.showBossBar(b);
                }
            }
            b.name(plugin.messenger().render("finale-bar", Messenger.Channel.ACTIONBAR,
                    Placeholder.unparsed("n", Integer.toString(FinaleCurve.percent(s)))));
            b.progress((float) Math.max(0, Math.min(1, s)));
            b.color(s < 0.3 ? BossBar.Color.RED : s < 0.5 ? BossBar.Color.YELLOW : BossBar.Color.GREEN);
            if (!previewing && barShown.add(p.getUniqueId())) p.showBossBar(bar);
        } else {
            hideBar(p.getUniqueId());
        }
        if (ph == Phase.CALM || ph == Phase.OVER) return;
        if (rnd.nextDouble() < FinaleCurve.eventRate(s) * testRate) glitch(p, s);
        if (ph == Phase.FINAL && plugin.clock().millis() - lastLine > 180_000 && !previewing) {
            lastLine = plugin.clock().millis();
            List<String> lines = plugin.settings().merged().getStringList("finale.lines");
            if (!lines.isEmpty()) {
                String line = lines.get(rnd.nextInt(lines.size()));
                for (Player o : season()) plugin.messenger().send(o, "finale-line", Messenger.Channel.ACTIONBAR, Placeholder.unparsed("line", line));
            }
        }
        if (previewing) {                                              // a preview walks through the one-time moments too
            if ((ph == Phase.GATHER || ph == Phase.BLACKOUT) && done.add("preview-gather:" + p.getUniqueId())) gather(p);
            if (ph == Phase.BLACKOUT && done.add("preview-blackout:" + p.getUniqueId())) blackout(p, toEnd);
        } else {
            // someone who joins (or comes back from the limbo) after the call or the pull gets them too (review EVENTS-7)
            if ((ph == Phase.GATHER || ph == Phase.BLACKOUT) && done.contains("gather") && done.add("gather:" + p.getUniqueId())) gather(p);
            if (ph == Phase.BLACKOUT && done.contains("blackout") && done.add("blackout:" + p.getUniqueId())) blackout(p, toEnd);
        }
    }

    /** A dark flicker or a static burst, effect-only. */
    private void glitch(Player p, double s) {
        if (rnd.nextBoolean()) {
            p.addPotionEffect(new PotionEffect(PotionEffectType.DARKNESS, 20 + rnd.nextInt(30), 0, false, false, false));
            count("flicker");
        } else {
            Location at = p.getEyeLocation();
            p.spawnParticle(Particle.ELECTRIC_SPARK, at, 25, 1.2, 0.8, 1.2, 0.05);
            p.playSound(at, Sound.BLOCK_BEACON_DEACTIVATE, 0.35f, 0.6f + rnd.nextFloat() * 0.6f);
            count("static");
        }
    }

    private void gather(Player p) {
        World over = overworld();                  // the overworld's spawn, wherever they are (review EVENTS-6)
        Location s = spawn(over != null ? over : p.getWorld());
        p.showTitle(Title.title(render("finale-gather-title"), render("finale-gather-subtitle"),
                Title.Times.times(Duration.ofMillis(400), Duration.ofSeconds(5), Duration.ofSeconds(1))));
        plugin.messenger().send(p, "finale-gather", Messenger.Channel.CHAT,
                Placeholder.unparsed("x", Integer.toString(s.getBlockX())), Placeholder.unparsed("z", Integer.toString(s.getBlockZ())));
    }

    /** The last minute: everyone to spawn, untouchable, the lights go out. */
    private void blackout(Player p, long toEnd) {
        World over = overworld();
        if (over != null) {
            if (p.isInsideVehicle()) p.leaveVehicle();
            p.teleport(spawn(over));
        }
        p.setInvulnerable(true);
        p.getPersistentDataContainer().set(heldKey, org.bukkit.persistence.PersistentDataType.BYTE, (byte) 1);
        invulnerableUntil.put(p.getUniqueId(), plugin.clock().millis() + 90_000L);
        int ticks = (int) Math.max(40, toEnd / 50 + 60);
        p.addPotionEffect(new PotionEffect(PotionEffectType.DARKNESS, ticks, 0, false, false, false));
        p.addPotionEffect(new PotionEffect(PotionEffectType.BLINDNESS, ticks, 0, false, false, false));
        p.showTitle(Title.title(render("finale-lost-title"), render("finale-lost-subtitle"),
                Title.Times.times(Duration.ofMillis(200), Duration.ofSeconds(8), Duration.ofSeconds(2))));
        plugin.testHooks().log("SMPFINALE", Map.of("event", "pulled", "player", p.getName()));
    }

    private void release(Player p) {
        p.setInvulnerable(false);
        p.getPersistentDataContainer().remove(heldKey);
    }

    /** Logged off while held (or during an op's preview): the flag and the blindness are saved with them; let go now. */
    @org.bukkit.event.EventHandler
    void onJoin(org.bukkit.event.player.PlayerJoinEvent e) {
        Player p = e.getPlayer();
        if (!p.getPersistentDataContainer().has(heldKey)) return;
        Long until = invulnerableUntil.get(p.getUniqueId());
        if (until != null && plugin.clock().millis() < until) return;   // still inside the 90 s: the tick lets go
        invulnerableUntil.remove(p.getUniqueId());
        release(p);
        p.removePotionEffect(PotionEffectType.DARKNESS);
        p.removePotionEffect(PotionEffectType.BLINDNESS);
        plugin.testHooks().log("SMPFINALE", Map.of("event", "released", "player", p.getName()));
    }

    private void restored(Player p) {
        p.removePotionEffect(PotionEffectType.DARKNESS);
        p.removePotionEffect(PotionEffectType.BLINDNESS);
        hideBar(p.getUniqueId());
        p.showTitle(Title.title(render("finale-restored-title"), render("finale-restored-subtitle"),
                Title.Times.times(Duration.ofMillis(600), Duration.ofSeconds(6), Duration.ofSeconds(2))));
        p.playSound(p.getLocation(), Sound.BLOCK_BEACON_ACTIVATE, 1f, 1f);
    }

    private World overworld() {
        for (World w : Bukkit.getWorlds()) if (w.getEnvironment() == World.Environment.NORMAL && plugin.settings().qol(w)) return w;
        return null;
    }

    /** A safe standing spot at world spawn (highest block + 1). */
    private Location spawn(World w) {
        Location s = w.getSpawnLocation();
        Block top = w.getHighestBlockAt(s.getBlockX(), s.getBlockZ());
        return new Location(w, s.getBlockX() + 0.5, top.getY() + 1, s.getBlockZ() + 0.5, s.getYaw(), 0);
    }

    private void hideBar(UUID id) {
        Player p = Bukkit.getPlayer(id);
        BossBar own = previewBars.remove(id);
        if (own != null && p != null) p.hideBossBar(own);
        if (barShown.remove(id) && p != null) p.hideBossBar(bar);
    }

    private Component render(String key) {
        Component c = plugin.messenger().render(key, Messenger.Channel.ACTIONBAR);
        return c == null ? Component.empty() : c;
    }

    private String text(String key) {
        return net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(render(key));
    }

    private void count(String what) {
        counts.merge(what, 1, Integer::sum);
    }

    // ------------------------------------------------------------------ admin (/smppolish finale)
    String status() {
        Long end = end();
        if (end == null) return "no season set: the finale is off";
        long to = end - plugin.clock().millis();
        return "season ends " + java.time.Instant.ofEpochMilli(end).atZone(plugin.settings().zone()) + " (" + FinaleCurve.phase(to)
                + ", signal " + FinaleCurve.percent(FinaleCurve.signal(to)) + " %)" + (on() ? "" : " [finale.enabled: false]");
    }

    /** Ops only: live the finale on yourself, as if the season ended in {@code minutes} (nobody else sees anything). */
    void preview(Player p, double minutes) {
        hideBar(p.getUniqueId());                    // the shared bar during a real final phase: theirs takes over
        preview.put(p.getUniqueId(), plugin.clock().millis() + (long) (minutes * 60_000));
        done.removeIf(k -> k.startsWith("preview-") && k.endsWith(":" + p.getUniqueId()));
    }

    private Map<String, Object> state() {
        Map<String, Object> m = new LinkedHashMap<>();
        Long end = end();
        long now = plugin.clock().millis();
        m.put("phase", end == null ? "CALM" : FinaleCurve.phase(end - now).name());
        m.put("signal", Math.round(signal * 1000) / 1000.0);
        m.put("bar", barShown.size());
        m.put("previewBars", previewBars.size());
        m.put("previewSignals", previewSignals());
        m.put("done", List.copyOf(done));
        m.put("counts", Map.copyOf(counts));
        Map<String, Boolean> inv = new LinkedHashMap<>();
        for (Player p : Bukkit.getOnlinePlayers()) inv.put(p.getName(), p.isInvulnerable());
        m.put("invulnerable", inv);
        return m;
    }

    // ------------------------------------------------------------------ persistence
    private boolean broken;

    private void load() {
        SafeYaml.Loaded l = SafeYaml.load(file, plugin.getLogger());
        if (l.broken()) {            // never overwrite it: the one-time steps it holds would run again (review TEST-7)
            broken = true;
            plugin.relay().admin("finale: " + l.note());
            return;
        }
        done.addAll(l.yaml().getStringList("done"));
    }

    /** What is kept: the season's one-time steps (preview keys, "name:..." are per session and never saved). */
    static YamlConfiguration toYaml(final Set<String> done) {
        YamlConfiguration y = new YamlConfiguration();
        y.set("done", done.stream().filter(k -> !k.contains(":")).sorted().toList());
        return y;
    }

    private void save() {
        if (broken) return;
        YamlConfiguration y = toYaml(done);
        try {
            SafeYaml.save(y, file);
        } catch (IOException e) {
            plugin.getLogger().log(Level.SEVERE, "could not save " + file, e);
        }
    }
}
