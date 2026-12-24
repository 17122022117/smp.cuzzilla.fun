package fun.cuzzilla.smp.polish;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.persistence.PersistentDataType;

/**
 * The Car Workshop as a block (docs/CARS-PLAN.md § The Car Workshop), built like the Gunsmith's Bench ({@link GunBench}):
 * polished tuff underneath (no screen, not burnable, mined with a pickaxe), our own model on an item display around it
 * (client/icons, make_workshop.py), which blocks are workshops kept in each chunk's data. It only ever comes back from a
 * player's break; explosions, pistons, fire and mobs can't take it. Right-click opens the workshop's menu.
 */
final class CarWorkshop implements Listener {
    static final NamespacedKey MODEL = new NamespacedKey("smp", "car_workshop");
    private static final Material BASE = Material.POLISHED_TUFF;
    private final SmpPolish plugin;
    private final NamespacedKey itemKey, chunkKey, lookKey, recipeKey;

    CarWorkshop(SmpPolish plugin) {
        this.plugin = plugin;
        this.itemKey = new NamespacedKey(plugin, "car-workshop");
        this.chunkKey = new NamespacedKey(plugin, "car-workshops");
        this.lookKey = new NamespacedKey(plugin, "car-workshop-look");
        this.recipeKey = new NamespacedKey(plugin, "car_workshop");
        if (on()) {
            Bukkit.removeRecipe(recipeKey);
            ShapedRecipe r = new ShapedRecipe(recipeKey, item(1));
            r.shape("IPI", "ICI", "SSS");
            r.setIngredient('I', Material.IRON_INGOT);
            r.setIngredient('P', Material.PISTON);
            r.setIngredient('C', Material.CRAFTING_TABLE);
            r.setIngredient('S', Material.SMOOTH_STONE);
            Bukkit.addRecipe(r);
            for (Player p : Bukkit.getOnlinePlayers()) p.discoverRecipe(recipeKey);
            Bukkit.getScheduler().runTaskTimer(plugin, this::relight, 40, 40);
        }
        plugin.testHooks().state("car-workshop-item", a -> {          // `state car-workshop-item <player> [n]`
            String[] v = a.trim().split("\\s+");
            Player p = Bukkit.getPlayerExact(v[0]);
            if (p != null) p.getInventory().addItem(item(v.length > 1 ? Integer.parseInt(v[1]) : 1));
            return Map.of("given", p != null);
        });
        plugin.testHooks().state("car-workshop-at", a -> {            // `state car-workshop-at <x> <y> <z>`: in the testers' world
            String[] v = a.trim().split("\\s+");
            World w = testWorld();
            Block b = w.getBlockAt(Integer.parseInt(v[0]), Integer.parseInt(v[1]), Integer.parseInt(v[2]));
            b.setType(BASE);
            mark(b, true);
            look(b);
            return Map.of("ok", true);
        });
        plugin.testHooks().state("car-workshop", a -> {               // `state car-workshop <x> <y> <z>`: is it one, has it its look
            String[] v = a.trim().split("\\s+");
            World w = testWorld();
            Block b = w.getBlockAt(Integer.parseInt(v[0]), Integer.parseInt(v[1]), Integer.parseInt(v[2]));
            ItemDisplay d = findLook(b);
            var lit = d == null ? null : d.getBrightness();
            return Map.of("workshop", isWorkshop(b), "look", d != null, "recorded", recorded(b),
                    "block", b.getType().getKey().getKey(), "recipe", Bukkit.getRecipe(recipeKey) != null,
                    "sky", lit == null ? -1 : lit.getSkyLight(), "name", d == null || !d.getItemStack().hasItemMeta() ? ""
                            : net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(
                                    java.util.Objects.requireNonNullElse(d.getItemStack().getItemMeta().displayName(), Component.empty())));
        });
    }

    /** Test hooks: the world the test players are in (qolWorlds is a set: its "first" changed between runs). */
    private static World testWorld() {
        return Bukkit.getOnlinePlayers().stream().findFirst().map(Player::getWorld).orElse(Bukkit.getWorlds().get(0));
    }

    boolean on() {
        return plugin.cars().on();
    }

    ItemStack item(int n) {
        ItemStack s = new ItemStack(BASE, Math.max(1, Math.min(64, n)));
        s.editMeta(m -> {
            m.displayName(Component.text("Car Workshop", Brand.GLOW).decoration(TextDecoration.ITALIC, false));
            m.lore(List.of(
                    Component.text("place it, then right-click it:", Brand.IRON).decoration(TextDecoration.ITALIC, false),
                    Component.text("car parts, cars, tyres, repairs, paint", Brand.IRON).decoration(TextDecoration.ITALIC, false),
                    Component.text("break it to take it with you · /help cars", Brand.IRON).decoration(TextDecoration.ITALIC, false)));
            m.setItemModel(MODEL);
            m.getPersistentDataContainer().set(itemKey, PersistentDataType.BYTE, (byte) 1);
        });
        return s;
    }

