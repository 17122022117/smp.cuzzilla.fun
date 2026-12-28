package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.Alarm;
import fun.cuzzilla.smp.polish.core.AlarmWatch;
import fun.cuzzilla.smp.polish.core.BaseBook;
import fun.cuzzilla.smp.polish.core.BaseBook.Base;
import fun.cuzzilla.smp.polish.core.ShopItems.Stack;
import com.destroystokyo.paper.event.server.ServerTickEndEvent;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockDamageEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

/**
 * The base alarm (docs/BASE-PROTECTION.md § 3b): one block anywhere in one's own base that says when somebody who isn't a friend is
 * on that land, most of all to an owner who is offline. When it goes off is core/AlarmWatch's; where it stands and how its
 * owner wants to hear of it is core/Alarm's, kept in bases.yml; the item moves through core/BaseBook like the base block.
 * <p>
 * While somebody of the owner's side is online it also shows them who it is about: an outline through walls ({@link PrivateGlow}) and a mark
 * on the maps ({@link FriendNet}), for the owner and their friends only.
 * <p>
 * The other side never learns of it: no word, no sound, no light, nothing at the block changes when it goes off (hidden
 * bases stay hidden). Only in a raid, when there is nothing left to hide: raiders are told that they are seen, the alarm rings, and
 * who finds it can break it for the rest of that raid. That is kept in memory like the raid itself: the block and its item never
 * leave the owner's record, so there is nothing to give back twice.
 */
final class BaseAlarm implements Listener, Bases.Events {
    private static final int EVERY = 10;                      // ticks

    private final SmpPolish plugin;
    private final Bases bases;
    private final AlarmWatch watch = new AlarmWatch();
    /** Who is on whose land right now, anybody's side. */
    private final Map<UUID, UUID> in = new HashMap<>();
    /** Where the last one to set it off was, as seen from the base block. */
    private final Map<UUID, String> where = new HashMap<>();
    private final Map<UUID, Long> placedAt = new HashMap<>(), testedAt = new HashMap<>(), told = new HashMap<>();
    /** Told in this session that their Discord messages are closed. */
    private final Set<UUID> toldClosed = new HashSet<>();
    /** Broken by raiders (Alarm.key), until the raid is over. */
    private final Map<UUID, String> broken = new HashMap<>();
    /** When an owner last heard that their alarm is walled in and shows nobody. */
    private final Map<UUID, Long> walledTold = new HashMap<>();
    /** Raiders who were told that they are seen, per base, in this raid. */
    private final Map<UUID, Set<UUID>> warned = new HashMap<>();

    /** Somebody sees somebody: {@code as} is who they are on the maps (no real id: the maps don't say who it is). */
    private static final class Sight {
        final UUID owner, as = UUID.randomUUID();
        Sight(UUID owner) { this.owner = owner; }
    }
    /** Viewer -> who they are shown. */
    private final Map<UUID, Map<UUID, Sight>> sights = new HashMap<>();
    private final PrivateGlow glow;
    /** Every open shop's place, per world; null = look again. */
    private Map<String, List<int[]>> shops;
    private long shopsAt;

