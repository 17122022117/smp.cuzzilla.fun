package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.Fmt;
import io.papermc.paper.chat.ChatRenderer;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

import java.time.Instant;

/** {@code [SMP] ✦flair✦ name » message}, with a hover card on the name. Runs async: reads caches only. */
final class ChatFormat implements Listener {
    private final SmpPolish plugin;

    ChatFormat(SmpPolish plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    void onChat(AsyncChatEvent e) {
        e.renderer(ChatRenderer.viewerUnaware((source, displayName, message) -> line(source, message)));
    }

    Component line(Player p, Component message) {
        String flair = plugin.store().flairs.get(p.getUniqueId());
        Component c = Brand.tag().append(Component.space());
        if (flair != null) c = c.append(Component.text("✦" + flair + "✦", Brand.EMBER)).append(Component.space());
        c = c.append(plugin.inputs().badge(p));
        if (plugin.settings().on("chat.heads"))                    // chat heads (owner 2026-12-10): the sender's face, 26.3 head object
            c = c.append(Component.object(net.kyori.adventure.text.object.ObjectContents.playerHead(p.getUniqueId()))).append(Component.space());
        return c.append(name(p)).append(Component.text(" » ", Brand.IRON)).append(message.colorIfAbsent(Brand.TEXT));
    }

    /** The player's name with the hover card (also used by /stats and broadcasts). */
    Component name(Player p) {
        return Component.text(p.getName(), Brand.TEXT).hoverEvent(HoverEvent.showText(card(p)));
    }

    Component card(Player p) {
        Stats.Snap s = plugin.stats().get(p.getUniqueId());
        String flair = plugin.store().flairs.get(p.getUniqueId());
        Component c = Component.empty().append(Component.text(p.getName(), Brand.TEXT, TextDecoration.BOLD)); // only the name is bold
        if (flair != null) c = c.appendNewline().append(Component.text("✦" + flair + "✦", Brand.EMBER));
        String input = plugin.inputs().mode(p);
        if (input != null) c = c.appendNewline().append(Component.text(InputBadges.glyph(input) + " " + InputBadges.describe(input), Brand.IRON));
        c = c.appendNewline().append(Component.text("☠ " + s.deaths() + " deaths", Brand.BLOOD))
                .append(Component.text("  ·  ", Brand.IRON))
                .append(Component.text("⏱ " + Fmt.playtime(s.playTicks()), Brand.GLOW));
        int day = plugin.settings().season().day(Instant.ofEpochMilli(s.firstPlayed()));
        String joined = s.firstPlayed() == 0 ? "new here" : day == 0 ? "here before day 1" : "joined on day " + day;
        return c.appendNewline().append(Component.text(joined, Brand.IRON, TextDecoration.ITALIC));
    }
}
