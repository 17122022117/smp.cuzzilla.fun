package fun.cuzzilla.smp.polish;

import com.destroystokyo.paper.event.player.PlayerJumpEvent;
import fun.cuzzilla.smp.polish.core.ElevatorRules;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerToggleSneakEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.RecipeChoice;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.persistence.PersistentDataType;

/**
 * Elevators (owner 2026-12-10, mod-style pack): a crafted block (8 wool around an ender pearl → 2). Stand on one and
 * jump to go to the next elevator straight above (≤ 64 blocks), sneak to go to the next one below. A placed elevator is
 * a smooth stone block wearing the client pack's elevator model on an item display (the chunk loader trick), tracked in
 * elevators.yml; breaking it gives the elevator back; explosions, pistons and endermen can't take it. Season worlds + the test plot (Settings.play).
 */
final class Elevators implements Listener {
    static final NamespacedKey MODEL = new NamespacedKey("smp", "elevator");
    static final Material BASE = Material.SMOOTH_STONE;
    private static final long COOLDOWN_MS = 300;
    private final SmpPolish plugin;
    private final File file;
    private final NamespacedKey tag, recipeKey, lookKey;
    private final Set<String> elevators = new LinkedHashSet<>();      // "world:x:y:z"
    private final Map<String, String> owners = new HashMap<>();        // key -> placer's UUID (absent: placed before 2026-12-13)
    private static final Set<Material> HAZARDS = Set.of(Material.LAVA, Material.FIRE, Material.SOUL_FIRE, Material.COBWEB,
            Material.POWDER_SNOW, Material.SWEET_BERRY_BUSH, Material.WITHER_ROSE);
    private final Map<UUID, Long> lastRide = new HashMap<>();
    private final Map<UUID, Long> lastPvp = new HashMap<>();          // a fight's hits: no elevator escape for a moment
    private static final long COMBAT_MS = 5000;
    private boolean broken;

