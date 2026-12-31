package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.TvSpot;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.DyeColor;
import org.bukkit.GameMode;
import org.bukkit.Keyed;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.MultipleFacing;
import org.bukkit.block.data.type.Tripwire;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.inventory.FurnaceExtractEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.FurnaceRecipe;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Recipe;
import org.bukkit.inventory.RecipeChoice;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.inventory.ShapelessRecipe;
import org.bukkit.persistence.PersistentDataType;

/**
 * What a TV is made of (docs/TV-PLAN.md): plastic, plastic blocks in 16 colours, screen panels and cable. The two that
 * are blocks keep nothing anywhere: the block's own state says what it is, in a shape vanilla never makes.
 * <ul>
 * <li>Plastic block: a mushroom stem with its top closed, its bottom open and one of the 16 ways its sides can be.
 *   Stems of giant mushrooms are open at both ends. Paper must not let neighbours change the sides
 *   ({@link #frozenSides}).</li>
 * <li>Cable: a disarmed tripwire (vanilla only makes one in the moment shears cut it). {@code attached} is the kind of
 *   cable: power now, HDMI later (docs/CONSOLE-PLAN.md).</li>
 * </ul>
 */
final class TvItems implements Listener {
    static final NamespacedKey PART = new NamespacedKey("smp", "tv-part");
    static final String RAW = "raw", PLASTIC = "plastic", PANEL = "panel", CABLE = "cable", BLOCK = "block_";
    static final int NO_CABLE = 0, POWER = 1, HDMI = 2;
    private static final BlockFace[] SIDES = {BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST};

    private final SmpPolish plugin;
    private final Tvs tvs;
    private final Map<DyeColor, BlockData> plastic = new EnumMap<>(DyeColor.class);
    private final Set<NamespacedKey> recipes = new java.util.LinkedHashSet<>();

    TvItems(SmpPolish plugin, Tvs tvs) {
        this.plugin = plugin;
        this.tvs = tvs;
        for (DyeColor c : DyeColor.values()) {
            MultipleFacing d = (MultipleFacing) Material.MUSHROOM_STEM.createBlockData();
            d.setFace(BlockFace.UP, true);
            d.setFace(BlockFace.DOWN, false);
            for (int i = 0; i < 4; i++) d.setFace(SIDES[i], (c.ordinal() >> i & 1) != 0);
            plastic.put(c, d);
        }
        if (tvs.enabled()) {
            frozenSides();
            recipes();
        }
    }

    // ------------------------------------------------------------------ items

    /** A part by its name in the config and the recipes; null = there is none of that name. */
    ItemStack part(String id, int n) {
        String colour = id.startsWith(BLOCK) ? id.substring(BLOCK.length()) : null;
        Material base = switch (id) {
            case RAW -> Material.PRISMARINE_SHARD;                       // (neither burns, smelts nor composts)
            case PLASTIC -> Material.PRISMARINE_CRYSTALS;
            case PANEL -> Material.PRISMARINE_SHARD;
            case CABLE -> Material.STRING;
            default -> colour == null ? null : Material.MUSHROOM_STEM;
        };
        if (base == null) return null;
        String name = switch (id) {
            case RAW -> "Raw Plastic";
            case PLASTIC -> "Plastic";
            case PANEL -> "Screen Panel";
            case CABLE -> "TV Cable";
            default -> title(colour) + " Plastic";
        };
        List<String> lore = switch (id) {
            case RAW -> List.of("smelt it into plastic");
            case PLASTIC -> List.of("for screen panels, TV cable, TVs", "4 + a dye: plastic blocks in 16 colours");
            case PANEL -> List.of("6 of them, plastic and iron make a TV", "more of them make it bigger");
            case CABLE -> List.of("carries redstone power to a TV", "lay it on the ground, up to " + tvs.cfg("cable-length", 64) + " blocks");
            default -> List.of("to build with: around a TV, or a whole cinema");
        };
        ItemStack s = new ItemStack(base, n);
        s.editMeta(m -> {
            m.displayName(line(name, id.startsWith(BLOCK) ? Brand.TEXT : Brand.GLOW));
            m.lore(lore.stream().map(l -> line(l, Brand.IRON)).toList());
            m.setItemModel(new NamespacedKey("smp", "tv_" + id));
            m.getPersistentDataContainer().set(PART, PersistentDataType.STRING, id);
        });
        return s;
    }

