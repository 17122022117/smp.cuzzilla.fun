package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.Fmt;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;

import java.time.Instant;

/** %smppolish_*% for TAB: deaths, playtime, flair, day, afk, input, voice, and the tab list's per-server parts (server,
 *  network, tab_info, tab_suffix, below, below_fancy: TabLines). Reads caches only. */
final class PolishExpansion extends PlaceholderExpansion {
    private final SmpPolish plugin;

    PolishExpansion(SmpPolish plugin) {
        this.plugin = plugin;
    }

    @Override public String getIdentifier() { return "smppolish"; }
    @Override public String getAuthor() { return "smp.cuzzilla.fun"; }
    @Override public String getVersion() { return plugin.getPluginMeta().getVersion(); }
    @Override public boolean persist() { return true; }

    @Override
    public String onRequest(OfflinePlayer p, String params) {
        if (params.equals("day")) return plugin.settings().season().label(Instant.now());
        TabLines tab = plugin.tabLines();
        if (params.equals("server")) return tab.server();
        if (params.equals("network")) return tab.network();
        if (p == null) return "";
        switch (params) {                           // the per-server parts of the shared TAB config (TabLines)
            case "tab_info": return tab.row(p.getUniqueId()).info();
            case "tab_suffix": return tab.row(p.getUniqueId()).suffix();
            case "below": return Long.toString(tab.row(p.getUniqueId()).below());
            case "below_fancy": return tab.row(p.getUniqueId()).belowFancy();
            default: break;
        }
        Stats.Snap s = plugin.stats().get(p.getUniqueId());
        return switch (params) {
            case "afk" -> p instanceof org.bukkit.entity.Player pl && plugin.afk() != null && plugin.afk().isAfk(pl)
                    ? "  &#9aa3a8&ozzz" : "";
            case "deaths" -> Long.toString(s.deaths());
            case "playtime" -> Fmt.playtime(s.playTicks());
            case "input" -> {                       // the input badge for TAB (icon + space, or nothing)
                String g = p instanceof org.bukkit.entity.Player pl ? InputBadges.glyph(plugin.inputs().mode(pl)) : null;
                yield g == null ? "" : "&#9aa3a8" + g + " ";
            }
            case "voice" -> p instanceof org.bukkit.entity.Player pl && plugin.settings().on("voice.name-tags")   // TAB tagsuffix
                    ? VoiceTags.placeholder(plugin.voiceTags().mark(pl)) : "";
            case "flair" -> {
                String f = plugin.store().flairs.get(p.getUniqueId());
                yield f == null ? "" : "✦" + f + "✦";
            }
            default -> null;
        };
    }
}