    boolean isWorkshopItem(ItemStack s) {
        return s != null && s.getType() == BASE && s.hasItemMeta()
                && s.getItemMeta().getPersistentDataContainer().has(itemKey, PersistentDataType.BYTE);
    }

    // ------------------------------------------------------------------ which blocks are workshops (chunk data)

    private static long pack(int x, int y, int z) {
        return ((long) y << 8) | ((x & 15) << 4) | (z & 15);
    }

    private Set<Long> stored(Chunk c) {
        Set<Long> s = new HashSet<>();
        long[] v = c.getPersistentDataContainer().get(chunkKey, PersistentDataType.LONG_ARRAY);
        if (v != null) for (long x : v) s.add(x);
        return s;
    }

    private void mark(Block b, boolean workshop) {
        Chunk c = b.getChunk();
        Set<Long> s = stored(c);
        boolean changed = workshop ? s.add(pack(b.getX(), b.getY(), b.getZ())) : s.remove(pack(b.getX(), b.getY(), b.getZ()));
        if (!changed) return;
        if (s.isEmpty()) c.getPersistentDataContainer().remove(chunkKey);
        else c.getPersistentDataContainer().set(chunkKey, PersistentDataType.LONG_ARRAY, s.stream().mapToLong(Long::longValue).toArray());
    }

    private boolean recorded(Block b) {
        return stored(b.getChunk()).contains(pack(b.getX(), b.getY(), b.getZ()));
    }

    boolean isWorkshop(Block b) {
        return b != null && b.getType() == BASE && recorded(b);
    }

    // ------------------------------------------------------------------ discovery

