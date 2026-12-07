package fun.cuzzilla.smp.polish;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;

/**
 * Input badges (owner, 2026-12-07): the icon beside a name in chat and tab shows what that player plays with. The
 * client reports it to the gateway (its own session only); the gateway hands the current values back with every
 * voice positions post (VoicePositions). The glyphs are private-use characters drawn by the smp.cuzzilla.fun client's
 * built-in icon pack (client/icons): U+E100 keyboard, U+E101 controller, U+E102 phone.
 */
final class InputBadges {
    private final Map<String, String> byName = new ConcurrentHashMap<>();

    /** Replace everything with the gateway's answer ({name: mode}); unknown modes are ignored. */
    void update(JsonObject inputs) {
        Map<String, String> next = new java.util.HashMap<>();
        for (Map.Entry<String, JsonElement> e : inputs.entrySet()) {
            try {
                String m = e.getValue().getAsString();
                if (glyph(m) != null) next.put(e.getKey(), m);
            } catch (RuntimeException ignored) {
                // one odd value must not drop the rest
            }
        }
        byName.keySet().retainAll(next.keySet());
        byName.putAll(next);
    }

    String mode(Player p) {
        return byName.get(p.getName());
    }

    static String glyph(String mode) {
        if (mode == null) return null;
        return switch (mode) {
            case "kbm" -> "";
            case "pad" -> "";
            case "touch" -> "";
            default -> null;
        };
    }

    static String describe(String mode) {
        return switch (mode) {
            case "pad" -> "plays on a controller";
            case "touch" -> "plays on a phone or tablet";
            default -> "plays on keyboard and mouse";
        };
    }

    /** The badge as a chat component (grey icon + space), or empty when unknown. */
    Component badge(Player p) {
        String g = glyph(mode(p));
        return g == null ? Component.empty() : Component.text(g, Brand.IRON).append(Component.space());
    }
}
