package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.BaseBook;
import fun.cuzzilla.smp.polish.core.BaseBook.Base;
import fun.cuzzilla.smp.polish.core.BaseBook.Kind;
import fun.cuzzilla.smp.polish.core.BaseBook.Owed;
import fun.cuzzilla.smp.polish.core.BaseRaid;
import fun.cuzzilla.smp.polish.core.BaseRules.Area;
import fun.cuzzilla.smp.polish.core.BaseShield;
import fun.cuzzilla.smp.polish.core.ShopItems.Stack;
import fun.cuzzilla.smp.polish.core.Siege;
import io.papermc.paper.event.player.PlayerArmSwingEvent;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.TileState;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.type.Bed;
import org.bukkit.block.data.type.Piston;
import org.bukkit.block.data.type.Stairs;
import org.bukkit.block.data.type.TrapDoor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockDamageAbortEvent;
import org.bukkit.event.block.BlockDamageEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.util.RayTraceResult;

/**
 * Raids (docs/BASE-PROTECTION.md § 2): a breach charge opens a base for whoever wants in. They dig (slower, nothing drops), build
 * a little, squeeze past what can't be dug, and win by breaking the base block; the owner's side wins by keeping them off
 * until the time is up, and then every block comes back ({@link BaseWalls}). The clocks are core/Siege's and core/BaseRaid's; this
 * looks four times a second who does what and tells both sides what to do now and how long it takes.
 * <p>
 * A raid lives in memory: a restart ends it, with everything back and the charge returned. What must survive (the charge,
 * who has to wait, what was dug) is on disk before it happens.
 */
final class BaseRaids implements Listener {
    private static final int EVERY = 5;                       // ticks
    /** A held-down mine button swings every tick; this long without a swing is no hitting (lag included). */
    private static final long SWING_MS = 1500;
    private static final NamespacedKey DIG = new NamespacedKey("smp", "raid-dig");
    /** On a raider's own data: whose base they are in, until they are out of it again. */
    private static final NamespacedKey RAIDS = new NamespacedKey("smp", "raids");
    private static final String[] ARROWS = {"↑", "↗", "→", "↘", "↓", "↙", "←", "↖"};

    /** What holding the button does: break the base block, break the alarm, break a turret, squeeze past a block, get out of a base one is locked in. */
    private enum What { BLOCK, ALARM, TURRET, PAST, OUT }

    private static final class Hold {
        final UUID owner;
        final What what;
        final Block block;
        final BlockFace face;
        final long since;
        long swung;
        Hold(UUID owner, What what, Block block, BlockFace face, long now) {
            this.owner = owner; this.what = what; this.block = block; this.face = face; this.since = now; this.swung = now;
        }
    }

    private record Dig(Block block, double normal) { }

    private static final class Raid {
        final Siege siege;
        final Siege.Config cfg;
        final BaseRaid clock;
        final BossBar in = BossBar.bossBar(Component.empty(), 1, BossBar.Color.RED, BossBar.Overlay.PROGRESS);
        final BossBar out = BossBar.bossBar(Component.empty(), 1, BossBar.Color.RED, BossBar.Overlay.PROGRESS);
        final Map<Player, BossBar> shown = new HashMap<>();
        /** On a phone the buttons lie over the bar: the same words go above the hotbar. */
        final Set<Player> phones = new HashSet<>();
        final Set<Player> cracks = new HashSet<>();
        final Set<UUID> raiders = new HashSet<>();
        /** Who died in it: they come back somewhere else. */
        final Set<UUID> dead = new HashSet<>();
        /** The owner's side: when each may put up the next block. */
        final Map<UUID, Long> wall = new HashMap<>();
        /** What the owner's side put up during the raid: it always takes its full time. */
        final Set<Block> put = new HashSet<>();
        /** The block each raider is at, and how long it would take them outside a raid (ms). */
        final Map<UUID, Dig> digs = new HashMap<>();
        final List<Location> spots = new ArrayList<>();
        final UUID starter;
        final String charge;
        final int crackId;
        final Base base;
        Block digging;
        Raid(Siege.Config s, BaseRaid.Config c, Base b, UUID starter, String charge, int id, long now) {
            siege = new Siege(s, now); cfg = s; clock = new BaseRaid(c); base = b; this.starter = starter; this.charge = charge; crackId = id;
        }
    }

    private final SmpPolish plugin;
    private final Bases bases;
    private final BaseWalls walls;
    private final Map<UUID, Hold> holds = new HashMap<>();
    private final Map<UUID, Raid> raids = new HashMap<>();
    private final Map<UUID, Long> dmed = new HashMap<>(), sure = new HashMap<>();
    /** When somebody was last really there (not AFK): an AFK switch at the sight of a raider doesn't close the base. */
    private final Map<UUID, Long> awake = new HashMap<>();
    private final Set<UUID> slowed = new HashSet<>();
    private int nextCrack = -7_300_000;                       // (entity ids are positive: never anybody's own cracks)

