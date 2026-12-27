package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.BaseBook.Base;
import fun.cuzzilla.smp.polish.core.BaseRaid;
import io.papermc.paper.event.player.PlayerArmSwingEvent;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockDamageAbortEvent;
import org.bukkit.event.block.BlockDamageEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.util.RayTraceResult;

/**
 * Raids (docs/FRIENDS-BASES-PLAN.md § 5): strangers breaking a base block. How far it is and when it counts are
 * core/BaseRaid's rules; this looks four times a second who is hitting which block, and shows it: a bar and cracks for
 * everyone near, one line to the owner and their friends, one Discord DM to the owner. Progress lives in memory only: a
 * restart starts a raid over.
 */
final class BaseRaids implements Listener {
    private static final int EVERY = 5;                       // ticks
    /** A held-down mine button swings every tick; this long without a swing is no hitting (lag included). */
    private static final long SWING_MS = 1500;

    /** A player who started on a base block: whose, and their last swing at it. */
    private static final class Hit {
        final UUID owner;
        long swung;
        Hit(UUID owner, long at) { this.owner = owner; this.swung = at; }
    }

    private static final class Raid {
        final BaseRaid clock;
        final BossBar bar = BossBar.bossBar(Component.empty(), 0, BossBar.Color.RED, BossBar.Overlay.NOTCHED_20);
        final Set<Player> shown = new HashSet<>();
        final int crackId;
        Base base;
        Raid(BaseRaid.Config c, Base b, int id) { clock = new BaseRaid(c); base = b; crackId = id; }
    }

    private final SmpPolish plugin;
    private final Bases bases;
    private final Map<UUID, Hit> hits = new HashMap<>();
    private final Map<UUID, Raid> raids = new HashMap<>();
    private final Map<UUID, Long> alarmed = new HashMap<>(), dmed = new HashMap<>();
    private int nextCrack = -7_300_000;                       // (entity ids are positive: never anybody's own cracks)

