package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.RadioRules;
import io.papermc.paper.datacomponent.DataComponentTypes;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.persistence.PersistentDataType;

/**
 * Hand radios (owner 2026-12-21): a craftable walkie-talkie on an open channel 1-99. Hold it (either hand) and your
 * push-to-talk reaches everyone tuned to that channel anywhere in the season worlds, nether and end included, through
 * the voice relay with a radio sound; people near you still hear your own voice as always. Right-click tunes it.
 * <p>
 * Talk = held, listen = carried (anywhere in the inventory). Why carried: a walkie-talkie on your belt still plays, and
 * friends must be able to hear a call while they mine, fight or build with something else in their hands; holding it is
 * the "press to talk" part, so a radio in the bag never sends your voice by accident.
 * <p>
 * The server decides it, never the client: every voice positions post (VoicePositions, 5 a second) carries each
 * player's channels ("rtx" = talking on, "rrx" = listening to) and the gateway routes radio audio from those. Season
 * worlds only (so not in the arena, the deathmatch or Season 0, whose configs have no season worlds); spectators and
 * dead players are off the air.
 */
final class Radios implements Listener {
    static final NamespacedKey MODEL = new NamespacedKey("smp", "radio");
    /** Within this many blocks a channel mate gets the real voice instead of the radio (gateway voice.py: 24 + 4). */
    private static final double HEARS_VOICE = 28;
    private final SmpPolish plugin;
    private final NamespacedKey tag, recipeKey;

    Radios(SmpPolish plugin) {
        this.plugin = plugin;
        this.tag = new NamespacedKey(plugin, "radio-channel");
        this.recipeKey = new NamespacedKey(plugin, "radio");
        if (on()) {
            Bukkit.removeRecipe(recipeKey);
            ShapedRecipe r = new ShapedRecipe(recipeKey, item(1));
            r.shape(" A ", "IRI", "ICI");
            r.setIngredient('A', Material.LIGHTNING_ROD);   // the aerial
            r.setIngredient('I', Material.IRON_INGOT);
            r.setIngredient('R', Material.REDSTONE);
            r.setIngredient('C', Material.COPPER_INGOT);
            Bukkit.addRecipe(r);
        }
        Bukkit.getScheduler().runTaskTimer(plugin, this::heardCheck, 20, 10);
        plugin.testHooks().state("radio-item", a -> {          // "<player> <channel> [off|bag|drop]": main hand by default
            String[] w = a.trim().split("\\s+");
            Player p = Bukkit.getPlayerExact(w[0]);
            if (p == null) return Map.of("given", false);
            ItemStack r = item(w.length > 1 ? Integer.parseInt(w[1]) : 1);
            if (w.length > 2 && w[2].equals("off")) p.getInventory().setItemInOffHand(r);
            else if (w.length > 2 && w[2].equals("bag")) p.getInventory().setItem(20, r);
            else if (w.length > 2 && w[2].equals("drop")) p.getWorld().dropItem(p.getLocation(), r);   // picked up like any drop
            else p.getInventory().setItemInMainHand(r);
            return Map.of("given", true);
        });
        plugin.testHooks().state("radio", a -> {
            Player p = Bukkit.getPlayerExact(a.trim());
            if (p == null) return Map.of();
            ItemStack h = p.getInventory().getItemInMainHand();
            ItemStack face = p.getOpenInventory().getTopInventory().getHolder() instanceof Tuner t ? t.inv.getItem(4) : null;
            return Map.of("tx", transmit(p), "rx", listen(p), "recipe", Bukkit.getRecipe(recipeKey) != null,
                    "held", isRadio(h) ? channel(h) : 0, "name", isRadio(h) ? plain(h.getItemMeta().displayName()) : "",
                    "dial", face == null ? Map.of() : Map.of("count", face.getAmount(), "name", plain(face.getItemMeta().displayName()),
                            "left", plain(t2(p, 3)), "right", plain(t2(p, 5))));
        });
    }

    private static Component t2(Player p, int slot) {
        ItemStack b = p.getOpenInventory().getTopInventory().getItem(slot);
        return b == null ? null : b.getItemMeta().displayName();
    }

    private static String plain(Component c) {
        return c == null ? "" : net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(c);
    }

    boolean on() {
        return plugin.settings().on("radio.enabled") && !plugin.settings().qolWorlds().isEmpty();
    }

    @SuppressWarnings("UnstableApiUsage")
    ItemStack item(int channel) {
        ItemStack s = new ItemStack(Material.PAPER);
        s.setData(DataComponentTypes.MAX_STACK_SIZE, 1);
        s.editMeta(m -> {
            m.setItemModel(MODEL);
            m.getPersistentDataContainer().set(tag, PersistentDataType.INTEGER, RadioRules.clamp(channel));
        });
        label(s);
        return s;
    }

