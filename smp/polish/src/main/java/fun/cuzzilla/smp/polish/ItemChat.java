package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.ItemCard;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextReplacementConfig;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * [item] in chat (QoL batch 4 #15): "[item]" in a chat message becomes the held item's name in its rarity colour, with
 * a hover card (count, enchantments, lore, durability) built by core/ItemCard from a sanitised copy. Discord gets
 * "[Diamond Sword]" as text; the other game servers get the same card through the bot (DiscordRelay adds its code to
 * the chat event; `smppolish fromserveritem` shows it there).
 */
final class ItemChat implements Listener {
    static final Pattern TOKEN = Pattern.compile("(?i)\\[item]");
    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

    private final SmpPolish plugin;
    /** The card of a player's chat line in flight: DiscordRelay takes it (same event, later priority). */
    private final Map<UUID, ItemCard.Card> pending = new ConcurrentHashMap<>();
    private volatile Map<String, Object> last = Map.of();

    ItemChat(SmpPolish plugin) {
        this.plugin = plugin;
        plugin.testHooks().state("item-chat", a -> last);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onChat(AsyncChatEvent e) {
        pending.remove(e.getPlayer().getUniqueId());
        if (!plugin.settings().on("qol4-server.item-chat.enabled")) return;
        Player p = e.getPlayer();
        if (!TOKEN.matcher(PLAIN.serialize(e.message())).find()) {
            if (!plugin.hints().seen(p, "item-chat")) Bukkit.getScheduler().runTask(plugin, () -> {
                if (p.isOnline() && plugin.settings().play(p.getWorld()) && worthShowing(p.getInventory().getItemInMainHand()))
                    plugin.hints().offer(p, "item-chat");
            });
            return;
        }
        ItemCard.Card card;
        try {   // the held item is read on the main thread (chat is async); a stalled server just leaves "[item]" as text
            card = Bukkit.isPrimaryThread() ? card(p.getInventory().getItemInMainHand())
                    : Bukkit.getScheduler().callSyncMethod(plugin, () -> card(p.getInventory().getItemInMainHand())).get(1, TimeUnit.SECONDS);
        } catch (Exception ex) {
            return;
        }
        if (card == null) return;
        e.message(e.message().replaceText(TextReplacementConfig.builder().match(TOKEN).once().replacement(component(card)).build()));
        pending.put(p.getUniqueId(), card);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("player", p.getName());
        m.put("name", card.name());
        m.put("rarity", card.rarity());
        m.put("lines", card.lines());
        last = m;
        plugin.testHooks().log("SMPITEMCHAT", m);
        Bukkit.getScheduler().runTask(plugin, () -> plugin.hints().firstTime(p, "item-chat"));      // they know it: no hint
    }

    /** Something people talk about: named, enchanted, or with a story of its own (a gun, a car). */
    private static boolean worthShowing(ItemStack it) {
        return !it.isEmpty() && (it.hasData(DataComponentTypes.CUSTOM_NAME) || !it.getEnchantments().isEmpty());
    }

    /** DiscordRelay: the card of this player's chat line (once), or null. */
    ItemCard.Card take(UUID player) {
        return pending.remove(player);
    }

    /** The sanitised card of an item, or null for an empty hand. */
    static ItemCard.Card card(ItemStack it) {
        if (it == null || it.isEmpty()) return null;
        String name = null;
        if (it.hasData(DataComponentTypes.CUSTOM_NAME)) name = PLAIN.serialize(it.getData(DataComponentTypes.CUSTOM_NAME));
        if (name == null || name.isBlank()) {
            try {
                @SuppressWarnings("deprecation") String n = it.getI18NDisplayName();     // vanilla's English name
                name = n;
            } catch (RuntimeException ex) {
                name = null;
            }
        }
        if (name == null || name.isBlank()) name = DeathRecaps.itemName(it);
        String rarity = "common";
        var r = it.getData(DataComponentTypes.RARITY);
        if (r != null) rarity = r.name().toLowerCase(java.util.Locale.ROOT);
        List<String> ench = new ArrayList<>();
        var enchants = it.getEnchantments();
        if (!enchants.isEmpty() && (rarity.equals("common") || rarity.equals("uncommon"))) rarity = "rare";   // vanilla's glint bump
        else if (!enchants.isEmpty() && rarity.equals("rare")) rarity = "epic";
        enchants.forEach((k, v) -> ench.add(DeathRecaps.words(k.getKey().getKey()) + (k.getMaxLevel() > 1 || v > 1 ? " " + ItemCard.roman(v) : "")));
        if (it.hasData(DataComponentTypes.STORED_ENCHANTMENTS))
            it.getData(DataComponentTypes.STORED_ENCHANTMENTS).enchantments().forEach((k, v) ->
                    ench.add(DeathRecaps.words(k.getKey().getKey()) + (k.getMaxLevel() > 1 || v > 1 ? " " + ItemCard.roman(v) : "")));
        List<String> lore = new ArrayList<>();
        if (it.hasData(DataComponentTypes.LORE))
            for (Component l : it.getData(DataComponentTypes.LORE).lines()) {
                if (lore.size() >= ItemCard.MAX_LORE) break;
                lore.add(PLAIN.serialize(l));
            }
        String dur = null;
        Integer max = it.getData(DataComponentTypes.MAX_DAMAGE), dmg = it.getData(DataComponentTypes.DAMAGE);
        if (max != null && max > 0 && !it.hasData(DataComponentTypes.UNBREAKABLE))
            dur = "durability " + (max - (dmg == null ? 0 : dmg)) + " / " + max;
        return ItemCard.of(name, rarity, it.getAmount(), ench, lore, dur);
    }

    static TextColor colour(String rarity) {
        return switch (rarity) {
            case "uncommon" -> NamedTextColor.YELLOW;
            case "rare" -> NamedTextColor.AQUA;
            case "epic" -> NamedTextColor.LIGHT_PURPLE;
            default -> NamedTextColor.WHITE;
        };
    }

    /** "[Name]" in the rarity colour (vanilla's item colours), with the card as its hover. */
    static Component component(ItemCard.Card c) {
        Component hover = Component.text(c.name(), colour(c.rarity()));
        for (String l : c.lines()) hover = hover.appendNewline().append(Component.text(l, Brand.IRON));
        return Component.text("[" + c.name() + "]", colour(c.rarity())).decoration(TextDecoration.ITALIC, false)
                .hoverEvent(HoverEvent.showText(hover));
    }

    /** A relayed line from another server: its "[Name]" gets the card's hover again (same caps, re-checked). */
    static Component withCard(Component line, ItemCard.Card c) {
        return line.replaceText(TextReplacementConfig.builder().matchLiteral("[" + c.name() + "]").once()
                .replacement(component(c)).build());
    }
}