    BaseRaids(SmpPolish plugin, Bases bases) {
        this.plugin = plugin;
        this.bases = bases;
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, EVERY, EVERY);
    }

    boolean running(UUID owner) {
        Raid r = raids.get(owner);
        return r != null && r.clock.running();
    }

    // ------------------------------------------------------------------ who is hitting
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onDamage(BlockDamageEvent e) {
        Bases.Found f = bases.blockOf(e.getBlock());
        if (f == null) return;
        Player p = e.getPlayer();
        if (!bases.on(p.getWorld())) return;
        if (bases.ours(p.getUniqueId(), f.owner())) { bases.bar(p, "base-use-menu"); return; }
        if (p.getGameMode() != GameMode.SURVIVAL) return;
        hits.put(p.getUniqueId(), new Hit(f.owner(), bases.now()));
    }

    @EventHandler
    void onStop(BlockDamageAbortEvent e) { hits.remove(e.getPlayer().getUniqueId()); }

    @EventHandler
    void onSwing(PlayerArmSwingEvent e) {
        Hit h = hits.get(e.getPlayer().getUniqueId());
        if (h != null) h.swung = bases.now();
    }

    @EventHandler
    void onQuit(PlayerQuitEvent e) {
        hits.remove(e.getPlayer().getUniqueId());
        raids.values().forEach(r -> r.shown.remove(e.getPlayer()));
    }

    /** Still at it: there, in reach, looking at the block, swinging. */
    private boolean hitting(UUID who, Hit h, long now) {
        Player p = Bukkit.getPlayer(who);
        Base b = bases.baseOf(h.owner);
        if (p == null || b == null || p.isDead() || p.getGameMode() != GameMode.SURVIVAL || now - h.swung > SWING_MS
                || bases.ours(who, h.owner) || !p.getWorld().getName().equals(b.world()) || !bases.on(p.getWorld())) return false;
        RayTraceResult t = p.rayTraceBlocks(bases.cfg("raid.reach", 6));
        Block at = t == null ? null : t.getHitBlock();
        return at != null && at.getX() == b.x() && at.getY() == b.y() && at.getZ() == b.z();
    }

    /** Somebody who could come and defend it: the owner or a friend, on this server and not AFK. */
    private boolean defended(UUID owner) {
        for (Player p : Bukkit.getOnlinePlayers())
            if (bases.ours(p.getUniqueId(), owner) && (plugin.afk() == null || !plugin.afk().isAfk(p))) return true;
        return false;
    }

    // ------------------------------------------------------------------ the clock
    private void tick() {
        if (hits.isEmpty() && raids.isEmpty()) return;
        long now = bases.now();
        Map<UUID, Set<Player>> at = new LinkedHashMap<>();
        for (var e : Map.copyOf(hits).entrySet()) {
            // (aiming past the block for a moment keeps the button's hit: the client says when it lets go)
            if (now - e.getValue().swung > SWING_MS || Bukkit.getPlayer(e.getKey()) == null) { hits.remove(e.getKey()); continue; }
            if (hitting(e.getKey(), e.getValue(), now)) at.computeIfAbsent(e.getValue().owner, k -> new HashSet<>()).add(Bukkit.getPlayer(e.getKey()));
        }
        for (UUID owner : at.keySet())
            raids.computeIfAbsent(owner, k -> new Raid(config(), bases.baseOf(k), nextCrack--));
        for (UUID owner : List.copyOf(raids.keySet())) {
            Raid r = raids.get(owner);
            Base b = bases.baseOf(owner);
            if (b == null || !b.key().equals(r.base.key())) { end(owner); continue; }     // taken down, or gone some other way
            Set<Player> who = at.getOrDefault(owner, Set.of());
            switch (r.clock.step(now, !who.isEmpty(), defended(owner))) {
                case STARTED -> {
                    alarm(owner, b, now);
                    who.forEach(p -> plugin.hints().offerChat(p, "base-raid", "hint-base-raid", Bases.ph("minutes", bases.cfg("raid.minutes", 8))));
                }
                case UNDEFENDED -> { if (now / 1000 % 3 == 0) who.forEach(p -> bases.bar(p, "base-raid-nobody")); }
                case FALLEN -> {
                    if (bases.fall(owner)) { fallen(owner, b, r); continue; }              // (else: the next look tries again)
                }
                default -> { }
            }
            if (!r.clock.running()) end(owner);
            else show(owner, r, b, who, now);
        }
    }

    private BaseRaid.Config config() {
        return new BaseRaid.Config((long) (plugin.settings().merged().getDouble("bases.raid.minutes", 8) * 60_000), bases.cfg("raid.keep-seconds", 30) * 1000L,
                (long) (plugin.settings().merged().getDouble("bases.raid.grace-minutes", 10) * 60_000), plugin.settings().merged().getDouble("bases.raid.fall", 0.5));
    }

    /** The first hit. The line at most every 2 minutes, the DM at most every dm-minutes: somebody tapping it is no siren. */
    private void alarm(UUID owner, Base b, long now) {
        bases.log("alarm", null, Map.of("owner", bases.book().get(owner).name()));
        Long last = alarmed.get(owner);
        if (last == null || now - last >= 120_000) {
            alarmed.put(owner, now);
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (!bases.ours(p.getUniqueId(), owner)) continue;
                boolean mine = p.getUniqueId().equals(owner);
                bases.chat(p, mine ? "base-alarm" : "base-alarm-friend", Bases.ph("name", bases.book().get(owner).name()),
                        Bases.ph("x", b.x()), Bases.ph("y", b.y()), Bases.ph("z", b.z()));
                p.playSound(p.getLocation(), Sound.BLOCK_BELL_USE, SoundCategory.PLAYERS, 0.8f, 0.7f);
            }
            if (Bukkit.getPlayer(owner) == null) bases.book().change(owner, r -> r.news().contains("base-news-raid") ? r : r.tell("base-news-raid"));
        }
        Long dm = dmed.get(owner);
        if (dm == null || now - dm >= bases.cfg("raid.dm-minutes", 10) * 60_000L) {
            dmed.put(owner, now);
            plugin.relay().baseRaid(bases.book().get(owner).name());
            bases.log("dm", null, Map.of("owner", bases.book().get(owner).name()));
        }
    }

    private void fallen(UUID owner, Base b, Raid r) {
        World w = Bukkit.getWorld(b.world());
        Location at = new Location(w, b.x() + 0.5, b.y() + 0.5, b.z() + 0.5);
        Set<Player> hear = new HashSet<>(r.shown);
        for (Player p : Bukkit.getOnlinePlayers()) if (bases.ours(p.getUniqueId(), owner)) hear.add(p);
        for (Player p : hear) {
            String key = p.getUniqueId().equals(owner) ? "base-fell" : bases.ours(p.getUniqueId(), owner) ? "base-fell-friend" : "base-fell-raider";
            bases.chat(p, key, Bases.ph("name", bases.book().get(owner).name()), Bases.ph("time", Friends.hours(bases.cfg("lock-minutes", 60) * 60_000L)));
        }
        if (w != null) {
            w.playSound(at, Sound.BLOCK_BEACON_DEACTIVATE, SoundCategory.BLOCKS, 1.5f, 0.6f);
            w.spawnParticle(Particle.BLOCK, at, 60, 0.4, 0.4, 0.4, Bases.BLOCK.createBlockData());
        }
        bases.log("fallen", null, Map.of("owner", bases.book().get(owner).name()));
        end(owner);
    }

    // ------------------------------------------------------------------ what everyone near sees
    private void show(UUID owner, Raid r, Base b, Set<Player> who, long now) {
        World w = Bukkit.getWorld(b.world());
        if (w == null) return;
        float part = (float) r.clock.progress();
        long left = (r.clock.left() + 999) / 1000;
        String key = !who.isEmpty() ? "base-raid-bar" : r.clock.falling(now) ? "base-raid-bar-falling" : "base-raid-bar-waiting";
        Component text = plugin.messenger().render(key, Messenger.Channel.ACTIONBAR, Bases.ph("percent", (int) (part * 100)),
                Bases.ph("left", left / 60 + ":" + String.format("%02d", left % 60)));
        if (text != null) r.bar.name(text);
        r.bar.progress(part);
        Location at = new Location(w, b.x() + 0.5, b.y() + 0.5, b.z() + 0.5);
        double see = bases.cfg("raid.see", 48);
        Set<Player> near = new HashSet<>(w.getNearbyPlayers(at, see));
        for (Player p : Set.copyOf(r.shown)) if (!near.contains(p)) hide(r, p);
        for (Player p : near) {
            if (r.shown.add(p)) p.showBossBar(r.bar);
            // (each player's client forgets cracks nobody renews)
            p.sendBlockDamage(at, Math.max(0.05f, part), r.crackId);
        }
        if (!who.isEmpty() && now / 250 % 4 == 0) w.playSound(at, Sound.BLOCK_DEEPSLATE_HIT, SoundCategory.BLOCKS, 0.7f, 0.6f);
    }

    private void hide(Raid r, Player p) {
        r.shown.remove(p);
        p.hideBossBar(r.bar);
        World w = Bukkit.getWorld(r.base.world());
        if (w != null && p.getWorld().equals(w)) p.sendBlockDamage(new Location(w, r.base.x(), r.base.y(), r.base.z()), 0, r.crackId);
    }

    private void end(UUID owner) {
        Raid r = raids.remove(owner);
        if (r != null) for (Player p : Set.copyOf(r.shown)) hide(r, p);
    }

    Map<String, Object> state(UUID owner) {
        Raid r = raids.get(owner);
        return r == null ? Map.of() : Map.of("progress", r.clock.progress(), "falling", r.clock.falling(bases.now()),
                "seen", r.shown.stream().map(Player::getName).sorted().toList());
    }

    void reset() {
        shutdown();
        hits.clear();
        alarmed.clear();
        dmed.clear();
    }

    void shutdown() { List.copyOf(raids.keySet()).forEach(this::end); }
}
