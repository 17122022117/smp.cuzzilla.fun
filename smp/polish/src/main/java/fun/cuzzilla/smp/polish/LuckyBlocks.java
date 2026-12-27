package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.LuckyDebts;
import fun.cuzzilla.smp.polish.core.LuckyDebts.Debt;
import fun.cuzzilla.smp.polish.core.LuckyPick;
import fun.cuzzilla.smp.polish.core.LuckyTable;
import fun.cuzzilla.smp.polish.core.LuckyTable.Cell;
import fun.cuzzilla.smp.polish.core.LuckyTable.Tier;
import java.io.File;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.DyeColor;
import org.bukkit.ExplosionResult;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Chest;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Creeper;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.entity.Sheep;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.entity.Zombie;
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
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.EntityTargetLivingEntityEvent;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.inventory.meta.LeatherArmorMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

/**
 * Lucky blocks (owner 2026-12-21, docs/LUCKY-PLAN.md): a crafted block (4 gold blocks, 2 diamonds, an ender pearl, a
 * dropper, an amethyst block). A player breaking it by hand rolls {@code lucky-blocks.table}.
 *
 * Owner direction: "addictive but not necessarily worth it, like CS2 cases". The roll happens at the break; then the
 * block rises and spins for {@code opening-ticks} while ticks speed up and its glow flickers through the rarity colours
 * (grey, blue, purple, pink; core/LuckyTable#spin), last flashing the tier just above the real one where there is one
 * (the near miss), then it reveals: a burst and a sound in the tier's colour, a title with the tier. The odds stay honest
 * (config.yml, /smppolish lucky); on average about 38 % of the recipe's worth comes back. Jackpots and the odd results go
 * to chat and Discord; every player's tally (opened, best pull) is kept for ops.
 *
 * An opener whose client has the reel (LuckyReelNet) watches a strip of items roll by instead, for {@code reel-ticks};
 * everyone else sees the block spin for as long. Whatever was rolled is owed from the break on and paid once, when its
 * opener is there for it (core/LuckyDebts, kept in lucky.yml): leaving, dying, a restart or a crash only make it wait.
 *
 * Traps may change blocks anywhere (owner: "open it next to someone's base, that's on you"), but the blocks other
 * features guard (graves, chunk loaders, elevators, signal pods, lucky blocks) are never touched: a trap's block list
 * goes through the explosion event those features already clean. Trap mobs go for the opener only, drop nothing and
 * leave after {@code mob-seconds}.
 *
 * A placed lucky block is yellow wool underneath, wearing the client pack's lucky block model on an item display (the
 * chunk loader trick), tracked in lucky.yml. Pistons, explosions, fire and endermen can't take it; only a player's break
 * opens it, and it never drops itself. Season worlds + the test plot (Settings.play).
 */
final class LuckyBlocks implements Listener {
    static final NamespacedKey MODEL = new NamespacedKey("smp", "lucky_block");
    static final Material BASE = Material.YELLOW_WOOL;
    private static final int RECENT = 30;
    /** The glow colour of each tier (same as the chat tier labels: Brand.TIER_*). */
    private static final Map<Tier, Color> GLOW = Map.of(
            Tier.TRAP, Color.fromRGB(0xc0504d), Tier.COMMON, Color.fromRGB(0xb0c3d9), Tier.UNCOMMON, Color.fromRGB(0x4b69ff),
            Tier.RARE, Color.fromRGB(0x8847ff), Tier.EPIC, Color.fromRGB(0xd32ce6), Tier.JACKPOT, Color.fromRGB(0xffd700));

    /** One player's numbers (ops see them in /smppolish lucky). */
    static final class Tally {
        String name;
        int opened;
        String best;                                                   // outcome id of the best pull so far
        Tally(String name) { this.name = name; }
    }

    /** On the lucky sheep: a gift stays the sheep it is (it never joins an animal stack). */
    static final org.bukkit.NamespacedKey GIFT = new org.bukkit.NamespacedKey("smp", "lucky-sheep");

    private final SmpPolish plugin;
    private final File file;
    private final NamespacedKey tag, recipeKey, lookKey, mobKey;
    private final Set<String> blocks = new LinkedHashSet<>();          // "world:x:y:z"
    private final Map<UUID, Long> lastOpened = new HashMap<>();
    private final Map<UUID, Tally> tallies = new LinkedHashMap<>();
    private final Map<UUID, UUID> mobs = new HashMap<>();              // trap mob -> the opener it hunts
    /** The show between the break and the reveal. What it will hand out is in {@link #debts}. */
    private record Spin(Player player, Location at, Debt debt, ItemDisplay display, org.bukkit.scheduler.BukkitTask[] task) {}
    private final List<Spin> spinning = new ArrayList<>();
    private final Deque<String> recent = new ArrayDeque<>();           // the last results, newest first
    private final Random rnd = new Random();
    /** The roll: not {@link #rnd}, whose next numbers could be worked out from the ones a client gets to see. */
    private final Random dice = new java.security.SecureRandom();
    private final LuckyDebts debts = new LuckyDebts();
    private final LuckyReelNet reel;
    private final Set<String> looking = new HashSet<>();               // debts whose place is being loaded and looked at
    private boolean unsaved;                                           // the last write failed: tried again every second
    /** How far from the block its loot still drops there; further away it comes to the opener. */
    private static final double NEAR = 48;
    /** How long after joining an old debt waits: the world has to be on their screen first. */
    private static final int BACK_TICKS = 60;
    private final Map<UUID, Integer> backAt = new HashMap<>();         // player -> server tick from which debts are paid
    private final Elevators elevators;
    private final HangGlider glider;
    private String forced;                                             // test hook: the next result ("guns:ammo" etc.)
    private boolean broken;

    LuckyBlocks(SmpPolish plugin, Elevators elevators, HangGlider glider) {
        this.plugin = plugin;
        this.elevators = elevators;
        this.glider = glider;
        this.file = new File(plugin.getDataFolder(), "lucky.yml");
        this.tag = new NamespacedKey(plugin, "lucky-block");
        this.recipeKey = new NamespacedKey(plugin, "lucky_block");
        this.lookKey = new NamespacedKey(plugin, "lucky-block-look");
        this.mobKey = new NamespacedKey(plugin, "lucky-mob");
        load();
        this.reel = new LuckyReelNet(plugin, this);
        if (on()) {
            Bukkit.removeRecipe(recipeKey);
            ShapedRecipe r = new ShapedRecipe(recipeKey, item());
            r.shape("GDG", "EXA", "GDG");
            r.setIngredient('G', Material.GOLD_BLOCK);
            r.setIngredient('D', Material.DIAMOND);
            r.setIngredient('E', Material.ENDER_PEARL);
            r.setIngredient('X', Material.DROPPER);
            r.setIngredient('A', Material.AMETHYST_BLOCK);
            Bukkit.addRecipe(r);
            List<String> bad = LuckyTable.problems(weights());
            if (!bad.isEmpty()) plugin.relay().admin("lucky blocks stay closed: " + String.join("; ", bad));
        }
        Bukkit.getScheduler().runTaskTimer(plugin, this::verify, 1200, 1200);
        Bukkit.getScheduler().runTaskTimer(plugin, this::seen, 40, 40);
        Bukkit.getScheduler().runTaskTimer(plugin, this::payAll, 1, 1);
        Bukkit.getScheduler().runTaskTimer(plugin, () -> { if (unsaved) save(); }, 20, 20);
        // chunks that were loaded before this plugin listened (spawn, force-loaded ones): their looks are checked once
        Bukkit.getScheduler().runTask(plugin, () -> {
            boolean adopted = false;
            for (World w : Bukkit.getWorlds()) for (ItemDisplay d : w.getEntitiesByClass(ItemDisplay.class)) adopted |= adopt(d);
            if (adopted) save();
        });
        testHooks();
    }