    /** Name + lore follow the channel, so it shows on the item itself (hover, the held-item name, the hotbar tooltip). */
    private void label(ItemStack s) {
        int ch = channel(s);
        s.editMeta(m -> {
            m.displayName(Component.text("Radio", Brand.GLOW).append(Component.text(" · CH " + ch, Brand.TEXT))
                    .decoration(TextDecoration.ITALIC, false));
            m.lore(List.of(Component.text("hold it + push-to-talk: everyone on CH " + ch + " hears you", Brand.IRON).decoration(TextDecoration.ITALIC, false),
                    Component.text("carried, you hear CH " + ch + " · right-click to tune", Brand.IRON).decoration(TextDecoration.ITALIC, false),
                    Component.text("needs voice chat on: Options, SMP Settings, Voice", Brand.IRON).decoration(TextDecoration.ITALIC, false)));
        });
    }

    boolean isRadio(ItemStack s) {
        return s != null && s.hasItemMeta() && s.getItemMeta().getPersistentDataContainer().has(tag, PersistentDataType.INTEGER);
    }

    int channel(ItemStack s) {
        Integer v = s.getItemMeta().getPersistentDataContainer().get(tag, PersistentDataType.INTEGER);
        return RadioRules.clamp(v == null ? 1 : v);
    }

    /** On the air here: season worlds, alive, not a spectator. */
    private boolean allowed(Player p) {
        return on() && plugin.settings().play(p.getWorld()) && !p.isDead() && p.getGameMode() != GameMode.SPECTATOR;
    }

    int transmit(Player p) {
        ItemStack m = p.getInventory().getItemInMainHand(), o = p.getInventory().getItemInOffHand();
        return RadioRules.transmit(allowed(p), isRadio(m) ? channel(m) : 0, isRadio(o) ? channel(o) : 0);
    }

    List<Integer> listen(Player p) {
        if (!allowed(p)) return List.of();
        List<Integer> chs = new ArrayList<>();
        int car = plugin.cars() == null ? 0 : plugin.cars().radio(p);             // the car radio: everyone inside hears it
        if (car > 0) chs.add(car);
        for (ItemStack s : p.getInventory().getContents()) if (isRadio(s)) chs.add(channel(s));   // hotbar, bag, armour, off hand
        return RadioRules.listen(true, chs);
    }

