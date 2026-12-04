package fun.cuzzilla.smp.polish;

import com.mojang.brigadier.tree.LiteralCommandNode;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

import static com.mojang.brigadier.Command.SINGLE_SUCCESS;

/**
 * /vault (owner, batch 2): 9 private slots per player, kept forever (an alternative to keep_inventory: what's in the
 * vault isn't on you, so a death never drops it). Opens anywhere in the season worlds, but not within
 * vault.combat-seconds of PvP damage (dealt or taken), so it can't hide loot mid-fight.
 * <p>
 * Safety: one live inventory per player (opening twice shows the same one); every change is written back the next
 * tick, and on close (which also runs on disconnect and death) and on shutdown; the file is written atomically.
 */
final class Vault implements Listener {
    static final int SIZE = 9;

    static final class VaultHolder implements InventoryHolder {
        final UUID owner;
        Inventory inv;
        VaultHolder(UUID owner) { this.owner = owner; }
        @Override public Inventory getInventory() { return inv; }
    }

    private final SmpPolish plugin;
    private final File file;
    private final Map<UUID, ItemStack[]> stored = new ConcurrentHashMap<>();
    private final Map<UUID, VaultHolder> open = new HashMap<>();
    private final Map<UUID, Long> lastPvp = new ConcurrentHashMap<>();