    private void testHooks() {
        var t = plugin.testHooks();
        t.state("lucky", a -> {
            List<Map<String, Object>> l = new ArrayList<>();
            for (String k : blocks) {
                Block b = block(k);
                String[] v = k.split(":");
                l.add(Map.of("world", v[0], "x", Integer.parseInt(v[1]), "y", Integer.parseInt(v[2]), "z", Integer.parseInt(v[3]),
                        "look", b != null && findLook(b) != null, "looks", b == null ? 0 : looks(b).size(),
                        "block", b == null ? "" : b.getType().getKey().getKey()));
            }
            List<Map<String, Object>> m = new ArrayList<>();
            mobs.forEach((id, opener) -> {
                if (Bukkit.getEntity(id) instanceof Mob mob) m.add(Map.of("type", mob.getType().getKey().getKey(),
                        "opener", opener.toString(), "target", mob.getTarget() == null ? "" : mob.getTarget().getName(),
                        "armour", mob.getEquipment().getChestplate() == null ? "" : mob.getEquipment().getChestplate().getType().getKey().getKey(),
                        "powered", mob instanceof Creeper c && c.isPowered(), "valid", mob.isValid()));
            });
            Map<String, Object> tal = new LinkedHashMap<>();
            tallies.forEach((id, x) -> tal.put(x.name, Map.of("opened", x.opened, "best", x.best == null ? "" : x.best)));
            return Map.of("blocks", l, "recipe", Bukkit.getRecipe(recipeKey) != null, "problems", LuckyTable.problems(weights()),
                    "mobs", m, "recent", List.copyOf(recent), "tally", tal, "spinning", spinning.size(),
                    "owed", debts.all().stream().map(d -> d.name() + " " + d.pick() + " " + debts.phase(d.id()).name().toLowerCase()).toList());
        });
        t.state("lucky-item", a -> {                       // `state lucky-item <player> [n]`
            String[] v = a.trim().split("\\s+");
            Player p = Bukkit.getPlayerExact(v[0]);
            if (p != null) {
                ItemStack s = item();
                s.setAmount(v.length > 1 ? Integer.parseInt(v[1]) : 1);
                p.getInventory().addItem(s);
            }
            return Map.of("given", p != null);
        });
        t.state("lucky-next", a -> {                       // `state lucky-next <outcome>[:parts|ammo|grenades]`
            forced = a.trim().isEmpty() ? null : a.trim();
            return Map.of("next", forced == null ? "" : forced);
        });
        t.state("lucky-place", a -> {                      // `state lucky-place x y z`: a registered lucky block, no player
            String[] v = a.trim().split("\\s+");
            Block b = Bukkit.getWorlds().get(0).getBlockAt(Integer.parseInt(v[0]), Integer.parseInt(v[1]), Integer.parseInt(v[2]));
            b.setType(BASE);
            blocks.add(key(b));
            look(b);
            save();
            return Map.of("placed", key(b));
        });
        t.state("lucky-around", a -> {                     // `state lucky-around x y z r [player]`: what an outcome left
            String[] v = a.trim().split("\\s+");
            World w = Bukkit.getWorlds().get(0);
            Location c = new Location(w, Double.parseDouble(v[0]) + 0.5, Double.parseDouble(v[1]) + 0.5, Double.parseDouble(v[2]) + 0.5);
            double r = Double.parseDouble(v[3]);
            Map<String, Integer> items = new java.util.TreeMap<>(), ents = new java.util.TreeMap<>();
            for (Entity e : w.getNearbyEntities(c, r, r, r)) {
                if (e instanceof org.bukkit.entity.Item it) items.merge(it.getItemStack().getType().getKey().getKey(), it.getItemStack().getAmount(), Integer::sum);
                else if (!(e instanceof Player)) ents.merge(e.getType().getKey().getKey(), 1, Integer::sum);
            }
            List<String> fx = new ArrayList<>();
            Player p = v.length > 4 ? Bukkit.getPlayerExact(v[4]) : null;
            Map<String, Integer> inv = new java.util.TreeMap<>();
            if (p != null) {
                for (PotionEffect pe : p.getActivePotionEffects()) fx.add(pe.getType().getKey().getKey() + ":" + pe.getAmplifier());
                for (ItemStack it : p.getInventory().getContents())
                    if (it != null && !it.getType().isAir()) inv.merge(it.getType().getKey().getKey(), it.getAmount(), Integer::sum);
            }
            return Map.of("items", items, "entities", ents, "effects", fx, "inv", inv);
        });
        t.reset("lucky", () -> {
            for (String k : List.copyOf(blocks)) {
                Block b = block(k);
                if (b != null) removeLook(b);
            }
            blocks.clear();
            for (Spin s : List.copyOf(spinning)) cut(s);
            debts.clear();
            lastOpened.clear();
            tallies.clear();
            for (UUID id : List.copyOf(mobs.keySet())) {
                Entity e = Bukkit.getEntity(id);
                if (e != null) e.remove();
            }
            mobs.clear();
            recent.clear();
            forced = null;
            save();
        });
    }

    HangGlider glider() { return glider; }

    Elevators elevators() { return elevators; }

    boolean on() {
        return plugin.settings().on("lucky-blocks.enabled") && !plugin.settings().qolWorlds().isEmpty();
    }

    int num(String key, int dflt) {
        return plugin.settings().merged().getInt("lucky-blocks." + key, dflt);
    }

    /** The table, the private file's if it has one, else the shipped one (in config order). */
    Map<String, Integer> weights() {
        Map<String, Integer> out = new LinkedHashMap<>();
        ConfigurationSection t = section("lucky-blocks.table");
        if (t != null) for (String k : t.getKeys(false)) out.put(k, t.getInt(k));
        return out;
    }

    private ConfigurationSection section(String path) {
        var c = plugin.settings().merged();
        ConfigurationSection own = c.getConfigurationSection(path);
        if (own != null && !own.getKeys(false).isEmpty()) return own;
        return c.getDefaults() == null ? own : c.getDefaults().getConfigurationSection(path);
    }

    // ------------------------------------------------------------------ the item

    ItemStack item() {
        ItemStack s = new ItemStack(BASE);
        s.editMeta(m -> {
            m.displayName(Component.text("Lucky Block", Brand.EMBER).decoration(TextDecoration.ITALIC, false));
            m.lore(List.of(Component.text("place it, break it by hand · a gamble: loot, a trap or a jackpot", Brand.IRON)
                    .decoration(TextDecoration.ITALIC, false)));
            m.setItemModel(MODEL);                                     // client/icons: the lucky block look
            m.getPersistentDataContainer().set(tag, PersistentDataType.BYTE, (byte) 1);
        });
        return s;
    }

    boolean isLuckyItem(ItemStack s) {
        return s != null && s.getType() == BASE && s.hasItemMeta()
                && s.getItemMeta().getPersistentDataContainer().has(tag, PersistentDataType.BYTE);
    }

    private static String key(Block b) {
        return b.getWorld().getName() + ":" + b.getX() + ":" + b.getY() + ":" + b.getZ();
    }

    private static Block block(String k) {
        String[] v = k.split(":");
        World w = Bukkit.getWorld(v[0]);
        return w == null ? null : w.getBlockAt(Integer.parseInt(v[1]), Integer.parseInt(v[2]), Integer.parseInt(v[3]));
    }

    /** A registered lucky block that is still wool. */
    boolean isLucky(Block b) {
        return b.getType() == BASE && blocks.contains(key(b));
    }