    @EventHandler
    void onJoin(PlayerJoinEvent e) {
        if (on()) e.getPlayer().discoverRecipe(recipeKey);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onCraft(CraftItemEvent e) {
        if (!isWorkshopItem(e.getRecipe().getResult()) || !(e.getWhoClicked() instanceof Player p)) return;
        plugin.hints().offerAfterScreen(p, "car-workshop");
        plugin.cars().learn(p);
    }

    // ------------------------------------------------------------------ place / use / break

    /** A workshop where survival guns are off (another server): it stays an item. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onPlaceOff(BlockPlaceEvent e) {
        if (!on() && isWorkshopItem(e.getItemInHand())) e.setCancelled(true);
    }

    // MONITOR: only a placement nothing cancelled becomes a workshop
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onPlace(BlockPlaceEvent e) {
        Block b = e.getBlockPlaced();
        if (!isWorkshopItem(e.getItemInHand())) {
            if (recorded(b)) mark(b, false);                   // a stale record (/setblock, a wiped spot): stays plain
            return;
        }
        mark(b, true);
        look(b);
        plugin.hints().offer(e.getPlayer(), "car-workshop");
        plugin.cars().learn(e.getPlayer());                    // (a workshop from a friend or a chest: the book knows its parts too)
        plugin.testHooks().log("SMPCAR", Map.of("event", "workshop-placed", "player", e.getPlayer().getName(),
                "x", b.getX(), "y", b.getY(), "z", b.getZ()));
    }

    @EventHandler(priority = EventPriority.HIGH)
    void onUse(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || !isWorkshop(e.getClickedBlock())) return;
        Player p = e.getPlayer();
        if (p.isSneaking() && e.getItem() != null) return;                    // sneak + item: place it, like vanilla
        e.setCancelled(true);
        if (e.getHand() == EquipmentSlot.HAND && on()) {
            plugin.cars().menus().workshop(p, e.getClickedBlock());
            if (plugin.cars().owns(p)) plugin.hints().offerAfterScreen(p, "car-paint");   // (once they have a car to paint)
        }
    }

    // MONITOR: the workshop comes back only once the break is final
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onBreak(BlockBreakEvent e) {
        Block b = e.getBlock();
        if (!isWorkshop(b)) return;
        e.setDropItems(false);                                 // the workshop, not a plain block
        if (e.getPlayer().getGameMode() != GameMode.CREATIVE)
            b.getWorld().dropItemNaturally(b.getLocation().add(0.5, 0.5, 0.5), item(1));
        mark(b, false);
        ItemDisplay d = findLook(b);
        if (d != null) d.remove();
        plugin.testHooks().log("SMPCAR", Map.of("event", "workshop-broken", "player", e.getPlayer().getName()));
    }

    // only a player's pickaxe takes it away
    @EventHandler(priority = EventPriority.HIGHEST) void onExplode(EntityExplodeEvent e) { e.blockList().removeIf(this::isWorkshop); }
    @EventHandler(priority = EventPriority.HIGHEST) void onBlockExplode(BlockExplodeEvent e) { e.blockList().removeIf(this::isWorkshop); }
    @EventHandler(priority = EventPriority.HIGHEST) void onPiston(BlockPistonExtendEvent e) {
        if (e.getBlocks().stream().anyMatch(this::isWorkshop)) e.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.HIGHEST) void onPistonRetract(BlockPistonRetractEvent e) {
        if (e.getBlocks().stream().anyMatch(this::isWorkshop)) e.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.HIGHEST) void onBurn(BlockBurnEvent e) { if (isWorkshop(e.getBlock())) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST) void onEntityChange(EntityChangeBlockEvent e) { if (isWorkshop(e.getBlock())) e.setCancelled(true); }

    /** A loaded chunk: records whose block is gone (/setblock, /fill) go; a workshop missing its look gets it back. */
    @EventHandler
    void onChunkLoad(ChunkLoadEvent e) {
        Chunk c = e.getChunk();
        if (!c.getPersistentDataContainer().has(chunkKey, PersistentDataType.LONG_ARRAY)) return;
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (!c.isLoaded()) return;
            for (long v : stored(c)) {
                Block b = c.getBlock((int) ((v >> 4) & 15), (int) (v >> 8), (int) (v & 15));
                if (b.getType() != BASE) {
                    mark(b, false);
                    ItemDisplay d = findLook(b);
                    if (d != null) d.remove();
                } else if (findLook(b) == null) {
                    look(b);
                }
            }
        });
    }

    // ------------------------------------------------------------------ the look (like the chunk loader's)

    private void look(Block b) {
        if (findLook(b) != null) return;
        ItemStack model = new ItemStack(BASE);
        model.editMeta(m -> {
            m.setItemModel(MODEL);
            m.displayName(Component.text("Car Workshop"));    // the client's look-at panel names the block by it
        });
        World w = b.getWorld();
        w.spawn(new Location(w, b.getX() + 0.5, b.getY() + 0.5, b.getZ() + 0.5), ItemDisplay.class, d -> {
            d.setItemStack(model);
            d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
            d.setTransformation(new org.bukkit.util.Transformation(new org.joml.Vector3f(), new org.joml.AxisAngle4f(),
                    new org.joml.Vector3f(1.004f, 1.004f, 1.004f), new org.joml.AxisAngle4f()));
            d.setPersistent(true);
            d.setBrightness(light(b));
            d.getPersistentDataContainer().set(lookKey, PersistentDataType.STRING, b.getX() + ":" + b.getY() + ":" + b.getZ());
        });
    }

    /**
     * The display sits inside a solid block, where the light is 0: it would render black. It takes the light of the
     * brightest open neighbour instead (block light and sky light separately: the client still dims sky light at night),
     * refreshed every few seconds near players so torches and a roof show on it like on any block.
     */
    private static org.bukkit.entity.Display.Brightness light(Block b) {
        int block = 0, sky = 0;
        for (org.bukkit.block.BlockFace f : new org.bukkit.block.BlockFace[] {org.bukkit.block.BlockFace.UP, org.bukkit.block.BlockFace.NORTH,
                org.bukkit.block.BlockFace.SOUTH, org.bukkit.block.BlockFace.EAST, org.bukkit.block.BlockFace.WEST, org.bukkit.block.BlockFace.DOWN}) {
            Block n = b.getRelative(f);
            block = Math.max(block, n.getLightFromBlocks());
            sky = Math.max(sky, n.getLightFromSky());
        }
        return new org.bukkit.entity.Display.Brightness(block, sky);
    }

    private void relight() {
        for (Player p : Bukkit.getOnlinePlayers())
            for (ItemDisplay d : p.getWorld().getNearbyEntitiesByType(ItemDisplay.class, p.getLocation(), 48)) {
                String id = d.getPersistentDataContainer().get(lookKey, PersistentDataType.STRING);
                if (id == null) continue;
                var want = light(d.getLocation().getBlock());
                if (!want.equals(d.getBrightness())) d.setBrightness(want);
            }
    }

    private ItemDisplay findLook(Block b) {
        String id = b.getX() + ":" + b.getY() + ":" + b.getZ();
        for (ItemDisplay d : b.getWorld().getNearbyEntitiesByType(ItemDisplay.class, b.getLocation().add(0.5, 0.5, 0.5), 0.6))
            if (id.equals(d.getPersistentDataContainer().get(lookKey, PersistentDataType.STRING))) return d;
        return null;
    }
}
