package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.MailRules;
import fun.cuzzilla.smp.polish.core.MailRules.Box;
import fun.cuzzilla.smp.polish.core.MailRules.Delivery;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.input.TextDialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import java.io.File;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.Statistic;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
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
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.RecipeChoice;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.inventory.meta.BookMeta;
import org.bukkit.persistence.PersistentDataType;

/**
 * Mailboxes (owner, 2026-12-21): a crafted mailbox block you place at your base. Anyone else right-clicks it, writes a
 * short letter (a dialog; it arrives as a written book) and/or puts items in, and sends; the owner gets a ping (and a
 * "you've got mail" line on their next login) and is the only one who can take mail out.
 * <p>
 * The mail belongs to the player, not the block: one mailbox per player; breaking it (only its owner can) gives the
 * item back and the mail waits, placing it elsewhere moves the mailbox. Underneath it is a plain smooth stone block (no
 * container, so hoppers, comparators and droppers see nothing); its look is a model in the client's built-in pack worn
 * by an item display (flag up while there's mail the owner hasn't opened), like the chunk loader's.
 * <p>
 * Dupe safety: a send is all-or-nothing (it only goes in when everything fits, and the parcel slots are emptied in the
 * same tick); items in an unsent parcel go back to the sender when the screen closes (also on quit and death); the
 * owner's view is take-only; one live view per owner (like /vault); the file is written right after every send and at
 * most every 2 s after takes, then the players' data is saved too, so a crash can't leave an item in both places.
 * Explosions, pistons, endermen and fire can't touch the block. Season worlds + the test plot (Settings.play).
 */
final class Mailboxes implements Listener {
    static final NamespacedKey MODEL = new NamespacedKey("smp", "mailbox");
    static final NamespacedKey MODEL_FULL = new NamespacedKey("smp", "mailbox_full");
    static final Material BASE = Material.SMOOTH_STONE;
    static final int PARCEL = 9;                      // parcel slots in the sender's screen (row 1); row 2 = buttons
    static final int SEND_SLOT = 13;

    /** The owner's take-only view. One per owner, shared if they somehow open it twice. */
    static final class OwnerHolder implements InventoryHolder {
        final UUID owner;
        Inventory inv;
        OwnerHolder(UUID owner) { this.owner = owner; }
        @Override public Inventory getInventory() { return inv; }
    }

    /** A sender's parcel: who it's for, at which mailbox, with which letter (null = none). */
    static final class ParcelHolder implements InventoryHolder {
        final UUID sender, owner;
        final String boxKey, letter;
        Inventory inv;
        ParcelHolder(UUID sender, UUID owner, String boxKey, String letter) {
            this.sender = sender; this.owner = owner; this.boxKey = boxKey; this.letter = letter;
        }
        @Override public Inventory getInventory() { return inv; }
    }

    /** A sender who opened the letter dialog: which mailbox (checked again when they answer). */
    private record Writing(UUID owner, String boxKey, long at) {}

    private final SmpPolish plugin;
    private final File file;
    private final NamespacedKey tag, recipeKey, lookKey, buttonKey;
    private final Map<String, Box> boxes = new LinkedHashMap<>();
    private final Map<UUID, ItemStack[]> stored = new HashMap<>();
    private final Map<UUID, List<Delivery>> unseen = new HashMap<>();
    private final Map<String, List<String>> unreadable = new HashMap<>();
    private final Map<UUID, OwnerHolder> open = new HashMap<>();
    private final Map<UUID, ParcelHolder> parcels = new HashMap<>();
    private final Map<UUID, Writing> writing = new HashMap<>();
    private final Set<UUID> takeOwners = new HashSet<>();     // owners whose takes wait for the debounced save
    private final Map<UUID, Long> justPlaced = new HashMap<>();  // the placing click's repeat must not open it
    private final Set<String> receipts = new java.util.LinkedHashSet<>();   // server mail whose sender may ask again
    private boolean saveQueued, broken;