    // ------------------------------------------------------------------ discovery
    @EventHandler
    void onJoin(PlayerJoinEvent e) {
        if (debts.owes(e.getPlayer().getUniqueId())) backAt.put(e.getPlayer().getUniqueId(), Bukkit.getCurrentTick() + BACK_TICKS);
        if (on()) e.getPlayer().discoverRecipe(recipeKey);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onCraft(CraftItemEvent e) {
        if (isLuckyItem(e.getRecipe().getResult()) && e.getWhoClicked() instanceof Player p)
            plugin.hints().offerAfterScreen(p, "lucky-block", seconds());
    }

    // the owner's friends need the next step spelled out (owner 2026-12-21): each hint once, at the moment it helps.
    // 1. at a crafting table with gold blocks on them: the recipe in words (it is also in the recipe book)
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onOpenTable(org.bukkit.event.inventory.InventoryOpenEvent e) {
        if (on() && e.getInventory().getType() == org.bukkit.event.inventory.InventoryType.WORKBENCH
                && e.getPlayer() instanceof Player p && plugin.settings().play(p.getWorld())
                && p.getInventory().contains(Material.GOLD_BLOCK))
            plugin.hints().offerChat(p, "lucky-recipe", "hint-lucky-recipe");   // too long for the action bar: chat wraps
    }

    // 2. near someone's placed lucky block: what it is and where the recipe is
    private void seen() {
        if (blocks.isEmpty()) return;
        for (String k : blocks) {
            Block b = block(k);
            if (b == null || !b.getWorld().isChunkLoaded(b.getX() >> 4, b.getZ() >> 4)) continue;
            Location c = b.getLocation().add(0.5, 0.5, 0.5);
            ItemDisplay d = findLook(b);
            if (d != null) d.setBrightness(light(b));
            if (!on()) continue;
            for (Player p : b.getWorld().getNearbyPlayers(c, 6))
                if (!plugin.hints().seen(p, "lucky-block") && !plugin.hints().seen(p, "lucky-seen") && sees(p, b))
                    plugin.hints().offer(p, "lucky-seen");
        }
    }

    /** Can the player see a face of it? (A ray to its centre would stop at the block itself.) */
    private static boolean sees(Player p, Block b) {
        Location c = b.getLocation().add(0.5, 0.5, 0.5);
        for (Vector off : new Vector[]{new Vector(0, 0.52, 0), new Vector(0.52, 0, 0), new Vector(-0.52, 0, 0),
                new Vector(0, 0, 0.52), new Vector(0, 0, -0.52)})
            if (p.hasLineOfSight(c.clone().add(off))) return true;
        return false;
    }

    private TagResolver seconds() {
        return Placeholder.unparsed("s", Integer.toString(num("cooldown-seconds", 10)));
    }

    // ------------------------------------------------------------------ place
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onPlace(BlockPlaceEvent e) {
        if (!isLuckyItem(e.getItemInHand())) return;
        Block b = e.getBlockPlaced();
        if (!on() || !plugin.settings().play(b.getWorld())) {
            e.setCancelled(true);
            plugin.messenger().send(e.getPlayer(), "lucky-block-world", Messenger.Channel.ACTIONBAR);
            return;
        }
        blocks.add(key(b));
        look(b);
        save();
        plugin.hints().offer(e.getPlayer(), "lucky-block", seconds());
        plugin.testHooks().log("SMPLUCKY", Map.of("event", "placed", "player", e.getPlayer().getName(), "x", b.getX(), "y", b.getY(), "z", b.getZ()));
    }

    // a plain block placed where a stale record sits (a /setblock replaced the lucky block) is no lucky block
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onPlainPlace(BlockPlaceEvent e) {
        if (isLuckyItem(e.getItemInHand()) || !blocks.remove(key(e.getBlockPlaced()))) return;
        removeLook(e.getBlockPlaced());                                // or the look would claim the plain block (adopt)
        save();
    }

    // ------------------------------------------------------------------ break = open
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onBreakCheck(BlockBreakEvent e) {
        if (!isLucky(e.getBlock())) return;
        Player p = e.getPlayer();
        if (!LuckyTable.problems(weights()).isEmpty() || !on()) {
            e.setCancelled(true);
            plugin.messenger().send(p, "lucky-block-closed", Messenger.Channel.ACTIONBAR);
            return;
        }
        if (debts.owes(p.getUniqueId())) {                             // one at a time: the last one isn't paid yet
            e.setCancelled(true);
            plugin.messenger().send(p, "lucky-block-owed", Messenger.Channel.ACTIONBAR);
            return;
        }
        long wait = LuckyTable.waitMillis(lastOpened.get(p.getUniqueId()), plugin.clock().millis(), num("cooldown-seconds", 10) * 1000L);
        if (wait > 0) {
            e.setCancelled(true);
            plugin.messenger().send(p, "lucky-block-wait", Messenger.Channel.ACTIONBAR,
                    Placeholder.unparsed("s", Long.toString((wait + 999) / 1000)));
            plugin.testHooks().log("SMPLUCKY", Map.of("event", "wait", "player", p.getName(), "ms", wait));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onBreak(BlockBreakEvent e) {
        Block b = e.getBlock();
        if (!isLucky(b)) return;
        e.setDropItems(false);                                         // it never drops itself: no dupes, silk touch or not
        e.setExpToDrop(0);
        blocks.remove(key(b));
        removeLook(b);
        Player p = e.getPlayer();
        lastOpened.put(p.getUniqueId(), plugin.clock().millis());
        String pick = forced != null ? forced : LuckyTable.roll(dice, weights(), unavailable());
        forced = null;
        if (pick == null) { save(); return; }
        Debt debt = new Debt(UUID.randomUUID().toString(), p.getUniqueId(), p.getName(), key(b), exact(pick, dice));
        debts.opened(debt);
        save();                                                        // one write: the block is gone, its result is owed
        Location at = b.getLocation().add(0.5, 0.5, 0.5);
        plugin.testHooks().log("SMPLUCKY", Map.of("event", "rolled", "player", p.getName(), "outcome", pick));
        opening(p, at, debt);
    }

    /** The result with everything about it decided (core/LuckyPick): what the strip shows, says and pays. */
    String exact(String pick, Random r) {
        return LuckyPick.complete(pick, r, stock).toString();
    }

    private static final List<String> TOOLS = List.of("diamond_pickaxe", "diamond_axe", "diamond_shovel", "diamond_sword"), DISCS = new ArrayList<>(),
            TRIMS = new ArrayList<>();
    static {
        for (Material m : Material.values()) {
            if (m.isLegacy()) continue;
            if (m.name().startsWith("MUSIC_DISC_")) DISCS.add(m.getKey().getKey());
            if (m.name().endsWith("_ARMOR_TRIM_SMITHING_TEMPLATE")) TRIMS.add(m.getKey().getKey());
        }
    }

    private final LuckyPick.Stock stock = new LuckyPick.Stock() {
        @Override public List<int[]> loot(String id) {
            return lootOf(id).values().stream().toList();
        }

        @Override public List<String> any(String kind) {
            return switch (kind) {
                case "tool" -> TOOLS;
                case "disc" -> DISCS;
                case "trim" -> TRIMS;
                case "guns" -> List.of("parts", "ammo", "grenades");
                case "cars" -> List.of("part", "wheels", "service");
                case "gadget" -> gadgets();
                case "ammo" -> ammoKinds();
                case "grenade" -> Grenades.KINDS;
                case "car-part" -> List.of("chassis", "engine", "body");
                default -> List.of();
            };
        }

        @Override public int count(String kind) {
            return kind.equals("disc") ? num("discs", 2) : num("guns.grenades", 3);
        }

        @Override public String tier(String of, java.util.random.RandomGenerator r) {
            return LuckyBlocks.this.tier("lucky-blocks." + of + ".tiers", r);
        }
    };

    /** The words for a result, the same ones for the card and the line in chat. */
    private Map<String, String> words(LuckyPick k) {
        Map<String, String> v = new HashMap<>();
        var c = plugin.settings().merged();
        switch (k.key()) {
            case "books" -> v.put("n", "" + num("books", 3));
            case "discs" -> v.put("n", "" + k.with().size() / 2);
            case "tool" -> {
                v.put("item", k.with().get(0).replace('_', ' '));
                v.put("n", "" + num("tool-diamonds", 3));
            }
            case "guns-parts" -> v.put("tier", k.with().get(0).substring(1));
            case "guns-ammo" -> {
                v.put("n", "" + num("guns.ammo", 64));
                String set = c.getString("guns.ammo." + k.with().get(0) + ".name");   // (an inline default would skip the shipped layer)
                v.put("kind", set != null ? set : k.with().get(0) + " rounds");
            }
            case "guns-grenades" -> {
                Map<String, Integer> kinds = new java.util.TreeMap<>();
                k.with().forEach(g -> kinds.merge(g, 1, Integer::sum));
                v.put("n", "" + k.with().size());
                v.put("kinds", String.join(" + ", kinds.entrySet().stream().map(e -> e.getValue() + " " + e.getKey()).toList()));
            }
            case "cars-part" -> v.put("part", plugin.cars().parts().label(k.with().get(0)).toLowerCase(java.util.Locale.ROOT));
            case "cars-wheels" -> { v.put("n", "" + num("cars.wheels", 4)); v.put("seats", "" + num("cars.seats", 2)); }
            case "cars-service" -> { v.put("n", "" + num("cars.tyres", 2)); v.put("kits", "" + num("cars.repair-kits", 2)); }
            case "gadget-elevators" -> v.put("n", "" + num("elevators", 2));
            case "zombies" -> v.put("s", "" + num("mob-seconds", 60));
            default -> {
                for (int i = 0; i < Math.min(2, k.with().size()); i++) v.put(i == 0 ? "n" : "m", k.with().get(i));
            }
        }
        return v;
    }

    /** A plain text from config.yml with the result's words in it ("lucky-name-" for the card, "lucky-what-" for everybody). */
    String text(String prefix, String pick) {
        LuckyPick k = LuckyPick.of(pick);
        String t = plugin.settings().messages().getOrDefault(prefix + k.key(), k.id());
        for (var e : words(k).entrySet()) t = t.replace("<" + e.getKey() + ">", e.getValue());
        return t;
    }

    /** The line in chat about a result. */
    private void tell(Player p, LuckyPick k) {
        say(p, "lucky-" + k.key(), words(k).entrySet().stream().map(e -> (TagResolver) Placeholder.unparsed(e.getKey(), e.getValue())).toArray(TagResolver[]::new));
    }

    Set<String> unavailable() {
        Set<String> out = new HashSet<>();
        if (!plugin.guns().survival()) out.add("guns");                // only where guns are crafted (the smp)
        if (!plugin.cars().on()) out.add("cars");                      // only where cars are built
        if (gadgets().isEmpty()) out.add("gadget");
        if (plugin.loaders() == null || !plugin.loaders().on()) out.add("loader");
        return out;
    }

    static String idOf(String pick) { return LuckyDebts.outcome(pick); }

    // ------------------------------------------------------------------ the opening (the CS2-case moment)

    /**
     * The block rises a little and spins, faster at first, slowing as it nears the reveal; the glow flickers through the
     * tier colours with a tick each change, the ticks spacing out like a wheel coming to rest, last the near miss, then
     * the real tier. Then the reveal. The result was rolled before this started.
     */
    private void opening(Player p, Location at, Debt debt) {
        Tier tier = LuckyTable.tier(idOf(debt.pick()));
        boolean strip = reel.start(p, debt);
        int total = strip ? reel.ticks() : Math.max(10, num("opening-ticks", 36));
        // change times: gaps grow from 1 to ~6 ticks (a wheel slowing down); the last two are the near miss + the result
        List<Integer> when = new ArrayList<>();
        for (double t = 0, gap = 1; t < total - 4; t += gap, gap *= 1.22) when.add((int) Math.round(t));
        when.add(total - 4);
        List<Tier> colours = LuckyTable.spin(tier, when.size(), rnd);
        ItemStack model = new ItemStack(BASE);
        model.editMeta(m -> m.setItemModel(MODEL));
        ItemDisplay d = at.getWorld().spawn(at, ItemDisplay.class, x -> {
            x.setItemStack(model);
            x.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
            x.setPersistent(false);
            x.setGlowing(true);
            x.setGlowColorOverride(GLOW.get(colours.get(0)));
            x.setBrightness(new org.bukkit.entity.Display.Brightness(15, 15));
            x.setInterpolationDuration(2);
            x.setTeleportDuration(2);
        });
        Spin spin = new Spin(p, at, debt, d, new org.bukkit.scheduler.BukkitTask[1]);
        spinning.add(spin);
        float[] angle = {0};
        int[] t = {0}, next = {0};
        long began = System.nanoTime();
        spin.task()[0] = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            // the strip runs by the opener's clock: on a server that falls behind, its result must not come late
            int now = strip ? Math.max(t[0]++, (int) ((System.nanoTime() - began) / 50_000_000L)) : t[0]++;
            if (strip) reel.tick(p, now);
            // the block can go early (its chunk unloaded, an op's /kill): without a strip to finish, that ends the show;
            // the result was rolled at the break and is owed all the same
            if (!d.isValid()) {
                if (!strip || now >= total) settle(spin);
                return;
            }
            float k = now / (float) total;
            angle[0] += (float) (0.9 * (1 - k) + 0.08);                // spins fast, slows to a crawl
            float rise = 0.35f * Math.min(1, now / 8f);
            float shake = now > total - 6 ? 0 : 0.03f * (float) Math.sin(now * 2.7);
            d.setInterpolationDelay(0);
            d.setTransformation(new Transformation(new Vector3f(shake, rise, -shake), new AxisAngle4f(angle[0], 0, 1, 0),
                    new Vector3f(0.8f + 0.1f * k, 0.8f + 0.1f * k, 0.8f + 0.1f * k), new AxisAngle4f()));
            while (next[0] < when.size() && when.get(next[0]) <= now) {
                Tier c = colours.get(next[0]);
                d.setGlowColorOverride(GLOW.get(c));
                boolean last = next[0] == when.size() - 1;
                Sound tick = last ? Sound.BLOCK_NOTE_BLOCK_BELL : Sound.BLOCK_NOTE_BLOCK_HAT;
                float pitch = last ? 1.0f : 1.2f + 0.6f * next[0] / when.size();
                if (!strip) at.getWorld().playSound(at, tick, 0.9f, pitch);
                else for (Player o : at.getNearbyPlayers(16)) if (o != p) o.playSound(at, tick, 0.9f, pitch);   // the opener hears the strip's
                plugin.testHooks().log("SMPLUCKY", Map.of("event", "spin", "player", p.getName(), "tier", c.name().toLowerCase(),
                        "tick", now, "sound", tick.key().value()));
                next[0]++;
            }
            if (now >= total) settle(spin);
        }, 0, 1);
    }

    /** Ends the show without a reveal; what it was about stays owed. */
    private void cut(Spin spin) {
        if (!spinning.remove(spin)) return;
        if (spin.task()[0] != null) spin.task()[0].cancel();
        spin.display().remove();
    }

    /** The show is over: the reveal, then the result (with a strip, traps leave a moment to read it). */
    private void settle(Spin spin) {
        if (!spinning.contains(spin)) return;
        cut(spin);
        Debt d = spin.debt();
        Tier tier = LuckyTable.tier(idOf(d.pick()));
        boolean strip = reel.reveal(spin.player(), d);
        reveal(spin.player(), spin.at(), tier, !strip);
        if (strip && tier == Tier.TRAP) {
            Bukkit.getScheduler().runTaskLater(plugin, () -> debts.due(d.id()), Math.max(0, num("trap-delay-ticks", 10)));
        } else {
            debts.due(d.id());
            pay(d);
        }
    }

    /** The opener asked to skip the strip: the same result, now. */
    void skip(Player p, String debtId) {
        for (Spin s : List.copyOf(spinning))
            if (s.player().equals(p) && s.debt().id().equals(debtId)) settle(s);
    }

    /** Server stop: the shows end, everything owed is in lucky.yml already and is paid when its opener is back. */
    void shutdown() {
        for (Spin spin : List.copyOf(spinning)) cut(spin);
    }

    // ------------------------------------------------------------------ paying what is owed

    private void payAll() {
        if (debts.all().isEmpty()) return;
        Set<UUID> served = new HashSet<>();
        for (Debt d : debts.all()) if (served.add(d.player())) pay(d);  // oldest first, one per player and tick
    }

    /** Pays a debt if its opener is there for it; else it waits (payAll asks again every tick). */
    private void pay(Debt d) {
        Player p = Bukkit.getPlayer(d.player());
        if (p == null || Bukkit.getCurrentTick() < backAt.getOrDefault(d.player(), 0)) return;
        if (debts.unchecked(d.id())) { look(d); return; }
        String[] v = d.block().split(":");
        World w = Bukkit.getWorld(v[0]);
        Location at = w == null ? null : new Location(w, Integer.parseInt(v[1]) + 0.5, Integer.parseInt(v[2]) + 0.5, Integer.parseInt(v[3]) + 0.5);
        boolean near = p.getWorld().equals(w) && p.getLocation().distanceSquared(at) <= NEAR * NEAR && at.isChunkLoaded();
        LuckyDebts.Pay how = debts.ask(d.id(), new LuckyDebts.Where(true, !p.isDead(), plugin.settings().play(p.getWorld()), near, standing(p) && !visiting(p)));
        if (how == LuckyDebts.Pay.WAIT) return;
        String pick = exact(d.pick(), dice);                           // (owed since before the details were rolled along: now)
        boolean late = backAt.remove(d.player()) != null;
        if (how == LuckyDebts.Pay.AT_PLAYER) at = beside(p);
        if (late) {                                                    // they never saw the reveal: it comes with the result
            plugin.messenger().send(p, "lucky-waited", Messenger.Channel.CHAT);
            reveal(p, at, LuckyTable.tier(idOf(d.pick())), true);
        }
        if (debts.paid(d.id())) open(p, at, pick);                 // hands it out, then writes the file without the debt
    }

    /**
     * On dry ground, on their own feet: where a trap can do its work. Looked up in the world, not asked from the client
     * (its "on ground" is only its word). In a boat, in the air, in water or on a ladder nothing springs, but it waits.
     */
    private static boolean standing(Player p) {
        if (p.isDead() || p.isInsideVehicle() || p.isGliding() || p.isInWater() || p.isInLava() || p.isSleeping()
                || p.getGameMode() == org.bukkit.GameMode.SPECTATOR) return false;
        return p.getWorld().hasCollisionsIn(p.getBoundingBox().expand(-0.01, 0, -0.01).shift(0, -0.2, 0));
    }

    /**
     * In somebody else's base nothing is paid at their feet: a trap would dig there, and what falls down they couldn't pick
     * up. It comes when they are out (the block itself was outside: in there they can't open one).
     */
    private boolean visiting(Player p) {
        return plugin.bases() != null && plugin.bases().guard().stranger(p);
    }

    /** A free cell next to the player, for what is handed over where they are. */
    private static Location beside(Player p) {
        Block feet = p.getLocation().getBlock();
        BlockFace f = p.getFacing();
        for (BlockFace side : new BlockFace[]{f, BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST}) {
            Block b = feet.getRelative(side);
            if ((b.isEmpty() || b.isReplaceable()) && !b.isLiquid() && b.getRelative(BlockFace.DOWN).getType().isSolid()) return b.getLocation().add(0.5, 0.5, 0.5);
        }
        return p.getLocation().add(0, 0.5, 0);
    }

    /**
     * A debt from before the last start: if that was a crash, the world may be older than lucky.yml and still have the
     * block. So its place is loaded, look displays included, before anything is paid; adopt() makes a block that is back a
     * lucky block again and drops the debt.
     */
    private void look(Debt d) {
        if (!looking.add(d.id())) return;
        String[] v = d.block().split(":");
        World w = Bukkit.getWorld(v[0]);
        if (w == null) { looking.remove(d.id()); return; }              // that world isn't there (yet): it stays owed
        int cx = Integer.parseInt(v[1]) >> 4, cz = Integer.parseInt(v[3]) >> 4;
        w.addPluginChunkTicket(cx, cz, plugin);
        int[] left = {600};
        Bukkit.getScheduler().runTaskTimer(plugin, task -> {
            boolean ready = w.isChunkLoaded(cx, cz) && w.getChunkAt(cx, cz).isEntitiesLoaded();
            if (!ready && --left[0] > 0) return;
            task.cancel();
            looking.remove(d.id());
            if (ready) {
                boolean adopted = false;
                for (ItemDisplay x : looks(w.getBlockAt(Integer.parseInt(v[1]), Integer.parseInt(v[2]), Integer.parseInt(v[3])))) adopted |= adopt(x);
                if (adopted) save();
                debts.checked(d.id());
            }
            w.removePluginChunkTicket(cx, cz, plugin);
        }, 1, 1);
    }

    /** The burst and the sound in the tier's colour. title: the tier across the opener's screen (the strip has its own). */
    private void reveal(Player p, Location at, Tier tier, boolean title) {
        World w = at.getWorld();
        Color c = GLOW.get(tier);
        w.spawnParticle(Particle.DUST, at, tier.ordinal() >= Tier.RARE.ordinal() ? 90 : 40, 0.5, 0.5, 0.5,
                new Particle.DustOptions(c, 1.6f));
        if (tier == Tier.JACKPOT) w.spawnParticle(Particle.TOTEM_OF_UNDYING, at, 120, 0.4, 0.8, 0.4, 0.5);
        if (tier == Tier.EPIC) w.spawnParticle(Particle.END_ROD, at, 40, 0.3, 0.6, 0.3, 0.08);
        Sound sound = switch (tier) {
            case TRAP -> Sound.ENTITY_ELDER_GUARDIAN_CURSE;
            case COMMON -> Sound.ENTITY_ITEM_PICKUP;
            case UNCOMMON -> Sound.BLOCK_NOTE_BLOCK_CHIME;
            case RARE -> Sound.ENTITY_PLAYER_LEVELUP;
            case EPIC -> Sound.UI_TOAST_CHALLENGE_COMPLETE;
            case JACKPOT -> Sound.ITEM_TOTEM_USE;
        };
        // loudness measured (DECISIONS.md § Lucky block reel): the totem at 1 was louder than an explosion, the curse no louder than being hit
        float volume = switch (tier) { case TRAP -> 0.8f; case COMMON -> 0.6f; case JACKPOT -> 0.7f; default -> 1f; };
        float pitch = tier == Tier.TRAP ? 1.4f : tier == Tier.COMMON ? 0.8f : 1.2f;
        for (Player o : at.getNearbyPlayers(16)) if (title || o != p) o.playSound(at, sound, volume, pitch);
        if (!title && p.isOnline()) p.playSound(p, sound, volume, pitch);    // the strip is on their screen: heard wherever they went
        int heard = 0;
        if (tier == Tier.JACKPOT)                                      // the whole server hears a jackpot
            for (Player o : Bukkit.getOnlinePlayers()) { o.playSound(o, Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.6f, 1f); heard++; }
        if (p.isOnline()) {
            Component head = plugin.messenger().render("lucky-tier-" + tier.name().toLowerCase(), Messenger.Channel.ACTIONBAR);
            // the tier alone, big, in its colour; what it was follows in chat a moment later
            if (head != null && title) p.showTitle(Title.title(head, Component.empty(),
                    Title.Times.times(Duration.ZERO, Duration.ofMillis(2500), Duration.ofMillis(600))));
            plugin.testHooks().log("SMPLUCKY", Map.of("event", "reveal", "player", p.getName(), "tier", tier.name().toLowerCase(),
                    "title", head == null ? "" : plain(head), "sound", sound.key().value(), "heard", heard));
        }
    }

    /** Hands the result out. The debt is off the books already; the file loses it right after, in the same tick. */
    private void open(Player p, Location at, String pick) {
        String id = idOf(pick);
        String detail;
        try {
            LuckyPick k = LuckyPick.of(pick);
            detail = run(p, at, k);
            tell(p, k);
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.SEVERE, "lucky block " + id + " for " + p.getName() + " failed", ex);
            detail = "failed";
        }
        Tally tl = tallies.computeIfAbsent(p.getUniqueId(), u -> new Tally(p.getName()));
        tl.name = p.getName();
        tl.opened++;
        if (LuckyTable.better(id, tl.best)) tl.best = id;
        save();
        String line = p.getName() + " at " + at.getWorld().getName() + " " + at.getBlockX() + " " + at.getBlockY() + " " + at.getBlockZ()
                + ": " + LuckyTable.tier(id).name().toLowerCase() + " " + id + (detail.isEmpty() ? "" : " (" + detail + ")");
        plugin.getLogger().info("lucky block: " + line);               // every result is logged
        recent.addFirst(line);
        while (recent.size() > RECENT) recent.removeLast();
        if (LuckyTable.announced(id)) announce(p, id, text("lucky-what-", pick));
        if (p.isOnline() && !plugin.hints().seen(p, "lucky-after"))     // after their first: where the rest is explained
            Bukkit.getScheduler().runTaskLater(plugin, () -> { if (p.isOnline()) plugin.hints().offer(p, "lucky-after"); }, 80);
        if (reel.watches(p) && !plugin.hints().seen(p, "lucky-reel"))                // once: how to skip it, where to turn it off
            Bukkit.getScheduler().runTaskLater(plugin, () -> { if (p.isOnline()) plugin.hints().offer(p, "lucky-reel"); }, 140);
        plugin.testHooks().log("SMPLUCKY", Map.of("event", "opened", "player", p.getName(), "outcome", id, "detail", detail,
                "tier", LuckyTable.tier(id).name().toLowerCase(), "x", at.getBlockX(), "y", at.getBlockY(), "z", at.getBlockZ()));
    }

