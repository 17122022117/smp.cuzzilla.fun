package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.Fmt;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;

import java.time.Instant;

/**
 * %smppolish_deaths%, %smppolish_playtime%, %smppolish_flair%, %smppolish_day% for TAB; on the race server
 * %smppolish_race_best% (the player's best lap on the track they picked, "" without one). Reads caches only.
 */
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
        if (p == null) return "";
        if (params.equals("race_best")) return plugin.racing().active() ? plugin.racing().bestLapLabel(p.getUniqueId()) : "";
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