    BaseAlarm(SmpPolish plugin, Bases bases) {
        this.plugin = plugin;
        this.bases = bases;
        glow = new PrivateGlow(plugin);
        bases.listen(this);
        plugin.howTo().add(HowTo.card("alarm", p -> bases.items().alarm()));
        plugin.shops().onChange(c -> {
            if (c.type() != ShopsApi.ChangeType.COMMITTED && c.type() != ShopsApi.ChangeType.ARRIVED) shops = null;
        });
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, EVERY, EVERY);
        hooks();
    }

    private long ms(String k, double seconds) { return (long) (plugin.settings().merged().getDouble("bases.alarm." + k, seconds) * 1000); }

    private AlarmWatch.Config config() {
        return new AlarmWatch.Config(ms("foot-seconds", 3), ms("ride-seconds", 15), ms("shop-seconds", 60), ms("away-minutes", 10) * 60,
                ms("gap-minutes", 2) * 60, bases.cfg("alarm.per-hour", 8));
    }

    private Alarm of(UUID owner) { return bases.book().get(owner).alarm(); }

    // ------------------------------------------------------------------ who is there
    @Override public void entered(Player p, UUID owner, Base b) {
        in.put(p.getUniqueId(), owner);
        // their own land and no alarm on it: that there is one, once, when the base has been up for a while
        if (p.getUniqueId().equals(owner) && bases.alarmsOn() && !of(owner).up() && bases.now() - b.since() >= bases.cfg("alarm.hint-after-minutes", 30) * 60_000L)
            plugin.hints().offer(p, "base-alarm");
    }

    @Override public void left(Player p, UUID owner, Base b) {
        in.remove(p.getUniqueId());
        watch.left(owner, p.getUniqueId(), bases.now());
    }

    @Override public void ended(UUID owner, Base b, boolean fell) { watch.hush(owner); }

    /** Somebody an alarm is about: playing, alive, and no friend. Whoever only watches (spectators, admins in creative) isn't there. */
    private boolean counts(Player p, UUID owner) {
        return (p.getGameMode() == GameMode.SURVIVAL || p.getGameMode() == GameMode.ADVENTURE) && !p.isDead() && !bases.ours(p.getUniqueId(), owner);
    }

    private void tick() {
        if (!bases.alarmsOn()) return;
        AlarmWatch.Config c = config();
        long now = bases.now();
        for (Player p : Bukkit.getOnlinePlayers()) {
            UUID owner = in.get(p.getUniqueId());
            if (owner == null || !of(owner).watches()) continue;
            Base b = bases.baseOf(owner);
            if (b == null || !counts(p, owner)) continue;
            if (bases.raids().raider(owner, p.getUniqueId())) { watch.raid(owner, p.getUniqueId(), now, c); continue; }
            Location at = p.getLocation();
            if (watch.seen(owner, p.getUniqueId(), now, atShop(b, at), hasShop(b), p.isInsideVehicle() || p.isGliding(), c)) {
                where.put(owner, where(b, at));
                bases.log("alarm-seen", p, Map.of("owner", bases.book().get(owner).name()));
            }
        }
        // (also when nobody is there any more: whoever came by in the meantime is still told)
        List<UUID> lands = new ArrayList<>();
        bases.book().all().forEach((u, r) -> { if (r.alarm().watches() && watch.waiting(u) > 0) lands.add(u); });
        for (UUID u : lands) {
            if (bases.raids().running(u)) { watch.hush(u); continue; }      // (raids have an alarm of their own)
            AlarmWatch.Alert a = watch.due(u, now, c);
            if (a != null) alert(u, a, now);
        }
        look();
        ring();
    }

    // ------------------------------------------------------------------ showing them
    /** One side somebody could stand at is open: a bell needs room, and raiders a way to it. */
    boolean open(Alarm a) {
        World w = Bukkit.getWorld(a.world());
        if (w == null || !w.isChunkLoaded(a.x() >> 4, a.z() >> 4)) return true;
        Block b = w.getBlockAt(a.x(), a.y(), a.z());
        return open(b);
    }

    static boolean open(Block b) {
        for (BlockFace f : new BlockFace[]{BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST, BlockFace.UP, BlockFace.DOWN}) {
            Block n = b.getRelative(f);
            if (!n.isPassable() || n.isLiquid()) continue;
            Block up = n.getRelative(0, 1, 0), down = n.getRelative(0, -1, 0);
            if (f != BlockFace.DOWN && up.isPassable() || f != BlockFace.UP && down.isPassable()) return true;
        }
        return false;
    }

    boolean broken(Alarm a) { return broken.containsValue(a.key()); }

    /** It shows people right now: up, on, whole, not walled in. */
    private boolean works(UUID owner) {
        Alarm a = of(owner);
        return bases.alarmsOn() && a.watches() && !broken.containsKey(owner) && open(a);
    }

    /** This block is that base's alarm, and it works: raiders can break it. */
    boolean ringing(UUID owner, Block b) {
        Alarm a = of(owner);
        return a.watches() && a.key().equals(Bases.key(b)) && works(owner);
    }

    /** May this viewer be shown this stranger, on this land? Asked again every tick for everybody who is shown. */
    private boolean sees(Player v, Player p, UUID owner) {
        Base b = bases.baseOf(owner);
        return b != null && bases.ours(v.getUniqueId(), owner) && v.getWorld().equals(p.getWorld()) && !v.isDead() && counts(p, owner) && v.canSee(p)
                && of(owner).watches() && !broken.containsKey(owner)
                && bases.area(b).contains(p.getWorld().getName(), p.getLocation().getBlockX(), p.getLocation().getBlockZ());
    }

    /** Who is shown to whom, twice a second. Nobody in anybody's base: nothing to do. */
    private void look() {
        Map<UUID, Boolean> works = new HashMap<>();
        for (Player p : Bukkit.getOnlinePlayers()) {
            UUID owner = in.get(p.getUniqueId());
            if (owner == null || !watch.shows(owner, p.getUniqueId()) || !works.computeIfAbsent(owner, this::works)) {
                hide(p.getUniqueId());
                if (owner != null && watch.shows(owner, p.getUniqueId())) walled(owner);
                continue;
            }
            boolean any = false;
            for (Player v : Bukkit.getOnlinePlayers()) {
                if (!sees(v, p, owner)) continue;                      // (whoever was shown and isn't any more: atTickEnd)
                any = true;
                Map<UUID, Sight> s = sights.computeIfAbsent(v.getUniqueId(), k -> new HashMap<>());
                Sight was = s.get(p.getUniqueId());
                if (was == null || !was.owner.equals(owner)) {
                    s.put(p.getUniqueId(), new Sight(owner));
                    bases.log("alarm-shows", p, Map.of("to", v.getName()));
                }
            }
            if (any && bases.raids().raider(owner, p.getUniqueId()) && warned.computeIfAbsent(owner, k -> new HashSet<>()).add(p.getUniqueId()))
                bases.chat(p, "alarm-seen", Bases.ph("seconds", bases.cfg("alarm.break-seconds", 10)));
        }
    }

    /** Somebody would be shown now if the alarm had room to ring: its owner learns why nobody glows. */
    private void walled(UUID owner) {
        Alarm a = of(owner);
        Player o = Bukkit.getPlayer(owner);
        long now = bases.now();
        if (o == null || !bases.alarmsOn() || !a.watches() || broken.containsKey(owner) || open(a) || now - walledTold.getOrDefault(owner, 0L) < 600_000) return;
        walledTold.put(owner, now);
        bases.chat(o, "alarm-walled-in");
    }

    /** Nobody is shown this player any more. */
    private void hide(UUID who) {
        for (var e : sights.entrySet()) if (e.getValue().containsKey(who)) end(e.getKey(), who);
        sights.values().removeIf(Map::isEmpty);
    }

    private void end(UUID viewer, UUID who) {
        Map<UUID, Sight> s = sights.get(viewer);
        if (s == null || s.remove(who) == null) return;
        Player v = Bukkit.getPlayer(viewer), p = Bukkit.getPlayer(who);
        if (v == null) return;
        if (p != null) glow.show(v, p, glow.flags(p), false);
        plugin.friendNet().heads(v);                                     // (the mark goes now, not with the next second)
    }

    /**
     * After the server's own packets of this tick: whoever may not be shown any more goes dark at once, the others glow. Every tick, not
     * only when the flags look different: a change made after the tracker ran (or made and undone within one tick) is sent to everybody
     * a tick later, and would put the glow out until somebody noticed. It is one tiny packet for each pair in sight.
     */
    @EventHandler
    void atTickEnd(ServerTickEndEvent e) {
        if (sights.isEmpty()) return;
        for (UUID viewer : List.copyOf(sights.keySet())) {
            Player v = Bukkit.getPlayer(viewer);
            if (v == null) { sights.remove(viewer); continue; }
            for (var x : List.copyOf(sights.get(viewer).entrySet())) {
                Player p = Bukkit.getPlayer(x.getKey());
                Sight s = x.getValue();
                if (p == null || !sees(v, p, s.owner)) { end(viewer, x.getKey()); continue; }
                if (p.getTrackedBy().contains(v)) glow.show(v, p, glow.flags(p), true);
            }
        }
        sights.values().removeIf(Map::isEmpty);
    }

    /** For the maps: made-up id -> where. */
    Map<UUID, Player> marks(Player viewer) {
        Map<UUID, Sight> s = sights.get(viewer.getUniqueId());
        if (s == null) return Map.of();
        Map<UUID, Player> m = new LinkedHashMap<>();
        s.forEach((u, x) -> {
            Player p = Bukkit.getPlayer(u);
            if (p != null && sees(viewer, p, x.owner)) m.put(x.as, p);
        });
        return m;
    }

    // ------------------------------------------------------------------ in a raid
    /** It rings while it works: heard through walls, with a note over it that shows where it stands. */
    private void ring() {
        if (Bukkit.getCurrentTick() / EVERY % 4 != 0) return;
        for (var e : bases.book().all().entrySet()) {
            if (!e.getValue().alarm().watches() || !bases.raids().running(e.getKey()) || !works(e.getKey())) continue;
            Alarm a = e.getValue().alarm();
            World w = Bukkit.getWorld(a.world());
            if (w == null || !w.isChunkLoaded(a.x() >> 4, a.z() >> 4)) continue;
            Location at = new Location(w, a.x() + 0.5, a.y() + 0.5, a.z() + 0.5);
            w.playSound(at, Sound.BLOCK_BELL_USE, SoundCategory.BLOCKS, bases.cfg("alarm.ring-blocks", 24) / 16f, 1.4f);
            w.spawnParticle(Particle.NOTE, at.add(0, 0.9, 0), 1);
        }
    }

    /** For a raider close to it: how far it is (never the direction: that is for their ears), or null. */
    String near(Player p, UUID owner) {
        if (!works(owner)) return null;
        Alarm a = of(owner);
        if (!p.getWorld().getName().equals(a.world())) return null;
        double d = p.getLocation().distance(new Location(p.getWorld(), a.x() + 0.5, a.y(), a.z() + 0.5));
        return d > bases.cfg("alarm.ring-blocks", 24) ? null : String.valueOf(Math.max(1, Math.round(d)));
    }

    /** A raider broke it: everybody is hidden again until the raid is over. */
    void smash(UUID owner, Player by) {
        Alarm a = of(owner);
        broken.put(owner, a.key());
        bases.stand(owner);
        World w = Bukkit.getWorld(a.world());
        Location at = new Location(w, a.x() + 0.5, a.y() + 0.5, a.z() + 0.5);
        w.playSound(at, Sound.BLOCK_ANVIL_LAND, SoundCategory.BLOCKS, 0.8f, 0.6f);
        w.spawnParticle(Particle.BLOCK, at, 40, 0.4, 0.4, 0.4, Bases.BLOCK.createBlockData());
        bases.log("alarm-broken", by, Map.of("owner", bases.book().get(owner).name()));
        for (Player p : Bukkit.getOnlinePlayers()) {
            UUID u = p.getUniqueId();
            if (u.equals(owner)) bases.chat(p, "alarm-broken");
            else if (bases.ours(u, owner)) bases.chat(p, "alarm-broken-friend", Bases.ph("name", bases.book().get(owner).name()));
            else if (bases.raids().raider(owner, u)) bases.chat(p, "alarm-broken-raider");
        }
    }

    /** The raid is over: it is whole again, with the walls. */
    void mend(UUID owner) {
        warned.remove(owner);
        if (broken.remove(owner) != null) bases.stand(owner);
    }

    boolean hasShop(Base b) { return !shopsOn(b).isEmpty(); }

    /** Close enough to an open shop on this land to be its customer. */
    boolean atShop(Base b, Location at) {
        int r = bases.cfg("alarm.shop-near", 12);
        for (int[] s : shopsOn(b)) if (Math.abs(s[0] - at.getBlockX()) <= r && Math.abs(s[2] - at.getBlockZ()) <= r && Math.abs(s[1] - at.getBlockY()) <= r) return true;
        return false;
    }

    /** The open shops on this land, whoever's they are: that is where strangers have business. */
    private List<int[]> shopsOn(Base b) {
        long now = System.currentTimeMillis();
        if (shops == null || now - shopsAt > 30_000) {
            Map<String, List<int[]>> m = new HashMap<>();
            for (ShopView v : plugin.shops().all())
                if (!v.lost() && !v.paused() && (v.kind() != ShopsApi.ShopKind.SHOWCASE || !v.listings().isEmpty()))
                    m.computeIfAbsent(v.world(), k -> new ArrayList<>()).add(new int[]{v.x(), v.y(), v.z()});
            shops = m;
            shopsAt = now;
        }
        var area = bases.area(b);
        return shops.getOrDefault(b.world(), List.of()).stream().filter(s -> area.contains(b.world(), s[0], s[2])).toList();
    }

    /** "34 blocks north-east of the base block": enough to go and look, and only from this one moment. */
    static String where(Base b, Location l) {
        double dx = l.getX() - b.x() - 0.5, dz = l.getZ() - b.z() - 0.5;
        int d = (int) Math.round(Math.hypot(dx, dz));
        if (d <= 5) return "right at the base block";
        String[] names = {"south", "south-west", "west", "north-west", "north", "north-east", "east", "south-east"};
        return d + " blocks " + names[Math.floorMod((int) Math.round(Math.toDegrees(Math.atan2(-dx, dz)) / 45), 8)] + " of the base block";
    }

    // ------------------------------------------------------------------ telling
    private boolean away(Player p) { return p == null || plugin.afk() != null && plugin.afk().isAfk(p); }

    private void alert(UUID owner, AlarmWatch.Alert a, long now) {
        String name = bases.book().get(owner).name(), at = where.getOrDefault(owner, "");
        Alarm alarm = of(owner);
        Player own = Bukkit.getPlayer(owner);
        bases.log("alarm-off", null, Map.of("owner", name, "people", a.people(), "dm", a.dm()));
        // who isn't a friend any more is no longer told, and not asked for again either
        List<UUID> gone = alarm.friends().stream().filter(f -> !bases.ours(f, owner)).toList();
        if (!gone.isEmpty()) bases.book().change(owner, r -> {
            Alarm x = r.alarm();
            for (UUID f : gone) x = x.withFriend(f, false);
            return r.withAlarm(x);
        });
        for (Player p : Bukkit.getOnlinePlayers()) {
            UUID u = p.getUniqueId();
            boolean mine = u.equals(owner);
            if (!mine && (!bases.ours(u, owner) || !alarm.friends().contains(u) && !owner.equals(in.get(u)))) continue;
            String key = (mine ? "alarm-line" : "alarm-line-friend") + (a.people() > 1 ? "-more" : "");
            bases.chat(p, key, Bases.ph("name", name), Bases.ph("where", at), Bases.ph("people", a.people()));
            p.playSound(p.getLocation(), Sound.BLOCK_NOTE_BLOCK_BELL, SoundCategory.PLAYERS, 0.5f, 0.8f);
            Bukkit.getScheduler().runTaskLater(plugin, () -> { if (p.isOnline()) p.playSound(p.getLocation(), Sound.BLOCK_NOTE_BLOCK_BELL, SoundCategory.PLAYERS, 0.5f, 0.6f); }, 5);
        }
        if (a.dm() && alarm.dm().sends(away(own))) {
            bases.log("alarm-dm", null, Map.of("to", name));
            plugin.relay().baseAlarm(name, null, a.people(), false, r -> landed(owner, r, a.people(), now));
        } else if (own == null) miss(owner, a.people(), now);
        if (a.dm()) for (UUID f : alarm.friends()) {
            Player p = Bukkit.getPlayer(f);
            String to = plugin.friends().name(f);
            if (gone.contains(f) || !away(p) || to == null || to.isBlank()) continue;      // (online and there: they have the line)
            plugin.relay().baseAlarm(to, name, a.people(), false, r -> { });
        }
    }

    /** What became of the owner's Discord message: when it isn't there, the game says it instead. */
    private void landed(UUID owner, DiscordRelay.Dm r, int people, long at) {
        bases.log("alarm-dm-" + r.name().toLowerCase(java.util.Locale.ROOT), null, Map.of("owner", bases.book().get(owner).name()));
        boolean closed = r == DiscordRelay.Dm.CLOSED;
        if (r != DiscordRelay.Dm.FAILED && of(owner).closed() != closed) bases.book().change(owner, x -> x.withAlarm(x.alarm().withClosed(closed)));
        if (r == DiscordRelay.Dm.SENT) { toldClosed.remove(owner); return; }
        Player p = Bukkit.getPlayer(owner);
        if (p == null) miss(owner, people, at);
        else if (closed && toldClosed.add(owner)) bases.chat(p, "alarm-dm-closed");
    }

    /** They hear of it when they are back. (A write that fails here costs a line in the chat, nothing else.) */
    private void miss(UUID owner, int people, long at) {
        if (of(owner).up()) bases.book().change(owner, r -> r.withAlarm(r.alarm().miss(people, at)));
    }

    @EventHandler
    void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        UUID u = p.getUniqueId();
        if (of(u).missed() == 0) return;
        Bukkit.getScheduler().runTaskLater(plugin, () -> {               // after what is new about the base itself
            Alarm a = of(u);
            if (!p.isOnline() || a.missed() == 0 || bases.book().held(u)) return;
            bases.chat(p, a.missed() == 1 ? "alarm-missed" : "alarm-missed-more", Bases.ph("people", a.missed()), Bases.ph("time", Bases.time(bases.now() - a.missedAt())));
            if (a.closed() && a.dm() != Alarm.Dm.OFF && toldClosed.add(u)) bases.chat(p, "alarm-dm-closed");
            bases.book().change(u, r -> r.withAlarm(r.alarm().heard()));    // (said first: a crash in between says it twice)
        }, 140);
    }

    @EventHandler
    void onQuit(PlayerQuitEvent e) {
        UUID u = e.getPlayer().getUniqueId();
        placedAt.remove(u);
        testedAt.remove(u);
        told.remove(u);
        sights.remove(u);
        hide(u);
        toldClosed.remove(u);
    }

    // ------------------------------------------------------------------ putting it up and taking it down
    /** Why not here, or null. */
    private String refusal(Player p, Block b) {
        UUID me = p.getUniqueId();
        BaseBook.Rec r = bases.book().get(me);
        Bases.Found f = bases.at(b);
        if (!bases.on(b.getWorld())) return "base-world";
        if (!bases.alarmsOn()) return "alarm-closed";
        if (f != null && !f.owner().equals(me)) return "alarm-friends-base";
        if (r.base() == null) return "alarm-no-base";
        if (f == null) return "alarm-outside";
        if (r.alarm().up()) return "alarm-have";
        if (!open(b)) return "alarm-walled";
        if (bases.raids().running(me)) return "base-jam-raid";
        return bases.walls().restoring(me) || bases.busy(p) ? "base-busy" : null;
    }

    /** As with the base block: the event only says where, and the item is taken in the same step that puts it up. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onPlace(BlockPlaceEvent e) {
        if (!BaseItems.isAlarm(e.getItemInHand())) return;
        e.setCancelled(true);
        Player p = e.getPlayer();
        if (e.getHand() != EquipmentSlot.HAND) { bases.bar(p, "alarm-main-hand"); return; }
        Block b = e.getBlockPlaced();
        Bukkit.getScheduler().runTask(plugin, () -> place(p, b));
    }

    private void place(Player p, Block b) {
        ItemStack held = p.getInventory().getItemInMainHand();
        UUID me = p.getUniqueId();
        if (!p.isOnline() || p.isDead() || !BaseItems.isAlarm(held) || !b.isReplaceable()) return;
        String no = refusal(p, b);
        if (no != null) {
            Alarm a = of(me);
            bases.bar(p, no, Bases.ph("x", a.x()), Bases.ph("y", a.y()), Bases.ph("z", a.z()));
            p.playSound(p.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, SoundCategory.PLAYERS, 0.5f, 0.6f);
            bases.log("alarm-refused", p, Map.of("why", no));
            return;
        }
        Stack[] slots = bases.slots(p);
        Stack[] after = p.getGameMode() == GameMode.CREATIVE ? slots : BaseBook.without(slots, ShopFiles.stack(held.asOne()), 1, p.getInventory().getHeldItemSlot());
        if (after == null || bases.commit(p, after, r -> r.withAlarm(r.alarm().at(b.getWorld().getName(), b.getX(), b.getY(), b.getZ())), "alarm-place") != BaseBook.Result.OK) {
            bases.bar(p, "base-failed");
            return;
        }
        bases.stand(me);
        placedAt.put(me, bases.now());
        b.getWorld().playSound(b.getLocation().add(0.5, 0.5, 0.5), Sound.BLOCK_BEACON_POWER_SELECT, SoundCategory.BLOCKS, 0.6f, 1.8f);
        bases.chat(p, "alarm-placed");
        plugin.howTo().offer(p, "alarm");
    }

    /** Its owner takes it down: into their inventory. */
    boolean takeDown(Player p) {
        UUID me = p.getUniqueId();
        Alarm a = of(me);
        if (!a.up()) return false;
        String no = bases.raids().running(me) ? "base-jam-raid" : bases.walls().restoring(me) || bases.busy(p) ? "base-busy" : null;
        Stack[] after = no != null ? null : BaseBook.with(bases.slots(p), ShopFiles.stack(bases.items().alarm()));
        if (no == null && after == null) no = "base-down-room";
        if (no != null) { bases.bar(p, no); return false; }
        if (bases.commit(p, after, r -> r.withAlarm(r.alarm().down()), "alarm-down") != BaseBook.Result.OK) { bases.bar(p, "base-failed"); return false; }
        watch.hush(me);
        bases.clear(a);
        bases.bar(p, "alarm-down");
        p.playSound(p.getLocation(), Sound.BLOCK_BEACON_DEACTIVATE, SoundCategory.PLAYERS, 0.5f, 1.6f);
        return true;
    }

    /** Bedrock: only somebody in creative could. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    void onBreak(BlockBreakEvent e) {
        if (bases.alarmOf(e.getBlock()) == null) return;
        e.setCancelled(true);
        bases.bar(e.getPlayer(), "alarm-use-menu");
    }

    /** The mine button does nothing on it: its own side hears how it comes down. */
    @EventHandler(priority = EventPriority.MONITOR)
    void onMine(BlockDamageEvent e) {
        Bases.Found f = bases.alarmOf(e.getBlock());
        Player p = e.getPlayer();
        if (f == null || !p.getUniqueId().equals(f.owner())) return;
        long now = System.currentTimeMillis();
        Long t = told.put(p.getUniqueId(), now);
        if (t == null || now - t > 2000) bases.bar(p, "alarm-use-menu");
    }

    @EventHandler(priority = EventPriority.HIGH)
    void onUse(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        Bases.Found f = bases.alarmOf(e.getClickedBlock());
        if (f == null) return;
        Player p = e.getPlayer();
        UUID me = p.getUniqueId();
        if (p.isSneaking() && e.getItem() != null && e.getItem().getType().isBlock()) return;    // building against it
        if (!bases.ours(me, f.owner()) && bases.items().isCharge(e.getItem())) return;           // (the charge works on any block)
        e.setCancelled(true);
        if (e.getHand() != EquipmentSlot.HAND) return;
        Long placed = placedAt.get(me);                                  // (the click that put it up repeats while held)
        if (placed != null && bases.now() - placed < 1500) return;
        if (me.equals(f.owner())) bases.menu().alarm(p);
        else if (bases.ours(me, f.owner())) bases.menu().alarmFriend(p, f.owner());
        else bases.guard().tell(p, f);
    }

    // ------------------------------------------------------------------ its menu's buttons
    void turn(Player p, boolean on) {
        UUID me = p.getUniqueId();
        if (bases.raids().running(me)) { bases.bar(p, "base-jam-raid"); return; }     // (off and on again would hide it from whoever listens for it)
        if (!of(me).up() || !bases.book().change(me, r -> r.withAlarm(r.alarm().withOn(on)))) return;
        watch.hush(me);
        bases.stand(me);
    }

    void messages(Player p, Alarm.Dm dm) { bases.book().change(p.getUniqueId(), r -> r.withAlarm(r.alarm().withDm(dm))); }

    /** A friend wants to hear of it too, or not any more. */
    void tellMe(Player p, UUID owner, boolean yes) {
        if (of(owner).up() && bases.ours(p.getUniqueId(), owner)) bases.book().change(owner, r -> r.withAlarm(r.alarm().withFriend(p.getUniqueId(), yes)));
    }

    /** A real message, so they know now whether it gets through and not when somebody stands in their base. */
    void test(Player p, UUID owner) {
        UUID me = p.getUniqueId();
        long now = bases.now();
        Long t = testedAt.get(me);
        if (t != null && now - t < 30_000) { bases.bar(p, "alarm-test-wait"); return; }
        testedAt.put(me, now);
        bases.bar(p, "alarm-test-sending");
        plugin.relay().baseAlarm(p.getName(), me.equals(owner) ? null : bases.book().get(owner).name(), 1, true, r -> {
            if (!p.isOnline()) return;
            bases.chat(p, switch (r) { case SENT -> "alarm-test-sent"; case CLOSED -> "alarm-dm-closed"; case FAILED -> "alarm-test-failed"; });
            boolean closed = r == DiscordRelay.Dm.CLOSED;
            if (me.equals(owner) && r != DiscordRelay.Dm.FAILED && of(me).closed() != closed) bases.book().change(me, x -> x.withAlarm(x.alarm().withClosed(closed)));
        });
    }

    /** What wasn't told yet when the server stops waits for its owner. */
    void shutdown() {
        for (UUID u : List.copyOf(bases.book().all().keySet())) if (watch.waiting(u) > 0 && Bukkit.getPlayer(u) == null) miss(u, watch.waiting(u), bases.now());
    }

    // ------------------------------------------------------------------ test hooks
    @SuppressWarnings("unchecked")
    Map<String, Object> state(UUID owner, Alarm a) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("up", a.up());
        if (a.up()) m.put("at", List.of(a.x(), a.y(), a.z()));
        m.put("on", a.on());
        m.put("dm", a.dm().name());
        m.put("friends", a.friends().size());
        m.put("missed", a.missed());
        m.put("closed", a.closed());
        m.put("waiting", watch.waiting(owner));
        m.put("broken", broken.containsKey(owner));
        m.put("open", !a.up() || open(a));
        Map<String, Object> shown = new java.util.TreeMap<>();
        sights.forEach((v, s) -> s.forEach((p, x) -> {
            if (x.owner.equals(owner)) ((java.util.Set<Object>) shown.computeIfAbsent(String.valueOf(Bukkit.getOfflinePlayer(v).getName()), k -> new java.util.TreeSet<>())).add(String.valueOf(Bukkit.getOfflinePlayer(p).getName()));
        }));
        m.put("shows", shown);
        return m;
    }

    void reset() {
        for (UUID v : List.copyOf(sights.keySet())) for (UUID p : List.copyOf(sights.get(v).keySet())) end(v, p);
        sights.clear();
        broken.clear();
        warned.clear();
        walledTold.clear();
        watch.clear();
        where.clear();
        placedAt.clear();
        testedAt.clear();
        toldClosed.clear();
        shops = null;
    }

    private void hooks() {
        TestHooks t = plugin.testHooks();
        t.state("alarm-item", a -> { Bukkit.getPlayerExact(a.trim()).getInventory().addItem(bases.items().alarm()); return Map.of("ok", true); });
        t.state("alarm-down", a -> Map.of("ok", takeDown(Bukkit.getPlayerExact(a.trim()))));
        t.state("alarm-set", a -> {                                      // `<owner> on|off|ALWAYS|AWAY|OFF`
            String[] v = a.trim().split("\\s+");
            Player p = Bukkit.getPlayerExact(v[0]);
            if (v[1].equals("on") || v[1].equals("off")) turn(p, v[1].equals("on")); else messages(p, Alarm.Dm.valueOf(v[1]));
            return Map.of("ok", true);
        });
        t.state("alarm-tell", a -> {                                     // `<friend> <owner> on|off`
            String[] v = a.trim().split("\\s+");
            tellMe(Bukkit.getPlayerExact(v[0]), Bukkit.getOfflinePlayer(v[1]).getUniqueId(), v[2].equals("on"));
            return Map.of("ok", true);
        });
        t.state("alarm-test", a -> { Player p = Bukkit.getPlayerExact(a.trim()); test(p, p.getUniqueId()); return Map.of("ok", true); });
    }
}
