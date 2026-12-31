package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.TradeBook.Entry;
import fun.cuzzilla.smp.polish.core.TradeBook.Leg;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** trades.yml: the trades that count but aren't in both players' files yet (core/TradeBook); almost always empty. Strict: anything odd throws. */
final class TradeFile {
    static final int VERSION = 1;

    private TradeFile() { }

    static YamlConfiguration yaml(List<Entry<ItemStack>> open) {
        YamlConfiguration y = new YamlConfiguration();
        y.set("version", VERSION);
        List<Object> l = new ArrayList<>();
        for (Entry<ItemStack> e : open) l.add(List.of(leg(e.a()), leg(e.b())));
        y.set("open", l);
        return y;
    }

    private static Map<String, Object> leg(Leg<ItemStack> leg) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("player", leg.player().toString());
        m.put("seq", leg.seq());
        m.put("gets", leg.gets().isEmpty() ? "" : Base64.getEncoder().encodeToString(ItemStack.serializeItemsAsBytes(leg.gets())));
        return m;
    }

    static List<Entry<ItemStack>> entries(YamlConfiguration y) {
        List<Entry<ItemStack>> out = new ArrayList<>();
        if (y.getKeys(false).isEmpty()) return out;                 // no file yet
        if (y.getInt("version") != VERSION) throw new IllegalArgumentException("version " + y.get("version"));
        if (!(y.get("open") instanceof List<?> l)) throw new IllegalArgumentException("no list of trades");
        for (Object o : l) {
            if (!(o instanceof List<?> two) || two.size() != 2) throw new IllegalArgumentException("a trade without two sides");
            out.add(new Entry<>(leg(two.get(0)), leg(two.get(1))));
        }
        return out;
    }

    private static Leg<ItemStack> leg(Object o) {
        if (!(o instanceof Map<?, ?> m) || !(m.get("seq") instanceof Number seq) || !(m.get("gets") instanceof String gets)) throw new IllegalArgumentException("half a side: " + o);
        return new Leg<>(UUID.fromString(String.valueOf(m.get("player"))), seq.longValue(),
                gets.isEmpty() ? List.of() : List.of(ItemStack.deserializeItemsFromBytes(Base64.getDecoder().decode(gets))));
    }
}