    private static String title(String id) {
        StringBuilder b = new StringBuilder();
        for (String w : id.split("_")) b.append(b.isEmpty() ? "" : " ").append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
        return b.toString();
    }

    static Component line(String s, TextColor c) { return Component.text(s, c).decoration(TextDecoration.ITALIC, false); }

    /** The part this item is, or null. */
    static String partOf(ItemStack s) {
        return s == null || s.isEmpty() || !s.hasItemMeta() ? null
                : s.getItemMeta().getPersistentDataContainer().get(PART, PersistentDataType.STRING);
    }

    static String id(DyeColor c) { return BLOCK + c.name().toLowerCase(java.util.Locale.ROOT); }

    // ------------------------------------------------------------------ recipes

    private static final NamespacedKey key(String id) { return new NamespacedKey("smp", "tv_" + id); }

    private void recipes() {
        ItemStack plasticOne = part(PLASTIC, 1), panel = part(PANEL, 1);
        ShapelessRecipe raw = new ShapelessRecipe(key(RAW), part(RAW, 4));
        raw.addIngredient(4, Material.DRIED_KELP);
        raw.addIngredient(Material.SLIME_BALL);
        add(raw);
        add(new FurnaceRecipe(key(PLASTIC), plasticOne, new RecipeChoice.ExactChoice(part(RAW, 1)), 0.1f, 200));
        for (DyeColor c : DyeColor.values()) {
            ShapelessRecipe r = new ShapelessRecipe(key(id(c)), part(id(c), 4));
            for (int i = 0; i < 4; i++) r.addIngredient(new RecipeChoice.ExactChoice(plasticOne));
            r.addIngredient(Material.valueOf(c.name() + "_DYE"));
            r.setGroup("smp_tv_plastic");
            add(r);
        }
        ShapedRecipe pr = new ShapedRecipe(key(PANEL), part(PANEL, 2));
        pr.shape("GLG", "PRP");
        pr.setIngredient('G', Material.GLASS_PANE);
        pr.setIngredient('L', Material.GLOWSTONE_DUST);
        pr.setIngredient('R', Material.REDSTONE);
        pr.setIngredient('P', new RecipeChoice.ExactChoice(plasticOne));
        add(pr);
        ShapedRecipe cr = new ShapedRecipe(key(CABLE), part(CABLE, 8));
        cr.shape("PPP", "RRR", "PPP");
        cr.setIngredient('P', new RecipeChoice.ExactChoice(plasticOne));
        cr.setIngredient('R', Material.REDSTONE);
        add(cr);
        ShapedRecipe tv = new ShapedRecipe(key("small"), tvs.item(0));    // (the panels lie as the screen will stand: 3 x 2)
        tv.shape("SSS", "SSS", "IPI");
        tv.setIngredient('S', new RecipeChoice.ExactChoice(panel));
        tv.setIngredient('I', Material.IRON_INGOT);
        tv.setIngredient('P', new RecipeChoice.ExactChoice(plasticOne));
        add(tv);
    }

    private void add(Recipe r) {
        NamespacedKey k = ((Keyed) r).getKey();
        Bukkit.removeRecipe(k);
        Bukkit.addRecipe(r);
        recipes.add(k);
    }

    /** Somebody can make a TV here right now: they are on, and were on when the server started. */
    boolean craftable() { return tvs.enabled() && !recipes.isEmpty(); }

    /** One of ours: it is made of our parts, so {@link SpecialItems} lets them through. */
    boolean isRecipe(Recipe r) { return r instanceof Keyed k && recipes.contains(k.getKey()); }