    Vault(SmpPolish plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "vaults.yml");
        load();
        plugin.testHooks().ledgerExtra(() -> {
            List<TestHooks.Held> all = new ArrayList<>();
            for (UUID u : stored.keySet())
                for (ItemStack it : current(u)) if (it != null && !it.isEmpty()) all.add(new TestHooks.Held(null, 0, 0, 0, it));
            return all;
        });
        plugin.testHooks().state("vault", name -> {
            Player p = name == null ? null : Bukkit.getPlayerExact(name);
            if (p == null) return Map.of("error", "state vault <player>");
            List<Map<String, Object>> slots = new ArrayList<>();
            for (ItemStack it : current(p.getUniqueId()))
                slots.add(it == null || it.isEmpty() ? Map.of() : TestHooks.item(it));
            return Map.of("slots", slots, "open", open.containsKey(p.getUniqueId()));
        });
        plugin.testHooks().reset("vaults", () -> {
            for (VaultHolder h : new ArrayList<>(open.values())) for (var v : new ArrayList<>(h.inv.getViewers())) v.closeInventory();
            open.clear();
            stored.clear();
            lastPvp.clear();
            save();
        });
    }

    /** The live contents: the open GUI if it's open, else the stored copy. */
    private ItemStack[] current(UUID u) {
        VaultHolder h = open.get(u);
        if (h != null) return h.inv.getContents();
        return stored.getOrDefault(u, new ItemStack[SIZE]);
    }

    // ------------------------------------------------------------------ /vault
    LiteralCommandNode<CommandSourceStack> node() {
        return Commands.literal("vault")
                .requires(s -> s.getSender().hasPermission("smppolish.vault") && s.getExecutor() instanceof Player)
                .executes(c -> openFor((Player) c.getSource().getExecutor()))
                .build();
    }

    private int openFor(Player p) {
        if (!plugin.settings().on("vault.enabled") || !plugin.settings().qol(p.getWorld())) {
            plugin.messenger().send(p, "vault-off", Messenger.Channel.CHAT);
            return 0;
        }
        long left = combatLeft(p);
        if (left > 0) {
            plugin.messenger().send(p, "vault-combat", Messenger.Channel.CHAT,
                    Placeholder.unparsed("time", fun.cuzzilla.smp.polish.core.GraveRules.mmss(left)));
            return 0;
        }
        VaultHolder h = open.computeIfAbsent(p.getUniqueId(), u -> {
            VaultHolder nh = new VaultHolder(u);
            Component title = plugin.messenger().render("vault-title", Messenger.Channel.ACTIONBAR);
            nh.inv = Bukkit.createInventory(nh, SIZE, title == null ? Component.text("vault") : title);
            nh.inv.setContents(Arrays.copyOf(stored.getOrDefault(u, new ItemStack[SIZE]), SIZE));
            return nh;
        });
        p.openInventory(h.inv);
        p.playSound(p.getLocation(), Sound.BLOCK_ENDER_CHEST_OPEN, 0.5f, 1.1f);
        plugin.testHooks().log("SMPVAULT", Map.of("event", "opened", "player", p.getName()));
        return SINGLE_SUCCESS;
    }

    long combatLeft(Player p) {
        Long t = lastPvp.get(p.getUniqueId());
        if (t == null) return 0;
        long window = plugin.settings().merged().getLong("vault.combat-seconds") * 1000L;
        return Math.max(0, t + window - plugin.clock().millis());
    }

    // ------------------------------------------------------------------ combat tracking (PvP only)
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onDamage(EntityDamageByEntityEvent e) {
        if (!(e.getEntity() instanceof Player victim)) return;
        Player attacker = e.getDamager() instanceof Player a ? a
                : e.getDamager() instanceof Projectile pr && pr.getShooter() instanceof Player s ? s : null;
        if (attacker == null || attacker.equals(victim)) return;
        long now = plugin.clock().millis();
        lastPvp.put(victim.getUniqueId(), now);
        lastPvp.put(attacker.getUniqueId(), now);
        // an open vault closes when a fight starts
        for (Player p : List.of(victim, attacker))
            if (p.getOpenInventory().getTopInventory().getHolder(false) instanceof VaultHolder) p.closeInventory();
    }

    // ------------------------------------------------------------------ write-back
    @EventHandler(priority = EventPriority.MONITOR)
    void onClick(InventoryClickEvent e) {
        if (holder(e.getView().getTopInventory()) instanceof VaultHolder h) Bukkit.getScheduler().runTask(plugin, () -> sync(h));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onDrag(InventoryDragEvent e) {
        if (holder(e.getView().getTopInventory()) instanceof VaultHolder h) Bukkit.getScheduler().runTask(plugin, () -> sync(h));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onClose(InventoryCloseEvent e) {
        if (!(holder(e.getInventory()) instanceof VaultHolder h)) return;
        sync(h); // now, not next tick: a quit or death must not leave a stale copy
        Bukkit.getScheduler().runTask(plugin, () -> {
            VaultHolder still = open.get(h.owner);
            if (still == h && h.inv.getViewers().isEmpty()) open.remove(h.owner);
        });
    }

    private static InventoryHolder holder(Inventory inv) {
        return inv == null ? null : inv.getHolder(false);
    }

    private void sync(VaultHolder h) {
        if (open.get(h.owner) != h) return;
        stored.put(h.owner, Arrays.copyOf(h.inv.getContents(), SIZE));
        save();
    }

    // ------------------------------------------------------------------ discovery
    @EventHandler(priority = EventPriority.MONITOR)
    void onRespawn(PlayerRespawnEvent e) {
        Player p = e.getPlayer();
        if (!plugin.settings().on("vault.enabled")) return;
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (p.isOnline() && plugin.settings().qol(p.getWorld())) plugin.hints().offer(p, "vault");
        }, 60);
    }

    // ------------------------------------------------------------------ storage
    private void load() {
        if (!file.isFile()) return;
        ConfigurationSection s = YamlConfiguration.loadConfiguration(file).getConfigurationSection("vaults");
        if (s == null) return;
        for (String k : s.getKeys(false)) {
            try {
                ItemStack[] items = new ItemStack[SIZE];
                List<String> l = s.getStringList(k);
                for (int i = 0; i < Math.min(SIZE, l.size()); i++)
                    if (!l.get(i).isEmpty()) items[i] = ItemStack.deserializeBytes(Base64.getDecoder().decode(l.get(i)));
                stored.put(UUID.fromString(k), items);
            } catch (RuntimeException ex) {
                plugin.getLogger().log(Level.SEVERE, "unreadable vault " + k + " in " + file + " (kept in the file)", ex);
            }
        }
    }

    void save() {
        YamlConfiguration y = new YamlConfiguration();
        for (var e : stored.entrySet()) {
            List<String> l = new ArrayList<>();
            for (ItemStack it : e.getValue()) l.add(it == null || it.isEmpty() ? "" : Base64.getEncoder().encodeToString(it.serializeAsBytes()));
            y.set("vaults." + e.getKey(), l);
        }
        try {
            File tmp = new File(file.getParentFile(), file.getName() + ".tmp");
            y.save(tmp);
            java.nio.file.Files.move(tmp.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException ex) {
            plugin.getLogger().log(Level.SEVERE, "could not save " + file, ex);
        }
    }

    void shutdown() {
        for (VaultHolder h : new ArrayList<>(open.values())) stored.put(h.owner, Arrays.copyOf(h.inv.getContents(), SIZE));
        save();
    }
}