    Mailboxes(SmpPolish plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "mailboxes.yml");
        this.tag = new NamespacedKey(plugin, "mailbox");
        this.recipeKey = new NamespacedKey(plugin, "mailbox");
        this.lookKey = new NamespacedKey(plugin, "mailbox-look");
        this.buttonKey = new NamespacedKey(plugin, "mailbox-button");
        load();
        if (on()) {
            Bukkit.removeRecipe(recipeKey);
            ShapedRecipe r = new ShapedRecipe(recipeKey, item());
            r.shape("III", "IBI", " F ");
            r.setIngredient('I', Material.IRON_INGOT);
            r.setIngredient('B', Material.BARREL);
            r.setIngredient('F', new RecipeChoice.MaterialChoice(Tag.WOODEN_FENCES));
            Bukkit.addRecipe(r);
        }
        Bukkit.getScheduler().runTaskTimer(plugin, this::verify, 1200, 1200);
        Bukkit.getScheduler().runTaskTimer(plugin, this::firstDayHints, 1200, 1200);
        hooks();
    }

    /** A mailbox change of this player that waits for its save (takes are debounced), or a parcel open (chest shops
     *  wait for it: plan § 5.6 H-29). */
    boolean pendingFor(UUID u) {
        return takeOwners.contains(u) || parcels.containsKey(u) || open.containsKey(u);
    }

    private boolean on() {
        return plugin.settings().on("mailbox.enabled") && !plugin.settings().qolWorlds().isEmpty();
    }

    private int size() { return 9 * Math.max(1, Math.min(6, plugin.settings().merged().getInt("mailbox.rows", 3))); }
    private int perPlayer() { return Math.max(1, plugin.settings().merged().getInt("mailbox.per-player", 1)); }
    private int letterMax() { return plugin.settings().merged().getInt("mailbox.letter-max", 256); }
    private int letterLines() { return plugin.settings().merged().getInt("mailbox.letter-lines", 8); }
    private double reach() { return plugin.settings().merged().getDouble("mailbox.reach", 6); }

    // ------------------------------------------------------------------ the item
    ItemStack item() {
        ItemStack s = new ItemStack(BASE);
        s.editMeta(m -> {
            m.displayName(Component.text("Mailbox", Brand.GLOW).decoration(TextDecoration.ITALIC, false));
            m.lore(List.of(
                    Component.text("friends right-click it to leave you items + a letter", Brand.IRON).decoration(TextDecoration.ITALIC, false),
                    Component.text("one per player · break it to move it, your mail stays yours", Brand.IRON).decoration(TextDecoration.ITALIC, false)));
            m.setItemModel(MODEL);
            m.getPersistentDataContainer().set(tag, PersistentDataType.BYTE, (byte) 1);
        });
        return s;
    }

    boolean isMailboxItem(ItemStack s) {
        return s != null && s.getType() == BASE && s.hasItemMeta()
                && s.getItemMeta().getPersistentDataContainer().has(tag, PersistentDataType.BYTE);
    }

    /** Registered and still the base block: a stale entry (/setblock, a wiped world) is no mailbox. */
    private Box at(Block b) {
        Box x = boxes.get(key(b));
        return x != null && b.getType() == BASE ? x : null;
    }

    private static String key(Block b) {
        return b.getWorld().getName() + ":" + b.getX() + ":" + b.getY() + ":" + b.getZ();
    }

    private Box boxOf(UUID owner) {
        return MailRules.of(boxes.values(), owner);
    }

    // ------------------------------------------------------------------ discovery
    @EventHandler
    void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        if (on()) p.discoverRecipe(recipeKey);                // the recipe book shows it
        Bukkit.getScheduler().runTaskLater(plugin, () -> {     // "you've got mail" after the welcome lines
            if (!p.isOnline()) return;
            List<Delivery> u = unseen.get(p.getUniqueId());
            if (u == null || u.isEmpty()) return;
            Box b = boxOf(p.getUniqueId());
            if (b == null) plugin.messenger().send(p, "mail-waiting-nobox", Messenger.Channel.CHAT,
                    Placeholder.unparsed("who", MailRules.summary(u)));
            else plugin.messenger().send(p, "mail-waiting", Messenger.Channel.CHAT,
                    Placeholder.unparsed("who", MailRules.summary(u)), Placeholder.unparsed("x", Integer.toString(b.x())),
                    Placeholder.unparsed("y", Integer.toString(b.y())), Placeholder.unparsed("z", Integer.toString(b.z())));
            p.playSound(p.getLocation(), Sound.BLOCK_NOTE_BLOCK_BELL, 0.6f, 1.6f);
            plugin.testHooks().log("SMPMAIL", Map.of("event", "login-notice", "player", p.getName(), "who", MailRules.summary(u)));
        }, 80);
    }

    /**
     * The first-day hint (owner 2026-12-21: "advertised properly but not too in their face"): once a player has been
     * in the season worlds for hint-after-minutes and has no mailbox, one action-bar line, once ever.
     */
    private void firstDayHints() {
        if (!on()) return;
        int after = plugin.settings().merged().getInt("mailbox.hint-after-minutes", 45);
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (!plugin.settings().play(p.getWorld()) || boxOf(p.getUniqueId()) != null || plugin.hints().seen(p, "mailbox")) continue;
            if (p.getStatistic(Statistic.PLAY_ONE_MINUTE) / 1200 >= after) plugin.hints().offer(p, "mailbox");
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onCraft(CraftItemEvent e) {
        if (isMailboxItem(e.getRecipe().getResult()) && e.getWhoClicked() instanceof Player p)
            plugin.hints().offerAfterScreen(p, "mailbox-crafted");
    }

    // ------------------------------------------------------------------ place / break
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onPlainPlace(BlockPlaceEvent e) {
        if (isMailboxItem(e.getItemInHand())) return;
        Box b = boxes.get(key(e.getBlockPlaced()));
        if (b != null) drop(b, "replaced by a plain block");
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onPlace(BlockPlaceEvent e) {
        if (!isMailboxItem(e.getItemInHand())) return;
        Player p = e.getPlayer();
        Block bl = e.getBlockPlaced();
        if (!on() || broken || !plugin.settings().play(bl.getWorld())) {
            e.setCancelled(true);
            plugin.messenger().send(p, "mailbox-world", Messenger.Channel.ACTIONBAR);
            plugin.testHooks().log("SMPMAIL", Map.of("event", "refused", "player", p.getName(), "why", "WORLD"));
            return;
        }
        if (MailRules.place(boxes.values(), p.getUniqueId(), perPlayer()) != MailRules.Verdict.OK) {
            e.setCancelled(true);
            Box mine = boxOf(p.getUniqueId());
            plugin.messenger().send(p, "mailbox-own-limit", Messenger.Channel.ACTIONBAR,
                    Placeholder.unparsed("x", Integer.toString(mine.x())), Placeholder.unparsed("y", Integer.toString(mine.y())),
                    Placeholder.unparsed("z", Integer.toString(mine.z())));
            plugin.testHooks().log("SMPMAIL", Map.of("event", "refused", "player", p.getName(), "why", "OWN_LIMIT"));
            return;
        }
        if (plugin.bases() != null && !plugin.bases().mayPlace(p, bl.getLocation())) {      // somebody else's base
            e.setCancelled(true);
            return;
        }
        Box b = new Box(p.getUniqueId(), p.getName(), bl.getWorld().getName(), bl.getX(), bl.getY(), bl.getZ(),
                MailRules.facing(p.getLocation().getYaw()));
        boxes.put(b.key(), b);
        justPlaced.put(p.getUniqueId(), plugin.clock().millis());
        look(b);
        save();
        List<Delivery> u = unseen.get(p.getUniqueId());
        boolean waiting = u != null && !u.isEmpty() || !empty(current(p.getUniqueId()));
        if (waiting || !plugin.hints().offerChat(p, "mailbox-placed", "hint-mailbox-placed"))          // (one line, not two)
            plugin.messenger().send(p, waiting ? "mailbox-placed-waiting" : "mailbox-placed", Messenger.Channel.CHAT);
        plugin.testHooks().log("SMPMAIL", Map.of("event", "placed", "player", p.getName(), "x", b.x(), "y", b.y(), "z", b.z(),
                "facing", b.facing()));
    }

    // only its owner takes it down (the mail isn't in it: it waits for them either way)
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onBreakGuard(BlockBreakEvent e) {
        Box b = at(e.getBlock());
        if (b == null || e.getPlayer().getUniqueId().equals(b.owner())) return;
        e.setCancelled(true);
        plugin.messenger().send(e.getPlayer(), "mailbox-not-yours", Messenger.Channel.ACTIONBAR, Placeholder.unparsed("owner", b.ownerName()));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onBreak(BlockBreakEvent e) {
        Box b = at(e.getBlock());
        if (b == null) return;
        e.setDropItems(false);
        e.setExpToDrop(0);
        // only the owner picks it up: the drop pops up to a block either way, so a friend standing next to them while they
        // moved it took it (and with it their one mailbox; the e2e lost it to the player 2 blocks away, 2026-12-22)
        UUID owner = e.getPlayer().getUniqueId();
        if (e.getPlayer().getGameMode() != GameMode.CREATIVE)
            e.getBlock().getWorld().dropItemNaturally(e.getBlock().getLocation().add(0.5, 0.5, 0.5), item(), it -> it.setOwner(owner));
        boxes.remove(b.key());
        removeLook(b);
        closeParcelsFor(b.key());
        save();
        plugin.messenger().send(e.getPlayer(), "mailbox-removed", Messenger.Channel.ACTIONBAR);
        plugin.testHooks().log("SMPMAIL", Map.of("event", "broken", "player", e.getPlayer().getName()));
    }

    boolean guarded(Block b) { return at(b) != null; }

    boolean owns(Player p, Block b) {
        Box x = at(b);
        return x != null && x.owner().equals(p.getUniqueId());
    }

    /** A registered mailbox (QoL batch 4 ContainerAccess). */
    boolean isMailbox(Block b) { return at(b) != null; }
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

    @EventHandler
    void onChunkStale(org.bukkit.event.world.ChunkLoadEvent e) {
        String w = e.getWorld().getName();
        int cx = e.getChunk().getX(), cz = e.getChunk().getZ();
        for (Box b : List.copyOf(boxes.values())) {
            if (!b.world().equals(w) || b.x() >> 4 != cx || b.z() >> 4 != cz) continue;
            Bukkit.getScheduler().runTask(plugin, () -> {
                World world = Bukkit.getWorld(b.world());
                if (boxes.get(b.key()) == b && world != null && world.isChunkLoaded(cx, cz)
                        && world.getBlockAt(b.x(), b.y(), b.z()).getType() != BASE) drop(b, "is gone");
                else if (boxes.get(b.key()) == b) look(b);
            });
        }
    }

    /** A mailbox whose block is gone some other way (/setblock, /fill): forgotten (the mail stays its owner's). */
    private void verify() {
        for (Box b : List.copyOf(boxes.values())) {
            World w = Bukkit.getWorld(b.world());
            if (w == null || !w.isChunkLoaded(b.x() >> 4, b.z() >> 4)) continue;
            if (w.getBlockAt(b.x(), b.y(), b.z()).getType() != BASE) drop(b, "is gone");
            else if (findLook(b) == null || findLabel(b) == null) look(b);
        }
        if (!writing.isEmpty()) writing.values().removeIf(x -> plugin.clock().millis() - x.at() > 600_000);
    }

    private void drop(Box b, String why) {
        boxes.remove(b.key());
        removeLook(b);
        closeParcelsFor(b.key());
        save();
        plugin.getLogger().info("mailbox of " + b.ownerName() + " at " + b.key() + " " + why + ": forgotten (mail kept)");
    }

    // ------------------------------------------------------------------ right-click
    @EventHandler(priority = EventPriority.HIGH)
    void onUse(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || e.getClickedBlock() == null) return;
        Box b = at(e.getClickedBlock());
        if (b == null) return;
        Player p = e.getPlayer();
        // sneaking with a block in hand places against it, like any other block
        if (p.isSneaking() && e.getItem() != null && e.getItem().getType().isBlock()) return;
        e.setCancelled(true);
        if (e.getHand() != EquipmentSlot.HAND) return;                  // one open per click, not one per hand
        Long placed = justPlaced.get(p.getUniqueId());
        // the click that placed it repeats while held (and a slow client repeats it late): only a new click opens it
        if (placed != null && plugin.clock().millis() - placed < 1500) return;
        if (broken || !on()) { plugin.messenger().send(p, "mailbox-off", Messenger.Channel.ACTIONBAR); return; }
        if (p.getUniqueId().equals(b.owner())) openOwn(p);
        else startLetter(p, b);
    }

    // ------------------------------------------------------------------ the owner's side
    private void openOwn(Player p) {
        UUID u = p.getUniqueId();
        if (unreadable.containsKey(u.toString())) { plugin.messenger().send(p, "mailbox-off", Messenger.Channel.ACTIONBAR); return; }
        OwnerHolder h = open.computeIfAbsent(u, x -> {
            OwnerHolder nh = new OwnerHolder(x);
            Component title = plugin.messenger().render("mailbox-title-own", Messenger.Channel.ACTIONBAR);
            nh.inv = Bukkit.createInventory(nh, size(), title == null ? Component.text("your mailbox") : title);
            nh.inv.setContents(Arrays.copyOf(stored.getOrDefault(x, new ItemStack[size()]), size()));
            return nh;
        });
        p.openInventory(h.inv);
        p.playSound(p.getLocation(), Sound.BLOCK_BARREL_OPEN, 0.6f, 1.2f);
        List<Delivery> was = unseen.remove(u);
        if (was != null && !was.isEmpty()) {
            Box b = boxOf(u);
            if (b != null) look(b);                                          // flag down
            save();
        }
        plugin.testHooks().log("SMPMAIL", Map.of("event", "opened-own", "player", p.getName()));
    }

    /** The live contents: the open view if there is one, else the stored copy. */
    private ItemStack[] current(UUID u) {
        OwnerHolder h = open.get(u);
        if (h != null) return h.inv.getContents();
        return Arrays.copyOf(stored.getOrDefault(u, new ItemStack[size()]), size());
    }

    private void put(UUID u, ItemStack[] contents) {
        OwnerHolder h = open.get(u);
        if (h != null) h.inv.setContents(contents);
        stored.put(u, Arrays.copyOf(contents, size()));
    }

    private static boolean empty(ItemStack[] items) {
        for (ItemStack it : items) if (it != null && !it.isEmpty()) return false;
        return true;
    }

    // ------------------------------------------------------------------ the sender's side
    /** Step 1: the letter (optional), in a dialog. No items are held while it's open. */
    private void startLetter(Player p, Box b) {
        if (!plugin.settings().play(p.getWorld())) return;
        writing.put(p.getUniqueId(), new Writing(b.owner(), b.key(), plugin.clock().millis()));
        p.playSound(p.getLocation(), Sound.ITEM_BOOK_PAGE_TURN, 0.7f, 1.0f);
        p.showDialog(letterDialog(p, b));
        plugin.testHooks().log("SMPMAIL", Map.of("event", "dialog", "player", p.getName(), "to", b.ownerName()));
    }

    private Dialog letterDialog(Player p, Box b) {
        TagResolver owner = Placeholder.unparsed("owner", b.ownerName());
        Component title = text("mail-dialog-title", owner);
        Component body = text("mail-dialog-body", owner);
        ClickCallback.Options once = ClickCallback.Options.builder().uses(1).lifetime(Duration.ofMinutes(10)).build();
        UUID sender = p.getUniqueId();
        ActionButton items = ActionButton.builder(text("mail-dialog-items", owner)).width(122)
                .action(DialogAction.customClick((view, who) -> answer(sender, view.getText("letter"), true), once)).build();
        ActionButton letterOnly = ActionButton.builder(text("mail-dialog-letter-only", owner)).width(122)
                .action(DialogAction.customClick((view, who) -> answer(sender, view.getText("letter"), false), once)).build();
        ActionButton cancel = ActionButton.builder(text("mail-dialog-cancel", owner)).width(100)
                .action(DialogAction.customClick((view, who) -> answer(sender, null, null), once)).build();
        TextDialogInput letter = DialogInput.text("letter", text("mail-dialog-letter", owner)).width(250)
                .maxLength(letterMax()).multiline(TextDialogInput.MultilineOptions.create(letterLines(), 64)).build();
        return Dialog.create(f -> f.empty()
                .base(DialogBase.builder(title).canCloseWithEscape(true).pause(false)
                        // the client keeps the dialog up until the server answers: "add items…" is answered by the
                        // parcel screen replacing it (vanilla's protocol for that). With CLOSE, the parcel could reach
                        // a slow client while it was still closing the dialog and be lost (found by test_mailbox);
                        // every other answer closes the dialog itself (answer()).
                        .afterAction(DialogBase.DialogAfterAction.WAIT_FOR_RESPONSE)
                        .body(List.of(DialogBody.plainMessage(body, 250))).inputs(List.of(letter)).build())
                .type(DialogType.multiAction(List.of(items, letterOnly), cancel, 2)));
    }

    private Component text(String key, TagResolver... v) {
        Component c = plugin.messenger().render(key, Messenger.Channel.ACTIONBAR, v);
        return c == null ? Component.text(key) : c;
    }

    /**
     * The dialog's answer (also what the test hook calls): withItems true = open the parcel, false = send the letter on
     * its own, null = cancelled. The mailbox is looked up again: it may have gone while they wrote.
     */
    void answer(UUID senderId, String rawLetter, Boolean withItems) {
        Bukkit.getScheduler().runTask(plugin, () -> {
            Writing w = writing.remove(senderId);
            Player s = Bukkit.getPlayer(senderId);
            if (s == null) return;
            Box b = w == null ? null : boxes.get(w.boxKey());
            String letter = MailRules.letter(rawLetter, letterMax(), letterLines());
            if (w != null && withItems != null && b != null && b.owner().equals(w.owner()) && withItems) {
                openParcel(s, b, letter);                                    // replaces the waiting dialog
                return;
            }
            dismiss(s);
            if (w == null || withItems == null) return;
            if (b == null || !b.owner().equals(w.owner())) plugin.messenger().send(s, "mail-gone", Messenger.Channel.ACTIONBAR);
            else if (letter == null) plugin.messenger().send(s, "mail-nothing", Messenger.Channel.ACTIONBAR);
            else deliver(s, b, letter, List.of());
        });
    }

    /**
     * Ends the client's "waiting for response" after a dialog answer that isn't the parcel screen. A clear-dialog alone
     * doesn't: the client only clears real dialog screens (26.3 ClientCommonPacketListenerImpl.clearDialog), and the
     * waiting screen isn't one. A new dialog does replace it (and remembers the screen before), so: an empty dialog,
     * cleared in the same tick; the client lands back in the game without showing it.
     */
    private void dismiss(Player s) {
        s.showDialog(Dialog.create(f -> f.empty()
                .base(DialogBase.builder(Component.empty()).canCloseWithEscape(true).build())
                .type(DialogType.notice())));
        s.closeDialog();
    }

    /** Step 2: the parcel: nine slots, and a Send button that carries the letter. */
    private void openParcel(Player s, Box b, String letter) {
        ParcelHolder old = parcels.get(s.getUniqueId());
        if (old != null) s.closeInventory();                             // returns that parcel's items first
        ParcelHolder h = new ParcelHolder(s.getUniqueId(), b.owner(), b.key(), letter);
        Component title = plugin.messenger().render("mailbox-title-to", Messenger.Channel.ACTIONBAR, Placeholder.unparsed("owner", b.ownerName()));
        h.inv = Bukkit.createInventory(h, 18, title == null ? Component.text("mail for " + b.ownerName()) : title);
        // what to do, on every pane of the button row (the window title only has room for whose mail it is)
        ItemStack pane = button(Material.GRAY_STAINED_GLASS_PANE,
                Component.text("put items in the row above", Brand.TEXT).decoration(TextDecoration.ITALIC, false),
                List.of(Component.text("then press the green Send", Brand.IRON).decoration(TextDecoration.ITALIC, false)));
        for (int i = PARCEL; i < 18; i++) h.inv.setItem(i, pane);
        List<Component> lore = new ArrayList<>();
        lore.add(Component.text("the items above" + (letter == null ? "" : " + your letter"), Brand.IRON).decoration(TextDecoration.ITALIC, false));
        if (letter != null) {
            String first = letter.lines().findFirst().orElse("");
            lore.add(Component.text("\u201c" + (first.length() > 30 ? first.substring(0, 30) + "\u2026" : first) + "\u201d", Brand.TEXT)
                    .decoration(TextDecoration.ITALIC, true));
        }
        lore.add(Component.text("Esc keeps your items", Brand.IRON).decoration(TextDecoration.ITALIC, false));
        h.inv.setItem(SEND_SLOT, button(Material.LIME_STAINED_GLASS_PANE,
                Component.text("Send to " + b.ownerName(), Brand.GLOW).decoration(TextDecoration.ITALIC, false), lore));
        parcels.put(s.getUniqueId(), h);
        s.openInventory(h.inv);
        plugin.testHooks().log("SMPMAIL", Map.of("event", "parcel", "player", s.getName(), "letter", letter != null));
    }

    private ItemStack button(Material m, Component name, List<Component> lore) {
        ItemStack it = new ItemStack(m);
        it.editMeta(meta -> {
            meta.displayName(name);
            meta.lore(lore);
            meta.getPersistentDataContainer().set(buttonKey, PersistentDataType.BYTE, (byte) 1);
        });
        return it;
    }

    private void send(Player s, ParcelHolder h) {
        Box b = boxes.get(h.boxKey);
        if (b == null || !b.owner().equals(h.owner)) {
            plugin.messenger().send(s, "mail-gone", Messenger.Channel.ACTIONBAR);
            s.closeInventory();                                          // gives the parcel back
            return;
        }
        List<ItemStack> items = new ArrayList<>();
        for (int i = 0; i < PARCEL; i++) {
            ItemStack it = h.inv.getItem(i);
            if (it != null && !it.isEmpty()) items.add(it.clone());
        }
        if (items.isEmpty() && h.letter == null) { plugin.messenger().send(s, "mail-nothing", Messenger.Channel.ACTIONBAR); return; }
        if (deliver(s, b, h.letter, items)) {
            for (int i = 0; i < PARCEL; i++) h.inv.setItem(i, null);        // sent: nothing left to give back
            s.closeInventory();
        }
    }

    /**
     * Into the owner's mail, all or nothing: the letter (a written book) and the items go in only if everything fits.
     * The caller empties the parcel slots in the same tick when this returns true.
     */
    private boolean deliver(Player s, Box b, String letter, List<ItemStack> items) {
        if (!MailRules.near(b, s.getWorld().getName(), s.getX(), s.getY(), s.getZ(), reach())) {
            plugin.messenger().send(s, "mail-too-far", Messenger.Channel.ACTIONBAR);
            return false;
        }
        if (unreadable.containsKey(b.owner().toString())) { plugin.messenger().send(s, "mailbox-off", Messenger.Channel.ACTIONBAR); return false; }
        List<ItemStack> all = new ArrayList<>();
        if (letter != null) all.add(book(s.getName(), letter));
        all.addAll(items);
        Inventory tmp = Bukkit.createInventory(null, size());
        ItemStack[] cur = current(b.owner());
        for (int i = 0; i < cur.length; i++) tmp.setItem(i, cur[i] == null ? null : cur[i].clone());
        Map<Integer, ItemStack> left = tmp.addItem(all.stream().map(ItemStack::clone).toArray(ItemStack[]::new));
        if (!left.isEmpty()) {
            plugin.messenger().send(s, "mail-full", Messenger.Channel.ACTIONBAR, Placeholder.unparsed("owner", b.ownerName()));
            plugin.testHooks().log("SMPMAIL", Map.of("event", "full", "player", s.getName(), "to", b.ownerName()));
            return false;
        }
        put(b.owner(), tmp.getContents());
        int count = items.stream().mapToInt(ItemStack::getAmount).sum();
        unseen.computeIfAbsent(b.owner(), k -> new ArrayList<>()).add(new Delivery(s.getName(), count, letter != null, plugin.clock().millis()));
        save();
        s.saveData();
        look(b);                                                            // flag up
        String what = MailRules.what(count, letter == null ? 0 : 1);
        plugin.messenger().send(s, "mail-sent", Messenger.Channel.CHAT, Placeholder.unparsed("owner", b.ownerName()),
                Placeholder.unparsed("what", what));
        s.playSound(s.getLocation(), Sound.ENTITY_ITEM_FRAME_ADD_ITEM, 0.8f, 1.2f);
        Player owner = Bukkit.getPlayer(b.owner());
        if (owner != null) {
            plugin.messenger().send(owner, "mail-arrived", Messenger.Channel.CHAT, Placeholder.unparsed("who", s.getName()),
                    Placeholder.unparsed("what", what));
            owner.playSound(owner.getLocation(), Sound.BLOCK_NOTE_BLOCK_BELL, 0.6f, 1.6f);
            plugin.savePlayer(owner);
        }
        plugin.testHooks().log("SMPMAIL", Map.of("event", "sent", "player", s.getName(), "to", b.ownerName(), "items", count,
                "letter", letter != null, "online", owner != null));
        return true;
    }

    private ItemStack book(String sender, String letter) {
        String when = DateTimeFormatter.ofPattern("MMM d, HH:mm", Locale.ENGLISH)
                .format(Instant.ofEpochMilli(plugin.clock().millis()).atZone(plugin.settings().zone()));
        List<String> pages = MailRules.pages("From " + sender + "\n" + when, letter);
        ItemStack it = new ItemStack(Material.WRITTEN_BOOK);
        it.editMeta(BookMeta.class, m -> {
            m.setTitle("Letter from " + sender);
            m.setAuthor(sender);
            m.setGeneration(BookMeta.Generation.ORIGINAL);
            m.pages(pages.stream().map(t -> (Component) Component.text(t)).toList());
        });
        return it;
    }

    /** Close every parcel screen aimed at a mailbox that just went (their items go back to the senders). */
    private void closeParcelsFor(String boxKey) {
        for (ParcelHolder h : List.copyOf(parcels.values())) {
            if (!h.boxKey.equals(boxKey)) continue;
            Player s = Bukkit.getPlayer(h.sender);
            if (s != null) s.closeInventory();
        }
        // a letter being written for it stays known: its answer finds no mailbox and says so (answer())
    }

    // ------------------------------------------------------------------ clicks
    private static InventoryHolder holder(Inventory inv) {
        return inv == null ? null : inv.getHolder(false);
    }

    @EventHandler(priority = EventPriority.LOW)
    void onClick(InventoryClickEvent e) {
        InventoryHolder top = holder(e.getView().getTopInventory());
        if (top instanceof ParcelHolder h) parcelClick(e, h);
        else if (top instanceof OwnerHolder h) ownerClick(e, h);
    }

    private void parcelClick(InventoryClickEvent e, ParcelHolder h) {
        int raw = e.getRawSlot(), topSize = e.getView().getTopInventory().getSize();
        InventoryAction a = e.getAction();
        if (raw >= PARCEL && raw < topSize) {                                 // the button row
            e.setCancelled(true);
            if (raw == SEND_SLOT && e.getWhoClicked() instanceof Player p && a != InventoryAction.NOTHING)
                Bukkit.getScheduler().runTask(plugin, () -> { if (parcels.get(p.getUniqueId()) == h) send(p, h); });
            return;
        }
        // collecting to the cursor could pull a button pane; a shift-click from below would fill pane stacks: both done by hand
        if (a == InventoryAction.COLLECT_TO_CURSOR) { e.setCancelled(true); return; }
        if (raw >= topSize && a == InventoryAction.MOVE_TO_OTHER_INVENTORY) {
            e.setCancelled(true);
            ItemStack it = e.getCurrentItem();
            if (it == null || it.isEmpty()) return;
            ItemStack moving = it.clone();
            Inventory parcel = h.inv;
            for (int i = 0; i < PARCEL && moving.getAmount() > 0; i++) {       // merge into like stacks, then empty slots
                ItemStack s = parcel.getItem(i);
                if (s != null && s.isSimilar(moving) && s.getAmount() < s.getMaxStackSize()) {
                    int n = Math.min(moving.getAmount(), s.getMaxStackSize() - s.getAmount());
                    s.setAmount(s.getAmount() + n);
                    moving.setAmount(moving.getAmount() - n);
                }
            }
            for (int i = 0; i < PARCEL && moving.getAmount() > 0; i++) {
                ItemStack s = parcel.getItem(i);
                if (s == null || s.isEmpty()) { parcel.setItem(i, moving.clone()); moving.setAmount(0); }
            }
            e.setCurrentItem(moving.getAmount() > 0 ? moving : null);
        }
    }

    private void ownerClick(InventoryClickEvent e, OwnerHolder h) {
        int raw = e.getRawSlot(), topSize = e.getView().getTopInventory().getSize();
        boolean top = raw >= 0 && raw < topSize;
        InventoryAction a = e.getAction();
        boolean ok = switch (a) {
            case PICKUP_ALL, PICKUP_HALF, PICKUP_SOME, PICKUP_ONE, DROP_ALL_SLOT, DROP_ONE_SLOT, COLLECT_TO_CURSOR,
                 DROP_ALL_CURSOR, DROP_ONE_CURSOR, NOTHING -> true;                   // taking, never putting in
            case MOVE_TO_OTHER_INVENTORY -> top;                                       // out of the mail only
            case HOTBAR_SWAP -> !top || swapTargetEmpty(e);                            // swap into an empty hotbar slot = take
            case PLACE_ALL, PLACE_SOME, PLACE_ONE, SWAP_WITH_CURSOR -> !top;
            default -> !top;
        };
        if (!ok) {
            e.setCancelled(true);
            if (e.getWhoClicked() instanceof Player p) plugin.messenger().send(p, "mailbox-take-only", Messenger.Channel.ACTIONBAR);
            return;
        }
        if (top || a == InventoryAction.COLLECT_TO_CURSOR) Bukkit.getScheduler().runTask(plugin, () -> syncTake(h));
    }

    private static boolean swapTargetEmpty(InventoryClickEvent e) {
        int b = e.getHotbarButton();
        ItemStack other = b >= 0 ? e.getWhoClicked().getInventory().getItem(b) : e.getWhoClicked().getInventory().getItemInOffHand();
        return other == null || other.isEmpty();
    }

    @EventHandler(priority = EventPriority.LOW)
    void onDrag(InventoryDragEvent e) {
        InventoryHolder top = holder(e.getView().getTopInventory());
        if (!(top instanceof ParcelHolder) && !(top instanceof OwnerHolder)) return;
        int topSize = e.getView().getTopInventory().getSize(), limit = top instanceof ParcelHolder ? PARCEL : 0;
        for (int raw : e.getRawSlots()) {
            if (raw < topSize && raw >= limit) { e.setCancelled(true); return; }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onClose(InventoryCloseEvent e) {
        InventoryHolder top = holder(e.getInventory());
        if (top instanceof ParcelHolder h) {
            if (parcels.get(h.sender) == h) parcels.remove(h.sender);
            giveBack(e.getPlayer() instanceof Player p ? p : null, h);
        } else if (top instanceof OwnerHolder h) {
            syncTake(h);
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (open.get(h.owner) == h && h.inv.getViewers().isEmpty()) open.remove(h.owner);
            });
        }
    }

    /** An unsent parcel goes back to its sender: into their inventory, the rest at their feet. */
    private void giveBack(Player p, ParcelHolder h) {
        for (int i = 0; i < PARCEL; i++) {
            ItemStack it = h.inv.getItem(i);
            if (it == null || it.isEmpty()) continue;
            h.inv.setItem(i, null);
            if (p == null) continue;
            for (ItemStack rest : p.getInventory().addItem(it).values()) p.getWorld().dropItemNaturally(p.getLocation(), rest);
        }
    }

    /**
     * Dying with a parcel open: the death drops are already counted when the screen closes, so items handed back then
     * would be wiped with the inventory. They go into the drops (or the kept inventory) here instead.
     */
    @EventHandler(priority = EventPriority.LOWEST)
    void onDeath(org.bukkit.event.entity.PlayerDeathEvent e) {
        ParcelHolder h = parcels.remove(e.getPlayer().getUniqueId());
        if (h == null) return;
        for (int i = 0; i < PARCEL; i++) {
            ItemStack it = h.inv.getItem(i);
            if (it == null || it.isEmpty()) continue;
            h.inv.setItem(i, null);
            if (e.getKeepInventory()) e.getDrops().addAll(e.getPlayer().getInventory().addItem(it).values());
            else e.getDrops().add(it);
        }
    }

    @EventHandler
    void onQuit(PlayerQuitEvent e) {
        writing.remove(e.getPlayer().getUniqueId());
        justPlaced.remove(e.getPlayer().getUniqueId());
    }

    private void syncTake(OwnerHolder h) {
        if (open.get(h.owner) != h) return;
        stored.put(h.owner, Arrays.copyOf(h.inv.getContents(), size()));
        takeOwners.add(h.owner);
        if (!saveQueued) {
            saveQueued = true;
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                saveQueued = false;
                save();
                for (UUID u : takeOwners) { Player p = Bukkit.getPlayer(u); if (p != null) plugin.savePlayer(p); }
                takeOwners.clear();
            }, 40);
        }
    }

    // ------------------------------------------------------------------ the look
    private void look(Box b) {
        World w = Bukkit.getWorld(b.world());
        if (w == null || !w.isChunkLoaded(b.x() >> 4, b.z() >> 4)) return;
        List<Delivery> u = unseen.get(b.owner());
        boolean flag = u != null && !u.isEmpty();
        ItemStack model = new ItemStack(BASE);
        model.editMeta(m -> {
            m.setItemModel(flag ? MODEL_FULL : MODEL);
            m.displayName(Component.text("Mailbox"));             // the client's look-at panel names the block by it
        });
        org.bukkit.entity.ItemDisplay d = findLook(b);
        float yaw = b.facing() * 90f;
        if (d == null) {
            w.spawn(new Location(w, b.x() + 0.5, b.y() + 0.5, b.z() + 0.5, yaw, 0), org.bukkit.entity.ItemDisplay.class, nd -> {
                nd.setItemStack(model);
                nd.setItemDisplayTransform(org.bukkit.entity.ItemDisplay.ItemDisplayTransform.NONE);
                nd.setTransformation(new org.bukkit.util.Transformation(new org.joml.Vector3f(), new org.joml.AxisAngle4f(),
                        new org.joml.Vector3f(1.004f, 1.004f, 1.004f), new org.joml.AxisAngle4f()));
                // the display sits inside a solid block, where the light level is 0: without its own light it's black
                nd.setBrightness(new org.bukkit.entity.Display.Brightness(15, 15));
                nd.setPersistent(true);
                nd.getPersistentDataContainer().set(lookKey, PersistentDataType.STRING, b.key());
            });
        } else {
            if (!model.equals(d.getItemStack())) d.setItemStack(model);
            if (d.getBrightness() == null) d.setBrightness(new org.bukkit.entity.Display.Brightness(15, 15));
            if (d.getLocation().getYaw() != yaw) d.setRotation(yaw, 0);
        }
        label(b);
    }

    private org.bukkit.entity.ItemDisplay findLook(Box b) {
        return find(b, org.bukkit.entity.ItemDisplay.class, b.key());
    }

    private org.bukkit.entity.TextDisplay findLabel(Box b) {
        return find(b, org.bukkit.entity.TextDisplay.class, "label:" + b.key());
    }

    private <T extends org.bukkit.entity.Display> T find(Box b, Class<T> type, String id) {
        World w = Bukkit.getWorld(b.world());
        if (w == null || !w.isChunkLoaded(b.x() >> 4, b.z() >> 4)) return null;
        for (T d : w.getNearbyEntitiesByType(type, new Location(w, b.x() + 0.5, b.y() + 1, b.z() + 0.5), 1.2))
            if (id.equals(d.getPersistentDataContainer().get(lookKey, PersistentDataType.STRING))) return d;
        return null;
    }

    private void removeLook(Box b) {
        var d = findLook(b);
        if (d != null) d.remove();
        var t = findLabel(b);
        if (t != null) t.remove();
    }

    /** "X's mailbox" above it, so a visitor knows whose it is. */
    private void label(Box b) {
        World w = Bukkit.getWorld(b.world());
        if (w == null) return;
        Component text = text("mailbox-label", Placeholder.unparsed("owner", b.ownerName()));
        org.bukkit.entity.TextDisplay t = findLabel(b);
        if (t == null) {
            w.spawn(new Location(w, b.x() + 0.5, b.y() + 1.3, b.z() + 0.5), org.bukkit.entity.TextDisplay.class, d -> {
                d.text(text);
                d.setBillboard(org.bukkit.entity.Display.Billboard.CENTER);
                d.setPersistent(true);
                d.setViewRange(0.2f);                                       // ~13 blocks
                d.getPersistentDataContainer().set(lookKey, PersistentDataType.STRING, "label:" + b.key());
            });
        } else if (!text.equals(t.text())) {
            t.text(text);
        }
    }

    // ------------------------------------------------------------------ admin (/smppolish mailboxes)
    List<Box> list() {
        return List.copyOf(boxes.values());
    }

    boolean remove(String key) {
        Box b = boxes.remove(key);
        if (b == null) return false;
        removeLook(b);
        closeParcelsFor(key);
        save();
        return true;
    }

    // ------------------------------------------------------------------ persistence
    private void load() {
        SafeYaml.Loaded loaded = SafeYaml.load(file, plugin.getLogger());
        if (loaded.broken()) {
            broken = true;
            plugin.relay().admin("mailboxes are OFF: " + loaded.note());
            return;
        }
        fromYaml(loaded.yaml(), boxes, stored, unseen, unreadable, plugin.getLogger());
        receipts.addAll(loaded.yaml().getStringList("receipts"));
    }

    static void fromYaml(YamlConfiguration y, Map<String, Box> boxes, Map<UUID, ItemStack[]> stored,
                         Map<UUID, List<Delivery>> unseen, Map<String, List<String>> unreadable, java.util.logging.Logger log) {
        ConfigurationSection s = y.getConfigurationSection("boxes");
        if (s != null) for (String k : s.getKeys(false)) {
            try {
                ConfigurationSection c = s.getConfigurationSection(k);
                Box b = new Box(UUID.fromString(c.getString("owner")), c.getString("owner-name", ""), c.getString("world"),
                        c.getInt("x"), c.getInt("y"), c.getInt("z"), Math.floorMod(c.getInt("facing"), 4));
                boxes.put(b.key(), b);
            } catch (RuntimeException ex) {
                log.log(Level.SEVERE, "unreadable mailbox " + k + " (dropped; the mail is kept)", ex);
            }
        }
        ConfigurationSection m = y.getConfigurationSection("mail");
        if (m != null) for (String k : m.getKeys(false)) {
            List<String> raw = m.getStringList(k);
            try {
                ItemStack[] items = new ItemStack[raw.size()];
                for (int i = 0; i < raw.size(); i++)
                    if (!raw.get(i).isEmpty()) items[i] = ItemStack.deserializeBytes(Base64.getDecoder().decode(raw.get(i)));
                stored.put(UUID.fromString(k), items);
            } catch (RuntimeException ex) {
                unreadable.put(k, new ArrayList<>(raw));
                log.log(Level.SEVERE, "unreadable mail of " + k + " (kept in the file; that mailbox stays shut)", ex);
            }
        }
        ConfigurationSection u = y.getConfigurationSection("unseen");
        if (u != null) for (String k : u.getKeys(false)) {
            try {
                List<Delivery> l = new ArrayList<>();
                for (Map<?, ?> e : u.getMapList(k))
                    l.add(new Delivery(String.valueOf(e.get("sender")), ((Number) e.get("items")).intValue(),
                            Boolean.TRUE.equals(e.get("letter")), ((Number) e.get("at")).longValue()));
                unseen.put(UUID.fromString(k), l);
            } catch (RuntimeException ex) {
                log.log(Level.WARNING, "unreadable unseen-mail list of " + k + " (dropped: only the notice is lost)", ex);
            }
        }
    }

    static YamlConfiguration toYaml(java.util.Collection<Box> boxes, Map<UUID, ItemStack[]> stored,
                                    Map<UUID, List<Delivery>> unseen, Map<String, List<String>> unreadable) {
        YamlConfiguration y = new YamlConfiguration();
        int i = 0;
        for (Box b : boxes) {
            String p = "boxes.b" + i++;
            y.set(p + ".owner", b.owner().toString());
            y.set(p + ".owner-name", b.ownerName());
            y.set(p + ".world", b.world());
            y.set(p + ".x", b.x()); y.set(p + ".y", b.y()); y.set(p + ".z", b.z());
            y.set(p + ".facing", b.facing());
        }
        unreadable.forEach((k, v) -> y.set("mail." + k, v));
        stored.forEach((k, items) -> {
            if (empty(items)) return;
            List<String> l = new ArrayList<>();
            for (ItemStack it : items) l.add(it == null || it.isEmpty() ? "" : Base64.getEncoder().encodeToString(it.serializeAsBytes()));
            y.set("mail." + k, l);
        });
        unseen.forEach((k, l) -> {
            if (l.isEmpty()) return;
            List<Map<String, Object>> out = new ArrayList<>();
            for (Delivery d : l) out.add(Map.of("sender", d.sender(), "items", d.items(), "letter", d.letter(), "at", d.at()));
            y.set("unseen." + k, out);
        });
        return y;
    }

    void save() {
        saved();
    }

    /** As {@link #save}; false = not on disk. */
    private boolean saved() {
        if (broken) return false;
        for (OwnerHolder h : open.values()) stored.put(h.owner, Arrays.copyOf(h.inv.getContents(), size()));
        try {
            YamlConfiguration y = toYaml(boxes.values(), stored, unseen, unreadable);
            if (!receipts.isEmpty()) y.set("receipts", List.copyOf(receipts));
            SafeYaml.save(y, file);
            return true;
        } catch (IOException ex) {
            plugin.getLogger().log(Level.SEVERE, "could not save " + file, ex);
            return false;
        }
    }

    /**
     * From the server itself (a car that came back, docs/CARS-PLAN.md § No car is ever lost): into the owner's mail, all
     * or nothing, wherever they are. True only if they have a mailbox, it all fits, and the mail is on disk.
     */
    boolean deliver(UUID owner, String sender, String letter, List<ItemStack> items) {
        return deliver(owner, sender, letter, items, null);
    }

    /** The same with a receipt: kept with the mail in one write until {@link #forgetReceipt}, so whoever owes the items
     *  can ask again after a crash without sending them twice (a known receipt = delivered already). */
    boolean deliver(UUID owner, String sender, String letter, List<ItemStack> items, String receipt) {
        if (!on() || broken) return false;
        if (receipt != null && receipts.contains(receipt)) return true;
        Box b = boxOf(owner);
        if (b == null || unreadable.containsKey(owner.toString())) return false;
        List<ItemStack> all = new ArrayList<>();
        if (letter != null && !letter.isBlank()) all.add(book(sender, letter));
        all.addAll(items);
        Inventory tmp = Bukkit.createInventory(null, size());
        ItemStack[] was = current(owner), cur = was.clone();
        for (int i = 0; i < cur.length; i++) tmp.setItem(i, cur[i] == null ? null : cur[i].clone());
        if (!tmp.addItem(all.stream().map(ItemStack::clone).toArray(ItemStack[]::new)).isEmpty()) return false;
        put(owner, tmp.getContents());
        List<Delivery> u = unseen.computeIfAbsent(owner, k -> new ArrayList<>());
        Delivery d = new Delivery(sender, items.stream().mapToInt(ItemStack::getAmount).sum(), letter != null, plugin.clock().millis());
        u.add(d);
        if (receipt != null) receipts.add(receipt);
        if (!saved()) {
            receipts.remove(receipt);
            put(owner, was);
            u.remove(d);
            return false;
        }
        look(b);
        Player p = Bukkit.getPlayer(owner);
        if (p != null) {
            plugin.messenger().send(p, "mail-arrived", Messenger.Channel.CHAT, Placeholder.unparsed("who", sender),
                    Placeholder.unparsed("what", MailRules.what(d.items(), letter == null ? 0 : 1)));
            p.playSound(p.getLocation(), Sound.BLOCK_NOTE_BLOCK_BELL, 0.6f, 1.6f);
        }
        plugin.testHooks().log("SMPMAIL", Map.of("event", "sent", "player", sender, "to", b.ownerName(), "items", d.items(), "letter", letter != null, "online", p != null));
        return true;
    }

    /** The sender has written down that it arrived. (On disk with the next save; one too many there does no harm.) */
    void forgetReceipt(String receipt) { receipts.remove(receipt); }

    /**
     * The owner of the base around it sends a mailbox back (Bases hands its item to its owner): gone from the list and
     * the file, then from the world. False: nothing happened. The mail in it stays its owner's, unsent parcels go home.
     */
    boolean sendBack(String key) {
        Box b = boxes.get(key);
        if (b == null || broken) return false;
        boxes.remove(key);
        if (!saved()) {
            boxes.put(key, b);
            return false;
        }
        removeLook(b);
        closeParcelsFor(key);
        World w = Bukkit.getWorld(b.world());
        if (w != null && w.getBlockAt(b.x(), b.y(), b.z()).getType() == BASE) w.getBlockAt(b.x(), b.y(), b.z()).setType(Material.AIR);
        plugin.testHooks().log("SMPMAIL", Map.of("event", "sent-back", "owner", b.ownerName()));
        return true;
    }

    void shutdown() {
        // a disabling plugin gets no events any more, so closing the screen alone would not hand the parcel back
        // (the items sat in the parcel and were gone after a restart: skeptic round 2026-12-21). Give back first.
        for (ParcelHolder h : List.copyOf(parcels.values())) {
            parcels.remove(h.sender);
            Player s = Bukkit.getPlayer(h.sender);
            if (s != null) {
                giveBack(s, h);
                s.closeInventory();
                s.saveData();
            }
        }
        save();
    }

    // ------------------------------------------------------------------ test hooks
    private void hooks() {
        TestHooks t = plugin.testHooks();
        t.ledgerExtra(() -> {
            List<TestHooks.Held> all = new ArrayList<>();
            for (UUID u : new HashSet<>(stored.keySet()))
                for (ItemStack it : current(u)) if (it != null && !it.isEmpty()) all.add(new TestHooks.Held(null, 0, 0, 0, it));
            for (ParcelHolder h : parcels.values())
                for (int i = 0; i < PARCEL; i++) {
                    ItemStack it = h.inv.getItem(i);
                    if (it != null && !it.isEmpty()) all.add(new TestHooks.Held(null, 0, 0, 0, it));
                }
            return all;
        });
        t.state("mailboxes", a -> {
            List<Map<String, Object>> l = new ArrayList<>();
            for (Box b : boxes.values()) {
                var d = findLook(b);
                var lab = findLabel(b);
                l.add(Map.of("owner", b.ownerName(), "world", b.world(), "x", b.x(), "y", b.y(), "z", b.z(), "facing", b.facing(),
                        "look", d == null ? "" : String.valueOf(d.getItemStack().getItemMeta().getItemModel()),
                        "label", lab == null ? "" : net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(lab.text())));
            }
            return Map.of("boxes", l, "recipe", Bukkit.getRecipe(recipeKey) != null, "broken", broken);
        });
        t.state("mail", name -> {                                   // `state mail <owner>`: their mail + unseen list
            Player p = Bukkit.getPlayerExact(name);
            if (p == null) return Map.of("error", "state mail <online player>");
            List<Map<String, Object>> slots = new ArrayList<>();
            for (ItemStack it : current(p.getUniqueId())) {
                if (it == null || it.isEmpty()) continue;
                Map<String, Object> m = new LinkedHashMap<>(TestHooks.item(it));
                if (it.getItemMeta() instanceof BookMeta bm) {
                    m.put("title", bm.getTitle());
                    m.put("author", bm.getAuthor());
                    m.put("pages", bm.pages().stream().map(c -> net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(c)).toList());
                }
                slots.add(m);
            }
            List<Map<String, Object>> u = new ArrayList<>();
            for (Delivery d : unseen.getOrDefault(p.getUniqueId(), List.of()))
                u.add(Map.of("sender", d.sender(), "items", d.items(), "letter", d.letter()));
            ParcelHolder ph = parcels.get(p.getUniqueId());
            return Map.of("slots", slots, "unseen", u, "open", open.containsKey(p.getUniqueId()), "writing", writing.containsKey(p.getUniqueId()),
                    "parcel", ph == null ? "" : ph.letter == null ? "-" : ph.letter);
        });
        t.state("mail-item", name -> {                              // `state mail-item <player>`: the tagged item
            Player p = Bukkit.getPlayerExact(name);
            if (p != null) p.getInventory().addItem(item());
            return Map.of("given", p != null);
        });
        t.state("mail-playtime", a -> {                             // `state mail-playtime <player> <minutes>`
            String[] v = a.split(" ");
            Player p = Bukkit.getPlayerExact(v[0]);
            if (p == null) return Map.of("error", "no such player");
            p.setStatistic(Statistic.PLAY_ONE_MINUTE, Integer.parseInt(v[1]) * 1200);
            firstDayHints();
            return Map.of("ok", true);
        });
        t.reset("mailboxes", () -> {
            for (ParcelHolder h : List.copyOf(parcels.values())) { Player s = Bukkit.getPlayer(h.sender); if (s != null) s.closeInventory(); }
            for (OwnerHolder h : List.copyOf(open.values())) for (var v : List.copyOf(h.inv.getViewers())) v.closeInventory();
            for (Box b : List.copyOf(boxes.values())) removeLook(b);
            boxes.clear(); stored.clear(); unseen.clear(); open.clear(); parcels.clear(); writing.clear(); unreadable.clear(); receipts.clear();
            save();
        });
    }
}