    @EventHandler
    void onJoin(PlayerJoinEvent e) {
        if (on()) e.getPlayer().discoverRecipe(recipeKey);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onCraft(CraftItemEvent e) {
        if (isRadio(e.getRecipe().getResult()) && e.getWhoClicked() instanceof Player p) plugin.hints().offerAfterScreen(p, "radio");
    }

    /** A radio picked up off the ground (a friend dropped one for you): the same one-time how-to. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onPickup(org.bukkit.event.entity.EntityPickupItemEvent e) {
        if (on() && e.getEntity() instanceof Player p && isRadio(e.getItem().getItemStack())) plugin.hints().offer(p, "radio");
    }

    /**
     * The first time someone else's voice comes over a player's radio, a one-time line says what that was and how to
     * answer (owner 2026-12-21: friends must understand what just happened). Who talks comes from the voice relay's
     * name-tag marks (VoiceTags, refreshed with every positions post), so it is the same "talking" the relay routes on.
     */
    private void heardCheck() {
        if (!on()) return;
        Map<Integer, Player> talking = new HashMap<>();
        for (Player p : Bukkit.getOnlinePlayers()) {
            int tx = transmit(p);
            if (tx > 0 && "talking".equals(plugin.voiceTags().mark(p))) talking.putIfAbsent(tx, p);
        }
        if (talking.isEmpty()) return;
        for (Player p : Bukkit.getOnlinePlayers()) {
            for (int ch : listen(p)) {
                Player who = talking.get(ch);
                if (who == null || who == p || plugin.hints().seen(p, "radio-heard")) continue;
                // close by they hear the talker's own voice, not the radio (the relay never sends both: gateway voice.py
                // RADIO_NEAR + hysteresis = 28 blocks): the line waits for the first call that really is the radio
                if (who.getWorld() == p.getWorld() && who.getLocation().distance(p.getLocation()) <= HEARS_VOICE) continue;
                plugin.hints().offer(p, "radio-heard", Placeholder.unparsed("who", who.getName()), Placeholder.unparsed("ch", String.valueOf(ch)));
                plugin.testHooks().log("SMPRADIO", Map.of("event", "heard-hint", "player", p.getName(), "from", who.getName(), "channel", ch));
            }
        }
    }

    // ------------------------------------------------------------------ the tuner

    private static final int[] STEPS = {0, 0, -10, -1, 0, 1, 10, 0, 0};   // −10 −1 [radio] +1 +10 in the middle of the row

    private static final class Tuner implements InventoryHolder {
        Inventory inv;
        EquipmentSlot hand;

        @Override
        public Inventory getInventory() {
            return inv;
        }
    }

    /** Right-click with a radio: the tuner (a click on a door, chest or button still does what it always did). */
    @EventHandler(priority = EventPriority.HIGH)
    void onUse(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        if (e.getHand() == null || !isRadio(e.getItem())) return;
        if (e.getAction() == Action.RIGHT_CLICK_BLOCK && e.getClickedBlock() != null && e.getClickedBlock().getType().isInteractable()
                && !e.getPlayer().isSneaking()) return;
        e.setCancelled(true);
        if (!on()) return;
        open(e.getPlayer(), e.getHand());
    }

    void open(Player p, EquipmentSlot hand) {
        ItemStack r = p.getInventory().getItem(hand);
        if (!isRadio(r)) return;
        Tuner t = new Tuner();
        t.hand = hand;
        t.inv = Bukkit.createInventory(t, 9, Component.text("Radio dial"));
        fill(t, channel(r));
        p.openInventory(t.inv);
        plugin.testHooks().log("SMPRADIO", Map.of("event", "tuner", "player", p.getName(), "channel", channel(r)));
    }

    private void fill(Tuner t, int ch) {
        for (int i = 0; i < 9; i++) {
            int step = STEPS[i];
            if (step == 0 && i != 4) {
                t.inv.setItem(i, null);
                continue;
            }
            ItemStack b;
            if (i == 4) {
                // the dial's face: a look-alike radio (not a radio: nothing in the menu is real) whose stack count IS the
                // channel, so the number sits big on the slot without hovering
                b = item(ch);
                b.editMeta(m -> {
                    m.getPersistentDataContainer().remove(tag);
                    m.setMaxStackSize(99);
                    m.displayName(Component.text("CH " + ch, Brand.GLOW).decoration(TextDecoration.BOLD, true).decoration(TextDecoration.ITALIC, false));
                    m.lore(List.of(
                            Component.text("red: down · green: up", Brand.IRON).decoration(TextDecoration.ITALIC, false),
                            Component.text("anyone on CH " + ch + " hears you · Esc when done", Brand.IRON).decoration(TextDecoration.ITALIC, false)));
                });
                b.setAmount(ch);
            } else {
                // solid red / green blocks (not faint panes); the count shows the step: 10 or 1
                b = new ItemStack(step < 0 ? Material.RED_CONCRETE : Material.LIME_CONCRETE, Math.abs(step));
                int to = RadioRules.tune(ch, step);
                b.editMeta(m -> {
                    m.displayName(Component.text((step > 0 ? "+" : "-") + Math.abs(step) + "  (to CH " + to + ")", step < 0 ? Brand.BLOOD : Brand.GLOW)
                            .decoration(TextDecoration.BOLD, true).decoration(TextDecoration.ITALIC, false));
                    m.lore(List.of(Component.text(step < 0 ? "channel down" : "channel up", Brand.IRON).decoration(TextDecoration.ITALIC, false)));
                });
            }
            t.inv.setItem(i, b);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    void onClick(InventoryClickEvent e) {
        if (!(e.getInventory().getHolder() instanceof Tuner t)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player p) || e.getClickedInventory() != e.getInventory()) return;
        int slot = e.getRawSlot();
        if (slot < 0 || slot >= 9 || STEPS[slot] == 0) return;
        ItemStack r = p.getInventory().getItem(t.hand);
        if (!isRadio(r)) {                                          // swapped away meanwhile: nothing to tune
            p.closeInventory();
            return;
        }
        int ch = RadioRules.tune(channel(r), STEPS[slot]);
        r.editMeta(m -> m.getPersistentDataContainer().set(tag, PersistentDataType.INTEGER, ch));
        label(r);
        p.getInventory().setItem(t.hand, r);
        fill(t, ch);
        p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.4f, 1.6f + 0.004f * ch);
        plugin.messenger().send(p, "radio-tuned", Messenger.Channel.ACTIONBAR, Placeholder.unparsed("ch", String.valueOf(ch)));
        plugin.testHooks().log("SMPRADIO", Map.of("event", "tuned", "player", p.getName(), "channel", ch));
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    void onDrag(InventoryDragEvent e) {
        if (e.getInventory().getHolder() instanceof Tuner) e.setCancelled(true);
    }

    /** For the voice positions post: {name: [tx, rx...]} only for players on the air (the rest send nothing). */
    Map<String, int[]> channels(Iterable<? extends Player> players) {
        Map<String, int[]> out = new HashMap<>();
        if (!on()) return out;
        for (Player p : players) {
            int tx = transmit(p);
            List<Integer> rx = listen(p);
            if (tx == 0 && rx.isEmpty()) continue;
            int[] v = new int[1 + rx.size()];
            v[0] = tx;
            for (int i = 0; i < rx.size(); i++) v[i + 1] = rx.get(i);
            out.put(p.getName(), v);
        }
        return out;
    }
}