    Elevators(SmpPolish plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "elevators.yml");
        this.tag = new NamespacedKey(plugin, "elevator");
        this.recipeKey = new NamespacedKey(plugin, "elevator");
        this.lookKey = new NamespacedKey(plugin, "elevator-look");
        load();
        if (on()) {
            Bukkit.removeRecipe(recipeKey);
            ShapedRecipe r = new ShapedRecipe(recipeKey, item().asQuantity(2));
            r.shape("WWW", "WEW", "WWW");
            r.setIngredient('W', new RecipeChoice.MaterialChoice(Tag.WOOL));
            r.setIngredient('E', Material.ENDER_PEARL);
            Bukkit.addRecipe(r);
        }
        plugin.testHooks().state("elevators", a -> Map.of("elevators", List.copyOf(elevators), "recipe", Bukkit.getRecipe(recipeKey) != null));
        plugin.testHooks().state("elevator-item", a -> {
            Player p = Bukkit.getPlayerExact(a.trim());
            if (p != null) p.getInventory().addItem(item().asQuantity(4));
            return Map.of("given", p != null);
        });
        // `state elevator-at x y z [placer]`: a placed elevator (setblock + register), placed by that player if given
        plugin.testHooks().state("elevator-at", a -> {
            String[] v = a.trim().split("\\s+");
            Block b = Bukkit.getWorlds().get(0).getBlockAt(Integer.parseInt(v[0]), Integer.parseInt(v[1]), Integer.parseInt(v[2]));
            b.setType(BASE);
            elevators.add(key(b));
            if (v.length >= 4) owners.put(key(b), Bukkit.getOfflinePlayer(v[3]).getUniqueId().toString());
            look(b);
            save();
            return Map.of("ok", true);
        });
        plugin.testHooks().state("elevator-ride", a -> {          // `state elevator-ride <player> up|down`: the ride itself, no key
            String[] v = a.trim().split("\\s+");
            org.bukkit.entity.Player p = Bukkit.getPlayerExact(v[0]);
            lastRide.remove(p.getUniqueId());
            lastPvp.remove(p.getUniqueId());
            Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("to", ride(p, v[1].equals("up")) ? lastTo : null);
            return m;
        });
        plugin.testHooks().reset("elevators", () -> {
            for (String k : List.copyOf(elevators)) removeLook(k);
            elevators.clear();
            owners.clear();
            lastRide.clear();
            lastPvp.clear();
            save();
        });
    }

    boolean on() {
        return plugin.settings().on("mods.elevators.enabled") && !plugin.settings().qolWorlds().isEmpty();
    }

    private int maxGap() { return plugin.settings().merged().getInt("mods.elevators.max-gap"); }

    ItemStack item() {
        ItemStack s = new ItemStack(BASE);
        s.editMeta(m -> {
            m.displayName(Component.text("Elevator", Brand.GLOW).decoration(TextDecoration.ITALIC, false));
            m.lore(List.of(Component.text("jump on it to go up, sneak to go down", Brand.IRON).decoration(TextDecoration.ITALIC, false),
                    Component.text("place another one straight above or below", Brand.IRON).decoration(TextDecoration.ITALIC, false)));
            m.setItemModel(MODEL);
            m.getPersistentDataContainer().set(tag, PersistentDataType.BYTE, (byte) 1);
        });
        return s;
    }

    boolean isElevatorItem(ItemStack s) {
        return s != null && s.getType() == BASE && s.hasItemMeta() && s.getItemMeta().getPersistentDataContainer().has(tag, PersistentDataType.BYTE);
    }

    private static String key(Block b) {
        return b.getWorld().getName() + ":" + b.getX() + ":" + b.getY() + ":" + b.getZ();
    }

    /** Registered and still the elevator block: a stale key (the world was replaced, /setblock) is no elevator. */
    private boolean isElevator(Block b) {
        return b.getType() == BASE && elevators.contains(key(b));
    }

    private void forget(String k) {
        elevators.remove(k);
        owners.remove(k);
        removeLook(k);
        save();
    }

    // ------------------------------------------------------------------ discovery
    @EventHandler
    void onJoin(PlayerJoinEvent e) {
        if (on()) e.getPlayer().discoverRecipe(recipeKey);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onCraft(CraftItemEvent e) {
        if (isElevatorItem(e.getRecipe().getResult()) && e.getWhoClicked() instanceof Player p) plugin.hints().offerAfterScreen(p, "elevator");
    }

    // ------------------------------------------------------------------ place / break
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onPlace(BlockPlaceEvent e) {
        if (!isElevatorItem(e.getItemInHand())) return;
        Block b = e.getBlockPlaced();
        if (!on() || !plugin.settings().play(b.getWorld())) {
            e.setCancelled(true);
            plugin.messenger().send(e.getPlayer(), "elevator-world", Messenger.Channel.ACTIONBAR);
            return;
        }
        elevators.add(key(b));
        owners.put(key(b), e.getPlayer().getUniqueId().toString());
        look(b);
        save();
        plugin.hints().offer(e.getPlayer(), "elevator");
        plugin.testHooks().log("SMPELEVATOR", Map.of("event", "placed", "x", b.getX(), "y", b.getY(), "z", b.getZ()));
    }

    /** Review REG-3: plain smooth stone placed where a stale record points (a wiped world) never becomes an elevator. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onPlainPlace(BlockPlaceEvent e) {
        if (isElevatorItem(e.getItemInHand())) return;
        String k = key(e.getBlockPlaced());
        if (elevators.contains(k)) forget(k);
    }

    // MONITOR: the refund only once the break is final (review REG-6: at HIGH a later canceller left a plain block
    // behind after the item had already dropped)
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onBreak(BlockBreakEvent e) {
        Block b = e.getBlock();
        if (!isElevator(b)) return;
        e.setDropItems(false);
        if (e.getPlayer().getGameMode() != GameMode.CREATIVE)
            b.getWorld().dropItemNaturally(b.getLocation().add(0.5, 0.5, 0.5), item());
        forget(key(b));
    }

    boolean guarded(Block b) { return isElevator(b); }
    @EventHandler(priority = EventPriority.HIGHEST) void onExplode(EntityExplodeEvent e) { e.blockList().removeIf(this::guarded); }
    @EventHandler(priority = EventPriority.HIGHEST) void onBlockExplode(BlockExplodeEvent e) { e.blockList().removeIf(this::guarded); }
    @EventHandler(priority = EventPriority.HIGHEST) void onPiston(BlockPistonExtendEvent e) {
        if (e.getBlocks().stream().anyMatch(this::guarded)) e.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.HIGHEST) void onPistonRetract(BlockPistonRetractEvent e) {
        if (e.getBlocks().stream().anyMatch(this::guarded)) e.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.HIGHEST) void onBurn(BlockBurnEvent e) { if (guarded(e.getBlock())) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST) void onEntityChange(EntityChangeBlockEvent e) { if (guarded(e.getBlock())) e.setCancelled(true); }

    /** A look lost to a crash or /kill comes back when its chunk loads. */
    @EventHandler
    void onChunk(ChunkLoadEvent e) {
        String prefix = e.getWorld().getName() + ":";
        for (String k : elevators) {
            if (!k.startsWith(prefix)) continue;
            Block b = block(k);
            if (b != null && b.getX() >> 4 == e.getChunk().getX() && b.getZ() >> 4 == e.getChunk().getZ())
                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (!elevators.contains(k)) return;
                    if (b.getType() != BASE) forget(k);                     // stale: no elevator here any more
                    else if (findLook(k) == null) look(b);
                });
        }
    }

    // ------------------------------------------------------------------ riding
    /** Not cancelled: a cancelled PlayerJumpEvent makes Paper put the player back where the jump began, after us. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onJump(PlayerJumpEvent e) {
        ride(e.getPlayer(), true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onSneak(PlayerToggleSneakEvent e) {
        if (e.isSneaking()) ride(e.getPlayer(), false);
    }

    private int lastTo;                                     // (test hook)

    private boolean ride(Player p, boolean up) {
        if (!on() || p.isFlying() || p.isInsideVehicle()) return false;
        Block under = p.getLocation().subtract(0, 0.2, 0).getBlock();
        if (!isElevator(under)) return false;
        long now = plugin.clock().millis();
        Long hit = lastPvp.get(p.getUniqueId());
        if (hit != null && now - hit < COMBAT_MS) {      // review REG-5: an instant 64-block escape in the middle of a fight
            plugin.messenger().send(p, "elevator-combat", Messenger.Channel.ACTIONBAR);
            return true;
        }
        Long last = lastRide.get(p.getUniqueId());
        if (last != null && now - last < COOLDOWN_MS) return true;
        List<ElevatorRules.Stop> column = new ArrayList<>();
        String prefix = under.getWorld().getName() + ":" + under.getX() + ":";
        String suffix = ":" + under.getZ();
        String mine = owners.get(key(under));
        for (String k : elevators) {
            if (!k.startsWith(prefix) || !k.endsWith(suffix)) continue;
            Block b = block(k);
            if (b == null || b.getType() != BASE) continue;
            column.add(new ElevatorRules.Stop(b.getY(), safeOnTop(b), ElevatorRules.linked(mine, owners.get(k),
                    p.getUniqueId().toString(), this::friends)));
        }
        List<Integer> walls = new ArrayList<>();                        // bedrock (the Nether roof) is never ridden through
        int gap = maxGap(), y0 = under.getY();
        for (int y = Math.max(under.getWorld().getMinHeight(), y0 - gap); y <= Math.min(under.getWorld().getMaxHeight() - 1, y0 + gap); y++)
            if (y != y0 && under.getWorld().getBlockAt(under.getX(), y, under.getZ()).getType() == Material.BEDROCK
                    && !plugin.bases().isOurs(under.getWorld().getBlockAt(under.getX(), y, under.getZ()))) walls.add(y);
        int to = ElevatorRules.next(column, y0, up, gap, walls);
        if (to == Integer.MIN_VALUE) {
            if (up && column.size() == 1) alone(p, now);
            return false;
        }
        lastRide.put(p.getUniqueId(), now);
        lastTo = to;
        Location dest = p.getLocation().clone();
        dest.setY(to + 1);
        Bukkit.getScheduler().runTask(plugin, () -> {                  // next tick: after the jump's own movement
            if (!p.isOnline()) return;
            Location here = p.getLocation();
            dest.setYaw(here.getYaw());
            dest.setPitch(here.getPitch());
            p.teleport(dest);
            p.setVelocity(new org.bukkit.util.Vector(0, 0, 0));
            p.getWorld().playSound(dest, Sound.BLOCK_NOTE_BLOCK_CHIME, 0.5f, up ? 1.4f : 0.9f);
        });
        plugin.testHooks().log("SMPELEVATOR", Map.of("event", up ? "up" : "down", "player", p.getName(), "from", under.getY(), "to", to));
        return true;
    }

    private final Map<UUID, long[]> toldAlone = new HashMap<>();             // {when, how often}

    /** A jump on an elevator that has no partner: the usual first try. Said three times at most, and not on every hop. */
    private void alone(Player p, long now) {
        long[] t = toldAlone.computeIfAbsent(p.getUniqueId(), k -> new long[2]);
        if (t[1] >= 3 || t[1] > 0 && now - t[0] < 10_000) return;
        t[0] = now;
        t[1]++;
        plugin.messenger().send(p, "elevator-alone", Messenger.Channel.ACTIONBAR);
    }

    /** Two placers are friends now (docs/FRIENDS-BASES-PLAN.md § 2: asked at every ride, so a split counts at once). */
    private boolean friends(String a, String b) {
        try {
            return plugin.friends() != null && plugin.friends().areFriends(UUID.fromString(a), UUID.fromString(b));
        } catch (IllegalArgumentException e) {
            return false;                                            // an odd id in elevators.yml
        }
    }

    private static boolean safeOnTop(Block b) {
        Block feet = b.getRelative(BlockFace.UP), head = b.getRelative(BlockFace.UP, 2);
        return feet.isPassable() && head.isPassable() && !HAZARDS.contains(feet.getType()) && !HAZARDS.contains(head.getType());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onPvp(org.bukkit.event.entity.EntityDamageByEntityEvent e) {
        if (!(e.getEntity() instanceof Player victim)) return;
        Entity d = e.getDamager();
        Player by = d instanceof Player p ? p : d instanceof org.bukkit.entity.Projectile pr && pr.getShooter() instanceof Player sp ? sp : null;
        if (by != null && !by.equals(victim)) lastPvp.put(victim.getUniqueId(), plugin.clock().millis());
    }

    private static Block block(String k) {
        String[] v = k.split(":");
        World w = Bukkit.getWorld(v[0]);
        return w == null ? null : w.getBlockAt(Integer.parseInt(v[1]), Integer.parseInt(v[2]), Integer.parseInt(v[3]));
    }

    // ------------------------------------------------------------------ the look (see ChunkLoaders.look)
    private void look(Block b) {
        if (findLook(key(b)) != null) return;
        ItemStack model = new ItemStack(BASE);
        model.editMeta(m -> m.setItemModel(MODEL));
        String k = key(b);
        b.getWorld().spawn(b.getLocation().add(0.5, 0.5, 0.5), ItemDisplay.class, d -> {
            d.setItemStack(model);
            d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
            d.setTransformation(new org.bukkit.util.Transformation(new org.joml.Vector3f(), new org.joml.AxisAngle4f(),
                    new org.joml.Vector3f(1.004f, 1.004f, 1.004f), new org.joml.AxisAngle4f()));
            d.setPersistent(true);
            d.getPersistentDataContainer().set(lookKey, PersistentDataType.STRING, k);
        });
    }

    private ItemDisplay findLook(String k) {
        Block b = block(k);
        if (b == null || !b.getWorld().isChunkLoaded(b.getX() >> 4, b.getZ() >> 4)) return null;
        for (ItemDisplay d : b.getWorld().getNearbyEntitiesByType(ItemDisplay.class, b.getLocation().add(0.5, 0.5, 0.5), 0.6))
            if (k.equals(d.getPersistentDataContainer().get(lookKey, PersistentDataType.STRING))) return d;
        return null;
    }

    private void removeLook(String k) {
        ItemDisplay d = findLook(k);
        if (d != null) d.remove();
    }

    // ------------------------------------------------------------------ persistence
    private void load() {
        SafeYaml.Loaded loaded = SafeYaml.load(file, plugin.getLogger());
        if (loaded.broken()) {
            broken = true;
            plugin.relay().admin("elevators: " + loaded.note());
            return;
        }
        fromYaml(loaded.yaml(), elevators, owners);
    }

    static void fromYaml(final YamlConfiguration y, final Set<String> into, final Map<String, String> ownersInto) {
        into.addAll(y.getStringList("elevators"));
        var o = y.getConfigurationSection("owners");
        if (o != null) for (String k : o.getKeys(false)) {
            String id = o.getString(k);
            if (id != null) ownersInto.put(k.replace('|', '.'), id);
        }
    }

    static YamlConfiguration toYaml(final Set<String> elevators, final Map<String, String> owners) {
        YamlConfiguration y = new YamlConfiguration();
        y.set("elevators", List.copyOf(elevators));
        // world names may hold dots (YAML path separators): stored with '|' instead
        owners.forEach((k, id) -> { if (elevators.contains(k)) y.set("owners." + k.replace('.', '|'), id); });
        return y;
    }

    private void save() {
        if (broken) return;
        YamlConfiguration y = toYaml(elevators, owners);
        try {
            SafeYaml.save(y, file);
        } catch (IOException ex) {
            plugin.getLogger().log(Level.SEVERE, "could not save " + file, ex);
        }
    }
}