    @EventHandler void onJoin(PlayerJoinEvent e) { e.getPlayer().discoverRecipes(recipes); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onCraft(CraftItemEvent e) {
        if (!isRecipe(e.getRecipe()) || !(e.getWhoClicked() instanceof Player p)) return;
        String id = partOf(e.getRecipe().getResult());
        if (RAW.equals(id)) plugin.hints().offerAfterScreen(p, "tv-raw");
        else if (PANEL.equals(id)) plugin.hints().offerAfterScreen(p, "tv-panel");
        else if (id == null) plugin.hints().offerAfterScreen(p, "tv-crafted");
    }

    @EventHandler
    void onSmelt(FurnaceExtractEvent e) {
        if (e.getItemType() == Material.PRISMARINE_CRYSTALS) plugin.hints().offerAfterScreen(e.getPlayer(), "tv-plastic");
    }

    // ------------------------------------------------------------------ blocks

    /**
     * Neighbours must not close a stem's sides, or a wall of plastic changes its colours. That is a line in
     * paper-global.yml (block-updates.disable-mushroom-block-updates), but Paper keeps its own copy of that file on a
     * running server, so the switch is also set here. It is said out loud when neither works.
     */
    private void frozenSides() {
        try {
            Class<?> c = Class.forName("io.papermc.paper.configuration.GlobalConfiguration");
            Object updates = c.getField("blockUpdates").get(c.getMethod("get").invoke(null));
            var f = updates.getClass().getField("disableMushroomBlockUpdates");
            if (f.getBoolean(updates)) return;
            f.setBoolean(updates, true);
            plugin.getLogger().info("TV: mushroom block updates are off now (paper-global.yml had them on)");
        } catch (ReflectiveOperationException | RuntimeException e) {
            plugin.getLogger().severe("TV: can't switch mushroom block updates off, plastic blocks may change colour: " + e);
        }
    }

    /** The colour of a plastic block, or null. */
    DyeColor plastic(Block b) {
        if (b.getType() != Material.MUSHROOM_STEM) return null;
        MultipleFacing d = (MultipleFacing) b.getBlockData();
        if (!d.hasFace(BlockFace.UP) || d.hasFace(BlockFace.DOWN)) return null;
        int n = 0;
        for (int i = 0; i < 4; i++) if (d.hasFace(SIDES[i])) n |= 1 << i;
        return DyeColor.values()[n];
    }

    static int cable(Block b) {
        return b.getType() == Material.TRIPWIRE && b.getBlockData() instanceof Tripwire t && t.isDisarmed() ? t.isAttached() ? HDMI : POWER : NO_CABLE;
    }

    String blockPart(Block b) {
        DyeColor c = plastic(b);
        return c != null ? id(c) : cable(b) == POWER ? CABLE : null;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    void onPlace(BlockPlaceEvent e) {
        String id = partOf(e.getItemInHand());
        Block b = e.getBlockPlaced();
        if (id == null) return;
        if (!tvs.on(b.getWorld())) {                                     // (a part from here on another server)
            e.setCancelled(true);
            tvs.bar(e.getPlayer(), "tv-world");
        } else if (id.equals(CABLE) && b.getBlockData() instanceof Tripwire t) {
            t.setDisarmed(true);
            t.setAttached(false);
            b.setBlockData(t, false);
        } else if (id.startsWith(BLOCK)) {
            b.setBlockData(plastic.get(DyeColor.valueOf(id.substring(BLOCK.length()).toUpperCase(java.util.Locale.ROOT))), false);
        }
    }

    /**
     * The game marks every string between two tripwire hooks that face each other, and that mark is what tells one kind of our cable from the
     * other: the TV would go dark and the cable be lost. So nobody closes such a line with our cable in it. (A line that is closed already, by
     * command or from before, isn't undone.)
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    void onHook(BlockPlaceEvent e) {
        Block b = e.getBlockPlaced();
        boolean closes = false;
        if (b.getBlockData() instanceof org.bukkit.block.data.type.TripwireHook h) closes = toHook(b, h.getFacing()) == 2;
        else if (b.getType() == Material.TRIPWIRE) for (BlockFace f : new BlockFace[]{BlockFace.EAST, BlockFace.SOUTH}) {
            int there = toHook(b, f), back = toHook(b, f.getOppositeFace());
            closes |= there != 0 && back != 0 && (partOf(e.getItemInHand()) != null || cable(b) != NO_CABLE || there == 2 || back == 2);
        }
        if (!closes) return;
        e.setCancelled(true);
        tvs.bar(e.getPlayer(), "tv-cable-hook");
    }

    /** Along the string to a hook that looks back: 2 = there is one, with our cable on the way, 1 = there is one, without, 0 = there is none. */
    private static int toHook(Block b, BlockFace f) {
        boolean ours = false;
        for (int i = 1; i <= 41; i++) {
            Block n = b.getRelative(f, i);
            if (n.getType() == Material.TRIPWIRE) ours |= cable(n) != NO_CABLE;
            else return n.getBlockData() instanceof org.bukkit.block.data.type.TripwireHook h && h.getFacing() == f.getOppositeFace() ? ours ? 2 : 1 : 0;
        }
        return 0;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onBreak(BlockBreakEvent e) {
        String id = blockPart(e.getBlock());
        if (id == null) return;
        e.setDropItems(false);
        if (e.getPlayer().getGameMode() != GameMode.CREATIVE) drop(e.getBlock(), id);
    }

    private void drop(Block b, String id) { b.getWorld().dropItemNaturally(b.getLocation().add(0.5, 0.3, 0.5), part(id, 1)); }

    /** An explosion leaves cable alone and knocks plastic out whole (vanilla would leave nothing of a stem). */
    private void blast(List<Block> blocks) {
        for (Block b : List.copyOf(blocks)) {
            String id = blockPart(b);
            if (id == null) continue;
            blocks.remove(b);
            if (id.equals(CABLE)) continue;
            b.setType(Material.AIR);
            drop(b, id);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true) void onExplode(EntityExplodeEvent e) { blast(e.blockList()); }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true) void onExplode(BlockExplodeEvent e) { blast(e.blockList()); }

    /** Parts and TVs on the ground are blast-proof: the second creeper took what the first one had knocked out. */
    @EventHandler(ignoreCancelled = true)
    void onHurt(org.bukkit.event.entity.EntityDamageEvent e) {
        if (!(e.getEntity() instanceof org.bukkit.entity.Item i)) return;
        var c = e.getCause();
        if (c != org.bukkit.event.entity.EntityDamageEvent.DamageCause.BLOCK_EXPLOSION && c != org.bukkit.event.entity.EntityDamageEvent.DamageCause.ENTITY_EXPLOSION) return;
        if (tvs.isOurs(i.getItemStack())) e.setCancelled(true);
    }

    // Cable is waterproof, and a piston stops at it. (Plastic moves like any block and keeps its state.)
    @EventHandler(ignoreCancelled = true) void onFlow(BlockFromToEvent e) { if (cable(e.getToBlock()) != NO_CABLE) e.setCancelled(true); }
    @EventHandler(ignoreCancelled = true) void onBucket(PlayerBucketEmptyEvent e) { if (cable(e.getBlock()) != NO_CABLE) e.setCancelled(true); }
    @EventHandler(ignoreCancelled = true) void onPiston(BlockPistonExtendEvent e) { if (cableIn(e.getBlocks())) e.setCancelled(true); }
    @EventHandler(ignoreCancelled = true) void onPiston(BlockPistonRetractEvent e) { if (cableIn(e.getBlocks())) e.setCancelled(true); }
    private static boolean cableIn(List<Block> l) { return l.stream().anyMatch(b -> cable(b) != NO_CABLE); }

    /** Whatever else the server breaks by itself (a dispenser's bucket): not these. */
    @EventHandler(ignoreCancelled = true)
    void onDestroy(com.destroystokyo.paper.event.block.BlockDestroyEvent e) { if (blockPart(e.getBlock()) != null) e.setCancelled(true); }

    @EventHandler(ignoreCancelled = true)
    void onMob(EntityChangeBlockEvent e) { if (blockPart(e.getBlock()) != null && !(e.getEntity() instanceof Player)) e.setCancelled(true); }

    /** Test hook: one piece of power cable. */
    void lay(Block b) {
        Tripwire t = (Tripwire) Material.TRIPWIRE.createBlockData();
        t.setDisarmed(true);
        b.setBlockData(t, false);
    }

    /** Test hook: our recipes the server knows, and those that would take a plain item for one of our parts. */
    Map<String, Object> checkRecipes() {
        List<String> craft = new ArrayList<>(), bad = new ArrayList<>();
        ItemStack[] plain = {new ItemStack(Material.PRISMARINE_SHARD), new ItemStack(Material.PRISMARINE_CRYSTALS), new ItemStack(Material.STRING), new ItemStack(Material.MUSHROOM_STEM)};
        for (NamespacedKey k : recipes) {
            var r = org.bukkit.Bukkit.getRecipe(k);
            if (r == null) continue;
            craft.add(k.getKey());
            java.util.Collection<RecipeChoice> in = r instanceof ShapedRecipe s ? s.getChoiceMap().values() : r instanceof org.bukkit.inventory.ShapelessRecipe l ? l.getChoiceList()
                    : r instanceof FurnaceRecipe f ? List.of(f.getInputChoice()) : List.of();
            for (RecipeChoice c : in) if (c != null) for (ItemStack p : plain) if (c.test(p)) bad.add(k.getKey());
        }
        return Map.of("craft", craft, "bad", bad);
    }

    // ------------------------------------------------------------------ power

    /**
     * Is there redstone power at one of these blocks, or at a cable that leads to one? Cable joins cable beside it, above,
     * below and one step up or down (as redstone climbs). Walked twice a second for TVs with somebody near, never on a
     * redstone change; bounded by the cable's length.
     */
    boolean powered(World w, TvSpot tv) {
        Walk walk = new Walk(w, tvs.cableLength());
        TvSpot.Face f = tv.face();
        for (int v = 0; v < tv.h(); v++) for (int u = 0; u < tv.w(); u++) {
            int x = tv.x() + f.rx * u, y = tv.y() + v, z = tv.z() + f.rz * u;
            if (!walk.loaded(x, z)) continue;
            // what touches this block from outside: in front, behind, and past the edges
            boolean ask = walk.look(x + f.nx, y, z + f.nz, true, 0) | walk.look(x - f.nx, y, z - f.nz, true, 0);
            if (u == 0) ask |= walk.look(x - f.rx, y, z - f.rz, true, 0);
            if (u == tv.w() - 1) ask |= walk.look(x + f.rx, y, z + f.rz, true, 0);
            if (v == 0) ask |= walk.look(x, y - 1, z, true, 0);
            if (v == tv.h() - 1) ask |= walk.look(x, y + 1, z, true, 0);
            if (ask && w.getBlockAt(x, y, z).isBlockIndirectlyPowered()) return true;
        }
        for (int i = 0; i < walk.next.size() && i < walk.longest * 8; i++) {
            int[] b = walk.next.get(i);
            if (walk.along(b[0], b[1], b[2], b[3])) return true;
        }
        return false;
    }

    /**
     * From the TV along its cable, block by block. The game is asked for power only at a block with something beside it that could give some:
     * asking costs far more than looking at what stands there, and nearly all of it is air, cable and the TV itself.
     */
    private static final class Walk {
        final World w;
        final int longest, low, high;
        final Set<Long> seen = new java.util.HashSet<>();
        final List<int[]> next = new ArrayList<>();                      // x, y, z, how far from the TV
        private int cx, cz;
        private boolean first = true, there;

        Walk(World w, int longest) {
            this.w = w;
            this.longest = longest;
            low = w.getMinHeight();
            high = w.getMaxHeight();
        }

        boolean loaded(int x, int z) {
            if (first || cx != x >> 4 || cz != z >> 4) {
                first = false;
                there = w.isChunkLoaded(cx = x >> 4, cz = z >> 4);
            }
            return there;
        }

        /** Is there power at this block of its cable? Notes the cable that goes on from it: it climbs one block a step. */
        boolean along(int x, int y, int z, int far) {
            boolean ask = false;
            for (int dy = -1; dy <= 1; dy++) {
                if (dy != 0) ask |= look(x, y + dy, z, true, far);
                for (BlockFace f : SIDES) ask |= look(x + f.getModX(), y + dy, z + f.getModZ(), dy == 0, far);
            }
            return ask && w.getBlockAt(x, y, z).isBlockIndirectlyPowered();
        }

        /** Could this block give power to the one it touches? If it is cable, the walk goes on there. */
        boolean look(int x, int y, int z, boolean touches, int far) {
            if (y < low || y >= high || !loaded(x, z)) return false;
            Material m = w.getType(x, y, z);
            if (m == Material.TRIPWIRE) {
                if (far < longest && !seen.contains(key(x, y, z)) && cable(w.getBlockAt(x, y, z)) == POWER && seen.add(key(x, y, z))) next.add(new int[]{x, y, z, far + 1});
                return false;
            }
            return touches && !m.isAir() && m != Material.IRON_TRAPDOOR;
        }

        private static long key(int x, int y, int z) { return (x & 0x3FFFFFFL) << 38 | (z & 0x3FFFFFFL) << 12 | y & 0xFFF; }
    }
}