    BaseRaids(SmpPolish plugin, Bases bases, BaseWalls walls) {
        this.plugin = plugin;
        this.bases = bases;
        this.walls = walls;
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, EVERY, EVERY);
        Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            for (Player p : Bukkit.getOnlinePlayers()) if (!afk(p)) awake.put(p.getUniqueId(), bases.now());
        }, 20, 20);
    }

    private boolean afk(Player p) { return plugin.afk() != null && plugin.afk().isAfk(p); }

    boolean running(UUID owner) { return raids.containsKey(owner); }

    /** Did this player dig, build, hit or start it in the raid that runs on this base? */
    boolean raider(UUID owner, UUID who) {
        Raid r = raids.get(owner);
        return r != null && r.raiders.contains(who);
    }

    /** Squeezing past a block, or on the way out of a base they are locked in: they stand still for it. */
    boolean leaving(Player p) {
        Hold h = holds.get(p.getUniqueId());
        return h != null && (h.what == What.PAST || h.what == What.OUT) && bases.now() - h.swung <= SWING_MS;
    }

    /** A raider did something to this base (shot at a turret): the raid goes on, and they are one of them. */
    void act(Player p, UUID owner) {
        Raid r = raids.get(owner);
        if (r == null) return;
        r.siege.act(bases.now());
        raider(r, owner, p);
    }

    private double num(String k, double def) { return plugin.settings().merged().getDouble("bases." + k, def); }
    private long minutes(String k, double def) { return (long) (num(k, def) * 60_000); }

    private Siege.Config siege() {
        return new Siege.Config(num("raid.dig-slower", 2), (long) (num("raid.dig-max-seconds", 4) * 1000), num("raid.wall-times", 2.5),
                (long) (num("raid.past-seconds", 3) * 1000), minutes("raid.idle-minutes", 5), minutes("raid.total-minutes", 30),
                (long) (num("raid.dig-warm-seconds", 90) * 1000), (long) (num("raid.dig-fast-seconds", 1) * 1000));
    }

    private BaseRaid.Config block() {
        // (once it runs it goes on whoever logs off or goes AFK: the raid's own time ends it)
        return new BaseRaid.Config(minutes("raid.minutes", 8), bases.cfg("raid.keep-seconds", 30) * 1000L, Long.MAX_VALUE / 4, num("raid.fall", 0.5));
    }

    /** May this player go at this base's walls and block right now: a raid is on and they don't have to wait. */
    boolean mayRaid(Player p, UUID owner) {
        return raids.containsKey(owner) && p.getGameMode() == GameMode.SURVIVAL && !p.isDead()
                && !bases.ours(p.getUniqueId(), owner)
                && bases.book().get(owner).shield().raided().getOrDefault(p.getUniqueId(), 0L) <= bases.now();
    }

    /** Somebody who could come and defend it: the owner or a friend, on this server and there within the last minutes. */
    private boolean home(UUID owner) {
        long now = bases.now(), ago = minutes("raid.afk-minutes", 5);
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (!bases.ours(p.getUniqueId(), owner)) continue;
            Long t = awake.get(p.getUniqueId());
            if (!afk(p) || t != null && now - t < ago) return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ the charge
    /** Somebody right-clicked a block with a breach charge. */
    void charge(Player p, Block at) {
        UUID me = p.getUniqueId();
        Bases.Found f = bases.at(at);
        long now = bases.now();
        if (f == null) { bases.bar(p, bases.on(p.getWorld()) ? "base-charge-where" : "base-world"); return; }
        UUID owner = f.owner();
        BaseShield s = bases.book().get(owner).shield(), mine = bases.book().get(me).shield();
        long again = s.raided().getOrDefault(me, 0L) - now, time = 0;
        String no = null;
        if (bases.ours(me, owner)) no = me.equals(owner) ? "base-charge-own" : "base-charge-friend";
        else if (again > 0) { no = "base-charge-again"; time = again; }
        else if (raids.containsKey(owner)) no = "base-charge-on";
        else switch (s.raid(me, now)) {
            case JAMMED -> { no = "base-charge-jammed"; time = s.jamUntil() - now; }
            case RESTING -> { no = "base-charge-resting"; time = s.restUntil() - now; }
            default -> { if (!home(owner)) no = "base-charge-nobody"; }
        }
        if (no == null && walls.restoring(owner)) no = "base-busy";
        if (no == null && mine.jamUntil() > now) {                       // (their own jammer ends: asked first)
            Long t = sure.get(me);
            if (t == null || now - t > 10_000 || now - t < 400) {
                if (t == null || now - t > 10_000) sure.put(me, now);
                bases.bar(p, "base-charge-sure");
                return;
            }
        }
        if (no == null && bases.busy(p)) no = "base-busy";
        if (no != null) {
            bases.bar(p, no, Bases.ph("time", Bases.time(time)));
            bases.log("charge-refused", p, Map.of("why", no));
            return;
        }
        sure.remove(me);
        start(p, owner, f.base(), now);
    }

    private void start(Player p, UUID owner, Base b, long now) {
        boolean free = p.getGameMode() == GameMode.CREATIVE;
        Stack[] slots = bases.slots(p);
        Stack[] after = free ? slots : BaseBook.without(slots, ShopFiles.stack(p.getInventory().getItemInMainHand().asOne()), 1, p.getInventory().getHeldItemSlot());
        if (after == null || !walls.open(owner, b)) { bases.bar(p, "base-failed"); return; }
        String id = UUID.randomUUID().toString();
        // (owed to its owner while the raid runs, so a crash gives it back; settled together with the raid's end)
        if (bases.commit(p, after, r -> {
            BaseBook.Rec n = r.withName(p.getName()).withShield(r.shield().unjammed(now, bases.jammer().breakMs()));
            return free ? n : n.plus(new Owed(id, Kind.CHARGE, 0, owner.toString(), false));
        }, "charge") != BaseBook.Result.OK) {
            walls.restore(owner);                                        // (nothing was dug: this only closes the list)
            bases.bar(p, "base-failed");
            return;
        }
        bases.crash("charged");
        Raid r = new Raid(siege(), block(), b, p.getUniqueId(), free ? null : id, nextCrack--, now);
        raids.put(owner, r);
        raider(r, owner, p);
        World w = p.getWorld();
        bases.spots().around(w, b.x(), b.z(), bases.cfg("raid.back-min", 400), bases.cfg("raid.back-max", 500), bases.cfg("raid.back-spots", 6), r.spots);
        Location at = p.getLocation();
        w.playSound(at, Sound.ENTITY_WITHER_SPAWN, SoundCategory.HOSTILE, 0.5f, 1.6f);
        w.spawnParticle(Particle.EXPLOSION, at, 3, 1, 1, 1);
        bases.log("raid", p, Map.of("owner", bases.book().get(owner).name()));
        alarm(owner, b, now);
    }

    /** From now on they count as one of the raiders. */
    private void raider(Raid r, UUID owner, Player p) {
        if (!r.raiders.add(p.getUniqueId())) return;
        p.getPersistentDataContainer().set(RAIDS, PersistentDataType.STRING, owner.toString());
        plugin.hints().offerChat(p, "base-raid", "hint-base-raid", Bases.ph("minutes", bases.cfg("raid.minutes", 8)));
        if (r.siege.fast()) fast(p, "base-dig-fast");
    }

    private void fast(Player p, String key) { bases.chat(p, key, Bases.ph("seconds", plain(num("raid.dig-fast-seconds", 1)))); }

    private static String plain(double d) { return d == Math.rint(d) ? String.valueOf((long) d) : String.valueOf(d); }

    /** A raider got through something in this time. Walls that were there before the raid wear them out only so long: then both sides hear it. */
    private void dug(Raid r, UUID owner, double ms) {
        if (!r.siege.dug(ms)) return;
        for (UUID u : r.raiders) {
            Player p = Bukkit.getPlayer(u);
            if (p != null) fast(p, "base-dig-fast");
        }
        for (Player p : Bukkit.getOnlinePlayers()) if (bases.ours(p.getUniqueId(), owner)) fast(p, "base-dig-fast-ours");
        bases.log("dig-fast", null, Map.of("owner", bases.book().get(owner).name()));
    }

    /** The line and the bell for the owner's side, the DM at most every dm-minutes. */
    private void alarm(UUID owner, Base b, long now) {
        String name = bases.book().get(owner).name();
        bases.log("alarm", null, Map.of("owner", name));
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (!bases.ours(p.getUniqueId(), owner)) continue;
            bases.chat(p, p.getUniqueId().equals(owner) ? "base-alarm" : "base-alarm-friend", Bases.ph("name", name),
                    Bases.ph("x", b.x()), Bases.ph("y", b.y()), Bases.ph("z", b.z()));
            plugin.hints().offerChat(p, "base-defend", "hint-base-defend");
            p.playSound(p.getLocation(), Sound.BLOCK_BELL_USE, SoundCategory.PLAYERS, 0.8f, 0.7f);
        }
        Long dm = dmed.get(owner);
        if (dm == null || now - dm >= minutes("raid.dm-minutes", 10)) {
            dmed.put(owner, now);
            plugin.relay().baseRaid(name);
            bases.log("dm", null, Map.of("owner", name));
        }
    }

    // ------------------------------------------------------------------ digging
    /** Not dug, only squeezed past: whatever holds things, and blocks that belong to a feature. (A TV is dug: it goes back to its builder.) */
    boolean diggable(Block b) {
        Material m = b.getType();
        if (m.getHardness() < 0 || b.isLiquid() || m.isAir() || m == Material.PISTON_HEAD || m == Material.MOVING_PISTON) return false;
        BlockData d = b.getBlockData();
        return !(d instanceof Piston p && p.isExtended()) && !(d instanceof Bed) && !(b.getState(false) instanceof TileState) && (!plugin.guarded(b) || plugin.tvs().at(b) != null);
    }

    /** The other half of a door or a tall plant. */
    static Block half(Block b) {
        BlockData d = b.getBlockData();
        if (!(d instanceof Bisected h) || d instanceof Stairs || d instanceof TrapDoor) return null;
        Block o = b.getRelative(0, h.getHalf() == Bisected.Half.TOP ? -1 : 1, 0);
        return o.getType() == b.getType() ? o : null;
    }

    /** A raider got through this block: gone, nothing dropped, written down first. */
    void dig(Player p, UUID owner, Block b) {
        Raid r = raids.get(owner);
        if (r == null || !diggable(b)) return;
        Block o = half(b);
        BlockData was = b.getBlockData();
        Tvs.Found tv = plugin.tvs().at(b);
        if (tv != null) {                                                // (not on the walls' list: it doesn't come back here, its builder has it)
            if (!plugin.tvs().giveBack(p, tv)) return;
        } else if (!walls.was(owner, b, was) || o != null && !walls.was(owner, o, o.getBlockData())) { bases.bar(p, "base-raid-full"); return; }
        if (o != null) o.setType(Material.AIR, false);
        if (tv == null) b.setType(Material.AIR, false);
        bases.crash("dug");
        for (Player n : b.getWorld().getNearbyPlayers(b.getLocation(), 32)) if (n != p) {
            Location at = b.getLocation().add(0.5, 0.5, 0.5);
            n.playSound(at, was.getSoundGroup().getBreakSound(), SoundCategory.BLOCKS, 1, 0.8f);
            n.spawnParticle(Particle.BLOCK, at, 30, 0.25, 0.25, 0.25, was);
        }
        if (was.getMaterial().getHardness() > 0 && p.getInventory().getItemInMainHand().getType().getMaxDurability() > 0) p.damageItemStack(EquipmentSlot.HAND, 1);
        r.digging = b;
        r.siege.act(bases.now());
        raider(r, owner, p);
        Dig at = r.digs.remove(p.getUniqueId());
        boolean theirs = r.put.remove(b);
        if (o != null && r.put.remove(o)) theirs = true;
        if (!theirs && at != null && at.block.equals(b)) dug(r, owner, Siege.ms(r.cfg, at.normal, r.siege.fast()));
        // the client starts on the next block a quarter second later, with the speed it knows then: that block's
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (raids.get(owner) != r || !p.isOnline() || !mayRaid(p, owner)) return;
            Block next = p.getTargetBlockExact(6);
            Bases.Found f = next == null ? null : bases.at(p, next);
            if (f != null && f.owner().equals(owner) && !bases.isBase(next) && diggable(next)) pace(p, r, next);
        });
        bases.log("dug", p, Map.of("x", b.getX(), "y", b.getY(), "z", b.getZ(), "type", was.getMaterial().name()));
    }

    /** This block goes at the raid's speed for this player from now on. */
    private void pace(Player p, Raid r, Block b) {
        normal(p);
        float speed = b.getBreakSpeed(p);
        if (speed <= 0) return;
        double ms = Math.max(50, 50 / speed);
        r.digs.put(p.getUniqueId(), new Dig(b, ms));
        speed(p, Siege.speed(r.cfg, ms, r.siege.fast() && !r.put.contains(b)));
    }

    /** What a raider may put down: plain blocks to get up and across, and light. Nothing that falls, holds things or does things. */
    boolean mayBuild(Material m) {
        if (m == Material.LADDER || m == Material.TORCH || m == Material.WALL_TORCH) return true;
        return m.isOccluding() && m.isSolid() && !m.hasGravity() && !m.isInteractable() && m.getHardness() >= 0 && m != Material.TNT && m != Material.REDSTONE_BLOCK
                && m != Material.TARGET && m != Material.OBSERVER && !(m.createBlockData().createBlockState() instanceof TileState);
    }

    /** A raider built here ({@code was}: what it replaced). False: it couldn't be written down, so it can't stay. */
    boolean built(Player p, UUID owner, Block b, BlockData was) {
        Raid r = raids.get(owner);
        if (r == null || !walls.was(owner, b, was)) return false;
        raider(r, owner, p);
        r.put.remove(b);
        return true;
    }

    /** The owner's side and their next block during a raid: how long until they may put it up (0 = now). */
    long wallWait(Player p, UUID owner) {
        Raid r = raids.get(owner);
        return r == null ? 0 : Math.max(0, r.wall.getOrDefault(p.getUniqueId(), 0L) - bases.now());
    }

    /** ... and they put this one up. */
    void walled(Player p, UUID owner, Block b) {
        Raid r = raids.get(owner);
        if (r == null) return;
        r.put.add(b);
        Block o = half(b);
        if (o != null) r.put.add(o);
        if (b.isPassable()) return;
        r.wall.put(p.getUniqueId(), bases.now() + Siege.wallMs(r.cfg, b.getType().getHardness(), !diggable(b)));
    }

    // ------------------------------------------------------------------ holding the button
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onDamage(BlockDamageEvent e) {
        Player p = e.getPlayer();
        Block b = e.getBlock();
        UUID me = p.getUniqueId();
        Bases.Found f = bases.at(p, b);
        Hold h = holds.get(me);
        if (h != null && !h.block.equals(b)) { holds.remove(me); h = null; }
        if (f == null || p.getGameMode() != GameMode.SURVIVAL) { normal(p); return; }
        boolean block = bases.isBase(b);
        if (bases.ours(me, f.owner())) { normal(p); if (block) bases.bar(p, "base-use-menu"); return; }
        long now = bases.now();
        Raid r = mayRaid(p, f.owner()) ? raids.get(f.owner()) : null;
        if (r != null && block) {
            normal(p);
            hold(h, me, new Hold(f.owner(), What.BLOCK, b, e.getBlockFace(), now), now);
            raider(r, f.owner(), p);
        } else if (r != null && bases.alarm().ringing(f.owner(), b)) {
            normal(p);
            hold(h, me, new Hold(f.owner(), What.ALARM, b, e.getBlockFace(), now), now);
            raider(r, f.owner(), p);
        } else if (r != null && bases.turrets().target(f.owner(), b)) {
            normal(p);
            hold(h, me, new Hold(f.owner(), What.TURRET, b, e.getBlockFace(), now), now);
            raider(r, f.owner(), p);
        } else if (r != null && diggable(b)) {
            pace(p, r, b);
        } else if (plugin.ownThing(p, b)) {                              // (also in a raid: it can only be from before the base)
            normal(p);
        } else if (r == null && bases.raidedAt(p, b) != null) {          // (a TV across two bases, a raid on one: it stays, but it is no wall)
            speed(p, 0);
            hold(h, me, new Hold(bases.raidedAt(p, b), What.PAST, b, e.getBlockFace(), now), now);
        } else if (r != null) {
            speed(p, 0);
            hold(h, me, new Hold(f.owner(), What.PAST, b, e.getBlockFace(), now), now);
            plugin.hints().offerChat(p, "base-past", "hint-base-past");
        } else if (BaseGuard.own(p, b)) {
            normal(p);
        } else {
            speed(p, 0);                                                 // (no cracks: nothing gives here)
            if (block) bases.bar(p, "base-theirs"); else bases.guard().tell(p, f);
            if (bases.at(p.getLocation().getBlock()) == f) hold(h, me, new Hold(f.owner(), What.OUT, b, e.getBlockFace(), now), now);
        }
    }

    /** Going on with the same thing counts on; anything new starts anew. */
    private void hold(Hold was, UUID who, Hold is, long now) {
        if (was != null && was.what == is.what && now - was.swung <= SWING_MS) was.swung = now;
        else holds.put(who, is);
    }

    private void normal(Player p) {
        if (!slowed.remove(p.getUniqueId())) return;
        AttributeInstance a = p.getAttribute(Attribute.BLOCK_BREAK_SPEED);
        if (a != null) a.removeModifier(DIG);
    }

    private void speed(Player p, double times) {
        AttributeInstance a = p.getAttribute(Attribute.BLOCK_BREAK_SPEED);
        if (a == null) return;
        a.removeModifier(DIG);
        a.addTransientModifier(new AttributeModifier(DIG, times - 1, AttributeModifier.Operation.MULTIPLY_SCALAR_1));
        slowed.add(p.getUniqueId());
    }

    @EventHandler
    void onStop(BlockDamageAbortEvent e) { holds.remove(e.getPlayer().getUniqueId()); }

    @EventHandler
    void onSwing(PlayerArmSwingEvent e) {
        Hold h = holds.get(e.getPlayer().getUniqueId());
        if (h != null) h.swung = bases.now();
    }

    @EventHandler
    void onQuit(PlayerQuitEvent e) {
        Player p = e.getPlayer();
        holds.remove(p.getUniqueId());
        normal(p);
        raids.values().forEach(r -> { r.shown.remove(p); r.phones.remove(p); r.cracks.remove(p); });
    }

    /** Still at it: there, in reach, looking at the block, swinging. */
    private boolean holding(Player p, Hold h, long now) {
        if (p.isDead() || p.getGameMode() != GameMode.SURVIVAL || now - h.swung > SWING_MS || bases.ours(p.getUniqueId(), h.owner)
                || !p.getWorld().equals(h.block.getWorld())) return false;
        RayTraceResult t = p.rayTraceBlocks(bases.cfg("raid.reach", 6));
        return t != null && h.block.equals(t.getHitBlock());
    }

    /** Behind this block, in the direction they push: where they could stand, and which blocks are in between. */
    private record Past(Location to, List<Block> through) { }

    /** Through the side they hit; if that leads nowhere (the top of a chest), the way they look. */
    private Past past(Player p, Hold h) {
        Past t = past(p, h, h.face.getOppositeFace());
        return t != null ? t : past(p, h, p.getFacing());
    }

    private Past past(Player p, Hold h, BlockFace d) {
        List<Block> through = new ArrayList<>(List.of(h.block));
        for (int i = 1; i <= bases.cfg("raid.past-blocks", 16); i++) {
            Block b = h.block.getRelative(d, i);
            if (bases.closed(p, b)) return null;                         // (not through the base next door, and not into it)
            for (Block feet : new Block[]{b, b.getRelative(0, -1, 0)})
                if (feet.getY() > feet.getWorld().getMinHeight() && feet.isPassable() && feet.getRelative(0, 1, 0).isPassable() && feet.getType() != Material.LAVA) {
                    Location to = feet.getLocation().add(0.5, 0, 0.5);
                    to.setYaw(p.getLocation().getYaw());
                    to.setPitch(p.getLocation().getPitch());
                    return new Past(to, through);
                }
            through.add(b);
        }
        return null;
    }

    private void squeeze(Player p, Hold h, long now) {
        Raid r = raids.get(h.owner);
        Past to = r == null ? null : past(p, h);
        if (r == null) { holds.remove(p.getUniqueId()); return; }
        if (to == null) { bases.bar(p, "base-past-no"); return; }
        long all = 0, old = 0;
        for (Block b : to.through) {
            boolean put = r.put.contains(b);
            long ms = Siege.pastMs(r.cfg, r.siege.fast() && !put);
            all += ms;
            if (!put) old += ms;
        }
        long left = h.since + all - now;
        r.siege.act(now);
        raider(r, h.owner, p);
        if (left > 0) { bases.bar(p, "base-past", Bases.ph("seconds", (left + 999) / 1000)); return; }
        holds.remove(p.getUniqueId());
        normal(p);
        if (p.isInsideVehicle()) p.leaveVehicle();
        p.teleport(to.to);
        p.getWorld().playSound(to.to, Sound.ENTITY_ENDERMAN_TELEPORT, SoundCategory.PLAYERS, 0.4f, 0.7f);
        dug(r, h.owner, old);
        bases.log("past", p, Map.of("blocks", to.through.size()));
    }

    /** The alarm: held for its seconds, it is broken for the rest of the raid. More raiders aren't faster. */
    private void smash(Player p, Hold h, long now) {
        Raid r = raids.get(h.owner);
        if (r == null || !mayRaid(p, h.owner) || !bases.alarm().ringing(h.owner, h.block)) { holds.remove(p.getUniqueId()); return; }
        r.siege.act(now);
        long left = h.since + bases.cfg("alarm.break-seconds", 10) * 1000L - now;
        if (left > 0) {
            bases.bar(p, "alarm-breaking", Bases.ph("seconds", (left + 999) / 1000));
            if (now / 250 % 2 == 0) p.getWorld().playSound(h.block.getLocation(), Sound.BLOCK_BELL_USE, SoundCategory.BLOCKS, 1, 1.8f);
            return;
        }
        holds.remove(p.getUniqueId());
        bases.alarm().smash(h.owner, p);
    }

    /** A visitor who holds on long enough gets out of a base they can't leave; only ever out, and not out of a fight. */
    private void out(Player p, Hold h, long now) {
        if (now - h.since < 3000) return;
        long left = Math.max(plugin.vault().tagLeft(p), h.since + bases.cfg("way-out-seconds", 10) * 1000L - now);
        if (left > 0) { bases.bar(p, "base-out", Bases.ph("seconds", (left + 999) / 1000)); return; }
        holds.remove(p.getUniqueId());
        putOut(p, h.owner, "base-out-done");
    }

    private void putOut(Player p, UUID owner, String key) {
        normal(p);
        Bases.Found f = bases.at(p.getLocation().getBlock());
        if (f == null || !f.owner().equals(owner) || bases.ours(p.getUniqueId(), owner)) return;
        bases.spots().outside(p, bases.area(f.base()), () -> {
            if (key != null) bases.bar(p, key);
            bases.log("put-out", p, Map.of());
        });
    }

    // ------------------------------------------------------------------ the clock
    private void tick() {
        if (holds.isEmpty() && raids.isEmpty()) return;
        long now = bases.now();
        Map<UUID, Set<Player>> at = new HashMap<>();
        for (var e : Map.copyOf(holds).entrySet()) {
            Player p = Bukkit.getPlayer(e.getKey());
            Hold h = e.getValue();
            // (aiming past the block for a moment keeps the button's hold: the client says when it lets go)
            if (p == null || now - h.swung > SWING_MS) { holds.remove(e.getKey()); continue; }
            if (!holding(p, h, now)) continue;
            switch (h.what) {
                case BLOCK -> { if (mayRaid(p, h.owner)) at.computeIfAbsent(h.owner, k -> new HashSet<>()).add(p); }
                case ALARM -> smash(p, h, now);
                case TURRET -> { if (bases.turrets().target(h.owner, h.block)) bases.turrets().hurt(p, h.block, bases.turrets().byHand(), "hands"); else holds.remove(p.getUniqueId()); }
                case PAST -> squeeze(p, h, now);
                case OUT -> out(p, h, now);
            }
        }
        for (UUID owner : List.copyOf(raids.keySet())) {
            Raid r = raids.get(owner);
            Base b = bases.baseOf(owner);
            if (b == null || !b.key().equals(r.base.key())) { gone(owner, r); continue; }
            Set<Player> who = at.getOrDefault(owner, Set.of());
            if (!who.isEmpty()) r.siege.act(now);
            if (r.clock.step(now, !who.isEmpty(), true) == BaseRaid.Step.FALLEN && bases.fall(owner, r.starter, r.charge)) { fallen(owner, r); continue; }
            Siege.End end = r.siege.over(now);
            if (end == Siege.End.NONE || !held(owner, r, end, now)) show(owner, r, who, now);
        }
    }

    /** It failed: written down first (who has to wait, the charge is used up), then everybody out and everything back. */
    private boolean held(UUID owner, Raid r, Siege.End end, long now) {
        if (bases.busy(null)) return false;                              // (a backup copies the files: ended a moment later)
        long again = now + (long) (num("raid.again-hours", 24) * 3_600_000), rest = now + minutes("raid.rest-minutes", 30);
        boolean away = Bukkit.getPlayer(owner) == null;
        long t0 = System.nanoTime();
        if (!bases.settle(owner, x -> {
            BaseBook.Rec n = x.withShield(x.shield().held(r.raiders, again, rest, now));
            return away ? n.tell("base-news-held") : n;
        }, r.starter, r.charge)) return false;
        bases.crash("held");
        long t1 = System.nanoTime();
        boolean time = end == Siege.End.TIME;
        String name = bases.book().get(owner).name();
        for (UUID u : r.raiders) {
            Player p = Bukkit.getPlayer(u);
            if (p != null) bases.chat(p, time ? "base-over-time" : "base-over-idle", Bases.ph("minutes", (time ? r.cfg.totalMs() : r.cfg.idleMs()) / 60_000),
                    Bases.ph("time", Bases.time(again - now)));
        }
        for (Player p : Bukkit.getOnlinePlayers()) if (bases.ours(p.getUniqueId(), owner)) {
            bases.chat(p, p.getUniqueId().equals(owner) ? "base-held" : "base-held-friend", Bases.ph("name", name));
            p.playSound(p.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, SoundCategory.PLAYERS, 0.6f, 1.2f);
        }
        close(owner, r);
        walls.restore(owner);
        bases.log("held", null, Map.of("owner", name, "why", end.name(), "file-us", (t1 - t0) / 1000, "rest-us", (System.nanoTime() - t1) / 1000));
        return true;
    }

    /** Its base isn't there any more (a test's reset; nobody can take it down during a raid): the charge goes back. */
    private void gone(UUID owner, Raid r) {
        if (r.charge != null) bases.book().change(r.starter, x -> x.withOwed(x.owed().stream().map(o -> o.id().equals(r.charge) ? o.confirmed() : o).toList()));
        close(owner, r);
        walls.discard(owner);
    }

    private void fallen(UUID owner, Raid r) {
        Base b = r.base;
        String name = bases.book().get(owner).name();
        for (Player p : Bukkit.getOnlinePlayers()) {
            UUID u = p.getUniqueId();
            if (u.equals(owner)) {
                bases.chat(p, "base-fell");
                bases.chat(p, "base-fell-safe");
                bases.chat(p, "base-fell-next", bases.fellValues());
            } else if (bases.ours(u, owner)) bases.chat(p, "base-fell-friend", Bases.ph("name", name));
            else if (r.raiders.contains(u) || r.shown.containsKey(p) || r.phones.contains(p)) bases.chat(p, "base-fell-raider");
        }
        World w = Bukkit.getWorld(b.world());
        if (w != null) {
            Location at = new Location(w, b.x() + 0.5, b.y() + 0.5, b.z() + 0.5);
            w.playSound(at, Sound.BLOCK_BEACON_DEACTIVATE, SoundCategory.BLOCKS, 1.5f, 0.6f);
            w.spawnParticle(Particle.BLOCK, at, 60, 0.4, 0.4, 0.4, Bases.BLOCK.createBlockData());
        }
        bases.log("fallen", null, Map.of("owner", name));
        close(owner, r);
        walls.discard(owner);
    }

    /** The bars go, and every raider who is still in there is put outside (whoever is offline at their next login). */
    private void close(UUID owner, Raid r) {
        raids.remove(owner);
        bases.alarm().mend(owner);
        bases.turrets().mend(owner);
        for (Player p : Set.copyOf(r.shown.keySet())) p.hideBossBar(r.shown.remove(p));
        for (Player p : Set.copyOf(r.cracks)) uncrack(r, p);
        for (UUID u : r.raiders) {
            Player p = Bukkit.getPlayer(u);
            if (p != null) leave(p);
        }
    }

    /** They raided: out of that base now, unless it isn't one any more or the raid still runs. */
    private void leave(Player p) {
        String s = p.getPersistentDataContainer().get(RAIDS, PersistentDataType.STRING);
        if (s == null) return;
        UUID owner = UUID.fromString(s);
        if (raids.containsKey(owner)) return;
        p.getPersistentDataContainer().remove(RAIDS);
        if (p.isDead()) return;                                          // (they come back somewhere else anyway)
        putOut(p, owner, null);
    }

    @EventHandler
    void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        Bukkit.getScheduler().runTaskLater(plugin, () -> { if (p.isOnline()) leave(p); }, 20);
    }

    // ------------------------------------------------------------------ dying in one
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onDeath(PlayerDeathEvent e) {
        if (raids.isEmpty()) return;
        Bases.Found f = bases.at(e.getEntity().getLocation().getBlock());
        Raid r = f == null ? null : raids.get(f.owner());
        if (r != null) r.dead.add(e.getEntity().getUniqueId());
    }

    @EventHandler(priority = EventPriority.HIGH)
    void onRespawn(PlayerRespawnEvent e) {
        if (raids.isEmpty()) return;
        Player p = e.getPlayer();
        UUID me = p.getUniqueId();
        for (var x : raids.entrySet()) {
            Raid r = x.getValue();
            boolean ours = bases.ours(me, x.getKey()), died = r.dead.remove(me);
            if (!ours && (!r.raiders.contains(me) || !plugin.settings().merged().getBoolean("bases.raid.back-raiders", true))) continue;
            Location to = e.getRespawnLocation();
            World w = Bukkit.getWorld(r.base.world());
            boolean near = to.getWorld().equals(w) && Math.hypot(to.getX() - r.base.x(), to.getZ() - r.base.z()) < bases.cfg("raid.back-min", 400);
            // (a base in the Nether: whoever died in it wakes up in the overworld as always, unless that is near it too)
            if (!near && !(died && w != null && w.getEnvironment() == World.Environment.NORMAL)) continue;
            if (r.spots.isEmpty()) { bases.log("no-spot", p, Map.of()); continue; }
            Location spot = r.spots.get(ThreadLocalRandom.current().nextInt(r.spots.size())).clone();
            e.setRespawnLocation(spot);
            long far = Math.round(Math.hypot(spot.getX() - r.base.x(), spot.getZ() - r.base.z()));
            Bukkit.getScheduler().runTaskLater(plugin, () -> { if (p.isOnline()) bases.chat(p, ours ? "base-back-far" : "base-back-far-raider", Bases.ph("blocks", far)); }, 10);
            bases.log("respawn", p, Map.of("blocks", far));
            return;
        }
    }

    /** No warping next to a base that is being raided. */
    boolean noWarp(Location to) {
        for (Raid r : raids.values()) {
            Area a = bases.area(r.base);
            int far = a.r() + bases.cfg("raid.no-warp", 100);
            if (to.getWorld().getName().equals(a.world()) && Math.abs(to.getBlockX() - a.x()) <= far && Math.abs(to.getBlockZ() - a.z()) <= far) return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ what both sides see
    static String clock(long ms) {
        long s = (Math.max(0, ms) + 999) / 1000;
        return s / 60 + ":" + String.format("%02d", s % 60);
    }

    /** Where it is from here: how far, which way (from where they look), and how much higher or lower. */
    static String way(double x, double y, double z, float yaw, Base b) {
        double dx = b.x() + 0.5 - x, dz = b.z() + 0.5 - z;
        int i = (int) Math.floorMod(Math.round((Math.toDegrees(Math.atan2(-dx, dz)) - yaw) / 45), 8L);
        long up = Math.round(b.y() - y);
        return Math.round(Math.hypot(dx, dz)) + " blocks " + ARROWS[i] + (up > 3 ? " · " + up + " up" : up < -3 ? " · " + -up + " down" : "");
    }

    private void show(UUID owner, Raid r, Set<Player> who, long now) {
        Base b = r.base;
        World w = Bukkit.getWorld(b.world());
        if (w == null) return;
        float part = (float) r.clock.progress();
        Location at = new Location(w, b.x() + 0.5, b.y() + 0.5, b.z() + 0.5);
        double see = bases.cfg("raid.see", 48), wide = bases.cfg("raid.back-max", 500) + 100;
        boolean second = now / 250 % 4 == 0, near = false, hit = !who.isEmpty();
        Map<Player, BossBar> to = new HashMap<>();
        r.phones.clear();
        for (Player p : Bukkit.getOnlinePlayers()) {
            boolean raider = r.raiders.contains(p.getUniqueId());
            double far = p.getWorld().equals(w) ? p.getLocation().distance(at) : Double.MAX_VALUE;
            if (bases.ours(p.getUniqueId(), owner)) { if (p.getUniqueId().equals(owner) || far < wide) to.put(p, r.out); }
            else if (raider && far < wide || far < see) to.put(p, r.in);
            if (far < see && part > 0) {
                r.cracks.add(p);
                p.sendBlockDamage(at, Math.max(0.05f, part), r.crackId);   // (a client forgets cracks nobody renews)
            } else if (r.cracks.contains(p)) uncrack(r, p);
            near |= raider && far < 8;
            if (second && far < wide && to.containsKey(p)) plugin.quiet().fighting(p);     // (no cards and tips in the middle of it)
            // the bar is the same for all raiders; the way there is each one's own (never over a hint or what a hold says)
            String bell = second && raider && now / 1000 % 4 < 2 && !holds.containsKey(p.getUniqueId()) && !plugin.hints().holdsActionBar(p) ? bases.alarm().near(p, owner) : null;
            if (bell != null) bases.bar(p, "alarm-near", Bases.ph("way", bell));
            else if (second && !hit && raider && far > 6 && far < wide && !holds.containsKey(p.getUniqueId()) && !plugin.hints().holdsActionBar(p)) {
                Location l = p.getLocation();
                bases.bar(p, plugin.messenger().keyFor(p, "base-way"), Bases.ph("way", way(l.getX(), l.getY(), l.getZ(), l.getYaw(), b)), Bases.ph("end", clock(r.siege.left(now))));
            } else if (second && to.containsKey(p) && "touch".equals(plugin.inputs().mode(p)) && !plugin.hints().holdsActionBar(p)
                    && (!holds.containsKey(p.getUniqueId()) || holds.get(p.getUniqueId()).what == What.BLOCK)) p.sendActionBar(to.get(p).name());
            if (to.containsKey(p) && "touch".equals(plugin.inputs().mode(p))) { r.phones.add(p); to.remove(p); }
        }
        boolean atBlock = hit || near;
        Block d = r.digging == null ? w.getBlockAt(b.x(), b.y(), b.z()) : r.digging;
        TagResolver[] v = {Bases.ph("x", d.getX()), Bases.ph("y", d.getY()), Bases.ph("z", d.getZ()), Bases.ph("left", clock(r.clock.left())), Bases.ph("end", clock(r.siege.left(now)))};
        r.in.name(text(atBlock ? "base-bar-in-block" : "base-bar-in", v));
        r.out.name(text(atBlock ? "base-bar-out-block" : r.digging != null ? "base-bar-out-dig" : "base-bar-out", v));
        float full = atBlock ? 1 - part : Math.clamp(r.siege.left(now) / (float) r.cfg.totalMs(), 0f, 1f);
        r.in.progress(full);
        r.out.progress(full);
        for (Player p : Set.copyOf(r.shown.keySet())) if (r.shown.get(p) != to.get(p)) p.hideBossBar(r.shown.remove(p));
        to.forEach((p, bar) -> { if (r.shown.put(p, bar) == null) p.showBossBar(bar); });
        if (hit && second) w.playSound(at, Sound.BLOCK_DEEPSLATE_HIT, SoundCategory.BLOCKS, 0.7f, 0.6f);
    }

    private Component text(String key, TagResolver... v) {
        Component c = plugin.messenger().render(key, Messenger.Channel.ACTIONBAR, v);
        return c == null ? Component.empty() : c;
    }

    private void uncrack(Raid r, Player p) {
        r.cracks.remove(p);
        World w = Bukkit.getWorld(r.base.world());
        if (w != null && p.getWorld().equals(w)) p.sendBlockDamage(new Location(w, r.base.x(), r.base.y(), r.base.z()), 0, r.crackId);
    }

    Map<String, Object> state(UUID owner) {
        Raid r = raids.get(owner);
        if (r == null) return Map.of();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("progress", r.clock.progress());
        m.put("falling", r.clock.falling(bases.now()));
        m.put("seen", java.util.stream.Stream.concat(r.shown.keySet().stream(), r.phones.stream()).map(Player::getName).sorted().toList());
        m.put("raiders", r.raiders.stream().map(u -> String.valueOf(Bukkit.getOfflinePlayer(u).getName())).sorted().toList());
        m.put("phones", r.phones.stream().map(Player::getName).sorted().toList());
        m.put("dug", walls.dug(owner));
        m.put("fast", r.siege.fast());
        m.put("dug-ms", Math.round(r.siege.dug()));
        m.put("put", r.put.size());
        m.put("left", r.siege.left(bases.now()));
        m.put("spots", r.spots.size());
        m.put("in", plain(r.in));
        m.put("out", plain(r.out));
        return m;
    }

    private static String plain(BossBar b) { return net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(b.name()); }

    void reset() {
        for (UUID u : List.copyOf(raids.keySet())) {
            Raid r = raids.get(u);
            r.raiders.forEach(x -> { Player p = Bukkit.getPlayer(x); if (p != null) p.getPersistentDataContainer().remove(RAIDS); });
            gone(u, r);
        }
        holds.clear();
        dmed.clear();
        sure.clear();
        awake.clear();
    }

    /** The server stops: the lists and what is owed stay on disk as they are, like after a kill. */
    void shutdown() {
        for (Raid r : raids.values()) for (Player p : Set.copyOf(r.shown.keySet())) p.hideBossBar(r.shown.get(p));
        for (Player p : Bukkit.getOnlinePlayers()) normal(p);
        raids.clear();
    }
}