    private void announce(Player p, String id, String what) {
        String key = LuckyTable.kind(id) == LuckyTable.Kind.JACKPOT ? "lucky-announce-jackpot" : "lucky-announce-odd";
        for (Player o : Bukkit.getOnlinePlayers())
            plugin.messenger().send(o, key, Messenger.Channel.CHAT, Placeholder.unparsed("player", p.getName()), Placeholder.unparsed("what", what));
        plugin.relay().lucky(p.getName(), id);
    }

    /** Does the outcome, exactly as {@code k} has it; returns a short detail for the log ("" = nothing to add). */
    private String run(Player p, Location at, LuckyPick k) {
        World w = at.getWorld();
        String id = k.id();
        switch (id) {
            case "metals", "food", "pearls", "diamonds", "coal", "netherite", "totem" -> { return loot(at, k); }
            case "books" -> {
                int n = num("books", 3);
                for (int i = 0; i < n; i++) drop(at, Bukkit.getItemFactory().enchantWithLevels(new ItemStack(Material.BOOK), 30, false, rnd));
                return n + " books";
            }
            case "discs" -> {
                for (String item : k.with()) drop(at, new ItemStack(Material.matchMaterial(item)));
                return String.join(", ", k.with());
            }
            case "tool" -> {
                String tool = k.with().get(0);
                drop(at, Bukkit.getItemFactory().enchantWithLevels(new ItemStack(Material.matchMaterial(tool)), 30, false, rnd));
                int d = num("tool-diamonds", 3);
                if (d > 0) drop(at, new ItemStack(Material.DIAMOND, d));
                return tool;
            }
            case "guns" -> { return guns(at, k); }
            case "cars" -> { return cars(at, k); }
            case "gadget" -> { return gadget(at, k); }
            case "loader" -> {
                drop(at, plugin.loaders().item());
                return "chunk loader";
            }
            case "sheep" -> {
                DyeColor[] colours = DyeColor.values();
                for (int i = 0; i < colours.length; i++) {
                    double a = 2 * Math.PI * i / colours.length;
                    DyeColor c = colours[i];
                    Location l = standable(at.clone().add(Math.cos(a) * 2.5, -0.5, Math.sin(a) * 2.5), at.clone().add(0, -0.5, 0));
                    Sheep sh = TestGuard.trusted(Sheep.class, () -> w.spawn(l, Sheep.class, s -> {
                        s.setColor(c);
                        s.getPersistentDataContainer().set(GIFT, org.bukkit.persistence.PersistentDataType.BYTE, (byte) 1);
                    }));
                    // the test plot has no mobs: there they are a visit (they leave like trap mobs); in the season they stay
                    if (plugin.settings().testPlot(w)) visit(sh, p);
                }
                return colours.length + " sheep";
            }
            case "confetti" -> {
                confetti(at);
                return "";
            }
            case "dead-bush" -> {
                Block b = at.getBlock();
                if (b.isEmpty() || b.isReplaceable()) {
                    b.setType(Material.CHEST);
                    if (b.getState() instanceof Chest c) c.getBlockInventory().setItem(13, new ItemStack(Material.DEAD_BUSH));
                } else {
                    drop(at, new ItemStack(Material.CHEST));
                    drop(at, new ItemStack(Material.DEAD_BUSH));
                }
                return "";
            }
            case "zombies" -> {
                for (int i = 0; i < 3; i++) {
                    double a = 2 * Math.PI * i / 3 + rnd.nextDouble();
                    Location l = standable(p.getLocation().add(Math.cos(a) * 2.5, 0, Math.sin(a) * 2.5), p.getLocation());
                    hunt(TestGuard.trusted(Zombie.class, () -> l.getWorld().spawn(l, Zombie.class, this::dress)), p);   // the opener's world: they may have left the block's
                }
                return "";
            }
            case "creeper" -> {
                Vector ahead = p.getLocation().getDirection().setY(0);
                if (ahead.lengthSquared() < 1e-4) ahead = new Vector(0, 0, 1);
                Location l = standable(p.getLocation().add(ahead.normalize().multiply(3)), p.getLocation());
                hunt(TestGuard.trusted(Creeper.class, () -> l.getWorld().spawn(l, Creeper.class, cr -> cr.setPowered(true))), p);
                return "";
            }
            case "blind" -> {
                p.addPotionEffect(new PotionEffect(PotionEffectType.BLINDNESS, 15 * 20, 0));
                p.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 15 * 20, 1));
                return "";
            }
            case "launch" -> {
                launch(p);
                return "";
            }
            case "lava", "cage", "pit" -> {
                center(p);
                Block feet = p.getLocation().getBlock();
                int changed = switch (id) {
                    case "lava" -> {
                        // sunk into the ground around you: at foot level it would flow in and flood the gap too
                        BlockFace f = p.getFacing();
                        Block floor = feet.getRelative(BlockFace.DOWN);
                        yield fill(floor, contained(floor, LuckyTable.lavaRing(f.getModX(), f.getModZ())), Material.LAVA, true);
                    }
                    case "cage" -> fill(feet, LuckyTable.cage(), Material.IRON_BARS, false);
                    default -> {
                        int depth = Math.max(3, num("pit-depth", 10));
                        int dug = fill(feet, LuckyTable.pitShaft(depth), Material.AIR, true);
                        yield dug + fill(feet, LuckyTable.pitWater(depth), Material.WATER, true);
                    }
                };
                return changed + " blocks";
            }
            case "tnt" -> {
                TestGuard.trusted(TNTPrimed.class, () -> p.getWorld().spawn(p.getLocation(), TNTPrimed.class, x -> {
                    x.setFuseTicks(num("tnt-fuse-ticks", 50));
                    x.setSource(p);
                }));
                return "";
            }
            default -> throw new IllegalArgumentException("unknown lucky outcome " + id);
        }
    }

    private void say(Player p, String key, TagResolver... v) {
        plugin.messenger().send(p, key, Messenger.Channel.CHAT, v);
    }

    /** The items of a plain outcome ({@code lucky-blocks.loot.<id>}) and how many of each: [min, max], in config order. */
    private Map<Material, int[]> lootOf(String id) {
        Map<Material, int[]> out = new LinkedHashMap<>();
        ConfigurationSection s = section("lucky-blocks.loot." + id);
        if (s != null) for (String item : s.getKeys(false)) {
            Material m = Material.matchMaterial(item);
            List<Integer> r = s.getIntegerList(item);
            if (m == null || r.isEmpty()) plugin.getLogger().warning("lucky-blocks.loot." + id + "." + item + " is not an item with [min, max]");
            else out.put(m, new int[]{r.get(0), r.get(r.size() - 1)});
        }
        return out;
    }

    private String loot(Location at, LuckyPick k) {
        List<String> got = new ArrayList<>();
        int i = 0;
        for (Material m : lootOf(k.id()).keySet()) {
            int n = k.number(i++);
            for (int left = n; left > 0; left -= m.getMaxStackSize()) drop(at, new ItemStack(m, Math.min(left, m.getMaxStackSize())));
            got.add(n + " " + m.getKey().getKey());
        }
        return String.join(", ", got);
    }

    private void drop(Location at, ItemStack it) {
        if (it != null && !it.getType().isAir()) at.getWorld().dropItemNaturally(at, it);
    }

    /** The parts a "gun parts" result of a tier has: what that tier's guns need, and a stock. */
    List<String> gunParts(String tier) {
        List<String> parts = new ArrayList<>(plugin.gunsmith().tierParts(tier));
        if (!parts.contains("stock")) parts.add("stock");
        return parts;
    }

    /** Gun parts for one tier, a stack of one ammo kind, or grenades (never a finished gun: owner 2026-12-21). */
    private String guns(Location at, LuckyPick k) {
        switch (k.shape()) {
            case "ammo" -> {
                int n = num("guns.ammo", 64);
                drop(at, plugin.guns().ammo(k.with().get(0), n));
                return n + " " + k.with().get(0) + " ammo";
            }
            case "grenades" -> {
                for (String g : k.with()) drop(at, plugin.grenades().item(g, 1));
                return String.join(", ", k.with());
            }
            default -> {
                List<String> parts = gunParts(k.with().get(0));
                for (String part : parts) drop(at, plugin.gunsmith().part(part, 1));
                return k.with().get(0) + " parts: " + String.join(", ", parts);
            }
        }
    }

    /**
     * Car parts (owner 2026-12-26), never a finished car: one big part of a tier, a set of wheels and seats, or what
     * keeps a car running (tyres and repair kits).
     */
    private String cars(Location at, LuckyPick k) {
        CarParts parts = plugin.cars().parts();
        switch (k.shape()) {
            case "wheels" -> {
                int wheels = num("cars.wheels", 4), seats = num("cars.seats", 2);
                drop(at, parts.part("wheel", wheels));
                drop(at, parts.part("seat", seats));
                return wheels + " wheel, " + seats + " seat";
            }
            case "service" -> {
                int tyres = num("cars.tyres", 2), kits = num("cars.repair-kits", 2);
                drop(at, parts.part(CarParts.TYRE, tyres));
                drop(at, parts.part(CarParts.KIT, kits));
                return tyres + " tyre, " + kits + " repair_kit";
            }
            default -> {
                drop(at, parts.part(k.with().get(0), 1));
                return k.with().get(0);
            }
        }
    }

    /** Our own small items that are switched on here (owner 2026-12-26: a way to find out they exist). */
    private List<String> gadgets() {
        List<String> out = new ArrayList<>();
        if (glider.on()) out.add("glider");
        if (plugin.radios().on()) out.add("radio");
        if (elevators.on()) out.add("elevators");
        return out;
    }

    private String gadget(Location at, LuckyPick k) {
        drop(at, switch (k.shape()) {
            case "glider" -> glider.item();
            case "radio" -> plugin.radios().item(1);
            default -> elevators.item().asQuantity(num("elevators", 2));
        });
        return k.shape();
    }

    /** A tier (t1, t2, t3) by the weights in the section at {@code path}. */
    private String tier(String path, java.util.random.RandomGenerator rnd) {
        ConfigurationSection t = section(path);
        Map<String, Integer> w = new LinkedHashMap<>();
        if (t != null) for (String k : t.getKeys(false)) w.put(k, t.getInt(k));
        int total = w.values().stream().mapToInt(Integer::intValue).sum();
        if (total <= 0) return "t1";
        int r = rnd.nextInt(total);
        for (Map.Entry<String, Integer> e : w.entrySet()) if ((r -= e.getValue()) < 0) return e.getKey();
        return "t1";
    }

    /** Ammo kinds a survival player can craft (guns.ammo entries with a recipe). */
    List<String> ammoKinds() {
        ConfigurationSection a = section("guns.ammo");
        List<String> out = new ArrayList<>();
        if (a != null) for (String k : a.getKeys(false)) if (a.contains(k + ".recipe")) out.add(k);
        if (out.isEmpty() && a != null) out.addAll(a.getKeys(false));
        return out;
    }

    // ------------------------------------------------------------------ odd + bad helpers

    private void confetti(Location at) {
        World w = at.getWorld();
        w.playSound(at, Sound.ENTITY_FIREWORK_ROCKET_TWINKLE, 1.2f, 1f);
        w.playSound(at, Sound.ENTITY_PLAYER_LEVELUP, 0.8f, 1.6f);
        int[] left = {20};
        Bukkit.getScheduler().runTaskTimer(plugin, task -> {
            if (--left[0] < 0) { task.cancel(); return; }
            for (int i = 0; i < 12; i++) {
                Color c = Color.fromRGB(rnd.nextInt(0xffffff));
                w.spawnParticle(Particle.DUST, at.clone().add(rnd.nextGaussian() * 0.8, 1 + rnd.nextDouble() * 2, rnd.nextGaussian() * 0.8),
                        1, new Particle.DustOptions(c, 1.4f));
            }
            w.spawnParticle(Particle.TOTEM_OF_UNDYING, at.clone().add(0, 1, 0), 8, 0.6, 0.6, 0.6, 0.3);
        }, 0, 2);
    }

    private void dress(Zombie z) {
        z.setAdult();
        z.setShouldBurnInDay(false);                                   // a trap works at noon too
        z.setCanPickupItems(false);
        var eq = z.getEquipment();
        Material[] set = {Material.LEATHER_HELMET, Material.LEATHER_CHESTPLATE, Material.LEATHER_LEGGINGS, Material.LEATHER_BOOTS};
        EquipmentSlot[] slots = {EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET};
        for (int i = 0; i < set.length; i++) {
            ItemStack piece = new ItemStack(set[i]);
            piece.editMeta(LeatherArmorMeta.class, m -> m.setColor(Color.fromRGB(0xE8B730)));   // lucky-block gold
            eq.setItem(slots[i], piece);
            eq.setDropChance(slots[i], 0f);
        }
        eq.setItemInMainHand(null);
    }

    /** A trap mob: tagged with its opener, after them, gone after mob-seconds. */
    private void hunt(Mob mob, Player p) {
        if (!visit(mob, p)) return;
        mob.setTarget(p);
    }

    /** Tagged with its opener (drops nothing, hurts nobody else), gone after mob-seconds. False when the spawn was
     *  refused (nothing to tag). */
    private boolean visit(Mob mob, Player p) {
        if (mob == null || !mob.isValid()) return false;
        mob.getPersistentDataContainer().set(mobKey, PersistentDataType.STRING, p.getUniqueId().toString());
        mob.setPersistent(false);
        mobs.put(mob.getUniqueId(), p.getUniqueId());
        UUID id = mob.getUniqueId();
        Bukkit.getScheduler().runTaskLater(plugin, () -> leave(id), num("mob-seconds", 60) * 20L);
        return true;
    }

    private void leave(UUID id) {
        mobs.remove(id);
        Entity e = Bukkit.getEntity(id);
        if (e != null && e.isValid()) {
            e.getWorld().spawnParticle(Particle.POOF, e.getLocation().add(0, 1, 0), 12, 0.3, 0.5, 0.3, 0.02);
            e.remove();
        }
    }

    private UUID opener(Entity e) {
        UUID id = mobs.get(e.getUniqueId());
        if (id != null) return id;
        String s = e.getPersistentDataContainer().get(mobKey, PersistentDataType.STRING);
        try { return s == null ? null : UUID.fromString(s); } catch (IllegalArgumentException ex) { return null; }
    }

    /** A spot where a mob or sheep can stand: the wanted one if its feet and head are free, else the fallback. */
    private static Location standable(Location want, Location fallback) {
        Block feet = want.getBlock();
        if (feet.isPassable() && feet.getRelative(BlockFace.UP).isPassable() && !feet.isLiquid()) return want;
        Block up = feet.getRelative(BlockFace.UP);
        if (up.isPassable() && up.getRelative(BlockFace.UP).isPassable() && !up.isLiquid()) return up.getLocation().add(0.5, 0, 0.5);
        return fallback.clone();
    }

    private void center(Player p) {
        Location l = p.getLocation();
        Location c = l.getBlock().getLocation().add(0.5, l.getY() - l.getBlockY(), 0.5);
        c.setYaw(l.getYaw());
        c.setPitch(l.getPitch());
        p.teleport(c);
    }

    /**
     * The question "may a trap change these blocks?", asked as an explosion so that whoever protects blocks takes theirs out, as from a
     * real one. Nothing explodes: a listener that hurts, pushes or plays something must let this one pass.
     */
    static final class MayChange extends BlockExplodeEvent {
        MayChange(Block origin, List<Block> blocks) { super(origin, origin.getState(), blocks, 0f, ExplosionResult.DESTROY); }
    }

    /**
     * Sets the shape's cells to {@code to}. Lava and bars only go where nothing stands (air, grass, flowers); the pit
     * also digs (dig = true) but never through bedrock-like blocks or block entities (chests, furnaces, heads), and the
     * blocks other features guard drop out of the list through the explosion event they already watch.
     */
    private int fill(Block origin, List<Cell> cells, Material to, boolean dig) {
        World w = origin.getWorld();
        List<Block> list = new ArrayList<>();
        for (Cell c : cells) {
            Block b = origin.getRelative(c.dx(), c.dy(), c.dz());
            if (b.getY() <= w.getMinHeight()) continue;
            boolean free = b.isEmpty() || b.isReplaceable();
            if (!dig && !free) continue;
            if (dig && !free && (b.getType().getHardness() < 0 || b.getType().getHardness() >= 50
                    || b.getState() instanceof org.bukkit.block.TileState)) continue;
            if (isLucky(b)) continue;
            list.add(b);
        }
        if (list.isEmpty()) return 0;
        MayChange guard = new MayChange(origin, list);
        Bukkit.getPluginManager().callEvent(guard);                     // graves, loaders, elevators, pods take theirs out
        if (guard.isCancelled()) return 0;
        int n = 0;
        for (Block b : guard.blockList()) {
            // a trap deletes what it digs, whatever it is: harsh traps anywhere is the design (owner 12-22, after the
            // skeptic pass had them drop built blocks as items)
            b.setType(to, true);
            n++;
        }
        return n;
    }

    /**
     * The ring cells where lava stays put: the cell itself solid (it is dug out), solid under it, and every side
     * solid or another ring cell, so nothing ever flows out into the world or in onto the player's floor.
     */
    private static List<Cell> contained(Block floor, List<Cell> ring) {
        List<Cell> out = new ArrayList<>();
        for (Cell c : ring) {
            Block b = floor.getRelative(c.dx(), c.dy(), c.dz());
            if (b.getType().isSolid() && b.getRelative(BlockFace.DOWN).getType().isSolid()
                    && b.getRelative(BlockFace.UP).isPassable()) out.add(c);
        }
        // a side only counts as "another ring cell" while that cell really gets lava: a ring cell that is a hole (a
        // trench, a stair down) stays empty, and its neighbours would pour into it. Dropping a cell can unseal the
        // next one, so repeat until nothing changes.
        for (boolean changed = true; changed; ) {
            changed = false;
            Set<String> in = new HashSet<>();
            for (Cell c : out) in.add(c.dx() + ":" + c.dz());
            for (Cell c : List.copyOf(out)) {
                Block b = floor.getRelative(c.dx(), c.dy(), c.dz());
                for (BlockFace f : new BlockFace[]{BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST}) {
                    boolean lava = in.contains((c.dx() + f.getModX()) + ":" + (c.dz() + f.getModZ()));
                    if (!lava && !b.getRelative(f).getType().isSolid()) { out.remove(c); changed = true; break; }
                }
            }
        }
        return out;
    }

    /** Thrown up launch-height blocks; slow falling once the fall has passed its first half, so it scares, not kills. */
    private void launch(Player p) {
        double h = Math.max(2, num("launch-height", 12));
        double start = p.getLocation().getY();
        p.setVelocity(new Vector(0, LuckyTable.launchSpeed(h), 0));
        double[] peak = {start};
        int[] ticks = {0};
        Bukkit.getScheduler().runTaskTimer(plugin, task -> {
            if (!p.isOnline() || p.isDead() || ++ticks[0] > 200) { task.cancel(); return; }
            double y = p.getLocation().getY();
            peak[0] = Math.max(peak[0], y);
            if (ticks[0] > 3 && peak[0] - start > 1 && peak[0] - y >= (peak[0] - start) / 2) {
                p.addPotionEffect(new PotionEffect(PotionEffectType.SLOW_FALLING, 8 * 20, 0));
                plugin.testHooks().log("SMPLUCKY", Map.of("event", "slow-falling", "player", p.getName(), "peak", peak[0] - start));
                task.cancel();
            }
        }, 1, 1);
    }

    // ------------------------------------------------------------------ trap mobs: the opener only, no drops
    @EventHandler(ignoreCancelled = true)
    void onTarget(EntityTargetLivingEntityEvent e) {
        UUID o = opener(e.getEntity());
        if (o != null && e.getTarget() != null && !o.equals(e.getTarget().getUniqueId())) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    void onMobHit(EntityDamageByEntityEvent e) {
        UUID o = opener(e.getDamager());
        if (o != null && !o.equals(e.getEntity().getUniqueId())) e.setCancelled(true);   // bystanders + other mobs
    }

    @EventHandler
    void onMobDeath(EntityDeathEvent e) {
        if (opener(e.getEntity()) == null) return;
        e.getDrops().clear();
        e.setDroppedExp(0);
        mobs.remove(e.getEntity().getUniqueId());
    }

    @EventHandler(priority = EventPriority.HIGH)
    void onMobExplode(EntityExplodeEvent e) {
        if (opener(e.getEntity()) != null) e.blockList().clear();      // the charged creeper hurts, breaks nothing
    }

    @EventHandler
    void onQuit(PlayerQuitEvent e) {                                  // the hunt ends when the opener leaves
        UUID id = e.getPlayer().getUniqueId();
        for (Spin s : List.copyOf(spinning)) if (s.player().getUniqueId().equals(id)) cut(s);
        debts.left(id);                                                // loot or trap: it is there when they are back
        backAt.remove(id);
        for (Map.Entry<UUID, UUID> m : List.copyOf(mobs.entrySet())) if (m.getValue().equals(id)) leave(m.getKey());
    }

    @EventHandler
    void onEntitiesLoad(EntitiesLoadEvent e) {                        // a restart mid-hunt: the leftovers go
        boolean adopted = false;
        for (Entity en : e.getEntities()) {
            if (en.getPersistentDataContainer().has(mobKey, PersistentDataType.STRING) && !mobs.containsKey(en.getUniqueId())) en.remove();
            else if (en instanceof ItemDisplay d) adopted |= adopt(d);
        }
        if (adopted) save();
    }

    /**
     * lucky.yml is written at every change, the world only at its next save: after a crash the world can be older
     * than the file. A look that comes back over its wool block without a record (the block was opened after the last
     * world save) is that block again: without this it would be plain wool in a lucky block's clothes, 113 iron that
     * no break ever opens. A look without its wool goes. Players can't make or move a look, so it is a safe witness.
     */
    private boolean adopt(ItemDisplay d) {
        String k = d.getPersistentDataContainer().get(lookKey, PersistentDataType.STRING);
        if (k == null || blocks.contains(k) || broken) return false;
        Block b = block(k);
        if (b == null || !b.getWorld().equals(d.getWorld()) || b.getType() != BASE) {
            d.remove();
            return false;
        }
        blocks.add(k);
        debts.blockIsBack(k);                                          // so it was never opened: nothing is owed for it
        plugin.getLogger().warning("lucky block at " + k + " was in the world but not in lucky.yml (a crash rolled the world back): it is a lucky block again");
        return true;
    }

    // ------------------------------------------------------------------ nothing but a player's break takes it
    private boolean guarded(Block b) { return isLucky(b); }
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

    // ------------------------------------------------------------------ the look
    private void look(Block b) {
        if (findLook(b) != null) return;
        ItemStack model = new ItemStack(BASE);
        model.editMeta(m -> {
            m.setItemModel(MODEL);
            m.displayName(Component.text("Lucky Block"));              // the client's look-at panel names the block by it
        });
        b.getWorld().spawn(b.getLocation().add(0.5, 0.5, 0.5), ItemDisplay.class, d -> {
            d.setItemStack(model);
            d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
            d.setTransformation(new Transformation(new Vector3f(), new AxisAngle4f(), new Vector3f(1.004f, 1.004f, 1.004f), new AxisAngle4f()));
            d.setPersistent(true);
            d.setBrightness(light(b));
            d.getPersistentDataContainer().set(lookKey, PersistentDataType.STRING, key(b));
        });
    }

    /**
     * The look sits inside the wool, where the light is 0 (it would render black): it takes the light of its brightest
     * open neighbour instead, like a real block's faces, so it is dark at night and in caves and bright by a torch.
     */
    private static org.bukkit.entity.Display.Brightness light(Block b) {
        int block = 0, sky = 0;
        for (BlockFace f : new BlockFace[]{BlockFace.UP, BlockFace.DOWN, BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST}) {
            Block n = b.getRelative(f);
            block = Math.max(block, n.getLightFromBlocks());
            sky = Math.max(sky, n.getLightFromSky());
        }
        return new org.bukkit.entity.Display.Brightness(block, sky);
    }

    private ItemDisplay findLook(Block b) {
        List<ItemDisplay> l = looks(b);
        return l.isEmpty() ? null : l.get(0);
    }

    /** Every look display that belongs to this block (one, unless something went wrong). */
    private List<ItemDisplay> looks(Block b) {
        List<ItemDisplay> out = new ArrayList<>();
        if (!b.getWorld().isChunkLoaded(b.getX() >> 4, b.getZ() >> 4)) return out;
        for (ItemDisplay d : b.getWorld().getNearbyEntitiesByType(ItemDisplay.class, b.getLocation().add(0.5, 0.5, 0.5), 0.8))
            if (key(b).equals(d.getPersistentDataContainer().get(lookKey, PersistentDataType.STRING))) out.add(d);
        return out;
    }

    private void removeLook(Block b) {
        ItemDisplay d = findLook(b);
        if (d != null) d.remove();
    }

    /** A record whose block is gone some other way (/setblock, a wiped world) is dropped; a missing look comes back. */
    private void verify() {
        boolean changed = false;
        for (String k : List.copyOf(blocks)) {
            Block b = block(k);
            if (b == null || !b.getWorld().isChunkLoaded(b.getX() >> 4, b.getZ() >> 4)) continue;
            if (b.getType() != BASE) {
                blocks.remove(k);
                removeLook(b);
                changed = true;
            } else if (findLook(b) == null) {
                look(b);
            }
        }
        if (changed) save();
    }

    @EventHandler
    void onChunkLoad(ChunkLoadEvent e) {
        String w = e.getWorld().getName();
        int cx = e.getChunk().getX(), cz = e.getChunk().getZ();
        for (String k : blocks) {
            String[] v = k.split(":");
            if (v[0].equals(w) && Integer.parseInt(v[1]) >> 4 == cx && Integer.parseInt(v[3]) >> 4 == cz) {
                Bukkit.getScheduler().runTask(plugin, this::verify);
                return;
            }
        }
    }

    // ------------------------------------------------------------------ admin (/smppolish lucky)

    /** What ops read: the honest odds by tier and outcome, the tallies (most opened first), the last results. */
    List<String> report() {
        List<String> out = new ArrayList<>();
        Map<String, Integer> w = weights();
        List<String> bad = LuckyTable.problems(w);
        out.add(bad.isEmpty() ? "lucky blocks: open · " + blocks.size() + " placed" : "lucky blocks CLOSED: " + String.join("; ", bad));
        StringBuilder tiers = new StringBuilder("odds by tier:");
        LuckyTable.tierChances(w).forEach((t, pct) -> tiers.append(' ').append(t.name().toLowerCase()).append(' ').append(pct).append('%'));
        out.add(tiers.toString());
        StringBuilder each = new StringBuilder("each:");
        w.forEach((id, pct) -> each.append(' ').append(id).append(' ').append(pct).append('%'));
        out.add(each.toString());
        List<Tally> by = new ArrayList<>(tallies.values());
        by.sort((a, b) -> Integer.compare(b.opened, a.opened));
        for (Tally t : by.subList(0, Math.min(15, by.size())))
            out.add("  " + t.name + ": " + t.opened + " opened · best " + (t.best == null ? "-" : LuckyTable.tier(t.best).name().toLowerCase() + " " + t.best));
        for (String r : List.copyOf(recent).subList(0, Math.min(10, recent.size()))) out.add("  · " + r);
        return out;
    }

    // ------------------------------------------------------------------ persistence
    private void load() {
        SafeYaml.Loaded loaded = SafeYaml.load(file, plugin.getLogger());
        if (loaded.broken()) {
            broken = true;
            plugin.relay().admin("lucky: " + loaded.note());
            return;
        }
        YamlConfiguration y = loaded.yaml();
        blocks.addAll(y.getStringList("blocks"));
        ConfigurationSection owed = y.getConfigurationSection("owed");
        if (owed != null) for (String k : owed.getKeys(false)) {
            try {
                String pick = owed.getString(k + ".pick", "");
                if (!LuckyTable.OUTCOMES.containsKey(idOf(pick)) || owed.getString(k + ".block", "").split(":").length != 4) throw new IllegalArgumentException(pick);
                debts.load(new Debt(k, UUID.fromString(owed.getString(k + ".player", "")), owed.getString(k + ".name", "?"), owed.getString(k + ".block"), pick));
            } catch (IllegalArgumentException ex) {
                plugin.getLogger().warning("lucky.yml: unreadable debt " + k + " (dropped): " + ex.getMessage());
                plugin.relay().admin("lucky: an opened block's result in lucky.yml can't be read (" + k + "), nobody gets it");
            }
        }
        ConfigurationSection t = y.getConfigurationSection("tally");
        if (t != null) for (String k : t.getKeys(false)) {
            try {
                Tally x = new Tally(t.getString(k + ".name", "?"));
                x.opened = t.getInt(k + ".opened");
                x.best = t.getString(k + ".best");
                tallies.put(UUID.fromString(k), x);
            } catch (IllegalArgumentException ex) {
                plugin.getLogger().warning("lucky.yml: unreadable tally " + k + " (dropped)");
            }
        }
    }

    private void save() {
        if (broken) return;
        YamlConfiguration y = new YamlConfiguration();
        y.set("blocks", List.copyOf(blocks));
        tallies.forEach((id, x) -> {
            y.set("tally." + id + ".name", x.name);
            y.set("tally." + id + ".opened", x.opened);
            if (x.best != null) y.set("tally." + id + ".best", x.best);
        });
        for (Debt d : debts.all()) {
            y.set("owed." + d.id() + ".player", d.player().toString());
            y.set("owed." + d.id() + ".name", d.name());
            y.set("owed." + d.id() + ".block", d.block());
            y.set("owed." + d.id() + ".pick", d.pick());
        }
        try {
            SafeYaml.save(y, file);
            unsaved = false;
        } catch (IOException ex) {
            unsaved = true;                                            // or what was paid would still be owed after a restart
            plugin.getLogger().log(Level.SEVERE, "could not save " + file, ex);
        }
    }

    static String plain(Component c) {
        return PlainTextComponentSerializer.plainText().serialize(c);
    }
}
